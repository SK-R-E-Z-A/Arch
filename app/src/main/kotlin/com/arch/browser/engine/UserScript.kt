package com.arch.browser.engine

import com.arch.browser.util.LocalNet
import org.json.JSONObject

/** A userscript and what its `==UserScript==` block says about it. */
class UserScript(
    val id: Long,
    val source: String,
    val enabled: Boolean,
    /** Address to text: the @require and @resource files fetched at install. */
    val resources: JSONObject,
    /** What GM_setValue stored: key to JSON text. Main thread. */
    val values: JSONObject,
) {
    /** Characters in [values], to limit them without writing them all out each time. */
    var stored = values.keys().asSequence().sumOf { it.length + values.optString(it).length }

    private val meta: Map<String, List<String>> = parse(source)

    private fun one(key: String) = meta[key]?.firstOrNull().orEmpty()
    private fun many(vararg keys: String) = keys.flatMap { meta[it].orEmpty() }.filter { it.isNotEmpty() }

    val name = one("name").ifEmpty { "Unnamed script" }
    val namespace = one("namespace")
    val version = one("version")
    val description = one("description")
    val updateUrl = one("downloadURL").ifEmpty { one("updateURL") }
    val runAt = one("run-at").ifEmpty { "document-idle" }
    val noFrames = "noframes" in meta
    val requires = many("require")
    val namedResources = many("resource").mapNotNull { line ->
        line.split(Regex("\\s+"), 2).takeIf { it.size == 2 }?.let { it[0] to it[1] }
    }
    val connects = many("connect").map { it.lowercase() }
    val sites = many("match", "include")
    val excludes = many("exclude-match", "exclude")

    private val matches = many("match").map { matchRegex(it) }
    private val globs = many("include")
    val include: List<String> = matches.map { it.url } + globs.map { globRegex(it) } +
        if (sites.isEmpty()) listOf(matchRegex("*://*/*").url) else emptyList()
    val exclude: List<String> = many("exclude-match").map { matchRegex(it).url } + many("exclude").map { globRegex(it) }

    /** The sites its lines allow, as far as scheme, host and port tell. A pattern that does not say allows all. */
    private val origins: List<Regex> =
        if (sites.isEmpty()) listOf(ANY_ORIGIN) else matches.map { Regex(it.origin) } + globs.map { globOrigin(it) }
    private val excluded = exclude.mapNotNull { regex(it) }

    /** May it run on any website, not just listed ones? Undecided cases are judged by an address nobody lists. */
    val everySite: Boolean = sites.isEmpty() || matches.any { Regex(it.origin).matches(NOWHERE) } ||
        globs.any { globOrigin(it).matches(NOWHERE) && (!isRegex(it) || regex(globRegex(it))?.containsMatchIn("$NOWHERE/") == true) }

    fun runsOn(url: String) = include.any { regex(it)?.containsMatchIn(url) == true } && excluded.none { it.containsMatchIn(url) }

    /**
     * Could it be running on some page of [origin] ("https://host" or with a port)? The browser's own check
     * behind the one in userscript.js; pages change their address without loading, so only the origin is certain.
     */
    fun mayRunAt(origin: String): Boolean {
        if (!ANY_ORIGIN.matches(origin)) return false
        return origins.any { it.matches(origin) } &&
            excluded.none { it.containsMatchIn("$origin/") && it.containsMatchIn("$origin/arch-probe?x=1") }
    }

    /** Is [host] named by an @connect line, or the site of the page itself? */
    fun namesHost(host: String, pageHost: String): Boolean =
        (host.isNotEmpty() && host == pageHost) || connects.any { it != "*" && (host == it || host.endsWith(".$it")) }

    /** May the script call [host] from a page on [pageHost]? "*" means the internet, not the user's own network. */
    fun mayConnect(host: String, pageHost: String): Boolean =
        namesHost(host, pageHost) || ("*" in connects && !LocalNet.isLocal(host))

    /** Two regexes that Kotlin and JavaScript both understand: for a whole address and for scheme, host and port. */
    private class Pattern(val url: String, val origin: String)

    companion object {
        /** Characters, or bytes of a download. */
        const val MAX_SOURCE = 2_000_000

        private val LINE = Regex("^\\s*//\\s*@([\\w:-]+)(?:\\s+(.*?))?\\s*$")
        private val ANY_ORIGIN = Regex("https?://[^/?#@]+")
        private const val NOWHERE = "https://arch-probe.invalid"
        private const val PORT = "(?::\\d+)?"

        fun preview(source: String) = UserScript(0, source, true, JSONObject(), JSONObject())

        fun isScript(source: String) = "==UserScript==" in source && "==/UserScript==" in source

        fun isScriptUrl(url: String): Boolean {
            val u = url.lowercase().substringBefore('#').substringBefore('?')
            return (u.startsWith("https://") || u.startsWith("http://")) && u.endsWith(".user.js")
        }

        fun parse(source: String): Map<String, List<String>> =
            source.substringAfter("==UserScript==", "").substringBefore("==/UserScript==").lineSequence()
                .mapNotNull { LINE.find(it) }
                .groupBy({ it.groupValues[1] }, { it.groupValues[2] })

        private fun regex(s: String): Regex? = runCatching { Regex(s) }.getOrNull()

        private fun glob(s: String, star: String = ".*") =
            s.map { if (it == '*') star else if (it in "\\^$.|?+()[]{}/-") "\\$it" else "$it" }.joinToString("")

        /** Chrome match pattern: scheme, host and path with stars. */
        private fun matchRegex(pattern: String): Pattern {
            if (pattern == "<all_urls>") return Pattern("^https?:\\/\\/", ANY_ORIGIN.pattern)
            val m = Regex("^(\\*|https?):\\/\\/(\\*|(?:\\*\\.)?[^/*]+)(\\/.*)$").find(pattern) ?: return Pattern("(?!)", "(?!)")
            val (scheme, name, path) = m.destructured
            val host = name.lowercase()
            val h = when {
                host == "*" -> "[^\\/?#@]+"
                host.startsWith("*.") -> "(?:[^\\/:?#@]+\\.)?" + glob(host.substring(2)) + PORT
                else -> glob(host) + (if (':' in host) "" else PORT)
            }
            val origin = (if (scheme == "*") "https?" else scheme) + ":\\/\\/" + h
            return Pattern("^$origin" + glob(path) + "$", origin)
        }

        private fun isRegex(pattern: String) = pattern.length > 2 && pattern.startsWith("/") && pattern.endsWith("/")

        /** An @include glob that has a scheme, a host and a path. */
        private val SITE_GLOB = Regex("^(\\*|https?\\*?|http\\*):\\/\\/([^/]+)(\\/.*)$")

        /** Scheme and host of such a glob. Its stars stay inside the host, or example.com in a query would count as the site. */
        private fun siteOf(pattern: String): Pair<String, String>? {
            val (scheme, host, path) = SITE_GLOB.find(pattern)?.destructured ?: return null
            return (if ('*' in scheme) "https?" else scheme) + ":\\/\\/" + glob(host.lowercase(), "[^\\/?#@]*") to path
        }

        /** Greasemonkey @include: a glob, or a regex between slashes. */
        fun globRegex(pattern: String): String {
            if (isRegex(pattern)) return pattern.substring(1, pattern.length - 1)
            val (origin, path) = siteOf(pattern) ?: return "^" + glob(pattern) + "$"
            return "^" + origin + glob(path) + "$"
        }

        private fun globOrigin(pattern: String): Regex =
            (if (isRegex(pattern)) null else siteOf(pattern))?.let { Regex(it.first) } ?: ANY_ORIGIN
    }
}
