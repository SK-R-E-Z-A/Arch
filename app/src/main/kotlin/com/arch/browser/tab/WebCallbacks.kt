package com.arch.browser.tab

import android.net.Uri
import com.arch.browser.engine.ContentBlocker

/**
 * Callbacks the WebView clients fire into. Implemented by [TabManager], which owns
 * persistence and forwards UI-facing events to the current [BrowserUiDelegate].
 */
interface WebCallbacks {
    val blocker: ContentBlocker
    fun progress(tab: TabModel, progress: Int)
    fun started(tab: TabModel, url: String)
    fun finished(tab: TabModel, url: String, title: String?)
    fun title(tab: TabModel, title: String?)
    /** Hand a non-web URL (intent:, tel:, mailto:, market:, …) to the system. */
    fun openExternal(uri: Uri): Boolean
}

/**
 * UI hooks the Activity implements. TabManager holds this weakly in effect: it is
 * cleared in [TabManager.destroyAll], so a finished Activity is never retained.
 */
interface BrowserUiDelegate {
    fun onProgress(tabId: Long, progress: Int)
    fun onUrlChanged(tabId: Long, url: String)
    fun onTabMetaChanged()
    fun openExternal(uri: Uri): Boolean
}
