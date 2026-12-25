package com.arch.browser

import android.os.Build
import com.arch.browser.data.ArchDatabase
import com.arch.browser.engine.Downloads
import com.arch.browser.engine.PageFile
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.util.ReflectionHelpers
import java.io.File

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

    @Test fun `a part is not the whole file`() {
        assertEquals(100_000_000L, Downloads.totalSize("bytes 10000000-10999999/100000000", 10_000_000, 1_000_000))
        assertEquals(200L, Downloads.totalSize("bytes 100-199/*", 100, 100)) // size unknown: the best guess
        assertEquals(200L, Downloads.totalSize(null, 0, 200))
        assertEquals(-1L, Downloads.totalSize(null, 0, -1))
    }

    @Test fun `stored states keep their numbers`() {
        assertEquals(listOf("RUNNING", "PAUSED", "FAILED", "DONE", "WAITING"), Downloads.State.entries.map { it.name })
    }

    @Test fun `a new download never takes the path of a listed one`() {
        val sdk = Build.VERSION.SDK_INT
        val app = RuntimeEnvironment.getApplication()
        val db = ArchDatabase(app)
        ReflectionHelpers.setStaticField(Build.VERSION::class.java, "SDK_INT", 28) // plain files, as on Android 8-9
        try {
            val second = runBlocking {
                val downloads = Downloads(app, db, this) { true }
                val first = downloads.save("report.pdf", "application/pdf", false) { it.write(1) }!!
                assertTrue(File(first.target).delete()) // by a file manager, or after a failure
                val second = downloads.save("report.pdf", "application/pdf", false) { it.write(2) }!!
                assertNotEquals(first.target, second.target)
                downloads.remove(first.id, file = true)
                second
            } // waits for remove()
            assertTrue(File(second.target).exists())
        } finally {
            ReflectionHelpers.setStaticField(Build.VERSION::class.java, "SDK_INT", sdk)
            db.close()
        }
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
