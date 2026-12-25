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

    const val SEARCH_WORDS = """w https://en.wikipedia.org/w/index.php?search=%s
yt https://m.youtube.com/results?search_query=%s
g https://www.google.com/search?q=%s
gh https://github.com/search?q=%s"""

    /** "w cats" with a line "w https://…?search=%s" in [words] becomes that address; null if no keyword matches. */
    fun shortcut(input: String, words: String): String? {
        val (word, rest) = input.trim().split(Regex("\\s+"), limit = 2).takeIf { it.size == 2 } ?: return null
        val line = words.lines().map { it.trim().split(Regex("\\s+"), limit = 2) }
            .firstOrNull { it.size == 2 && it[0].equals(word, ignoreCase = true) } ?: return null
        return line[1].replace("%s", Uri.encode(rest)).takeIf { it.startsWith("https://") || it.startsWith("http://") }
    }

    private val WEB = Regex("https?://.*", RegexOption.IGNORE_CASE)

    /** "javascript:", "file:", "data:" and the like, but not the port in "example.com:8080/x". */
    private val OTHER_SCHEME = Regex("^[a-zA-Z][a-zA-Z0-9+.-]*:(?!\\d{1,5}(?:[/?#]|$))")

    /** The only addresses Arch itself opens; anything else could run script in a page or read local files. */
    fun isLoadable(url: String): Boolean = url == "about:blank" || WEB.matches(url)

    /** A content: address of another app, not one of ours. Android ignores what is before the last '@' of the authority (a user id), so it must not hide our name. */
    fun isForeign(uri: Uri, ownPackage: String): Boolean =
        uri.scheme == "content" && !uri.authority.orEmpty().substringAfterLast('@').startsWith("$ownPackage.")

    /** Turn omnibox text into either a URL to load or a search URL. */
    fun toUrlOrSearch(input: String, searchPrefix: String = ENGINES[0].second): String {
        val t = input.trim()
        if (t.isEmpty()) return "about:blank"
        if (isLoadable(t)) return t

        val looksLikeHost = !t.contains(' ') && !OTHER_SCHEME.containsMatchIn(t) &&
            (Patterns.WEB_URL.matcher(t).matches() || (t.contains('.') && !t.contains('?')))
        return if (looksLikeHost) "https://$t" else searchPrefix + Uri.encode(t)
    }

    fun host(url: String): String? = try {
        Uri.parse(url).host
    } catch (e: Exception) {
        null
    }

    /** Is one host the other, or below it? "www." does not count. ponytail: no public-suffix list, so a.co.uk is fine but co.uk itself would match all. */
    fun sameSite(a: String?, b: String?): Boolean {
        val x = a?.lowercase()?.removePrefix("www.") ?: return false
        val y = b?.lowercase()?.removePrefix("www.") ?: return false
        return x == y || x.endsWith(".$y") || y.endsWith(".$x")
    }

    /** Short label for the omnibox: host without "www.", or the raw string for non-http. */
    fun displayLabel(url: String): String {
        if (url.isEmpty() || url == "about:blank") return ""
        val h = host(url) ?: return url
        return h.removePrefix("www.")
    }
}
