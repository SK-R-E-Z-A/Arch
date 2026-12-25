package com.arch.browser.engine

import android.content.Context
import com.arch.browser.util.Http
import com.arch.browser.util.Prefs
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.ConcurrentHashMap

/**
 * The rules in force: the user's own plus downloaded lists, which are kept as files.
 * Everything but [rules], [lists], [updated] and [error] blocks; never hold the lock while on the network.
 */
class Filters(context: Context, private val prefs: Prefs) {

    private val dir = File(context.filesDir, "filters")
    private val errors = ConcurrentHashMap<String, String>()

    @Volatile var rules: FilterRules = FilterRules.EMPTY
        private set

    @Volatile private var loaded = false

    val lists: List<String> get() = prefs.adLists.lines().filter { it.isNotBlank() }

    /** When [url] was last downloaded; 0 if never. */
    fun updated(url: String): Long = file(url).lastModified()

    /** Why the last download of [url] failed, if it did. */
    fun error(url: String): String? = errors[url]

    private fun file(url: String) = File(dir, java.lang.Long.toHexString(ContentBlocker.fnv1a(url)))

    /** The first [reload], if it has not happened yet. Blocks. */
    fun ensureLoaded() {
        if (!loaded) synchronized(this) { if (!loaded) reload() }
    }

    /** Read everything again. Files are streamed: a list can be larger than what is worth keeping of it. */
    @Synchronized
    fun reload() {
        val files = lists.map(::file)
        val lines = sequence {
            for (f in files) try {
                f.bufferedReader().use { reader ->
                    var line = reader.readLine()
                    while (line != null) {
                        yield(line)
                        line = reader.readLine()
                    }
                }
            } catch (e: IOException) {
                // missing or unreadable: the other lists still count
            }
        }
        try {
            rules = FilterRules.parse(prefs.adRules.lineSequence(), lines)
        } catch (e: OutOfMemoryError) {
            // too many lists for this phone: the rules from before stay
        } finally {
            loaded = true // also after giving up, or every request would parse again
        }
    }

    /** Download [address] and subscribe to it; throws IOException if it can't be fetched or isn't a list. */
    fun subscribe(address: String) {
        val url = address.trim()
        val new = download(url)
        synchronized(this) {
            replace(new, url)
            if (url !in lists) prefs.adLists = (lists + url).joinToString("\n")
            reload()
        }
    }

    @Synchronized
    fun unsubscribe(url: String) {
        prefs.adLists = (lists - url).joinToString("\n")
        errors.remove(url)
        file(url).delete()
        reload()
    }

    /** Fetch lists older than a week again. */
    fun refreshOld() {
        val now = System.currentTimeMillis()
        // Left by a process that died while downloading.
        dir.listFiles { f -> f.name.endsWith(TEMP) && now - f.lastModified() > DAY }?.forEach { it.delete() }
        refresh(lists.filter { now - updated(it) > 7 * DAY })
    }

    /** Fetch [urls] again; a failure keeps the old copy and is told by [error]. */
    fun refresh(urls: List<String> = lists) {
        var changed = false
        for (url in urls) try {
            val new = download(url)
            synchronized(this) {
                if (url in lists) replace(new, url).also { changed = true }
                else new.delete() // unsubscribed meanwhile
            }
        } catch (e: IOException) {
            errors[url] = e.message ?: e.javaClass.simpleName
        }
        if (changed) reload()
    }

    /** In one step, so a crash leaves either the old list or the new one. */
    private fun replace(new: File, url: String) {
        try {
            Files.move(new.toPath(), file(url).toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            errors.remove(url)
        } finally {
            new.delete()
        }
    }

    /** To a temporary file next to the lists. https only, on every redirect. */
    private fun download(url: String): File {
        if (!url.startsWith("https://", ignoreCase = true) || url.any { it.isWhitespace() }) throw IOException("The address must start with https://")
        dir.mkdirs()
        val file = File.createTempFile("list", TEMP, dir)
        var ok = false
        try {
            val c = Http.open(url)
            try {
                if (c.responseCode != 200) throw IOException("HTTP ${c.responseCode}")
                c.inputStream.use { input ->
                    file.outputStream().use { out ->
                        val buffer = ByteArray(16_384)
                        var size = 0
                        while (true) {
                            val n = input.read(buffer)
                            if (n < 0) break
                            size += n
                            if (size > MAX) throw IOException("The list is larger than 15 MB")
                            out.write(buffer, 0, n)
                        }
                    }
                }
            } finally {
                c.disconnect()
            }
            if (!isList(file)) throw IOException("This is not a filter list")
            ok = true
            return file
        } catch (e: IllegalArgumentException) { // an address Java can't make sense of
            throw IOException("The address is not valid")
        } finally {
            if (!ok) file.delete()
        }
    }

    companion object {
        private const val DAY = 24 * 3600 * 1000L
        private const val MAX = 15_000_000
        private const val TEMP = ".tmp"

        val SUGGESTED = listOf(
            "EasyList" to "https://easylist.to/easylist/easylist.txt",
            "EasyPrivacy" to "https://easylist.to/easylist/easyprivacy.txt",
            "Fanboy's Annoyances" to "https://easylist.to/easylist/fanboy-annoyance.txt",
        )

        /** Text with at least one rule we can use, and not a web page such as an error or login form. */
        fun isList(file: File): Boolean = file.bufferedReader().useLines { lines ->
            var first = true
            lines.filter { it.isNotBlank() }.chunked(500).any { part ->
                if (first && (part[0].trimStart('\uFEFF', ' ', '\t').startsWith("<") || part.any { '\u0000' in it })) return@useLines false
                first = false
                FilterRules.parse(emptySequence(), part.asSequence()).size > 0
            }
        }
    }
}
