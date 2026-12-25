package com.arch.browser

import com.arch.browser.engine.Downloads
import com.arch.browser.engine.PageFile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class DownloadNamesTest {

    @Test fun `names can't be paths, hidden or misleading`() {
        assertEquals("_.._etc_passwd", Downloads.safeName("/../etc/passwd"))
        assertEquals("htaccess", Downloads.safeName(".htaccess"))
        assertEquals("photogpj.exe", Downloads.safeName("photo\u202Egpj.exe"))
        assertEquals("a_b.txt", Downloads.safeName("a\nb.txt "))
        assertEquals("", Downloads.safeName(" .. "))
        val long = Downloads.safeName("\uD83D\uDE00".repeat(100) + ".pdf")
        assertTrue(long.endsWith("\uD83D\uDE00.pdf") && long.toByteArray().size <= 200)
    }

    @Test fun `names from the server`() {
        fun name(disposition: String?) = Downloads.fileName("https://example.com/files/report.pdf?x=1", disposition, "application/pdf")
        assertEquals("a b.pdf", name("attachment; filename=\"a b.pdf\"; size=3"))
        assertEquals("caf\u00e9.pdf", name("attachment; filename=\"cafe.pdf\"; filename*=UTF-8''caf%C3%A9.pdf"))
        assertEquals("_x.pdf", name("attachment; filename*=UTF-8''..%2Fx.pdf"))
        assertEquals("plain.pdf", name("inline; filename=plain.pdf"))
        assertEquals("report.pdf", name(null))
        assertEquals("report.pdf", name("attachment; filename*=nonsense''x; filename=\"\""))
    }

    @Test fun `types and percent decoding`() {
        assertEquals("text/html", Downloads.cleanMime("Text/HTML; charset=utf-8"))
        assertEquals("application/octet-stream", Downloads.cleanMime("nonsense"))
        assertEquals("a+b \u00e9%", String(Downloads.percentDecode("a+b%20\u00e9%")))
        assertEquals(listOf<Byte>(-1, 0), Downloads.percentDecode("%FF%00").toList())
    }

    @Test fun `retries five times, then gives up`() {
        assertEquals(listOf(2000L, 4000L, 8000L, 16000L, 32000L, null), (1..6).map { Downloads.retryDelay(it) })
    }

    @Test fun `only the part asked for is appended`() {
        assertEquals(100L, Downloads.rangeStart("bytes 100-199/200"))
        assertNull(Downloads.rangeStart("bytes */200"))
        assertNull(Downloads.rangeStart(null))
    }

    @Test fun `stored states keep their numbers`() {
        assertEquals(listOf("RUNNING", "PAUSED", "FAILED", "DONE", "WAITING"), Downloads.State.entries.map { it.name })
    }

    @Test fun `a blob belongs to the page that made it`() {
        assertTrue(PageFile.readable("blob:https://example.com/1", "https://example.com:443/a"))
        for ((blob, page) in listOf(
            "blob:https://example.com/1" to "https://other.example/",
            "blob:https://example.com/1" to "https://example.com:8443/",
            "blob:https://example.com/1" to "http://example.com/",
            "blob:https://example.com/1" to "about:blank",
            "blob:https://example.com/1" to null,
            "blob:null/1" to "https://example.com/",
            "https://example.com/1" to "https://example.com/",
        )) assertFalse("$blob on $page", PageFile.readable(blob, page))
    }
}
