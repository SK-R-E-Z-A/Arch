package com.arch.browser.util

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL

/** Small blocking HTTP client for everything Arch fetches itself (pages go through WebView). */
object Http {

    private const val MAX_REDIRECTS = 10

    /**
     * Send a request and follow redirects by hand: every hop must pass [allow], cookies are asked for
     * per hop, and credentials never travel to another origin.
     */
    fun open(
        url: String,
        method: String = "GET",
        headers: Map<String, String> = emptyMap(),
        body: ByteArray? = null,
        cookies: (String) -> String? = { null },
        allow: (URL) -> Boolean = { it.protocol == "https" },
    ): HttpURLConnection {
        var at = URL(url)
        val first = at
        var verb = method
        var data = body
        repeat(MAX_REDIRECTS) {
            if ((at.protocol != "https" && at.protocol != "http") || !allow(at)) throw IOException("Not allowed: ${at.host}")
            val c = at.openConnection() as HttpURLConnection
            c.instanceFollowRedirects = false
            c.connectTimeout = 20_000
            c.readTimeout = 60_000
            c.requestMethod = verb
            headers.forEach { (k, v) ->
                if (sameOrigin(at, first) || !(k.equals("authorization", true) || k.equals("cookie", true))) c.setRequestProperty(k, v)
            }
            cookies(at.toString())?.let { cookie -> c.setRequestProperty("Cookie", cookie) }
            val code = try {
                if (data != null) {
                    c.doOutput = true
                    c.outputStream.use { out -> out.write(data) }
                }
                c.responseCode
            } catch (e: Exception) {
                c.disconnect()
                throw e
            }
            val next = c.getHeaderField("Location")
            if (code !in listOf(301, 302, 303, 307, 308) || next == null) return c
            c.disconnect()
            at = URL(at, next)
            if (code == 303 || (code != 307 && code != 308 && verb == "POST")) {
                verb = "GET"
                data = null
            }
        }
        throw IOException("Too many redirects")
    }

    /** Same scheme, host and port. Not URL.equals, which looks the hosts up in DNS. */
    fun sameOrigin(a: URL, b: URL): Boolean =
        a.protocol.equals(b.protocol, true) && a.host.equals(b.host, true) && port(a) == port(b)

    private fun port(url: URL) = if (url.port >= 0) url.port else url.defaultPort

    /** GET as text; throws unless the answer is 2xx and at most [max] bytes. */
    fun text(url: String, max: Int = 15_000_000): String {
        val c = open(url)
        try {
            if (c.responseCode !in 200..299) throw IOException("HTTP ${c.responseCode}")
            return String(read(c.inputStream, max), Charsets.UTF_8)
        } finally {
            c.disconnect()
        }
    }

    fun read(input: InputStream, max: Int): ByteArray = input.use {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(16_384)
        while (true) {
            val n = it.read(buffer)
            if (n < 0) break
            if (out.size() + n > max) throw IOException("Too large")
            out.write(buffer, 0, n)
        }
        out.toByteArray()
    }
}
