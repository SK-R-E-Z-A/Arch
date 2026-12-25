package com.arch.browser.engine

import android.net.Uri

/**
 * Ad rules in Adblock Plus / hosts-file syntax: `||host^`, `@@` exceptions, `host##selector`,
 * `host#@#selector`, and plain host names. In the user's own rules also address patterns such as
 * `||site.com/ads*banner`.
 *
 * ponytail: rules of subscribed lists that need more than that (address patterns, per-type options,
 * scriptlets, generic hiding) are skipped. Host and per-site hiding rules do most of the work, and
 * matching thousands of patterns on every request would need a token index.
 */
class FilterRules private constructor(
    private val ownBlocked: LongArray,
    private val blocked: LongArray,
    private val allowed: LongArray,
    private val patterns: List<Regex>,
    private val allowedPatterns: List<Regex>,
    private val hide: Map<String, List<String>>,
    private val unhide: Map<String, List<String>>,
) {
    /** True: block, false: explicitly allowed, null: no rule. On its own site only the user's own rules block. Any thread. */
    fun check(url: Uri, sameSite: Boolean): Boolean? {
        val host = url.host?.lowercase() ?: return null
        val text = if (patterns.isEmpty() && allowedPatterns.isEmpty()) "" else url.toString()
        return when {
            hasHost(allowed, host) || allowedPatterns.any { it.containsMatchIn(text) } -> false
            hasHost(ownBlocked, host) || patterns.any { it.containsMatchIn(text) } -> true
            !sameSite && hasHost(blocked, host) -> true
            else -> null
        }
    }

    /** Style sheet that hides ads on pages of [host]; one rule per selector, so a bad one spoils only itself. */
    fun css(host: String): String {
        val names = parents(host.lowercase()) + ""
        val keep = names.flatMap { unhide[it].orEmpty() }.toSet()
        return names.flatMap { hide[it].orEmpty() }.filter { it !in keep }.distinct()
            .joinToString("\n") { "$it{display:none!important}" }
    }

    companion object {
        private val HIDING = Regex("^([^#\\s]*)#(@?)#(.+)$")
        private val HOSTS_LINE = Regex("^(?:0\\.0\\.0\\.0|127\\.0\\.0\\.1|::1?)\\s+([^\\s#]+).*$")
        private val HOST = Regex("^[a-z0-9_-]+(?:\\.[a-z0-9_-]+)+$")
        private val OPTIONS = Regex("\\$([\\w~,=.|-]+)$")
        private val SAFE_OPTIONS = setOf("third-party", "3p", "important", "all")
        /** Extensions that are not CSS. */
        private val NOT_CSS = listOf(":-abp-", ":has-text(", ":matches-", ":upward(", ":xpath(", ":remove(", ":style(", ":contains(", "+js(")

        val EMPTY = parse(emptySequence(), emptySequence())

        fun parse(own: Sequence<String>, subscribed: Sequence<String>): FilterRules {
            val ownBlocked = LongList()
            val blocked = LongList()
            val allowed = LongList()
            val patterns = ArrayList<Regex>()
            val allowedPatterns = ArrayList<Regex>()
            val hide = HashMap<String, MutableList<String>>()
            val unhide = HashMap<String, MutableList<String>>()

            fun line(raw: String, isOwn: Boolean) {
                var rule = raw.trim()
                if (rule.isEmpty() || rule[0] == '!' || rule[0] == '[') return
                HIDING.find(rule)?.let { m ->
                    val (sites, exception, selector) = m.destructured
                    if (selector.any { it == '{' || it == '}' } || NOT_CSS.any { it in selector }) return
                    val into = if (exception.isEmpty()) hide else unhide
                    val names = sites.lowercase().split(',').filter { it.isNotEmpty() && it[0] != '~' }
                    if (names.isNotEmpty()) names.forEach { into.getOrPut(it) { ArrayList(1) }.add(selector) }
                    else if (isOwn && sites.isEmpty()) into.getOrPut("") { ArrayList() }.add(selector)
                    return
                }
                if (rule[0] == '#' || "#?#" in rule || "#$#" in rule) return
                val exception = rule.startsWith("@@")
                rule = rule.removePrefix("@@")
                OPTIONS.find(rule)?.let { m ->
                    if (m.groupValues[1].split(',').any { it !in SAFE_OPTIONS }) return
                    rule = rule.substring(0, m.range.first)
                }
                val host = (HOSTS_LINE.find(rule)?.groupValues?.get(1)
                    ?: rule.takeIf { it.startsWith("||") }?.removePrefix("||")?.removeSuffix("^")
                    ?: rule).lowercase()
                if (HOST.matches(host)) {
                    (if (exception) allowed else if (isOwn) ownBlocked else blocked).add(ContentBlocker.fnv1a(host))
                } else if (isOwn) {
                    pattern(rule)?.let((if (exception) allowedPatterns else patterns)::add)
                }
            }
            own.forEach { line(it, true) }
            subscribed.forEach { line(it, false) }
            return FilterRules(ownBlocked.sorted(), blocked.sorted(), allowed.sorted(), patterns, allowedPatterns, hide, unhide)
        }

        /** An address pattern (stars, `^`, `|`) as a regex; null for things too short to mean anything. */
        private fun pattern(rule: String): Regex? {
            if (rule.count { it.isLetterOrDigit() } < 3) return null
            val out = StringBuilder()
            var body = rule
            when {
                body.startsWith("||") -> { out.append("^https?://(?:[^/?#]*\\.)?"); body = body.substring(2) }
                body.startsWith("|") -> { out.append('^'); body = body.substring(1) }
            }
            val end = body.endsWith("|")
            for (c in body.removeSuffix("|")) when {
                c == '*' -> out.append(".*")
                c == '^' -> out.append("(?:[^\\w.%-]|$)")
                c.isLetterOrDigit() -> out.append(c)
                else -> out.append('\\').append(c)
            }
            if (end) out.append('$')
            return runCatching { Regex(out.toString(), RegexOption.IGNORE_CASE) }.getOrNull()
        }

        /** a.b.c, b.c, c */
        private fun parents(host: String) = generateSequence(host) { it.substringAfter('.', "").ifEmpty { null } }.toList()

        private fun hasHost(table: LongArray, host: String): Boolean =
            table.isNotEmpty() && parents(host).any { table.binarySearch(ContentBlocker.fnv1a(it)) >= 0 }
    }

    private class LongList {
        private var data = LongArray(64)
        private var size = 0
        fun add(v: Long) {
            if (size == data.size) data = data.copyOf(size * 2)
            data[size++] = v
        }
        fun sorted(): LongArray = data.copyOf(size).apply { sort() }
    }
}
