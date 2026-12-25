package com.arch.browser.engine

import android.net.Uri

/**
 * Ad rules in Adblock Plus / hosts-file syntax: `||host^`, `@@` exceptions, `host##selector`,
 * `host#@#selector`, and plain host names. In the user's own rules also address patterns such as
 * `||site.com/ads*banner`. The user's own rules win over subscribed ones.
 *
 * ponytail: rules of subscribed lists that need more than that (address patterns, per-type options,
 * scriptlets, generic hiding) are skipped. Host and per-site hiding rules do most of the work, and
 * matching thousands of patterns on every request would need a token index.
 */
class FilterRules private constructor(
    private val own: Hosts,
    private val subscribed: Hosts,
    private val patterns: List<Pattern>,
    private val hide: Map<String, List<String>>,
    private val unhide: Map<String, List<String>>,
    /** Usable rules found. */
    val size: Int,
) {
    /** Sorted host hashes; [third] counts only on other sites. */
    private class Hosts(val blocked: LongArray, val third: LongArray, val allowed: LongArray)

    private class Pattern(val regex: Regex, val exception: Boolean, val third: Boolean)

    /** True: block, false: explicitly allowed, null: no rule. On its own site only the user's own rules block. Any thread. */
    fun check(url: Uri, sameSite: Boolean): Boolean? {
        val host = url.host?.lowercase()?.trimEnd('.')?.ifEmpty { null } ?: return null
        val text = if (patterns.isEmpty()) "" else url.toString()
        fun matches(exception: Boolean) =
            patterns.any { it.exception == exception && !(it.third && sameSite) && it.regex.containsMatchIn(text) }
        return when {
            hasHost(own.allowed, host) || matches(exception = true) -> false
            hasHost(own.blocked, host) || (!sameSite && hasHost(own.third, host)) || matches(exception = false) -> true
            hasHost(subscribed.allowed, host) -> false
            !sameSite && (hasHost(subscribed.blocked, host) || hasHost(subscribed.third, host)) -> true
            else -> null
        }
    }

    /** Style sheet that hides ads on pages of [host]; one rule per selector, so a bad one spoils only itself. */
    fun css(host: String): String {
        val names = parents(host.lowercase().trimEnd('.')) + ""
        val keep = names.flatMap { unhide[it].orEmpty() }.toSet()
        return names.flatMap { hide[it].orEmpty() }.filter { it !in keep }.distinct()
            .joinToString("\n") { "$it{display:none!important}" }
    }

    private class Builder {
        val blocked = LongList()
        val third = LongList()
        val allowed = LongList()
        fun build() = Hosts(blocked.sorted(), third.sorted(), allowed.sorted())
    }

    private class Parser {
        val own = Builder()
        val subscribed = Builder()
        val patterns = ArrayList<Pattern>()
        val hide = HashMap<String, MutableList<String>>()
        val unhide = HashMap<String, MutableList<String>>()
        /** What the user hides stays hidden, whatever a list says. */
        val ownHidden = HashSet<String>()
        var size = 0

        // Runs for every one of maybe 100,000 lines: decide by first characters, no regexes on the common path.
        fun line(raw: String, isOwn: Boolean) {
            var rule = raw.trim()
            if (rule.isEmpty() || rule[0] == '!' || rule[0] == '[') return
            val hash = rule.indexOf('#')
            if (hash >= 0) {
                val exception = rule.startsWith("#@#", hash)
                if (exception || rule.startsWith("##", hash)) {
                    return hiding(rule.substring(0, hash), exception, rule.substring(hash + if (exception) 3 else 2).trim(), isOwn)
                }
                if (hash == 0 || EXTENDED.any { rule.startsWith(it, hash) }) return
            }
            if (rule.startsWith("0.0.0.0") || rule.startsWith("127.0.0.1") || rule.startsWith(":")) {
                val words = rule.substringBefore('#').split(' ', '\t').filter { it.isNotEmpty() }
                if (words.size > 1) return words.drop(1).forEach { host(it.lowercase(), false, false, isOwn) }
            }
            val exception = rule.startsWith("@@")
            rule = rule.removePrefix("@@")
            var third = false
            val dollar = rule.lastIndexOf('$')
            if (dollar >= 0 && OPTIONS.matches(rule.substring(dollar + 1))) {
                val options = rule.substring(dollar + 1).split(',')
                if (options.any { it !in SAFE_OPTIONS }) return
                third = "third-party" in options || "3p" in options
                rule = rule.substring(0, dollar)
            }
            val name = rule.removePrefix("||").removeSuffix("^").lowercase()
            if (host(name, exception, third, isOwn) || !isOwn) return
            pattern(rule)?.let { patterns.add(Pattern(it, exception, third)); size++ }
        }

        private fun host(name: String, exception: Boolean, third: Boolean, isOwn: Boolean): Boolean {
            if (!isHost(name)) return false
            val into = if (isOwn) own else subscribed
            (if (exception) into.allowed else if (third) into.third else into.blocked).add(ContentBlocker.fnv1a(name))
            size++
            return true
        }

        private fun hiding(sites: String, exception: Boolean, selector: String, isOwn: Boolean) {
            if (sites.isEmpty() && !isOwn) return
            if (NOT_CSS.any { it in selector } || !isSafe(selector)) return
            if (exception && !isOwn && selector in ownHidden) return
            val into = if (exception) unhide else hide
            val names = if (sites.isEmpty()) listOf("") else sites.lowercase().split(',').map { it.trim() }.filter { isHost(it) }
            if (names.isEmpty()) return
            names.forEach { into.getOrPut(it) { ArrayList(1) }.add(selector) }
            if (isOwn && !exception) ownHidden.add(selector)
            size++
        }
    }

    companion object {
        private val OPTIONS = Regex("[\\w~,=.|-]+")
        private val SAFE_OPTIONS = setOf("third-party", "3p", "important", "all")
        /** Hiding with more than CSS, and rules that change pages. */
        private val EXTENDED = listOf("#?#", "#$", "#%", "#@")
        private val NOT_CSS = listOf(":-abp-", ":has-text(", ":matches-", ":upward(", ":xpath(", ":remove(", ":style(", ":contains(", "+js(")

        val EMPTY = parse(emptySequence(), emptySequence())

        /** Reads each line once and keeps only what can match, so a list may be streamed from a file. */
        fun parse(own: Sequence<String>, subscribed: Sequence<String>): FilterRules {
            val p = Parser()
            own.forEach { p.line(it, true) }
            subscribed.forEach { p.line(it, false) }
            return FilterRules(p.own.build(), p.subscribed.build(), p.patterns, p.hide, p.unhide, p.size)
        }

        /** Can [selector] stand in front of a `{` without breaking the rules after it? */
        fun isSafe(selector: String): Boolean {
            if (selector.isEmpty() || selector[0] in "@^+" || "/*" in selector) return false
            val open = ArrayDeque<Char>()
            var quote: Char? = null
            var i = 0
            while (i < selector.length) {
                val c = selector[i]
                when {
                    c == '{' || c == '}' || c < ' ' -> return false
                    c == '\\' -> if (i + 1 >= selector.length || selector[i + 1] in "{}") return false else i++
                    quote != null -> if (c == quote) quote = null
                    c == '"' || c == '\'' -> quote = c
                    c == '(' -> open.addLast(')')
                    c == '[' -> open.addLast(']')
                    c == ')' || c == ']' -> if (open.removeLastOrNull() != c) return false
                }
                i++
            }
            return quote == null && open.isEmpty()
        }

        /** A full host name such as "ads.example.com". */
        private fun isHost(s: String): Boolean {
            if (s.length !in 3..253 || '.' !in s || s[0] == '.' || s.last() == '.' || ".." in s) return false
            return s.all { it in 'a'..'z' || it in '0'..'9' || it == '.' || it == '-' || it == '_' }
        }

        /** An address pattern (stars, `^`, `|`) as a regex; null for things too short to mean anything. */
        private fun pattern(rule: String): Regex? {
            if (rule.count { it.isLetterOrDigit() } < 3) return null
            val out = StringBuilder()
            var body = rule.replace(Regex("\\*+"), "*")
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
