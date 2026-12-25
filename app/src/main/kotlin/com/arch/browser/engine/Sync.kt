package com.arch.browser.engine

import android.database.SQLException
import androidx.core.database.sqlite.transaction
import com.arch.browser.data.ArchDatabase
import com.arch.browser.data.PageRecord
import com.arch.browser.util.Http
import com.arch.browser.util.Prefs
import com.arch.browser.util.Secrets
import com.arch.browser.util.UrlUtils
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.URI
import java.net.URL
import java.util.Base64
import java.util.UUID

data class Bookmark(val title: String, val folder: String, val time: Long)

/**
 * Everything that is synced: bookmarks by address, and the user's own ad rules. [id] is chosen when the
 * file is first made: in a file made anew, what is missing was never there, not deleted.
 */
data class SyncData(val bookmarks: Map<String, Bookmark>, val rules: String, val id: String = "") {

    fun toJson(): String = JSONObject()
        .put("version", VERSION)
        .put("id", id)
        .put("bookmarks", JSONArray(bookmarks.map { (url, b) ->
            JSONObject().put("url", url).put("title", b.title).put("folder", b.folder).put("time", b.time)
        }))
        .put("rules", rules)
        .toString()

    companion object {
        const val MAX_BOOKMARKS = 10_000
        const val MAX_RULES = 1_000_000
        private const val VERSION = 1

        /** The same trimming for local and remote data, or the two would never be equal. Null if it can't be synced. */
        fun bookmark(url: String, title: String, folder: String, time: Long): Pair<String, Bookmark>? {
            if (url.length > 8_000 || url != utf8(url) || !UrlUtils.isLoadable(url)) return null
            if (runCatching { URL(url).host }.getOrNull().isNullOrEmpty()) return null
            return url to Bookmark(utf8(title.take(1_000)), utf8(folder.take(500)), time.coerceAtLeast(0))
        }

        fun rules(text: String): String =
            utf8(text.lines().joinToString("\n")).filter { it >= ' ' || it == '\n' || it == '\t' }

        /** Half an emoji becomes "?" here rather than on its way to the server. */
        private fun utf8(text: String) = String(text.toByteArray())

        /** Throws [SyncException] unless [text] is a complete sync file; entries that are no web address are dropped. */
        fun parse(text: String): SyncData = try {
            val root = JSONObject(text)
            val version = root.typed<Int>("version")
            if (version > VERSION) throw SyncException(Problem.NEWER)
            if (version != VERSION) throw SyncException(Problem.BAD_FILE)
            val list = root.typed<JSONArray>("bookmarks")
            val rules = root.typed<String>("rules")
            if (list.length() > MAX_BOOKMARKS || rules.length > MAX_RULES) throw SyncException(Problem.BAD_FILE)
            val bookmarks = (0 until list.length()).mapNotNull { i ->
                val b = list.getJSONObject(i)
                bookmark(b.typed("url"), b.typed("title", ""), b.typed("folder", ""), b.typed<Number>("time", 0).toLong())
            }
            SyncData(bookmarks.toMap(), rules(rules), root.typed("id", ""))
        } catch (e: JSONException) {
            throw SyncException(Problem.BAD_FILE)
        } catch (e: StackOverflowError) { // org.json recurses into nested arrays
            throw SyncException(Problem.BAD_FILE)
        }

        // JSONObject.getString and friends would convert a wrong type instead of refusing it.
        private inline fun <reified T : Any> JSONObject.typed(key: String, default: T? = null): T =
            (opt(key) ?: default) as? T ?: throw SyncException(Problem.BAD_FILE)

        /** Three-way merge; [base] is what both sides held last time, null on the first sync. */
        fun merge(base: SyncData?, local: SyncData, remote: SyncData) = SyncData(
            (local.bookmarks.keys + remote.bookmarks.keys).mapNotNull { url ->
                merge(base?.bookmarks?.get(url), local.bookmarks[url], remote.bookmarks[url])?.let { url to it }
            }.toMap(),
            mergeRules(base?.rules, local.rules, remote.rules),
            remote.id,
        )

        private fun merge(base: Bookmark?, local: Bookmark?, remote: Bookmark?): Bookmark? = when {
            local == base -> remote // unchanged here, so changed, deleted or added there
            remote == base -> local
            local == null -> remote // deleted here but edited there: the edit survives
            remote == null -> local
            base == null -> Bookmark(
                local.title.ifBlank { remote.title },
                local.folder.ifBlank { remote.folder },
                listOf(local.time, remote.time).filter { it > 0 }.minOrNull() ?: 0,
            )
            else -> Bookmark(
                pick(base.title, local.title, remote.title),
                pick(base.folder, local.folder, remote.folder),
                pick(base.time, local.time, remote.time),
            )
        }

        private fun <T> pick(base: T, local: T, remote: T) = if (local == base) remote else local

        private fun mergeRules(base: String?, local: String, remote: String): String {
            if (local == remote || remote == base) return local
            if (local == base) return remote
            val old = base.orEmpty().lines().toSet()
            val theirs = remote.lines()
            val deleted = old - theirs.toSet()
            val seen = HashSet<String>()
            return (local.lines().filter { it !in deleted } + theirs.filter { it.isNotBlank() && it !in old })
                .filter { it.isBlank() || seen.add(it) }
                .joinToString("\n").trim('\n')
        }
    }
}

