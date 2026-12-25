package com.arch.browser.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

/**
 * Single SQLite store for tabs, history, bookmarks and per-site settings.
 * WAL mode + synchronous=NORMAL for fast, low-latency writes.
 *
 * All methods block; callers MUST invoke them off the main thread (Dispatchers.IO).
 */
class ArchDatabase(context: Context) :
    SQLiteOpenHelper(context, NAME, null, VERSION) {

    override fun onConfigure(db: SQLiteDatabase) {
        db.enableWriteAheadLogging()
        db.execSQL("PRAGMA synchronous=NORMAL")
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE tabs(" +
                "_id INTEGER PRIMARY KEY AUTOINCREMENT," +
                "url TEXT," +
                "title TEXT," +
                "scroll_y INTEGER NOT NULL DEFAULT 0," +
                "position INTEGER NOT NULL DEFAULT 0," +
                "active INTEGER NOT NULL DEFAULT 0," +
                "updated_at INTEGER NOT NULL DEFAULT 0)"
        )

        db.execSQL(
            "CREATE TABLE history(" +
                "_id INTEGER PRIMARY KEY AUTOINCREMENT," +
                "url TEXT NOT NULL," +
                "title TEXT," +
                "updated_at INTEGER NOT NULL DEFAULT 0)"
        )
        db.execSQL("CREATE UNIQUE INDEX idx_history_url ON history(url)")
        db.execSQL("CREATE INDEX idx_history_updated ON history(updated_at DESC)")

        db.execSQL(
            "CREATE TABLE bookmarks(" +
                "_id INTEGER PRIMARY KEY AUTOINCREMENT," +
                "url TEXT NOT NULL," +
                "title TEXT," +
                "created_at INTEGER NOT NULL DEFAULT 0)"
        )
        db.execSQL("CREATE UNIQUE INDEX idx_bookmarks_url ON bookmarks(url)")

        db.execSQL(
            "CREATE TABLE site_settings(" +
                "domain TEXT PRIMARY KEY NOT NULL," +
                "data TEXT)"
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        // Version 1 only. Future migrations are added here.
    }

    // ---- tabs ----

    fun loadTabs(): List<TabRecord> {
        val out = ArrayList<TabRecord>()
        readableDatabase.rawQuery(
            "SELECT _id,url,title,scroll_y,position,active FROM tabs ORDER BY position ASC,_id ASC",
            null
        ).use { c ->
            while (c.moveToNext()) {
                out.add(
                    TabRecord(
                        id = c.getLong(0),
                        url = c.getString(1) ?: "about:blank",
                        title = c.getString(2) ?: "",
                        scrollY = c.getInt(3),
                        position = c.getInt(4),
                        active = c.getInt(5) == 1,
                    )
                )
            }
        }
        return out
    }

    /** Insert (id<=0) or update; returns the row id. */
    fun upsertTab(r: TabRecord): Long {
        val v = ContentValues().apply {
            put("url", r.url)
            put("title", r.title)
            put("scroll_y", r.scrollY)
            put("position", r.position)
            put("active", if (r.active) 1 else 0)
            put("updated_at", System.currentTimeMillis())
        }
        return if (r.id > 0) {
            writableDatabase.update("tabs", v, "_id=?", arrayOf(r.id.toString()))
            r.id
        } else {
            writableDatabase.insert("tabs", null, v)
        }
    }

    fun updateTab(id: Long, url: String, title: String, scrollY: Int) {
        val v = ContentValues().apply {
            put("url", url)
            put("title", title)
            put("scroll_y", scrollY)
            put("updated_at", System.currentTimeMillis())
        }
        writableDatabase.update("tabs", v, "_id=?", arrayOf(id.toString()))
    }

    fun deleteTab(id: Long) {
        writableDatabase.delete("tabs", "_id=?", arrayOf(id.toString()))
    }

    fun setActiveTab(id: Long) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.execSQL("UPDATE tabs SET active=0")
            db.execSQL("UPDATE tabs SET active=1 WHERE _id=?", arrayOf<Any>(id))
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    // ---- history ----

    fun addHistory(url: String, title: String, now: Long) {
        val v = ContentValues().apply {
            put("url", url)
            put("title", title)
            put("updated_at", now)
        }
        val updated = writableDatabase.update("history", v, "url=?", arrayOf(url))
        if (updated == 0) writableDatabase.insert("history", null, v)
    }

    /** Newest first, optionally filtered by a substring of the title or URL. */
    fun history(query: String = ""): List<PageRecord> = pages("history", "updated_at", query)

    /** Address bar and home screen: a few matching pages, bookmarks first. */
    fun suggest(query: String, limit: Int): List<PageRecord> =
        (pages("bookmarks", "created_at", query, limit) + pages("history", "updated_at", query, limit))
            .distinctBy { it.url }.take(limit)

    fun recent(limit: Int): List<PageRecord> = pages("history", "updated_at", "", limit)

    fun deleteHistory(id: Long) {
        writableDatabase.delete("history", "_id=?", arrayOf(id.toString()))
    }

    fun clearHistory() {
        writableDatabase.delete("history", null, null)
    }

    // ---- bookmarks ----

    fun bookmarks(query: String = ""): List<PageRecord> = pages("bookmarks", "created_at", query)

    fun renameBookmark(id: Long, title: String) {
        val v = ContentValues().apply { put("title", title) }
        writableDatabase.update("bookmarks", v, "_id=?", arrayOf(id.toString()))
    }

    fun isBookmarked(url: String): Boolean {
        readableDatabase.rawQuery("SELECT 1 FROM bookmarks WHERE url=? LIMIT 1", arrayOf(url)).use { c ->
            return c.moveToFirst()
        }
    }

    fun addBookmark(url: String, title: String, now: Long) {
        val v = ContentValues().apply {
            put("url", url)
            put("title", title)
            put("created_at", now)
        }
        writableDatabase.insertWithOnConflict("bookmarks", null, v, SQLiteDatabase.CONFLICT_IGNORE)
    }

    fun removeBookmark(url: String) {
        writableDatabase.delete("bookmarks", "url=?", arrayOf(url))
    }

    // ponytail: newest 1000 rows; search still reaches older ones. Add paging if that ever pinches.
    private fun pages(table: String, timeColumn: String, query: String, limit: Int = 1000): List<PageRecord> {
        val like = "%" + query.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%"
        val out = ArrayList<PageRecord>()
        readableDatabase.rawQuery(
            "SELECT _id,url,title,$timeColumn FROM $table " +
                "WHERE title LIKE ?1 ESCAPE '\\' OR url LIKE ?1 ESCAPE '\\' " +
                "ORDER BY $timeColumn DESC,_id DESC LIMIT $limit",
            arrayOf(like)
        ).use { c ->
            while (c.moveToNext()) {
                out.add(PageRecord(c.getLong(0), c.getString(1), c.getString(2) ?: "", c.getLong(3)))
            }
        }
        return out
    }

    companion object {
        private const val NAME = "arch.db"
        private const val VERSION = 1
    }
}
