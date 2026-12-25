package com.arch.browser.util

import java.net.URL

/** One cookie as WebView reports it. [domain] and [path] are null where an old WebView does not tell them. */
data class Cookie(
    val name: String,
    val value: String,
    /** ".example.com" if subdomains get it too, "example.com" if only that host does. */
    val domain: String? = null,
    val path: String? = null,
    val partitioned: Boolean = false,
) {
    /**
     * Set-Cookie lines that make WebView forget this cookie. Its key is name, domain and path, so all
     * three have to match; where they are unknown, every combination [url] could have is tried.
     */
    fun deletion(url: String): List<String> {
        val at = URL(url)
        // Needed to touch __Secure- and __Host- cookies, but refused from an http page.
        val end = (if (at.protocol.equals("https", true)) "; Secure" else "") + if (partitioned) "; Partitioned" else ""
        // The value is not empty because a cookie with neither name nor value is refused.
        fun line(domain: String?, path: String) =
            "$name=x; Max-Age=0; Path=$path" + (if (domain == null) "" else "; Domain=$domain") + end
        // With a Domain attribute a cookie always covers subdomains, so one for a single host goes without.
        if (path != null) return listOf(line(domain?.takeIf { it.startsWith(".") }, path))
        val labels = at.host.split('.')
        val domains = listOf(null) + (0..labels.size - 2).map { labels.drop(it).joinToString(".") }
        val file = at.path
        val paths = listOf("/") + file.indices.drop(1).filter { file[it] == '/' }.flatMap { listOf(file.take(it), file.take(it + 1)) } + file
        return domains.flatMap { d -> paths.filter { it.isNotEmpty() }.distinct().map { line(d, it) } }
    }

    companion object {
        /** A line of CookieManagerCompat.getCookieInfo: "name=value; domain=…; path=…; secure; …". */
        fun parse(info: String): Cookie {
            val parts = info.split(';').map { it.trim() }
            fun attribute(key: String) = parts.drop(1).firstOrNull { it.startsWith("$key=", ignoreCase = true) }?.substringAfter('=')
            val (name, value) = pair(parts[0])
            return Cookie(name, value, attribute("domain"), attribute("path") ?: "/", parts.drop(1).any { it.equals("partitioned", true) })
        }

        /** CookieManager.getCookie: "a=b; c=d". */
        fun parseHeader(header: String): List<Cookie> =
            header.split(';').map { it.trim() }.filter { it.isNotEmpty() }.map { pair(it).let { (n, v) -> Cookie(n, v) } }

        /** A cookie without "=" is all value. */
        private fun pair(text: String) =
            if ('=' in text) text.substringBefore('=') to text.substringAfter('=') else "" to text
    }
}
