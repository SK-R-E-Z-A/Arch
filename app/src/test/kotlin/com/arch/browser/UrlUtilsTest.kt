package com.arch.browser

import com.arch.browser.util.UrlUtils.displayLabel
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

    @Test fun `blank input opens the home page`() = assertEquals("about:blank", toUrlOrSearch("   "))

    @Test fun `labels drop www`() {
        assertEquals("example.com", displayLabel("https://www.example.com/a"))
        assertEquals("", displayLabel("about:blank"))
    }
}
