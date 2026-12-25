package com.arch.browser

import android.view.KeyEvent
import com.arch.browser.ui.Shortcut
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ShortcutTest {

    private val ctrl = KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON
    private val shift = KeyEvent.META_SHIFT_ON or KeyEvent.META_SHIFT_LEFT_ON
    private val alt = KeyEvent.META_ALT_ON or KeyEvent.META_ALT_LEFT_ON

    private fun of(key: Int, meta: Int) = Shortcut.of(KeyEvent(0, 0, KeyEvent.ACTION_DOWN, key, 0, meta))

    @Test fun `maps the usual keys`() {
        assertEquals(Shortcut.NEW_TAB, of(KeyEvent.KEYCODE_T, ctrl))
        assertEquals(Shortcut.REOPEN_TAB, of(KeyEvent.KEYCODE_T, ctrl or shift))
        assertEquals(Shortcut.NEXT_TAB, of(KeyEvent.KEYCODE_TAB, ctrl))
        assertEquals(Shortcut.PREVIOUS_TAB, of(KeyEvent.KEYCODE_TAB, ctrl or shift))
        assertEquals(Shortcut.ADDRESS, of(KeyEvent.KEYCODE_L, ctrl))
    }

    @Test fun `leaves typing and editing alone`() {
        assertNull(of(KeyEvent.KEYCODE_T, 0))
        assertNull(of(KeyEvent.KEYCODE_T, shift))
        assertNull("AltGr", of(KeyEvent.KEYCODE_L, ctrl or alt))
        for (key in listOf(KeyEvent.KEYCODE_C, KeyEvent.KEYCODE_V, KeyEvent.KEYCODE_A, KeyEvent.KEYCODE_Z)) assertNull(of(key, ctrl))
        assertNull("a site's own shortcut", of(KeyEvent.KEYCODE_F, ctrl or shift))
    }
}
