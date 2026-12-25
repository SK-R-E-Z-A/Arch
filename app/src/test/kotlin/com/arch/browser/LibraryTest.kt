package com.arch.browser

import com.arch.browser.data.ArchDatabase
import com.arch.browser.data.Folders
import com.arch.browser.data.PageRecord
import com.arch.browser.ui.LibraryItem
import com.arch.browser.ui.groupByDay
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

@RunWith(RobolectricTestRunner::class)
class LibraryTest {

    private val db = ArchDatabase(RuntimeEnvironment.getApplication())

    @After fun tearDown() = db.close()

    @Test fun `history is newest first, unique per url, searchable and deletable`() {
        db.addHistory("https://a.example/", "Alpha", 1)
        db.addHistory("https://b.example/", "100% Beta", 2)
        db.addHistory("https://a.example/", "Alpha", 3)
        assertEquals(listOf("Alpha", "100% Beta"), db.history().map { it.title })

        assertEquals(listOf("Alpha"), db.history("ALPH").map { it.title })
        assertEquals(listOf("100% Beta"), db.history("b.example").map { it.title })
        assertEquals("% is literal", listOf("100% Beta"), db.history("0%").map { it.title })
        assertTrue("_ is literal", db.history("_").isEmpty())
        assertTrue("quotes are safe", db.history("' OR 1=1 --\\").isEmpty())

        db.deleteHistory(db.history("Alpha").single().id)
        assertEquals(1, db.history().size)
        db.clearHistory()
        assertTrue(db.history().isEmpty())
    }

    @Test fun `bookmarks can be renamed and removed without touching history`() {
        val url = "https://a.example/"
        db.addHistory(url, "Alpha", 1)
        db.addBookmark(url, "Alpha", 1)
        db.renameBookmark(db.bookmarks().single().id, "Mine")
        assertEquals("Mine", db.bookmarks("min").single().title)
        db.removeBookmark(url)
        assertFalse(db.isBookmarked(url))
        assertEquals(1, db.history().size)
    }

    @Test fun `no bookmark is left out of a large collection`() {
        db.putBookmarks((0..10_000).map { PageRecord(0, "https://$it.example/", "", it.toLong(), if (it == 0) "Old" else "") })
        assertEquals(10_001, db.bookmarks().size)
        assertEquals(1, db.bookmarks(folder = "Old").size)
        assertEquals(1, Folders.counts(db.bookmarks())["Old"])
    }

    @Test fun `groups by local calendar day`() {
        val zone = ZoneId.of("Asia/Dhaka")
        val today = LocalDate.of(2026, 3, 1)
        fun page(at: LocalDateTime) = PageRecord(0, "https://x.example/", "", at.atZone(zone).toInstant().toEpochMilli())
        val items = groupByDay(
            listOf(
                page(today.atTime(23, 59)),
                page(today.atStartOfDay()),
                page(today.atStartOfDay().minusSeconds(1)),
                page(today.atStartOfDay().minusDays(1).minusSeconds(1)),
                page(today.atStartOfDay().minusDays(90)),
            ),
            today,
            zone,
        )
        val shape = items.map { (it as? LibraryItem.Header)?.title ?: 0 }
        assertEquals(listOf(R.string.today, 0, 0, R.string.yesterday, 0, R.string.older, 0, 0), shape)
        assertTrue(groupByDay(emptyList()).isEmpty())
    }
}
