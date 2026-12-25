package com.arch.browser.engine

object HidingRule {
    // Only what picker.js writes. The page can tamper with that script's answer, and the text ends up in a
    // file with one rule per line and in a style sheet: no line breaks, braces, comments, commas or quotes.
    // Only one way to match any text, or a hostile one could keep the regex busy for ever.
    private val SELECTOR = Regex(
        """(?:[\w\-#. >]|[^\x00-\xA0\u2028\u2029]|\\[^\r\n\{\}]|:nth-of-type\(\d{1,4}\))+"""
    )
    private val HOST = Regex("[a-z0-9_-]+(?:\\.[a-z0-9_-]+)*")
    private val WHOLE_PAGE = Regex("(?:.*[ >])?(?:html|body)(?:[#.:][^ >]*)?", RegexOption.IGNORE_CASE)

    fun isSafe(selector: String): Boolean =
        selector.length in 1..500 && selector == selector.trim() && SELECTOR.matches(selector) && !WHOLE_PAGE.matches(selector)

    /** "example.com##selector", which covers www. and other subdomains; null if refused. */
    fun of(host: String?, selector: String): String? {
        val site = host?.lowercase()?.removePrefix("www.") ?: return null
        return if (HOST.matches(site) && isSafe(selector)) "$site##$selector" else null
    }
}
