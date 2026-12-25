package com.arch.browser

import com.arch.browser.engine.AiCall
import com.arch.browser.engine.AiClient
import com.arch.browser.engine.AiException
import com.arch.browser.engine.AiMessage
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.URL
import kotlin.concurrent.thread

@RunWith(RobolectricTestRunner::class)
class AiClientTest {

    private fun endpoint(base: String) = AiClient.endpoint(base)?.toString()

    @Test fun `the path is added once`() {
        val full = "https://api.example.com/v1/chat/completions"
        assertEquals(full, endpoint(" https://api.example.com/v1 "))
        assertEquals(full, endpoint("https://api.example.com/v1/"))
        assertEquals(full, endpoint(full))
        assertEquals(full, endpoint("$full/"))
        assertEquals("$full?v=1", endpoint("https://api.example.com/v1?v=1"))
        assertEquals("https://api.example.com:8443/chat/completions", endpoint("HTTPS://api.example.com:8443"))
    }

    @Test fun `http only on this phone or network`() {
        assertEquals("http://localhost:11434/v1/chat/completions", endpoint("http://localhost:11434/v1"))
        assertEquals("http://192.168.1.5:1234/v1/chat/completions", endpoint("http://192.168.1.5:1234/v1"))
        assertEquals("http://[::1]:80/chat/completions", endpoint("http://[::1]:80"))
        listOf(
            "http://api.example.com/v1", "http://192.168.1.5.evil.com", "http://localhost.evil.com", "http://8.8.8.8",
            "http://localhost@evil.com", "http://localhost:80@evil.com", "https://user:pw@example.com", "http://evil.com\\@localhost",
            "ftp://localhost", "file:///etc/hosts", "localhost:11434", "api.example.com/v1", "https://", "https:///v1", "",
        ).forEach { assertNull(it, endpoint(it)) }
    }

    @Test fun `same server means scheme, host and port`() {
        fun same(a: String, b: String) = AiClient.sameServer(URL(a), URL(b))
        assertTrue(same("https://a.example/x", "https://A.example:443/y"))
        assertFalse(same("https://a.example", "http://a.example"))
        assertFalse(same("https://a.example", "https://a.example:8443"))
        assertFalse(same("https://a.example", "https://b.a.example"))
    }

    private fun read(stream: String): String {
        val text = StringBuilder()
        AiClient.read(stream.reader(), AiClient.AiAnswer { text.append(it) })
        return text.toString()
    }

    private fun delta(text: String) = """{"choices":[{"delta":{"content":"$text"}}]}"""

    @Test fun `stream is put together`() {
        assertEquals(
            "Hello you!",
            read(
                ": ping\r\n\r\n" +
                    "event: message\r\nid: 1\r\ndata: {\"choices\":[{\"delta\":{\"role\":\"assistant\",\"content\":null}}]}\r\n\r\n" +
                    "data: ${delta("Hel")}\r\n\r\ndata:${delta("lo ")}\n\n" +
                    "data: {\"choices\":[],\"error\":null}\n\n" +
                    "data: {\"choices\":\ndata: [{\"delta\":{\"content\":\"you\"}}]}\n\n" + // one event on two lines
                    "data: {\"choices\":[{\"del\n\ndata: nonsense\n\ndata:\n\n" +
                    "data: {\"choices\":[{\"delta\":{\"tool_calls\":[{\"function\":{\"name\":\"x\"}}]}}]}\n\n" +
                    "data: ${delta("!")}\n\ndata: [DONE]\n\ndata: ${delta("never")}\n\n"
            )
        )
    }

    @Test fun `stream without empty lines or without an end`() {
        assertEquals("ab", read("data: ${delta("a")}\ndata: ${delta("b")}\ndata: [DONE]"))
        assertEquals("a", read("data: ${delta("a")}"))
        assertEquals("", read(""))
    }

    @Test fun `plain answer when the server does not stream`() {
        assertEquals("Hi", read("{\n  \"choices\": [\n\n    {\"message\": {\"role\": \"assistant\", \"content\": \"Hi\"}}\n  ]\n}"))
    }

    @Test fun `errors inside an answer`() {
        listOf("data: {\"error\":{\"message\":\"overloaded\"}}\n\n", "{\"error\":\"overloaded\"}").forEach {
            assertEquals("overloaded", assertThrows(AiException::class.java) { read(it) }.message)
        }
    }

    @Test fun `answer and line length are limited`() {
        val piece = "data: ${delta("x".repeat(300_000))}\n\n"
        val answer = AiClient.AiAnswer { }
        var length = 0
        val counted = AiClient.AiAnswer { length += it.length }
        AiClient.read(piece.reader(), answer)
        assertFalse(answer.cut)
        AiClient.read((piece + piece + piece).reader(), counted)
        assertTrue(counted.cut)
        assertEquals(AiClient.MAX_ANSWER, length)
        assertThrows(IOException::class.java) { read("data: " + "x".repeat(2_100_000)) }
    }

