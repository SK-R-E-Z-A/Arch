package com.arch.browser.data

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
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
        version2(db)
        version3(db)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) version2(db)
        if (oldVersion < 3) version3(db)
    }

    private fun version3(db: SQLiteDatabase) = db.execSQL("ALTER TABLE tabs ADD COLUMN grp TEXT NOT NULL DEFAULT ''")

    private fun version2(db: SQLiteDatabase) {
        db.execSQL("ALTER TABLE bookmarks ADD COLUMN folder TEXT NOT NULL DEFAULT ''")
        db.execSQL(
            "CREATE TABLE downloads(_id INTEGER PRIMARY KEY AUTOINCREMENT,url TEXT NOT NULL,name TEXT NOT NULL," +
                "mime TEXT,agent TEXT,target TEXT NOT NULL,total INTEGER NOT NULL,done INTEGER NOT NULL," +
                "tag TEXT,state INTEGER NOT NULL)"
        )
        db.execSQL(
            "CREATE TABLE scripts(_id INTEGER PRIMARY KEY AUTOINCREMENT,source TEXT NOT NULL," +
                "enabled INTEGER NOT NULL DEFAULT 1,resources TEXT NOT NULL DEFAULT '{}',data TEXT NOT NULL DEFAULT '{}')"
        )
        db.execSQL(
            "CREATE TABLE logins(_id INTEGER PRIMARY KEY AUTOINCREMENT,host TEXT NOT NULL,username TEXT NOT NULL," +
                "secret TEXT NOT NULL,UNIQUE(host,username))"
        )
    }

    // ---- tabs ----

    fun loadTabs(): List<TabRecord> {
        val out = ArrayList<TabRecord>()
        readableDatabase.rawQuery(
            "SELECT _id,url,title,scroll_y,position,active,grp FROM tabs ORDER BY position ASC,_id ASC",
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
                        group = c.getString(6),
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
            put("grp", r.group)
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

    fun setTabGroup(id: Long, group: String) {
        writableDatabase.update("tabs", ContentValues().apply { put("grp", group) }, "_id=?", arrayOf(id.toString()))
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

    /** All bookmarks matching [query], or only those directly in [folder] if given. */
    fun bookmarks(query: String = "", folder: String? = null): List<PageRecord> =
        // No limit (-1): export, folder changes and sync need every one.
        pages("bookmarks", "created_at", query, limit = -1).filter { folder == null || it.folder == folder }

    fun moveBookmark(id: Long, folder: String) {
        val v = ContentValues().apply { put("folder", folder) }
        writableDatabase.update("bookmarks", v, "_id=?", arrayOf(id.toString()))
    }

    /** Add or overwrite many bookmarks at once, by URL. */
    fun putBookmarks(pages: List<PageRecord>) = transaction { db ->
        for (p in pages) {
            val v = ContentValues().apply {
                put("url", p.url)
                put("title", p.title)
                put("folder", p.folder)
                put("created_at", p.time)
            }
            if (db.update("bookmarks", v, "url=?", arrayOf(p.url)) == 0) db.insert("bookmarks", null, v)
        }
    }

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

    private inline fun transaction(block: (SQLiteDatabase) -> Unit) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            block(db)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    // ---- downloads, scripts, logins ----

    /** Insert (id<=0) or update a row; returns its id. */
    fun put(table: String, id: Long, values: ContentValues): Long =
        if (id > 0) id.also { writableDatabase.update(table, values, "_id=?", arrayOf(id.toString())) }
        else writableDatabase.insertWithOnConflict(table, null, values, SQLiteDatabase.CONFLICT_REPLACE)

    fun delete(table: String, id: Long) {
        writableDatabase.delete(table, "_id=?", arrayOf(id.toString()))
    }

    fun <T> all(table: String, order: String, read: (Cursor) -> T): List<T> =
        readableDatabase.query(table, null, null, null, null, null, order).use { c ->
            buildList { while (c.moveToNext()) add(read(c)) }
        }

    // ponytail: newest 1000 rows; search still reaches older ones. Add paging if that ever pinches.
    private fun pages(table: String, timeColumn: String, query: String, limit: Int = 1000): List<PageRecord> {
        val like = "%" + query.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%"
        val out = ArrayList<PageRecord>()
        readableDatabase.rawQuery(
            "SELECT _id,url,title,$timeColumn,${if (table == "bookmarks") "folder" else "''"} FROM $table " +
                "WHERE title LIKE ?1 ESCAPE '\\' OR url LIKE ?1 ESCAPE '\\' " +
                "ORDER BY $timeColumn DESC,_id DESC LIMIT $limit",
            arrayOf(like)
        ).use { c ->
            while (c.moveToNext()) {
                out.add(PageRecord(c.getLong(0), c.getString(1), c.getString(2) ?: "", c.getLong(3), c.getString(4)))
            }
        }
        return out
    }

    companion object {
        private const val NAME = "arch.db"
        private const val VERSION = 3
    }
}
