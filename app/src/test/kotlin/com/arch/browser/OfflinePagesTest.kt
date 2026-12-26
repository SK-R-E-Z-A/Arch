package com.arch.browser

import com.arch.browser.data.OfflinePages
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class OfflinePagesTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun listsFinishedArchivesNewestFirstAndDeletesBothFiles() {
        val pages = OfflinePages(folder.root)
        val old = pages.newFile(1000).apply { writeText("a") }
        val new = pages.newFile(2000).apply { writeText("b") }
        pages.newFile(3000).writeText("half written") // never kept
        pages.keep(old, "https://a.test/", "Old\npage")
        pages.keep(new, "https://b.test/", "")
        assertEquals(listOf("https://b.test/", "https://a.test/"), pages.list().map { it.url })
        assertEquals("Old page", pages.find(old.name)!!.title)
        assertNull(pages.find("../" + old.name))
        pages.delete(pages.find(old.name)!!)
        assertEquals(listOf("2000.mht", "2000.txt", "3000.mht"), folder.root.list()!!.sorted())
    }
}
