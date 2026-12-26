package com.arch.browser

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import com.arch.browser.data.ArchDatabase
import com.arch.browser.data.PageRecord
import com.arch.browser.data.TabRecord
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class DatabaseUpgradeTest {

    private val context = RuntimeEnvironment.getApplication()
    private val db = ArchDatabase(context)

    /** The schema as version 1 shipped it: do not update it along with ArchDatabase. */
    @Before fun createVersion1() {
        val file = context.getDatabasePath("arch.db")
        file.parentFile!!.mkdirs()
        SQLiteDatabase.openOrCreateDatabase(file, null).use { old ->
            listOf(
                "CREATE TABLE tabs(_id INTEGER PRIMARY KEY AUTOINCREMENT,url TEXT,title TEXT," +
                    "scroll_y INTEGER NOT NULL DEFAULT 0,position INTEGER NOT NULL DEFAULT 0," +
                    "active INTEGER NOT NULL DEFAULT 0,updated_at INTEGER NOT NULL DEFAULT 0)",
                "CREATE TABLE history(_id INTEGER PRIMARY KEY AUTOINCREMENT,url TEXT NOT NULL,title TEXT," +
                    "updated_at INTEGER NOT NULL DEFAULT 0)",
                "CREATE UNIQUE INDEX idx_history_url ON history(url)",
                "CREATE INDEX idx_history_updated ON history(updated_at DESC)",
                "CREATE TABLE bookmarks(_id INTEGER PRIMARY KEY AUTOINCREMENT,url TEXT NOT NULL,title TEXT," +
                    "created_at INTEGER NOT NULL DEFAULT 0)",
                "CREATE UNIQUE INDEX idx_bookmarks_url ON bookmarks(url)",
                "CREATE TABLE site_settings(domain TEXT PRIMARY KEY NOT NULL,data TEXT)",
                "INSERT INTO tabs VALUES(4,'https://tab.example/','Tab',120,2,1,9)",
                "INSERT INTO history VALUES(5,'https://seen.example/','Seen',30)",
                "INSERT INTO bookmarks VALUES(6,'https://a.example/','Alpha',10)",
                "INSERT INTO bookmarks VALUES(7,'https://b.example/',NULL,20)",
                "INSERT INTO site_settings VALUES('a.example','{}')",
            ).forEach(old::execSQL)
            old.version = 1
        }
    }

    @After fun tearDown() = db.close()

    @Test fun `upgrade keeps everything and bookmarks start outside folders`() {
        assertEquals(
            listOf(PageRecord(7, "https://b.example/", "", 20, ""), PageRecord(6, "https://a.example/", "Alpha", 10, "")),
            db.bookmarks(),
        )
        assertEquals(listOf(PageRecord(5, "https://seen.example/", "Seen", 30)), db.history())
        assertEquals(
            listOf(TabRecord(id = 4, url = "https://tab.example/", title = "Tab", scrollY = 120, position = 2, active = true)),
            db.loadTabs(),
        )
        db.readableDatabase.rawQuery("SELECT data FROM site_settings WHERE domain='a.example'", null).use {
            assertTrue(it.moveToFirst())
            assertEquals("{}", it.getString(0))
        }
        assertEquals(3, db.readableDatabase.version)
    }

    @Test fun `an old tab can join a group`() {
        db.setTabGroup(4, "Work")
        assertEquals(listOf("Work"), db.loadTabs().map { it.group })
    }

    @Test fun `old bookmarks can be moved to a folder`() {
        db.moveBookmark(6, "News/Tech")
        assertEquals(listOf(6L), db.bookmarks(folder = "News/Tech").map { it.id })
        assertEquals(listOf(7L), db.bookmarks(folder = "").map { it.id })
    }

    @Test fun `new tables are usable after the upgrade`() {
        val rows = mapOf(
            "downloads" to ContentValues().apply {
                put("url", "https://a.example/f")
                put("name", "f")
                put("target", "f")
                put("total", 1)
                put("done", 0)
                put("state", 0)
            },
            "scripts" to ContentValues().apply { put("source", "// x") },
            "logins" to ContentValues().apply {
                put("host", "a.example")
                put("username", "me")
                put("secret", "encrypted")
            },
        )
        for ((table, values) in rows) {
            val id = db.put(table, 0, values)
            assertTrue(table, id > 0)
            assertEquals(table, listOf(id), db.all(table, "_id") { it.getLong(it.getColumnIndexOrThrow("_id")) })
            db.delete(table, id)
            assertTrue(table, db.all(table, "_id") { it.getLong(0) }.isEmpty())
        }
    }
}