enum class Problem {
    ADDRESS, PASSWORD, DENIED, FOLDER, HTTP, REDIRECT, NETWORK, BAD_FILE, NEWER, NO_ETAG, CONFLICT, TOO_MUCH, STORAGE
}

/** Carries only a kind and an HTTP status, so nothing secret can end up in a message. */
class SyncException(val problem: Problem, val code: Int = 0) : IOException(problem.name)

/** Keeps bookmarks and own ad rules the same on every phone through one file on a WebDAV server. */
class Sync(
    private val db: ArchDatabase,
    private val prefs: Prefs,
    /**
     * What both sides held after the last sync. It belongs outside all backups: restored onto a phone
     * without its bookmarks it would delete them on the server.
     */
    private val baseFile: File,
    private val applyRules: () -> Unit,
    private val decrypt: (String) -> String? = Secrets::decrypt,
    private val request: (method: String, url: String, headers: Map<String, String>, body: ByteArray?) -> Answer =
        { method, url, headers, body -> send(method, url, headers, body) },
) {

    class Answer(val code: Int, val etag: String? = null, val body: ByteArray = ByteArray(0))

    sealed interface Result {
        /** What changed on this phone, and whether the server got something new. */
        data class Done(val added: Int, val changed: Int, val removed: Int, val rules: Boolean, val sent: Boolean) : Result

        /** Nothing was changed: the merge would remove [removed] of the [total] bookmarks here, or on the server. */
        data class MassDelete(val removed: Int, val total: Int, val onServer: Boolean = false) : Result
        data class Failed(val problem: Problem, val code: Int = 0) : Result
    }

    /** Blocking. */
    fun run(allowMassDelete: Boolean = false): Result = synchronized(LOCK) {
        try {
            sync(allowMassDelete)
        } catch (e: SyncException) {
            Result.Failed(e.problem, e.code)
        } catch (e: IOException) {
            Result.Failed(Problem.NETWORK)
        } catch (e: SQLException) {
            Result.Failed(Problem.STORAGE)
        }
    }

    private fun sync(allowMassDelete: Boolean): Result {
        val address = prefs.davUrl
        val user = prefs.davUser
        val file = fileUrl(address) ?: throw SyncException(Problem.ADDRESS)
        val password = decrypt(prefs.davPassword) ?: throw SyncException(Problem.PASSWORD)
        val headers = mapOf(
            "Authorization" to "Basic " + Base64.getEncoder().encodeToString("$user:$password".toByteArray()),
            "Accept-Encoding" to "identity", // Apache changes the ETag of compressed answers
        )
        repeat(ATTEMPTS) {
            val local = snapshot()
            val got = request("GET", file, headers, null)
            if (got.code != 200 && got.code != 404) throw refused(got.code)
            val remote = if (got.code == 200) SyncData.parse(String(got.body)) else null
            val condition = if (remote == null) "If-None-Match" to "*" else "If-Match" to strong(got.etag)
            // A file that vanished or was made anew must not delete anything: the base doesn't count then.
            val merged = if (remote == null) local.copy(id = UUID.randomUUID().toString())
            else SyncData.merge(base()?.takeIf { it.id == remote.id }, local, remote)
            if (merged.bookmarks.size >= SyncData.MAX_BOOKMARKS || merged.rules.length > SyncData.MAX_RULES) {
                throw SyncException(Problem.TOO_MUCH)
            }
            // Both ways: Android replaces a damaged database with an empty one, which looks like deleting everything.
            if (!allowMassDelete) for (side in listOfNotNull(local, remote)) {
                val removed = (side.bookmarks.keys - merged.bookmarks.keys).size
                if (removed >= 10 && removed * 2 > side.bookmarks.size) {
                    return Result.MassDelete(removed, side.bookmarks.size, onServer = side !== local)
                }
            }
            val json = merged.toJson()
            if (merged != remote) {
                val body = json.toByteArray()
                if (body.size > MAX_FILE) throw SyncException(Problem.TOO_MUCH)
                val put = request("PUT", file, headers + condition + ("Content-Type" to "application/json"), body)
                if (put.code == 412) return@repeat // another phone was faster: start over
                if (put.code == 404 || put.code == 409) throw SyncException(Problem.FOLDER)
                if (put.code !in 200..299) throw refused(put.code)
            }
            val done = store(local, merged, sent = merged != remote)
            // Not if the user moved to another server meanwhile: this base would delete things there.
            if (prefs.davUrl == address && prefs.davUser == user) {
                // No base is safe (nothing gets deleted), half a base reads as none.
                runCatching { baseFile.writeText(json) }.onFailure { baseFile.delete() }
            }
            return done
        }
        throw SyncException(Problem.CONFLICT)
    }

    private fun base(): SyncData? = try {
        SyncData.parse(baseFile.readText())
    } catch (e: IOException) { // no file yet, or a SyncException for a damaged one
        null
    }

    private fun strong(etag: String?): String =
        etag?.takeIf { it.isNotEmpty() && !it.startsWith("W/") && it.all { c -> c in ' '..'~' } }
            ?: throw SyncException(Problem.NO_ETAG)

    private fun refused(code: Int) = SyncException(if (code == 401 || code == 403) Problem.DENIED else Problem.HTTP, code)

    private fun snapshot(): SyncData {
        val rows = db.bookmarks()
        // More than a sync file may hold; leaving some out would make them look deleted.
        if (rows.size >= SyncData.MAX_BOOKMARKS) throw SyncException(Problem.TOO_MUCH)
        return SyncData(
            rows.mapNotNull { SyncData.bookmark(it.url, it.title, it.folder, it.time) }.toMap(),
            SyncData.rules(prefs.adRules),
        )
    }

    /** Bring this phone to [merged], keeping what the user changed since [before] was read. */
    private fun store(before: SyncData, merged: SyncData, sent: Boolean): Result.Done {
        var done = Result.Done(0, 0, 0, rules = false, sent = sent)
        db.writableDatabase.transaction {
            val now = snapshot()
            val target = SyncData.merge(before, now, merged)
            val put = target.bookmarks.filter { (url, b) -> now.bookmarks[url] != b }
            val gone = now.bookmarks.keys - target.bookmarks.keys
            db.putBookmarks(put.map { (url, b) -> PageRecord(0, url, b.title, b.time, b.folder) })
            gone.forEach { db.removeBookmark(it) }
            val added = put.keys.count { it !in now.bookmarks }
            done = done.copy(added = added, changed = put.size - added, removed = gone.size)
        }
        val now = SyncData(emptyMap(), SyncData.rules(prefs.adRules))
        val rules = SyncData.merge(before, now, merged).rules
        if (rules != now.rules) {
            prefs.adRules = rules
            runCatching { applyRules() } // the rules are saved; at worst they take effect at the next start
            done = done.copy(rules = true)
        }
        return done
    }

    companion object {
        private val LOCK = Any()
        private const val ATTEMPTS = 3
        private const val MAX_FILE = 10_000_000

        /** The sync file inside the folder at [address]; null unless that is a plain https address. */
        fun fileUrl(address: String): String? {
            val uri = runCatching { URI(address.trim().trimEnd('/') + "/arch-sync.json") }.getOrNull() ?: return null
            val plain = uri.scheme.equals("https", true) && !uri.host.isNullOrEmpty() && uri.port <= 65_535 &&
                uri.rawUserInfo == null && uri.rawQuery == null && uri.rawFragment == null
            return if (plain) uri.toASCIIString() else null
        }

        private fun send(method: String, url: String, headers: Map<String, String>, body: ByteArray?): Answer {
            val first = URL(url)
            var refused = false
            val c = try {
                // Neither the password nor the bookmarks may follow a redirect to someone else.
                Http.open(url, method, headers, body) {
                    refused = !(it.protocol == "https" && Http.sameOrigin(it, first))
                    !refused
                }
            } catch (e: IOException) {
                throw if (refused) SyncException(Problem.REDIRECT) else e
            } catch (e: IllegalArgumentException) {
                throw SyncException(Problem.ADDRESS)
            }
            try {
                // A 303 turns a PUT into a GET, whose 200 would pass for "saved".
                if (c.requestMethod != method) throw SyncException(Problem.REDIRECT)
                val code = c.responseCode
                val content = if (method == "GET" && code == 200) Http.read(c.inputStream, MAX_FILE) else ByteArray(0)
                return Answer(code, c.getHeaderField("ETag"), content)
            } finally {
                c.disconnect()
            }
        }
    }
}
