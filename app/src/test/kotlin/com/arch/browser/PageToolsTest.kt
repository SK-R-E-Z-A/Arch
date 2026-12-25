package com.arch.browser

import com.arch.browser.engine.FilterRules
import com.arch.browser.engine.HidingRule
import com.arch.browser.engine.Media
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class PageToolsTest {

    @Test fun `picked selectors become rules that hide`() {
        for (s in listOf("#ad-top", "div.banner.big", "body > div:nth-of-type(3) > img", "div.sm\\:flex", "#\\31 st", "p.réclame")) {
            val rule = HidingRule.of("www.News.example", s)
            assertEquals("news.example##$s", rule)
            val rules = FilterRules.parse(sequenceOf(rule!!), emptySequence())
            assertEquals("$s{display:none!important}", rules.css("m.news.example"))
        }
    }

    @Test fun `selectors a page could use against us are refused`() {
        for (s in listOf(
            "", " ", "a{}", "a}body{", "\\{", "a\n||bank.example^", "a\r@@||ads.example^", "a\u2028b", "a/*", "a[href", "a\"", "a'",
            "a,b", "*", "p:has-text(x)", ":nth-of-type(", "a\\", "a\\\n", "body", "html > body", "body.home", "x".repeat(501),
        )) assertNull(s, HidingRule.of("news.example", s))
        assertNull(HidingRule.of(null, "p"))
        assertNull(HidingRule.of("a,b.example", "p"))
        assertNull(HidingRule.of("[::1]", "p"))
    }

    @Test fun `media is told by the extension of the path`() {
        assertEquals("video/mp4", Media.mimeOf("https://a.example/v/Film.MP4?sig=1.js#t"))
        assertNull(Media.mimeOf("https://a.example/mp4"))
        assertNull(Media.mimeOf("https://a.example/app.js?file=x.mp4"))
        assertNull(Media.mimeOf("https://a.example/"))
    }

    @Test fun `players first, no doubles, web addresses only`() {
        val found = Media.find(
            listOf("https://a.example/1.mp4", "https://a.example/x.css", "https://a.example/live.m3u8", "ftp://a.example/2.mp3"),
            listOf("https://a.example/play?id=7", "https://a.example/1.mp4", "blob:https://a.example/9"),
        )
        assertEquals(listOf("https://a.example/play?id=7", "https://a.example/1.mp4", "https://a.example/live.m3u8"), found.map { it.url })
        assertEquals(listOf(false, false, true), found.map { it.isStream })
        assertEquals("live.m3u8", found[2].name)
    }

    @Test fun `long source lines are cut and nothing is lost`() {
        assertEquals(emptyList<String>(), SourceActivity.lines(""))
        assertEquals(listOf("a", "", "b"), SourceActivity.lines("a\r\n\nb"))
        val long = "x".repeat(2500)
        val lines = SourceActivity.lines(long)
        assertEquals(listOf(1000, 1000, 500), lines.map { it.length })
        assertEquals(long, lines.joinToString(""))
    }

    @Test fun `picture in picture stays within Android's limits`() {
        assertEquals(1920 to 1080, PageExtras.pipRatio(1920, 1080))
        assertEquals(16 to 9, PageExtras.pipRatio(0, 0))
        assertEquals(239 to 100, PageExtras.pipRatio(3000, 1000))
        assertEquals(100 to 239, PageExtras.pipRatio(100, 1000))
        assertTrue(PageExtras.pipRatio(1080, 1920) == 1080 to 1920)
    }
}
