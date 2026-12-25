package com.arch.browser

import com.arch.browser.data.BookmarkHtml
import com.arch.browser.data.PageRecord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BookmarkHtmlTest {

    private fun page(url: String, title: String = "", time: Long = 0, folder: String = "") =
        PageRecord(0, url, title, time, folder)

    private fun urls(html: String) = BookmarkHtml.read(html).map { it.url }
    private fun title(html: String) = BookmarkHtml.read("<a href=http://x.example>$html</a>").single().title
    private fun folder(html: String) =
        BookmarkHtml.read("<DL><DT><H3>$html</H3><DL><a href=http://x.example>x</a></DL></DL>").single().folder

    @Test fun `round trip keeps folders, special characters and other scripts`() {
        val pages = listOf(
            page("https://root.example/?a=1&b='2'&lt;=3", "Root <b>\"it's\"</b> &amp; &lt;", 1_700_000_000_000),
            page("https://deep.example/", "বাংলা 日本語 😀", 1_600_000_000_000, "A/B & <C>/D"),
            page("https://a.example/", "In A", 1_000, "A"),
            page("https://a2.example/", "Beside A", 2_000, "A 2/B & <C>"),
            page("https://news.example/", "", 0, "খবর"),
        )
        assertEquals(pages.toSet(), BookmarkHtml.read(BookmarkHtml.write(pages.map { it.copy(id = 7) })).toSet())
        assertTrue(BookmarkHtml.read(BookmarkHtml.write(emptyList())).isEmpty())
    }

    @Test fun `writes parents that hold no bookmark, each folder once`() {
        val html = BookmarkHtml.write(
            listOf(page("https://1.example/", "1", 5_999, "A/B"), page("https://2.example/", "2", 0, "A/C"))
        )
        assertTrue(html.startsWith("<!DOCTYPE NETSCAPE-Bookmark-file-1>"))
        assertTrue(html.contains("charset=UTF-8"))
        assertTrue(html.contains("<DT><A HREF=\"https://1.example/\" ADD_DATE=\"5\">1</A>"))
        assertEquals(listOf("A", "B", "C"), Regex("<H3>(.*?)</H3>").findAll(html).map { it.groupValues[1] }.toList())
        assertEquals(html.split("<DL>").size, html.split("</DL>").size)
    }

    @Test fun `reads a Chrome export`() {
        val html = """
            <!DOCTYPE NETSCAPE-Bookmark-file-1>
            <!-- This is an automatically generated file.
                 It will be read and overwritten.
                 DO NOT EDIT! -->
            <META HTTP-EQUIV="Content-Type" CONTENT="text/html; charset=UTF-8">
            <TITLE>Bookmarks</TITLE>
            <H1>Bookmarks</H1>
            <DL><p>
                <DT><H3 ADD_DATE="1600000000" LAST_MODIFIED="1700000000" PERSONAL_TOOLBAR_FOLDER="true">Bookmarks bar</H3>
                <DL><p>
                    <DT><A HREF="https://a.example/?x=1&amp;y=2" ADD_DATE="1600000001" ICON="data:image/png;base64,iVBORw0KGgo=">A &amp; B</A>
                    <DT><H3 ADD_DATE="1600000002">News</H3>
                    <DL><p>
                        <DT><A HREF="https://news.example/" ADD_DATE="1600000003">News &#39;today&#39;</A>
                    </DL><p>
                    <DT><A HREF="javascript:alert('<a href=http://no.example>')" ADD_DATE="1">Bookmarklet</A>
                    <DT><A HREF="https://after.example/" ADD_DATE="1600000004">After</A>
                </DL><p>
                <DT><A HREF="https://other.example/">Other</A>
            </DL><p>
        """
        assertEquals(
            listOf(
                page("https://a.example/?x=1&y=2", "A & B", 1_600_000_001_000, "Bookmarks bar"),
                page("https://news.example/", "News 'today'", 1_600_000_003_000, "Bookmarks bar/News"),
                page("https://after.example/", "After", 1_600_000_004_000, "Bookmarks bar"),
                page("https://other.example/", "Other"),
            ),
            BookmarkHtml.read(html),
        )
    }

    @Test fun `tolerates loose markup`() {
        val html = """<dl><dt><h3>One<dl><dt><a add_date = 5 class='x>y' href = 'http://1.example/'>I <3 <b>bold</b>
            <dt><a href=http://2.example/a/b target=_blank>Two<dd>a note</dl><a HREF="http://3.example/">Three"""
        assertEquals(
            listOf(
                page("http://1.example/", "I <3 bold", 5_000, "One"),
                page("http://2.example/a/b", "Two", 0, "One"),
                page("http://3.example/", "Three"),
            ),
            BookmarkHtml.read(html),
        )
        assertEquals("no folder without its own list", "", BookmarkHtml.read("<h3>F</h3><a href=http://x.example>x</a><dl></dl>").single().folder)
    }

    @Test fun `decodes entities once and survives bad ones`() {
        assertEquals("&lt; <>\"' é 😀", title("&amp;lt; &lt;&gt;&quot;&apos; &#233; &#x1F600;"))
        assertEquals("a\u00A0b", title("a&nbsp;b"))
        assertEquals("\uFFFD\uFFFD\uFFFD\uFFFD", title("&#0;&#xD800;&#x110000;&#-5;"))
        assertEquals("&#99999999999; &#; &#x; &#xZZ; &bogus; & &amp", title("&#99999999999; &#; &#x; &#xZZ; &bogus; & &amp"))
    }

    @Test fun `keeps web addresses only`() {
        val bad = listOf(
            "javascript:alert(1)", "JaVaScRiPt:alert(1)", "&#106;avascript:alert(1)", "&#x6A;avascript&#58;alert(1)",
            "java&#9;script:alert(1)", "java\nscript:alert(1)", " \u0001javascript:alert(1)", "&nbsp;javascript:x//http://a.example",
            "&amp;#106;avascript:alert(1)", "data:text/html,http://a.example", "file:///sdcard/x", "content://x/y",
            "intent://x#Intent;end", "place:sort=8", "about:blank", "view-source:http://a.example", "//a.example", "",
            "http://", "https:///path", "http://?q", "http://:80/", "http://user@/", "http:a.example", "http://a b/",
        )
        for (url in bad) assertEquals(url, emptyList<String>(), urls("<a href=\"$url\">x</a>"))
        assertEquals(listOf("HTTPS://A.example/b"), urls("<a href=\" &#10;HTTPS://A.exam\nple/b&#0032; \">x</a>"))
        assertEquals(listOf("http://[::1]:8080/", "http://u:p@h/"), urls("<a href='http://[::1]:8080/'>x</a><a href=http://u:p@h/>x</a>"))
        assertTrue("no href", urls("<a name=x>x</a>").isEmpty())
    }

    @Test fun `cleans folder names and titles`() {
        assertEquals("a-b", folder(" a/b\n"))
        assertEquals("a  b", folder("a&#13;&#10;b"))
        assertEquals("a-b", folder("a&#47;b"))
        assertEquals("", folder(" &#9; "))
        assertEquals("one line", title(" one\nline "))
        assertEquals("&lt;script&gt; is only text", "<script>x</script>", title("&lt;script&gt;x&lt;/script&gt;"))
        val nested = "<DL><H3>A</H3><DL><H3> </H3><DL><a href=http://1.example>1</a></DL>" +
            "<a href=http://2.example>2</a></DL><a href=http://3.example>3</a></DL>"
        assertEquals(listOf("A", "A", ""), BookmarkHtml.read(nested).map { it.folder })
    }

    @Test fun `bad dates become zero`() {
        fun time(date: String) = BookmarkHtml.read("<a href=http://x.example add_date=\"$date\">x</a>").single().time
        assertEquals(12_000, time(" 12 "))
        for (date in listOf("", "soon", "-1", "1.5", "9223372036854775807", "99999999999999999999")) assertEquals(date, 0, time(date))
    }

    @Test fun `applies the limits`() {
        assertEquals(200, title("x".repeat(500)).length)
        assertEquals("no half emoji", "x".repeat(199), title("x".repeat(199) + "😀"))
        assertEquals(200, folder("x".repeat(500)).length)
        val base = "http://x.example/"
        assertEquals(1, urls("<a href=$base${"y".repeat(8_000 - base.length)}>x</a>").size)
        assertEquals(0, urls("<a href=$base${"y".repeat(8_001 - base.length)}>x</a>").size)

        val many = BookmarkHtml.read((1..50_050).joinToString("") { "<a href=http://$it.example>$it</a>" })
        assertEquals(50_000, many.size)
        assertEquals("50000", many.last().title)

        val same = BookmarkHtml.read("<a href=http://x.example>first</a><a href=http://x.example>second</a>")
        assertEquals("first", same.single().title)
    }

    @Test(timeout = 10_000) fun `deep nesting is flattened and does not break the way out`() {
        val n = 5_000
        val html = "</DL>".repeat(n) + "<H3>f</H3><DL>".repeat(n) + "<a href=http://deep.example>d</a>" +
            "</DL>".repeat(n) + "<a href=http://root.example>r</a>" + "</DL>".repeat(n) + "<a href=http://end.example>e</a>"
        assertEquals(listOf(List(20) { "f" }.joinToString("/"), "", ""), BookmarkHtml.read(html).map { it.folder })
    }

    @Test fun `an unclosed quote or tag costs little`() {
        assertEquals(listOf("http://a.example/"), urls("<a href=\"http://a.example/"))
        assertEquals(listOf("http://a.example/"), urls("<a href='http://a.example/>x</a>"))
        assertEquals(
            listOf("http://c.example/"),
            urls("<a href=\"http://a.example>a</a><a href=\"http://b.example\">b</a><a href=\"http://c.example/\">c</a>"),
        )
        for (html in listOf("<", "</", "<a", "<a ", "<a href", "<a href=", "<a href=\"", "<!", "<!--", "</>", "<a ==>", "&", "")) {
            assertTrue(html, urls(html).isEmpty())
        }
    }

    // Anything quadratic takes minutes on inputs of this size.
    @Test(timeout = 30_000) fun `stays linear on hostile input`() {
        val parts = listOf(
            "<", "</", "<!", "<a ", "<a href=", "<a href=\"", "<a href='", "<a x=\"'", "<h3>", "<h3>x", "<dl>", "&", "&#", "&#x1", "=", "'", "\"",
            "<a href=http://x.example>", "<a href=http://x.example>&",
        )
        for (part in parts) {
            BookmarkHtml.read(part.repeat(2_000_000 / part.length))
            BookmarkHtml.read("<a href=http://x.example>" + part.repeat(2_000_000 / part.length))
        }
        assertEquals(1, urls("<a icon=\"${"A".repeat(5_000_000)}\" href=http://x.example>x</a>").size)
    }
}
