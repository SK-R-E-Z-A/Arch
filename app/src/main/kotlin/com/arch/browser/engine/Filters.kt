package com.arch.browser.engine

import android.content.Context
import com.arch.browser.util.Http
import com.arch.browser.util.Prefs
import java.io.File

/** The rules in force: the user's own plus downloaded lists, which are kept as files. */
class Filters(context: Context, private val prefs: Prefs) {

    private val dir = File(context.filesDir, "filters")

    @Volatile var rules: FilterRules = FilterRules.EMPTY
        private set

    val lists: List<String> get() = prefs.adLists.lines().filter { it.isNotBlank() }

    fun file(url: String) = File(dir, java.lang.Long.toHexString(ContentBlocker.fnv1a(url)))

    /** Blocking. Read everything again. */
    @Synchronized
    fun reload() {
        val subscribed = lists.map(::file).filter { it.exists() }.asSequence().flatMap { f -> f.readLines().asSequence() }
        rules = FilterRules.parse(prefs.adRules.lineSequence(), subscribed)
    }

    /** Blocking. Download [url] and subscribe to it; throws if it can't be fetched or isn't a list. */
    fun subscribe(url: String) {
        val text = Http.text(url)
        require(!text.trimStart().startsWith("<")) { "Not a filter list" }
        dir.mkdirs()
        file(url).writeText(text)
        if (url !in lists) prefs.adLists = (lists + url).joinToString("\n")
        reload()
    }

    fun unsubscribe(url: String) {
        prefs.adLists = (lists - url).joinToString("\n")
        file(url).delete()
        reload()
    }

    /** Blocking. Fetch lists older than a week again; a failure keeps the old copy. */
    fun refreshOld() = lists.filter { System.currentTimeMillis() - file(it).lastModified() > WEEK }
        .forEach { runCatching { subscribe(it) } }

    companion object {
        private const val WEEK = 7 * 24 * 3600 * 1000L
        val SUGGESTED = listOf(
            "EasyList" to "https://easylist.to/easylist/easylist.txt",
            "EasyPrivacy" to "https://easylist.to/easylist/easyprivacy.txt",
            "Fanboy's Annoyances" to "https://easylist.to/easylist/fanboy-annoyance.txt",
        )
    }
}
