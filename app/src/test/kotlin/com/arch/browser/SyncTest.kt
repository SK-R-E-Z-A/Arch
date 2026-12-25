package com.arch.browser

import com.arch.browser.data.ArchDatabase
import com.arch.browser.data.PageRecord
import com.arch.browser.engine.Bookmark
import com.arch.browser.engine.Problem
import com.arch.browser.engine.Sync
import com.arch.browser.engine.SyncData
import com.arch.browser.engine.SyncException
import com.arch.browser.util.Prefs
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.io.File
import java.io.IOException
import java.util.Base64

@RunWith(RobolectricTestRunner::class)
class SyncTest {

    private val a = "https://a.example/"
    private val b = "https://b.example/"
    private val old = Bookmark("Old", "", 5)

    private fun data(vararg bookmarks: Pair<String, Bookmark>, rules: String = "") = SyncData(mapOf(*bookmarks), rules)
    private fun merged(base: Bookmark?, local: Bookmark?, remote: Bookmark?): Bookmark? {
        fun one(x: Bookmark?) = if (x == null) data() else data(a to x)
        return SyncData.merge(one(base), one(local), one(remote)).bookmarks[a]
    }

    // ---- merge ----

    @Test fun `a change on one side wins over none on the other`() {
        val new = Bookmark("New", "Folder", 5)
        assertEquals(new, merged(null, new, null))
        assertEquals(new, merged(null, null, new))
        assertEquals(new, merged(old, new, old))
        assertEquals(new, merged(old, old, new))
        assertNull(merged(old, null, old))
        assertNull(merged(old, old, null))
        assertNull(merged(old, null, null))
    }

    @Test fun `an edit survives a deletion`() {
        val new = old.copy(title = "New")
        assertEquals(new, merged(old, new, null))
        assertEquals(new, merged(old, null, new))
    }

    @Test fun `edits on both sides merge per field and this phone wins a conflict`() {
        assertEquals(Bookmark("New", "News", 5), merged(old, old.copy(title = "New"), old.copy(folder = "News")))
        assertEquals("Mine", merged(old, old.copy(title = "Mine"), old.copy(title = "Theirs"))!!.title)
    }

    @Test fun `the first sync keeps everything`() {
        val local = data(a to Bookmark("", "Mine", 9), rules = "one\ntwo")
        val remote = data(a to Bookmark("Theirs", "Theirs", 3), b to old, rules = "two\nthree")
        assertEquals(
            data(a to Bookmark("Theirs", "Mine", 3), b to old, rules = "one\ntwo\nthree"),
            SyncData.merge(null, local, remote),
        )
        val untimed = data(a to old.copy(time = 0))
        assertEquals(5, SyncData.merge(null, untimed, data(a to old)).bookmarks[a]!!.time)
        assertEquals("x", SyncData.merge(null, data(), data(rules = "x")).rules)
    }

    @Test fun `rules merge by line`() {
        fun rules(base: String, local: String, remote: String) =
            SyncData.merge(data(rules = base), data(rules = local), data(rules = remote)).rules
        assertEquals("new", rules("old", "old", "new"))
        assertEquals("new", rules("old", "new", "old"))
        assertEquals("a\n\nmine\ntheirs", rules("a\n\nb", "a\n\nb\nmine", "a\n\ntheirs\nmine"))
    }

    // ---- parse ----

    private fun file(bookmarks: String = "[]", rules: String = "\"\"", version: String = "1") =
        """{"version":$version,"bookmarks":$bookmarks,"rules":$rules}"""

    private fun problem(text: String): Problem {
        try {
            SyncData.parse(text)
        } catch (e: SyncException) {
            return e.problem
        }
        fail("Accepted: ${text.take(80)}")
        throw AssertionError()
    }

    @Test fun `written data reads back the same`() {
        val data = data(a to Bookmark("\"q\" \uD83D\uDE00 \n", "A/B", 7), rules = "||ads.example^\n! note").copy(id = "x")
        assertEquals(data, SyncData.parse(data.toJson()))
    }

    @Test fun `refuses anything that is not a sync file`() {
        val bad = listOf(
            "", "<html>", "[]", "{}", """{"version":1}""", """{"version":1,"bookmarks":[]}""",
            file(version = "\"1\""), file(version = "0"), file(bookmarks = "{}"), file(bookmarks = "[1]"), file(rules = "7"),
            file("""[{"url":7}]"""), file("""[{"title":"no url"}]"""), file("""[{"url":"$a","title":[]}]"""),
            file("""[{"url":"$a","time":"5"}]"""),
            file(bookmarks = "[" + "{},".repeat(10_000) + "{}]"), file(rules = "\"" + "x".repeat(1_000_001) + "\""),
            file(bookmarks = "[".repeat(200_000)),
        )
        bad.forEach { assertEquals(it.take(80), Problem.BAD_FILE, problem(it)) }
        assertEquals(Problem.NEWER, problem(file(version = "2")))
    }

