package com.arch.browser

import com.arch.browser.engine.UserScript
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class UserScriptTest {

    /** A script with these metadata lines, each without its "// @". */
    private fun script(vararg lines: String) = UserScript.preview(
        "// ==UserScript==\n// @name Test\n" + lines.joinToString("") { "// @$it\n" } + "// ==/UserScript==\nalert(1)\n"
    )

    private fun runs(s: UserScript, vararg urls: String) = urls.forEach { assertTrue(it, s.runsOn(it)) }
    private fun skips(s: UserScript, vararg urls: String) = urls.forEach { assertFalse(it, s.runsOn(it)) }

    // ---- the metadata block ----

    @Test fun `metadata survives CRLF, tabs, repeated and empty keys`() {
        val s = UserScript.preview(
            "// ==UserScript==\r\n//\t@name\t\tMy script \r\n// @version\r\n// @description  Does things\r\n" +
                "// @match https://a.example/*\r\n// @match\thttps://b.example/*\r\n// @exclude https://a.example/x*\r\n" +
                "// @connect api.example\r\n// @connect self\r\n// @require https://cdn.example/a.js\r\n" +
                "// @resource css https://cdn.example/a.css\r\n// @noframes\r\n// ==/UserScript==\r\nalert(1)"
        )
        assertEquals("My script", s.name)
        assertEquals("", s.version)
        assertEquals("Does things", s.description)
        assertEquals(listOf("https://a.example/*", "https://b.example/*"), s.sites)
        assertEquals(listOf("https://a.example/x*"), s.excludes)
        assertEquals(listOf("api.example", "self"), s.connects)
        assertEquals(listOf("https://cdn.example/a.js"), s.requires)
        assertEquals(listOf("css" to "https://cdn.example/a.css"), s.namedResources)
        assertTrue(s.noFrames)
        assertFalse(s.everySite)
    }

    @Test fun `keys outside the block are ignored`() {
        val s = UserScript.preview(
            "// @connect before.example\n// ==UserScript==\n// @name Test\n// @match https://a.example/*\n// ==/UserScript==\n" +
                "// @match https://b.example/*\n// @connect after.example\n"
        )
        assertEquals(listOf("https://a.example/*"), s.sites)
        assertEquals(emptyList<String>(), s.connects)
    }

    @Test fun `a text without a block is no script`() {
        assertFalse(UserScript.isScript("// @name X\nalert(1)"))
        assertFalse(UserScript.isScript("<html>not found</html>"))
        assertNotEquals("X", UserScript.preview("// @name X\nalert(1)").name)
        assertTrue(UserScript.isScript(script().source))
    }

    @Test fun `the download address wins over the update address`() {
        assertEquals("https://a.example/x.user.js", script("updateURL https://a.example/x.meta.js", "downloadURL https://a.example/x.user.js").updateUrl)
        assertEquals("", script().updateUrl)
    }

    // ---- which pages ----

    @Test fun `a match pattern means exactly that host`() {
        val s = script("match https://example.com/*")
        runs(s, "https://example.com/", "https://example.com/a?b=c")
        skips(
            s, "http://example.com/", "https://www.example.com/", "https://evil-example.com/", "https://example.com.evil.com/",
            "https://exampleXcom/", "https://evil.com/https://example.com/", "https://example.com:80@evil.com/", "https://example.com@evil.com/",
        )
    }

    @Test fun `a subdomain wildcard includes the bare domain and nothing else`() {
        val s = script("match *://*.example.com/*")
        runs(s, "https://example.com/", "http://example.com/", "https://www.example.com/", "https://a.b.example.com/x")
        skips(
            s, "https://evil-example.com/", "https://example.com.evil.com/", "https://evil.com/?x.example.com/",
            "https://evil.com/x.example.com/", "https://evil.com#x.example.com/", "https://example.com:80@evil.com/", "ftp://example.com/",
        )
    }

    @Test fun `paths are globs`() {
        val s = script("match https://example.com/a/*/c")
        runs(s, "https://example.com/a/b/c", "https://example.com/a/b/b/c")
        skips(s, "https://example.com/a/b/d", "https://example.com/b/a/b/c", "https://example.com/a/b/c/d")
    }

    @Test fun `every site`() {
        listOf(script("match <all_urls>"), script("match *://*/*"), script()).forEach {
            assertTrue(it.everySite)
            runs(it, "https://example.com/", "http://other.example/a")
        }
    }

    @Test fun `include takes globs and regular expressions`() {
        runs(script("include https://example.com/*"), "https://example.com/a")
        skips(script("include https://example.com/*"), "https://other.example/a")
        val regex = script("include /^https:\\/\\/(www\\.)?example\\.com\\/\\d+$/")
        runs(regex, "https://example.com/12", "https://www.example.com/3")
        skips(regex, "https://example.com/a")
    }

    @Test fun `a broken regular expression matches nothing and does not throw`() {
        skips(script("include /(unclosed/"), "https://example.com/")
        runs(script("match https://example.com/*", "include /(unclosed/"), "https://example.com/")
    }

    @Test fun `excludes win`() {
        listOf("exclude https://example.com/private*", "exclude-match https://example.com/private*").forEach {
            val s = script("match https://example.com/*", it)
            runs(s, "https://example.com/public")
            skips(s, "https://example.com/private/a")
        }
    }

    // ---- which servers ----

    @Test fun `connect covers the host and its subdomains`() {
        val s = script("match https://page.example/*", "connect API.example.com")
        assertTrue(s.mayConnect("api.example.com", "page.example"))
        assertTrue(s.mayConnect("v2.api.example.com", "page.example"))
        assertFalse(s.mayConnect("example.com", "page.example"))
        assertFalse(s.mayConnect("evilapi.example.com", "page.example"))
        assertFalse(s.mayConnect("api.example.com.evil.com", "page.example"))
    }

    @Test fun `the page's own server is always allowed`() {
        assertTrue(script().mayConnect("page.example", "page.example"))
        assertTrue(script("connect self").mayConnect("page.example", "page.example"))
        assertFalse(script("connect self").mayConnect("other.example", "page.example"))
        assertFalse(script().mayConnect("other.example", "page.example"))
    }

    @Test fun `a star does not open the home network`() {
        val star = script("connect *")
        assertTrue(star.mayConnect("any.example", "page.example"))
        val local = listOf("localhost", "192.168.1.1", "10.0.0.1", "nas.local")
        local.forEach { assertFalse(it, star.mayConnect(it, "page.example")) }
        local.forEach { assertTrue(it, script("connect *", "connect $it").mayConnect(it, "page.example")) }
    }

    // ---- which origins may use the bridge ----

    @Test fun `only origins the script can run on`() {
        val s = script("match https://example.com/app/*")
        assertTrue(s.mayRunAt("https://example.com"))
        assertTrue(s.mayRunAt("https://example.com:8443"))
        listOf("http://example.com", "https://other.example", "https://example.com.evil.com", "null", "").forEach { assertFalse(it, s.mayRunAt(it)) }
        assertFalse(script().mayRunAt("null"))
        assertFalse(script().mayRunAt(""))
    }

    @Test fun `an origin a regular expression can't rule out is allowed`() =
        assertTrue(script("include /example\\.com\\/\\d+/").mayRunAt("https://example.com"))

    @Test fun `only an exclude of the whole origin rules it out`() {
        assertFalse(script("match *://*/*", "exclude https://example.com/*").mayRunAt("https://example.com"))
        assertTrue(script("match *://*/*", "exclude https://example.com/private*").mayRunAt("https://example.com"))
        assertTrue(script("match *://*/*", "exclude https://example.com/*").mayRunAt("https://other.example"))
    }

    // ---- addresses and dialog text ----

    @Test fun `script addresses`() {
        listOf(
            "https://a.example/x.user.js", "http://a.example/x.user.js", "https://a.example/x.user.js?v=1", "https://a.example/x.user.js#top",
            "HTTPS://A.EXAMPLE/X.USER.JS",
        ).forEach { assertTrue(it, UserScript.isScriptUrl(it)) }
        listOf(
            "https://a.example/x.js", "https://a.example/?f=x.user.js", "https://a.example/x.user.js/about", "javascript:x.user.js",
            "file:///sdcard/x.user.js", "content://a.example/x.user.js", "",
        ).forEach { assertFalse(it, UserScript.isScriptUrl(it)) }
    }

    @Test fun `a script can't fake text of the install dialog`() {
        assertEquals("a b c d", ScriptsActivity.plain(" a\nb\u202Ec\u2028\u200B  d\u0000"))
        val long = ScriptsActivity.plain("www.good.example." + "a".repeat(500) + ".evil.example")
        assertTrue(long.length <= 200 && "…" in long && long.endsWith(".evil.example"))
    }
}
