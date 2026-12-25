package com.arch.browser.engine

/** A userscript and what its `==UserScript==` block says about it. */
class UserScript(
    val id: Long,
    val source: String,
    val enabled: Boolean,
    /** JSON {address or resource name: text}: @require and @resource files fetched at install. */
    val resources: String,
    /** JSON {key: value} written by GM_setValue. */
    @Volatile var data: String,
) {
    private val meta: Map<String, List<String>> = parse(source)

    private fun one(key: String) = meta[key]?.firstOrNull().orEmpty()
    private fun many(vararg keys: String) = keys.flatMap { meta[it].orEmpty() }

    val name = one("name").ifEmpty { "Unnamed script" }
    val version = one("version")
    val description = one("description")
    val updateUrl = one("downloadURL").ifEmpty { one("updateURL") }
    val runAt = one("run-at").ifEmpty { "document-idle" }
    val noFrames = "noframes" in meta
    val requires = many("require")
    val namedResources = many("resource").mapNotNull { it.split(Regex("\\s+"), 2).takeIf { p -> p.size == 2 }?.let { p -> p[0] to p[1] } }
    val connects = many("connect").map { it.lowercase() }
    val sites = many("match", "include").ifEmpty { listOf("*://*/*") }
    val include: List<String> = many("match").map(::matchRegex) +
        many("include").map(::globRegex).ifEmpty { if ("match" in meta) emptyList() else listOf(matchRegex("*://*/*")) }
    val exclude: List<String> = many("exclude-match").map(::matchRegex) + many("exclude").map(::globRegex)

    fun runsOn(url: String) = include.any { Regex(it).containsMatchIn(url) } && exclude.none { Regex(it).containsMatchIn(url) }

    /** May the script call [host] from a page on [pageHost]? Only where its @connect lines say so. */
    fun mayConnect(host: String, pageHost: String): Boolean =
        host == pageHost || connects.any { it == "*" || (it == "self" && host == pageHost) || host == it || host.endsWith(".$it") }

    companion object {
        private val LINE = Regex("^\\s*//\\s*@([\\w:-]+)(?:\\s+(.*?))?\\s*$")

        fun isScript(source: String) = "==UserScript==" in source && "==/UserScript==" in source

        fun parse(source: String): Map<String, List<String>> =
            source.substringAfter("==UserScript==", "").substringBefore("==/UserScript==").lineSequence()
                .mapNotNull { LINE.find(it) }
                .groupBy({ it.groupValues[1] }, { it.groupValues[2] })

        private fun glob(s: String) = s.map { if (it == '*') ".*" else if (it.isLetterOrDigit()) "$it" else "\\$it" }.joinToString("")

        /** Chrome match pattern (scheme, host and path with stars) as a regex both Kotlin and JavaScript understand. */
        fun matchRegex(pattern: String): String {
            if (pattern == "<all_urls>") return "^https?:\\/\\/"
            val m = Regex("^(\\*|https?):\\/\\/(\\*|(?:\\*\\.)?[^/*]+)(\\/.*)$").find(pattern) ?: return "(?!)"
            val (scheme, host, path) = m.destructured
            val h = when {
                host == "*" -> "[^\\/]+"
                host.startsWith("*.") -> "(?:[^\\/]+\\.)?" + glob(host.substring(2)) + "(?::\\d+)?"
                else -> glob(host) + (if (':' in host) "" else "(?::\\d+)?")
            }
            return "^" + (if (scheme == "*") "https?" else scheme) + ":\\/\\/" + h + glob(path) + "$"
        }

        /** Greasemonkey @include: a glob, or a regex between slashes. */
        fun globRegex(pattern: String): String =
            if (pattern.length > 2 && pattern.startsWith("/") && pattern.endsWith("/")) pattern.substring(1, pattern.length - 1)
            else "^" + glob(pattern) + "$"
    }
}