    @Test fun `drops entries that are no web address and cuts long text`() {
        val urls = listOf("javascript:alert(1)", " javascript:alert(1)", "file:///etc/hosts", "https://", "https:///x", "url:https://x.example", a + "x".repeat(8_000))
        val entries = urls.map { """{"url":"$it"}""" } +
            """{"url":"$a","title":"${"t".repeat(2_000)}","folder":"${"f".repeat(2_000)}","time":-4}"""
        val only = SyncData.parse(file(entries.toString())).bookmarks.entries.single()
        assertEquals(a, only.key)
        assertEquals(Bookmark("t".repeat(1_000), "f".repeat(500), 0), only.value)
    }

    @Test fun `only a plain https folder is an address`() {
        assertEquals("https://c.example/dav/arch-sync.json", Sync.fileUrl(" https://c.example/dav// "))
        listOf("", "c.example", "http://c.example", "https://", "https:///x", "https://u:p@c.example", "https://c.example/?a", "https://c.example/#a", "https://c.example/a b")
            .forEach { assertNull(it, Sync.fileUrl(it)) }
    }

    // ---- run ----

    private val db = ArchDatabase(RuntimeEnvironment.getApplication())
    private val prefs = Prefs(RuntimeEnvironment.getApplication()).apply {
        davUrl = "https://cloud.example/dav/"
        davUser = "me"
        davPassword = "sealed"
    }

    /** What the server holds; null is no file. */
    private var stored: String? = null
    private var revision = 1
    private val log = ArrayList<String>()
    private var weak = false
    private var putCode = 0
    private var before: (String) -> Unit = {}
    private var ruleChanges = 0

    private val baseFile = File(RuntimeEnvironment.getApplication().noBackupFilesDir, "sync-base.json")

    private val sync = Sync(db, prefs, baseFile, { ruleChanges++ }, { if (it == "sealed") "p\u00e4ss" else null }) { method, url, headers, body ->
        log += method
        before(method)
        assertEquals("https://cloud.example/dav/arch-sync.json", url)
        assertEquals("Basic " + Base64.getEncoder().encodeToString("me:p\u00e4ss".toByteArray()), headers["Authorization"])
        val tag = "\"$revision\""
        when {
            method == "GET" && stored == null -> Sync.Answer(404)
            method == "GET" -> Sync.Answer(200, if (weak) "W/$tag" else tag, stored!!.toByteArray())
            putCode != 0 -> Sync.Answer(putCode)
            stored == null && headers["If-None-Match"] != "*" -> Sync.Answer(412)
            stored != null && headers["If-Match"] != tag -> Sync.Answer(412)
            else -> {
                stored = String(body!!)
                revision++
                Sync.Answer(204)
            }
        }
    }

    private fun server() = SyncData.parse(stored!!)
    private fun here() = db.bookmarks().associate { it.url to Bookmark(it.title, it.folder, it.time) }
    private fun serverSaves(data: SyncData) {
        // Another phone rewrites the file and keeps its id.
        stored = data.copy(id = stored?.let { SyncData.parse(it).id } ?: data.id).toJson()
        revision++
    }

    @After fun tearDown() = db.close()

    @Test fun `first upload, then nothing to do, then changes from elsewhere`() {
        db.addBookmark(a, "Old", 5)
        db.addBookmark("javascript:void(0)", "Local only", 6)
        prefs.adRules = "mine"
        assertEquals(Sync.Result.Done(0, 0, 0, rules = false, sent = true), sync.run())
        assertEquals(data(a to old, rules = "mine"), server().copy(id = ""))

        assertEquals(Sync.Result.Done(0, 0, 0, rules = false, sent = false), sync.run())
        assertEquals(listOf("GET", "PUT", "GET"), log)

        serverSaves(data(b to old, rules = "mine\ntheirs"))
        assertEquals(Sync.Result.Done(1, 0, 1, rules = true, sent = false), sync.run())
        assertEquals(setOf(b, "javascript:void(0)"), here().keys)
        assertEquals("mine\ntheirs", prefs.adRules)
        assertEquals(1, ruleChanges)
    }

