package com.arch.browser.ui

import android.view.KeyEvent

/** What a key combination on a hardware keyboard does. */
enum class Shortcut {
    NEW_TAB, REOPEN_TAB, CLOSE_TAB, NEXT_TAB, PREVIOUS_TAB, ADDRESS, RELOAD, FIND, BOOKMARK, HISTORY, DOWNLOADS;

    companion object {
        /** Null for anything else, including Ctrl+Alt: that is AltGr, which types characters. */
        fun of(event: KeyEvent): Shortcut? {
            if (!event.isCtrlPressed || event.isAltPressed || event.isMetaPressed) return null
            if (event.isShiftPressed) return when (event.keyCode) {
                KeyEvent.KEYCODE_T -> REOPEN_TAB
                KeyEvent.KEYCODE_TAB -> PREVIOUS_TAB
                else -> null
            }
            return when (event.keyCode) {
                KeyEvent.KEYCODE_T -> NEW_TAB
                KeyEvent.KEYCODE_W -> CLOSE_TAB
                KeyEvent.KEYCODE_TAB -> NEXT_TAB
                KeyEvent.KEYCODE_L -> ADDRESS
                KeyEvent.KEYCODE_R -> RELOAD
                KeyEvent.KEYCODE_F -> FIND
                KeyEvent.KEYCODE_D -> BOOKMARK
                KeyEvent.KEYCODE_H -> HISTORY
                KeyEvent.KEYCODE_J -> DOWNLOADS
                else -> null
            }
        }
    }
}
