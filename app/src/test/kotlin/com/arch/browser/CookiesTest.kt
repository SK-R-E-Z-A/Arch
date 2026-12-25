package com.arch.browser

import com.arch.browser.util.Cookie
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CookiesTest {

    private val page = "https://www.example.com/a/b?q=1"

    @Test fun `a domain cookie is deleted with its domain, path and flags`() {
        val c = Cookie.parse("id=a=b; domain=.example.com; path=/a; expires=Wed, 01 Jan 2031 00:00:00 GMT; secure; httponly; partitioned; samesite=none")
        assertEquals(Cookie("id", "a=b", ".example.com", "/a", partitioned = true), c)
        assertEquals(listOf("id=x; Max-Age=0; Path=/a; Domain=.example.com; Secure; Partitioned"), c.deletion(page))
    }

    @Test fun `a cookie of one host is deleted without a domain`() {
        val c = Cookie.parse("__Host-s=1; domain=www.example.com; path=/; secure")
        assertEquals(listOf("__Host-s=x; Max-Age=0; Path=/; Secure"), c.deletion(page))
        assertEquals(listOf("__Host-s=x; Max-Age=0; Path=/"), c.deletion("http://www.example.com/"))
    }

    @Test fun `a cookie without a name`() {
        val c = Cookie.parse("token; domain=www.example.com; path=/")
        assertEquals("" to "token", c.name to c.value)
        assertEquals(listOf("=x; Max-Age=0; Path=/; Secure"), c.deletion(page))
    }

    @Test fun `without details every domain and path is tried`() {
        val (a, b) = Cookie.parseHeader("a=1; b=x=y")
        assertEquals("x=y", b.value)
        val lines = a.deletion(page)
        assertTrue("a=x; Max-Age=0; Path=/; Secure" in lines)
        assertTrue("a=x; Max-Age=0; Path=/a; Domain=example.com; Secure" in lines)
        assertTrue("a=x; Max-Age=0; Path=/a/b; Domain=www.example.com; Secure" in lines)
        assertTrue(lines.none { it.contains("Domain=com;") })
        assertTrue(Cookie.parseHeader("").isEmpty())
    }
}
