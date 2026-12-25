package com.arch.browser

import android.net.Uri
import com.arch.browser.engine.FilterRules
import com.arch.browser.engine.Filters
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

@RunWith(RobolectricTestRunner::class)
class FilterRulesTest {

    private fun rules(own: String = "", list: String = "") = FilterRules.parse(own.lineSequence(), list.lineSequence())
    private fun FilterRules.on(url: String, sameSite: Boolean = false) = check(Uri.parse(url), sameSite)

    @Test fun `hosts file and host rules`() {
        val r = rules(list = "# hosts\n127.0.0.1 localhost\n0.0.0.0 ads.example two.example # note\n||track.example^\nplain.example")
        for (h in listOf("ads.example", "two.example", "sub.track.example", "TRACK.example.", "plain.example")) assertEquals(h, true, r.on("https://$h/x"))
        for (h in listOf("localhost", "nottrack.example", "example")) assertNull(h, r.on("https://$h/x"))
    }

    @Test fun `options that are not understood skip the rule`() {
        val r = rules(list = "||a.example^\$third-party\n||b.example^\$script\n||c.example^\$domain=x.com|y.com\n||d.example/path")
        assertEquals(true, r.on("https://a.example/"))
        for (h in listOf("b", "c", "d")) assertNull(h, r.on("https://$h.example/path"))
    }

    @Test fun `own rules win over subscribed ones`() {
        val r = rules(
            own = "||mine.example^\n@@||good.example^\n||third.example^\$third-party",
            list = "@@||mine.example^\n||good.example^\n||listed.example^\n@@||ok.listed.example^",
        )
        assertEquals(true, r.on("https://mine.example/"))
        assertEquals(false, r.on("https://good.example/"))
        assertEquals(true, r.on("https://listed.example/"))
        assertEquals(false, r.on("https://ok.listed.example/"))
        // On the site itself
        assertEquals(true, r.on("https://mine.example/", sameSite = true))
        assertNull(r.on("https://listed.example/", sameSite = true))
        assertNull(r.on("https://third.example/", sameSite = true))
        assertEquals(true, r.on("https://third.example/"))
    }

    @Test fun `own address patterns`() {
        val r = rules(own = "||site.example/ads/***banner\n|https://exact.example/a|\n@@/ads/good-banner\n**")
        assertEquals(true, r.on("https://www.site.example/ads/big/banner.png", sameSite = true))
        assertNull(r.on("https://other.example/?u=site.example/ads/banner"))
        assertEquals(false, r.on("https://site.example/ads/good-banner"))
        assertEquals(true, r.on("https://exact.example/a"))
        assertNull(r.on("https://exact.example/ab"))
    }

    @Test fun `hiding with exceptions`() {
        val r = rules(
            own = "shop.example##.promo\n##.everywhere",
            list = "news.example,shop.example##.ad\nsub.news.example#@#.ad\nshop.example#@#.promo\n##.generic\nnews.example#?#.x:has-text(a)",
        )
        assertEquals(".ad{display:none!important}\n.everywhere{display:none!important}", r.css("www.news.example"))
        assertEquals(".everywhere{display:none!important}", r.css("sub.news.example"))
        assertTrue(".promo{" in r.css("shop.example"))
        assertNull(r.on("https://news.example/"))
    }

    @Test fun `a broken selector can't swallow the rules after it`() {
        for (s in listOf(".a", "a[href^=\"x)\"]", "div:not(.b) > p", ".a\\:b")) assertTrue(s, FilterRules.isSafe(s))
        for (s in listOf("", "a[x", "a)", "a(]", "a[x=\"]", "a{b", "a}b", "a/*", "a\\", "@media x", "a\nb")) assertFalse(s, FilterRules.isSafe(s))
    }

    @Test fun `garbage is harmless`() {
        val junk = "@@\n||\n^\n$\n#\n##\n#@#\n,,,##.a\n||^\n0.0.0.0\n@@$\n*\n|\n[Adblock\n\u0000\uFFFD\n" + "x".repeat(5000)
        val r = rules(own = junk, list = junk)
        assertNull(r.on("https://example.com/"))
        assertNull(r.on("data:text/plain,x"))
        assertEquals("", r.css("example.com"))
    }

    @Test fun `web pages and binaries are not lists`() {
        fun isList(text: String) = File.createTempFile("list", null).run { writeText(text); Filters.isList(this).also { delete() } }
        assertTrue(isList("[Adblock Plus 2.0]\n! Title\n||a.example^\n"))
        assertFalse(isList("\n<!DOCTYPE html>\nplain.example"))
        assertFalse(isList("\u0000\u0001\nplain.example"))
        assertFalse(isList("Not found"))
        assertFalse(isList(""))
    }
}