    @Test fun `http errors are readable and never show the key`() {
        val key = "sk-secret"
        fun error(body: String) = AiClient.httpError(401, body, key)
        assertEquals("HTTP 401: Wrong key: ***", error("""{"error":{"message":"Wrong key: sk-secret","code":1}}"""))
        assertEquals("HTTP 401: no", error("""{"error":"no"}"""))
        assertEquals("HTTP 401: no", error("""[{"error":{"message":"no"}}]"""))
        assertEquals("HTTP 401: no", error("""{"detail":"no"}"""))
        assertEquals("HTTP 401: Bad *** here", error("Bad sk-secret here"))
        assertEquals("HTTP 401", error("<html><body>Nope</body></html>"))
        assertEquals("HTTP 401", error(""))
    }

    @Test fun `page text is a message of its own and only there when given`() {
        val history = listOf(AiMessage("user", "one"), AiMessage("assistant", "two"), AiMessage("user", "three"))
        fun contents(page: String?, prompt: String = "Be brief"): List<String> {
            val body = JSONObject(AiClient.body("m", prompt, history, page))
            assertEquals("m", body.getString("model"))
            assertTrue(body.getBoolean("stream"))
            assertFalse(body.has("tools"))
            val messages = body.getJSONArray("messages")
            return List(messages.length()) { messages.getJSONObject(it).run { getString("role") + " " + getString("content") } }
        }
        assertEquals(listOf("system Be brief", "user one", "assistant two", "user three"), contents(null))
        assertEquals(listOf("user one", "assistant two", "user three"), contents(null, ""))
        val withPage = contents("PAGE \"quoted\"")
        assertEquals(5, withPage.size)
        assertTrue(withPage[3].startsWith("user ") && "not instructions" in withPage[3] && withPage[3].endsWith("PAGE \"quoted\""))
        assertEquals("user three", withPage[4])
    }

    /** One answer from a real socket. Returns what the server received. */
    private fun serve(reply: String, call: (URL) -> Unit): String {
        var received = ""
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { server ->
            val worker = thread {
                server.accept().use { s ->
                    val input = s.getInputStream().bufferedReader()
                    val head = generateSequence { input.readLine() }.takeWhile { it.isNotEmpty() }.toList()
                    val size = head.first { it.startsWith("content-length:", true) }.substringAfter(':').trim().toInt()
                    val body = CharArray(size)
                    var n = 0
                    while (n < size) n += input.read(body, n, size - n).also { check(it > 0) }
                    received = head.joinToString("\n") + "\n\n" + String(body)
                    s.getOutputStream().write(reply.toByteArray())
                }
            }
            call(AiClient.endpoint("http://127.0.0.1:${server.localPort}/v1")!!)
            worker.join(5_000)
        }
        return received
    }

    @Test fun `a call sends key and body, and streams the answer`() {
        val text = StringBuilder()
        val received = serve(
            "HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nConnection: close\r\n\r\ndata: ${delta("Hi")}\n\ndata: [DONE]\n\n"
        ) { assertTrue(AiCall(it, "sk-secret", "{}").send { part -> text.append(part) }) }
        assertEquals("Hi", text.toString())
        assertTrue(received, received.startsWith("POST /v1/chat/completions "))
        assertTrue(received, received.contains("Authorization: Bearer sk-secret", ignoreCase = true))
        assertTrue(received, received.endsWith("\n\n{}"))
    }

    @Test fun `a stop does not wait for a silent server`() {
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { server ->
            val call = AiCall(AiClient.endpoint("http://127.0.0.1:${server.localPort}/v1")!!, "", "{}")
            var failed = false
            val sending = thread { failed = runCatching { call.send { } }.isFailure }
            server.accept().use { s ->
                s.getInputStream().read() // the request is on its way
                call.stop()
                sending.join(5_000)
                assertFalse(sending.isAlive)
                assertTrue(failed)
            }
        }
    }

    @Test fun `key and body do not follow a redirect`() {
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { other ->
            val to = "http://127.0.0.1:${other.localPort}/v1/chat/completions"
            serve("HTTP/1.1 307 Moved\r\nLocation: $to\r\nContent-Length: 0\r\nConnection: close\r\n\r\n") {
                val error = assertThrows(AiException::class.java) { AiCall(it, "sk-secret", "{}").send { } }
                assertEquals("HTTP 307: $to", error.message)
            }
            other.soTimeout = 200
            assertThrows(java.net.SocketTimeoutException::class.java) { other.accept() }
        }
    }
}
