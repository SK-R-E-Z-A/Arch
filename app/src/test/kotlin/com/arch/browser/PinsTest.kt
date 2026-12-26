package com.arch.browser

import org.robolectric.RuntimeEnvironment
import com.arch.browser.util.Prefs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class PinsTest {
    private val prefs = Prefs(RuntimeEnvironment.getApplication())

    @Test fun pinsKeepOrderAndUnpinOnSecondToggle() {
        prefs.togglePin("https://a.test/", "A\tsite\n")
        prefs.togglePin("https://b.test/")
        assertEquals(listOf("https://a.test/" to "A site ", "https://b.test/" to ""), prefs.pinned())
        prefs.togglePin("https://a.test/")
        assertEquals(listOf("https://b.test/" to ""), prefs.pinned())
    }

    @Test fun aNinthPinIsRefusedButUnpinningStillWorks() {
        repeat(Prefs.MAX_PINS) { assertTrue(prefs.togglePin("https://$it.test/")) }
        assertFalse(prefs.togglePin("https://more.test/"))
        assertEquals(8, prefs.pinned().size)
        assertTrue(prefs.togglePin("https://0.test/"))
        assertEquals(7, prefs.pinned().size)
    }
}
