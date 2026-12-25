package com.arch.browser

import android.database.sqlite.SQLiteException
import com.arch.browser.data.ArchDatabase
import com.arch.browser.data.Logins
import com.arch.browser.data.PlainLogin
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class LoginsTest {

    private val db = ArchDatabase(RuntimeEnvironment.getApplication())

    // Robolectric has no AndroidKeyStore, so a fake cipher stands in.
    private val logins = Logins(
        db,
        encrypt = { check(it != "fail"); "enc:" + it.reversed() },
        decrypt = { if (it.startsWith("enc:")) it.drop(4).reversed() else null },
    )

    @After fun tearDown() = db.close()

    private fun shape() = logins.all().map { Triple(it.host, it.username, logins.password(it)) }

    @Test fun `host equals location host of an https page`() {
        val cases = mapOf(
            "https://example.com" to "example.com",
            "HTTPS://Example.COM/Path?q=a b|{}%zz#x@y" to "example.com",
            "https://example.com:443/" to "example.com",
            "https://example.com:/" to "example.com",
            "https://example.com:8443/" to "example.com:8443",
            "https://login.example.com/" to "login.example.com",
            "https://www.example.com/" to "www.example.com",
            "https://example.com./" to "example.com.",
            "https://good.com@evil.com/" to "evil.com",
            "https://good.com:pw@x@evil.com:444/" to "evil.com:444",
            "https://evil.com\\@good.com" to "evil.com",
            "https://evil.com?@good.com" to "evil.com",
            "https://evil.com#@good.com" to "evil.com",
            "https://B\u00FCcher.example/" to "xn--bcher-kva.example",
            "https://192.168.0.1:8443/" to "192.168.0.1:8443",
            "https://[::1]/" to "[::1]",
            "https://[2001:DB8:0:0:1:0:0:1]:8443/" to "[2001:db8::1:0:0:1]:8443",
            "https://[0:0:0:0:0:0:0:0]/" to "[::]",
        )
        for ((url, host) in cases) assertEquals(url, host, Logins.host(url))
    }

    @Test fun `host refuses everything else`() {
        val bad = listOf(
            "", "example.com", "http://example.com/", "android://hash@com.app/", "javascript:alert(1)",
            " https://example.com/", "https:/example.com", "https://", "https:///example.com", "https://user@/",
            "https://:443/", "https://exa mple.com/", "https://exa%6dple.com/", "https://exam\tple.com/",
            "https://example.com\u0000/", "https://example.com:x/", "https://example.com:+80/",
            "https://example.com:65536/", "https://example.com:99999999999/", "https://a:1:2/",
            "https://fa\u00DF.example/", "https://a\u2100b.example/", "https://127.1/", "https://0x7f.0.0.1/",
            "https://1.2.3.256/", "https://[::1/", "https://::1/", "https://[1:2]/", "https://[1::2::3]/", "https://[:::]/",
            "https://[g::1]/", "https://[::1]x/",
        )
        for (url in bad) assertNull(url, Logins.host(url))
    }

    @Test fun `save inserts, replaces and finds by exact host and username`() {
        logins.save(PlainLogin("b.example", "zoe", "1"))
        logins.save(PlainLogin("b.example", "Amy", "2"))
        logins.save(PlainLogin("a.example", "", "3"))
        logins.save(PlainLogin("b.example", "zoe", "4"))
        assertEquals(
            listOf(Triple("a.example", "", "3"), Triple("b.example", "Amy", "2"), Triple("b.example", "zoe", "4")),
            shape(),
        )
        assertFalse("stored encrypted", logins.find("a.example", "")!!.secret == "3")
        assertEquals(listOf("Amy", "zoe"), logins.forHost("b.example").map { it.username })
        assertTrue(logins.forHost("www.b.example").isEmpty())
        assertTrue("quotes are safe", logins.forHost("' OR 1=1 --").isEmpty())
        assertNull(logins.find("b.example", "ZOE"))

        logins.delete(logins.find("b.example", "zoe")!!.id)
        assertNull(logins.find("b.example", "zoe"))
    }

    @Test fun `an edit keeps its row, replaces a colliding one and survives a deleted one`() {
        logins.save(PlainLogin("a.example", "one", "1"))
        logins.save(PlainLogin("a.example", "two", "2"))
        val id = logins.find("a.example", "one")!!.id

        logins.save(PlainLogin("a.example", "three", "3"), id)
        assertEquals(id, logins.find("a.example", "three")!!.id)
        assertEquals(2, logins.all().size)

        logins.save(PlainLogin("a.example", "two", "4"), id)
        assertEquals(listOf(Triple("a.example", "two", "4")), shape())
        assertEquals(id, logins.all().single().id)

        logins.delete(id)
        logins.save(PlainLogin("a.example", "two", "5"), id)
        assertEquals(listOf(Triple("a.example", "two", "5")), shape())
    }

    @Test fun `saveAll is all or nothing`() {
        logins.save(PlainLogin("a.example", "me", "old"))
        val before = shape()
        assertThrows(IllegalStateException::class.java) {
            logins.saveAll(listOf(PlainLogin("a.example", "me", "new"), PlainLogin("b.example", "me", "fail")))
        }
        assertEquals(before, shape())

        db.writableDatabase.execSQL(
            "CREATE TRIGGER refuse BEFORE INSERT ON logins WHEN NEW.username='bad' BEGIN SELECT RAISE(ABORT,'no'); END"
        )
        assertThrows(SQLiteException::class.java) {
            logins.saveAll(listOf(PlainLogin("a.example", "me", "new"), PlainLogin("b.example", "bad", "x")))
        }
        assertEquals(before, shape())

        logins.saveAll(listOf(PlainLogin("a.example", "me", "new"), PlainLogin("b.example", "me", "x")))
        assertEquals(listOf(Triple("a.example", "me", "new"), Triple("b.example", "me", "x")), shape())
    }

    @Test fun `a secret from another phone gives null and passwords stay out of toString`() {
        Logins(db, encrypt = { "other:$it" }, decrypt = { null }).save(PlainLogin("a.example", "me", "1"))
        assertNull(logins.password(logins.all().single()))
        assertFalse(PlainLogin("a.example", "me", "hunter2").toString().contains("hunter2"))
    }
}