    @Test fun `starts over when another phone was faster, but not forever`() {
        db.addBookmark(a, "Old", 5)
        serverSaves(data())
        var once = true
        before = { if (it == "PUT" && once) { once = false; serverSaves(data(b to old)) } }
        assertEquals(Sync.Result.Done(1, 0, 0, rules = false, sent = true), sync.run())
        assertEquals(setOf(a, b), server().bookmarks.keys)
        assertEquals(setOf(a, b), here().keys)

        log.clear()
        db.removeBookmark(a)
        before = { if (it == "PUT") revision++ }
        assertEquals(Sync.Result.Failed(Problem.CONFLICT), sync.run())
        assertEquals(6, log.size)
    }

    @Test fun `a failure leaves this phone untouched`() {
        db.addBookmark(a, "Old", 5)
        sync.run()
        val base = baseFile.readText()
        db.addBookmark("https://c.example/", "Unsent", 6)
        val local = here()
        fun fails(problem: Problem, code: Int = 0) {
            assertEquals(Sync.Result.Failed(problem, code), sync.run())
            assertEquals(local, here())
            assertEquals(base, baseFile.readText())
        }

        serverSaves(data(b to old))
        putCode = 500
        fails(Problem.HTTP, 500)
        putCode = 401
        fails(Problem.DENIED, 401)
        putCode = 409
        fails(Problem.FOLDER)
        putCode = 0
        weak = true
        fails(Problem.NO_ETAG)
        weak = false
        before = { throw IOException("Basic secret") }
        fails(Problem.NETWORK)
        before = {}
        stored = "<html>"
        fails(Problem.BAD_FILE)
        prefs.davPassword = "from another phone"
        fails(Problem.PASSWORD)
        prefs.davUrl = "http://cloud.example/dav"
        fails(Problem.ADDRESS)
    }

    @Test fun `a vanished file or a damaged base deletes nothing`() {
        db.addBookmark(a, "Old", 5)
        sync.run()
        stored = null
        sync.run()
        assertEquals(setOf(a), here().keys)
        assertEquals(setOf(a), server().bookmarks.keys)

        baseFile.writeText("{broken")
        serverSaves(data(b to old))
        sync.run()
        assertEquals(setOf(a, b), here().keys)
        assertEquals(setOf(a, b), server().bookmarks.keys)
    }

    @Test fun `a file made anew by another phone deletes nothing`() {
        db.addBookmark(a, "Old", 5)
        sync.run()
        stored = data(b to old).copy(id = "other").toJson()
        revision++
        sync.run()
        assertEquals(setOf(a, b), here().keys)
        assertEquals(setOf(a, b), server().bookmarks.keys)
    }

    @Test fun `asks before removing most bookmarks`() {
        db.putBookmarks((1..12).map { PageRecord(0, "https://$it.example/", "", 1) })
        sync.run()
        serverSaves(data())
        val base = baseFile.readText()
        assertEquals(Sync.Result.MassDelete(12, 12), sync.run())
        assertEquals(12, here().size)
        assertEquals(base, baseFile.readText())
        assertTrue(server().bookmarks.isEmpty())

        assertEquals(Sync.Result.Done(0, 0, 12, rules = false, sent = false), sync.run(allowMassDelete = true))
        assertTrue(here().isEmpty())
    }

    @Test fun `asks before an emptied phone empties the server`() {
        val all = (1..12).map { PageRecord(0, "https://$it.example/", "", 1) }
        db.putBookmarks(all)
        sync.run()
        all.forEach { db.removeBookmark(it.url) }
        assertEquals(Sync.Result.MassDelete(12, 12, onServer = true), sync.run())
        assertEquals(12, server().bookmarks.size)

        baseFile.delete() // "Keep them"
        assertEquals(Sync.Result.Done(12, 0, 0, rules = false, sent = false), sync.run())
        assertEquals(12, here().size)
    }

    @Test fun `changes made while the request runs survive`() {
        db.addBookmark(a, "Old", 5)
        db.addBookmark(b, "Old", 5)
        sync.run()
        serverSaves(data(a to old.copy(folder = "News"), b to old))
        before = {
            before = {}
            db.renameBookmark(db.bookmarks().first { p -> p.url == a }.id, "New")
            db.removeBookmark(b)
            db.addBookmark("https://c.example/", "C", 6)
            prefs.adRules = "typed"
        }
        sync.run()
        assertEquals(mapOf(a to Bookmark("New", "News", 5), "https://c.example/" to Bookmark("C", "", 6)), here())
        assertEquals("typed", prefs.adRules)

        sync.run()
        assertEquals(here(), server().bookmarks)
        assertEquals("typed", server().rules)
    }

    @Test fun `a server chosen meanwhile gets no base from the old one`() {
        db.addBookmark(a, "Old", 5)
        before = { prefs.davUrl = "https://new.example/" }
        sync.run()
        assertFalse(baseFile.exists())
        assertFalse(prefs.davUrl.contains("cloud"))
    }
}
