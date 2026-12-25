package com.arch.browser.util

import android.net.Uri
import android.util.Patterns

object UrlUtils {

    /** Search engines for non-URL omnibox input. DuckDuckGo = privacy-first default. */
    val ENGINES = listOf(
        "DuckDuckGo" to "https://duckduckgo.com/?q=",
        "Google" to "https://www.google.com/search?q=",
        "Bing" to "https://www.bing.com/search?q=",
        "Startpage" to "https://www.startpage.com/sp/search?query=",
        "Brave" to "https://search.brave.com/search?q=",
    )

    private val SCHEME = Regex("^[a-zA-Z][a-zA-Z0-9+.-]*://.*")

    /** Turn omnibox text into either a URL to load or a search URL. */
    fun toUrlOrSearch(input: String, searchPrefix: String = ENGINES[0].second): String {
        val t = input.trim()
        if (t.isEmpty()) return "about:blank"
        if (t == "about:blank") return t
        if (SCHEME.matches(t)) return t

        val looksLikeHost = !t.contains(' ') &&
            (Patterns.WEB_URL.matcher(t).matches() || (t.contains('.') && !t.contains('?')))
        return if (looksLikeHost) "https://$t" else searchPrefix + Uri.encode(t)
    }

    fun host(url: String): String? = try {
        Uri.parse(url).host
    } catch (e: Exception) {
        null
    }

    /** Short label for the omnibox: host without "www.", or the raw string for non-http. */
    fun displayLabel(url: String): String {
        if (url.isEmpty() || url == "about:blank") return ""
        val h = host(url) ?: return url
        return h.removePrefix("www.")
    }
}
