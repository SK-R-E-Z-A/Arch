package com.arch.browser

import com.arch.browser.util.Http
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.URL
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

class HttpTest {

    /** Answers each request with [reply] for its path; keeps what was received. */
    private class Server(val reply: (String) -> String) : AutoCloseable {
        val requests = CopyOnWriteArrayList<List<String>>()
        private val socket = ServerSocket(0, 10, InetAddress.getByName("127.0.0.1"))
        val url = "http://127.0.0.1:${socket.localPort}"

        init {
            thread(isDaemon = true) {
                try {
                    while (true) socket.accept().use { s ->
                        val lines = s.getInputStream().bufferedReader().lineSequence().takeWhile { it.isNotEmpty() }.toList()
                        if (lines.isNotEmpty()) {
                            requests += lines
                            s.getOutputStream().write(reply(lines[0].split(" ")[1]).toByteArray())
                        }
                    }
                } catch (e: IOException) {
                    // closed
                }
            }
        }

        fun has(request: Int, header: String) = requests[request].any { it.startsWith("$header:", ignoreCase = true) }
        override fun close() = socket.close()
    }

    private val ok = "HTTP/1.1 200 OK\r\nContent-Length: 2\r\nConnection: close\r\n\r\nok"
    private fun to(url: String) = "HTTP/1.1 302 Found\r\nLocation: $url\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"

    private val other = Server { ok }
    private val first = Server {
        when (it) {
            "/same" -> to("/end")
            "/other" -> to("${other.url}/end")
            else -> ok
        }
    }
    private val secret = mapOf("Authorization" to "Basic eA==", "Cookie" to "a=b", "X-Plain" to "1")

    @After fun tearDown() {
        first.close()
        other.close()
    }

    @Test fun `credentials follow a redirect within the origin`() {
        assertEquals(200, Http.open("${first.url}/same", headers = secret) { true }.responseCode)
        assertEquals(2, first.requests.size)
        assertTrue(first.has(1, "Authorization") && first.has(1, "Cookie"))
    }

    @Test fun `credentials are dropped for another port`() {
        assertEquals(200, Http.open("${first.url}/other", headers = secret) { true }.responseCode)
        assertTrue(first.has(0, "Authorization"))
        assertFalse(other.has(0, "Authorization") || other.has(0, "Cookie"))
        assertTrue(other.has(0, "X-Plain"))
    }

    @Test fun `a refused redirect is never contacted`() {
        val start = URL(first.url)
        val result = runCatching { Http.open("${first.url}/other", "PUT", secret, "body".toByteArray()) { Http.sameOrigin(it, start) } }
        assertTrue(result.exceptionOrNull() is IOException)
        assertTrue(other.requests.isEmpty())
    }

    @Test fun `same origin means scheme, host and port`() {
        fun same(a: String, b: String) = Http.sameOrigin(URL(a), URL(b))
        assertTrue(same("https://a.example/x", "https://A.example:443/y?z"))
        assertTrue(same("http://a.example:80", "http://a.example/"))
        assertFalse(same("https://a.example", "http://a.example"))
        assertFalse(same("https://a.example:80", "http://a.example"))
        assertFalse(same("https://a.example", "https://a.example:8443"))
        assertFalse(same("https://a.example", "https://b.a.example"))
    }
}
