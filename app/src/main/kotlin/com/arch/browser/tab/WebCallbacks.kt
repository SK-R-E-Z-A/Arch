package com.arch.browser.tab

import android.net.Uri
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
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
    /** False for an http:// URL whose host the user has not approved this session. Any thread. */
    fun mayLoad(url: Uri): Boolean
    /** Ask before opening [httpUrl]. [secureFailed]: we got here because https did not work. Any thread. */
    fun insecure(tab: TabModel, httpUrl: Uri, secureFailed: Boolean)
    /** `<input type=file>`: must answer [result] exactly once if this returns true. */
    fun chooseFiles(result: ValueCallback<Array<Uri>>, params: WebChromeClient.FileChooserParams): Boolean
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
    fun onInsecure(tabId: Long, httpUrl: Uri, secureFailed: Boolean)
    fun onDownload(url: String, userAgent: String?, contentDisposition: String?, mimeType: String?)
    fun chooseFiles(result: ValueCallback<Array<Uri>>, params: WebChromeClient.FileChooserParams): Boolean
    fun openExternal(uri: Uri): Boolean
}
