package com.arch.browser.tab

import android.graphics.Bitmap
import android.os.Bundle
import android.webkit.WebView
import com.arch.browser.util.UrlUtils

/**
 * In-memory tab. [webView] is non-null only while this tab holds a live renderer;
 * [savedState] carries the serialized navigation stack while it does not.
 */
class TabModel(
    val id: Long,
    var url: String,
    var title: String,
    var scrollY: Int = 0,
    var position: Int = 0,
    /** Kept out of the database and history, with its own cookies and storage. */
    val isPrivate: Boolean = false,
) {
    var webView: WebView? = null
    var savedState: Bundle? = null
    val log = PageLog()

    /** One-shot scroll target applied on the next onPageFinished, then cleared. */
    var pendingScrollY: Int = 0

    private var icon: Bitmap? = null
    private var iconHost: String? = null

    /** The icon of the page [url] names, or null. */
    val pageIcon: Bitmap? get() = icon.takeIf { UrlUtils.host(url) == iconHost }

    /** WebView can report the last site's icon again on a site that has none; false for that one. */
    fun takeIcon(offered: Bitmap): Boolean {
        val host = UrlUtils.host(url)
        if (host != iconHost && icon?.sameAs(offered) == true) return false
        icon = offered
        iconHost = host
        return true
    }
    var desktop = false

    /** Name of the tab group; empty for none. */
    var group = ""

    /** When the page last killed its renderer (elapsed ms); see TabManager.rendererGone. */
    var crashedAt = 0L

    val isLive: Boolean get() = webView != null

    override fun equals(other: Any?): Boolean = other is TabModel && other.id == id
    override fun hashCode(): Int = id.hashCode()
}
