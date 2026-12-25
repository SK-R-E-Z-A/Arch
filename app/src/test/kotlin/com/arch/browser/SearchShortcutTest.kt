package com.arch.browser

import com.arch.browser.util.UrlUtils
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class SearchShortcutTest {

    private fun shortcut(input: String, words: String = UrlUtils.SEARCH_WORDS) = UrlUtils.shortcut(input, words)

    @Test fun `built-in keywords search, whatever their case`() {
        assertEquals("https://en.wikipedia.org/w/index.php?search=cats", shortcut("w cats"))
        assertEquals("https://m.youtube.com/results?search_query=cats", shortcut("  YT   cats "))
        assertEquals("https://github.com/search?q=cats", shortcut("Gh cats"))
    }

    @Test fun `the rest is encoded as one value`() {
        assertEquals("https://www.google.com/search?q=a%20b%26c%3Dd%23e%2Ff%3F", shortcut("g a b&c=d#e/f?"))
        assertEquals("https://www.google.com/search?q=%E7%8C%AB", shortcut("g 猫"))
        assertEquals("https://www.google.com/search?q=100%25%20%25s", shortcut("g 100% %s"))
    }

    @Test fun `no keyword or nothing to search for`() {
        for (input in listOf("w", " w ", "", "cats w", "wiki cats", "example.com")) assertNull(input, shortcut(input))
    }

    @Test fun `own lines, skipping blank and malformed ones`() {
        val words = "\n   \nx\nhttps://nokey.example/%s\n  X\thttp://x.example/%s/%s  \r\nx https://second.example/%s\n"
        assertEquals("http://x.example/a%20b/a%20b", shortcut("x a b", words))
        assertNull(shortcut("w cats", words))
        assertNull(shortcut("x a", ""))
    }

    @Test fun `only web templates`() {
        for (template in listOf("javascript:alert('%s')", "file:///%s", "intent://%s", "x.example/%s", "%s")) {
            assertNull(template, shortcut("x https://a.example", "x $template"))
        }
    }
}
