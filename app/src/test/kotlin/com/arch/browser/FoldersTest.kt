package com.arch.browser

import com.arch.browser.data.Folders
import com.arch.browser.data.PageRecord
import org.junit.Assert.assertEquals
import org.junit.Test

class FoldersTest {

    private fun page(id: Long, folder: String) = PageRecord(id, "https://$id.example/", "", 0, folder)
    private val pages = listOf(page(1, ""), page(2, "News/Tech"), page(3, "News/Tech"), page(4, "a"), page(5, "Newsletter"))

    @Test fun `counts include folders that only hold folders`() = assertEquals(
        listOf("a" to 1, "News" to 2, "News/Tech" to 2, "Newsletter" to 1),
        Folders.counts(pages).toList(),
    )

    @Test fun `moves a folder with everything in it and nothing else`() {
        fun moved(from: String, to: String) = Folders.move(pages, from, to).map { it.id to it.folder }
        assertEquals(listOf(2L to "Old/News/Tech", 3L to "Old/News/Tech"), moved("News", "Old/News"))
        assertEquals("removing a folder", listOf(2L to "Tech", 3L to "Tech"), moved("News", ""))
        assertEquals(listOf(4L to ""), moved("a", ""))
    }

    @Test fun `cleans typed paths`() {
        assertEquals("A/B c", Folders.clean(" /A// B c / "))
        assertEquals("", Folders.clean(" / "))
        assertEquals("A", Folders.parent("A/B"))
        assertEquals("", Folders.parent("A"))
        assertEquals("B", Folders.name("A/B"))
    }
}
