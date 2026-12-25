package com.arch.browser

import com.arch.browser.engine.QrCodes
import com.arch.browser.engine.QrCodes.webAddress
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class QrCodesTest {

    /** What the camera would deliver for this code. */
    private fun scan(text: String, black: Int = 0, white: Int = 255): String? {
        val m = QrCodes.matrix(text, 400)!!
        val luminance = ByteArray(m.width * m.height) { (if (m.get(it % m.width, it / m.width)) black else white).toByte() }
        return QrCodes.decode(luminance, m.width, m.height)
    }

    @Test fun `what is written can be read`() {
        for (text in listOf("https://example.com/a?b=c&d=%20#e", "12345", "Zażółć gęślą jaźń 日本語 \uD83D\uDE00")) {
            assertEquals(text, scan(text))
            assertEquals(text, scan(text, black = 230, white = 20)) // light on dark
        }
    }

    @Test fun `empty or too long text has no code`() {
        assertNull(QrCodes.matrix("", 400))
        assertNull(QrCodes.matrix("a".repeat(3000), 400))
    }

    @Test fun `noise and short buffers read as nothing`() {
        assertNull(QrCodes.decode(Random(1).nextBytes(200 * 200), 200, 200))
        assertNull(QrCodes.decode(ByteArray(10), 200, 200))
        assertNull(QrCodes.decode(ByteArray(0), 0, 0))
    }

    @Test fun `big pictures are shrunk`() {
        assertEquals(1, QrCodes.sampleSize(-1, -1))
        assertEquals(1, QrCodes.sampleSize(2000, 2000))
        assertEquals(2, QrCodes.sampleSize(4000, 3000))
        assertEquals(64, QrCodes.sampleSize(100_000, 100_000))
    }

    @Test fun `web addresses are recognised`() {
        for (ok in listOf("https://example.com", "http://192.168.1.1:8080/x", "https://[::1]/", "https://zażółć.pl/ż?q=a:b@c#d")) {
            assertEquals(ok, webAddress(ok))
        }
        assertEquals("https://example.com/A", webAddress(" https://example.com/A\n"))
        assertEquals("http://EXAMPLE.COM/", webAddress("HTTP://EXAMPLE.COM/"))
    }

    @Test fun `anything else is not a web address`() {
        for (bad in listOf(
            "", "example.com", "https://", "https:///path", "https:example.com", "https://?q", "https://:80/",
            "javascript:alert(1)", "javascript:alert(1)//https://a.com", "intent://a.com#Intent;scheme=https;end",
            "data:text/html,x", "file:///sdcard/a", "WIFI:S:net;P:pass;;", "https://a.com https://b.com",
            "https://a.com/\nx", "https://a.com/\u0000", "https://a.com/\u202Egpj", "https://bank.com@evil.com/",
            "https://evil.com\\@bank.com/", "https://a.com:99999999/",
        )) {
            assertNull(bad, webAddress(bad))
        }
    }
}
