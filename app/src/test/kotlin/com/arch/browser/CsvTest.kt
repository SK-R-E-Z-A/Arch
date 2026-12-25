package com.arch.browser

import com.arch.browser.data.Csv
import com.arch.browser.data.PlainLogin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class CsvTest {

    private fun List<PlainLogin>.plain() = map { Triple(it.host, it.username, it.password) }

    @Test fun `round trip keeps every character`() {
        val values = listOf(
            "a,b", "say \"hi\"", "\"", "line\nbreak\r\nand\rmore", "=1+1", "-x", "+1", "@a", "  spaces  ",
            "\u00FC\u5BC6\uD83D\uDD11", "\uFEFFbom",
        )
        val logins = values.map { PlainLogin("a.example", it, it) } +
            PlainLogin("b.example:8443", "", "no user") + PlainLogin("[::1]", "me", "six")
        val back = Csv.read(Csv.write(logins))
        assertEquals(logins.plain(), back.logins.plain())
        assertEquals(0, back.skipped)
    }

    @Test fun `writes the Chrome format`() {
        assertEquals(
            "name,url,username,password\r\n\"a.example\",\"https://a.example/\",\"me\",\"=1\"\"\"\r\n",
            Csv.write(listOf(PlainLogin("a.example", "me", "=1\""))),
        )
    }

    @Test fun `reads any column order, line end, blank lines and a BOM`() {
        val text = "\uFEFFPassword,note,URL,UserName\n\np1,x,https://a.example/login?q=a b|c,u1\r\n\r\n" +
            "p2,,https://b.example,u2\r\"p3\",\"n\",\"https://c.example\",u3"
        val result = Csv.read(text)
        assertEquals(
            listOf(Triple("a.example", "u1", "p1"), Triple("b.example", "u2", "p2"), Triple("c.example", "u3", "p3")),
            result.logins.plain(),
        )
        assertEquals(0, result.skipped)
    }

    @Test fun `later rows win and unusable rows are counted`() {
        val long = "x".repeat(10_001)
        val result = Csv.read(
            listOf(
                "url,username,password",
                "https://a.example/,me,old",
                "https://A.example/other,me,new",
                "https://a.example/,Me,other user",
                "http://a.example/,me,p",
                "android://hash@com.app/,me,p",
                "not a url,me,p",
                "https://a.example/,me,",
                "https://a.example/,me",
                "https://a.example/,me,$long",
            ).joinToString("\n"),
        )
        assertEquals(
            listOf(Triple("a.example", "me", "new"), Triple("a.example", "Me", "other user")),
            result.logins.plain(),
        )
        assertEquals(6, result.skipped)
    }

    @Test fun `refuses broken files without quoting them`() {
        val row = "https://a.example/,me,p\n"
        val bad = listOf(
            "",
            "url,username\nhttps://a.example/,hunter2",
            "url,username,password\nhttps://a.example/,me,\"hunter2",
            "url,username,password\n" + row.repeat(20_001),
        )
        for (text in bad) {
            val error = assertThrows(IllegalArgumentException::class.java) { Csv.read(text) }
            assertFalse(error.message!!.contains("hunter2") || error.message!!.contains("a.example"))
        }
        assertEquals(1, Csv.read("url,username,password\n" + row.repeat(20_000)).logins.size)
    }

    @Test fun `header alone is an empty import`() = assertTrue(Csv.read(Csv.write(emptyList())).logins.isEmpty())
}
