package com.arch.browser.ui

import android.content.Context
import android.webkit.WebView

/** A tab's WebView, which also tells when a drag went past the top of the page. */
class PageView(context: Context) : WebView(context) {

    /**
     * Set when the page itself could not scroll further up. A box inside the page that scrolls on its
     * own, or a map that takes the finger, never sets it.
     */
    var pastTop = false

    override fun onOverScrolled(scrollX: Int, scrollY: Int, clampedX: Boolean, clampedY: Boolean) {
        super.onOverScrolled(scrollX, scrollY, clampedX, clampedY)
        if (clampedY && scrollY <= 0) pastTop = true
    }
}
