package com.arch.browser

import com.arch.browser.engine.Speaker
import com.arch.browser.util.UrlUtils.displayLabel
import com.arch.browser.util.UrlUtils.isForeign
import com.arch.browser.util.UrlUtils.isLoadable
import com.arch.browser.util.UrlUtils.toUrlOrSearch
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class UrlUtilsTest {

    @Test fun `bare domains become https`() {
        assertEquals("https://example.com", toUrlOrSearch("example.com"))
        assertEquals("https://example.com/a?b=c", toUrlOrSearch("  example.com/a?b=c "))
        assertEquals("https://sub.example.co.uk:8443/x", toUrlOrSearch("sub.example.co.uk:8443/x"))
    }

    @Test fun `explicit schemes are kept, including http`() {
        assertEquals("https://example.com/", toUrlOrSearch("https://example.com/"))
        // Not upgraded silently: the http gate asks the user instead.
        assertEquals("http://example.com/", toUrlOrSearch("http://example.com/"))
        assertEquals("about:blank", toUrlOrSearch("about:blank"))
    }

    @Test fun `everything else is a DuckDuckGo search`() {
        assertEquals("https://duckduckgo.com/?q=kotlin", toUrlOrSearch("kotlin"))
        assertEquals("https://duckduckgo.com/?q=what%20is%20example.com", toUrlOrSearch("what is example.com"))
        assertEquals("https://duckduckgo.com/?q=a%26b%3Dc", toUrlOrSearch("a&b=c"))
        assertEquals("https://duckduckgo.com/?q=javascript%3Aalert(1)", toUrlOrSearch("javascript:alert(1)"))
    }

    @Test fun `only web addresses are opened, any other scheme is searched for`() {
        val hostile = listOf(
            "javascript://example.com/%0Aalert(1)", "JavaScript://a.b/", "javascript:location='//a.b'", "file:///sdcard/a.html",
            "FILE://sdcard/a.html", "content://com.example/a.b", "data:text/html,<p>a.b", "data://a.b", "blob:https://a.b/1",
            "intent://a.b#Intent;end", "about:srcdoc", "view-source:https://a.b/", "market://details?id=a.b", "https://a.b/\njavascript:x",
        )
        for (text in hostile) {
            assertEquals(text, "https://duckduckgo.com/?q=" + android.net.Uri.encode(text), toUrlOrSearch(" $text "))
            assertEquals(text, false, isLoadable(text))
        }
        assertEquals("HTTPS://Example.com/", toUrlOrSearch("HTTPS://Example.com/"))
        assertEquals("https://example.com:8080/x", toUrlOrSearch("example.com:8080/x"))
    }

    @Test fun `blank input opens the home page`() = assertEquals("about:blank", toUrlOrSearch("   "))

    @Test fun `long text is split for speech without losing words`() {
        val text = (1..500).joinToString(" ") { "word$it" }
        val parts = Speaker.chunks(text, 100)
        assertEquals(text, parts.joinToString(" "))
        assertEquals(true, parts.all { it.length in 1..100 })
        assertEquals(listOf("aaaa", "aa"), Speaker.chunks("aaaaaa", 4))
        assertEquals(emptyList<String>(), Speaker.chunks("  ", 4))
    }

    @Test fun `our own files are recognised behind a user id`() {
        fun foreign(uri: String) = isForeign(android.net.Uri.parse(uri), "com.arch.browser")
        for (uri in listOf("content://com.android.providers.media.documents/document/1", "content://10@media/external/1")) {
            assertEquals(uri, true, foreign(uri))
        }
        val refused = listOf(
            "content://com.arch.browser.provider/files/a", "content://0@com.arch.browser.provider/files/a",
            "content://1@0@com.arch.browser.provider/files/a", "file:///data/data/com.arch.browser/x",
        )
        for (uri in refused) assertEquals(uri, false, foreign(uri))
    }

    @Test fun `labels drop www`() {
        assertEquals("example.com", displayLabel("https://www.example.com/a"))
        assertEquals("", displayLabel("about:blank"))
    }
}
