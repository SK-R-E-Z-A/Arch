package com.arch.browser.tab

import android.graphics.Bitmap
import android.net.Uri
import android.view.View
import android.webkit.ValueCallback
import android.webkit.WebChromeClient

/**
 * Callbacks the WebView clients fire into. Implemented by [TabManager], which owns
 * persistence and forwards UI-facing events to the current [BrowserUiDelegate].
 */
interface WebCallbacks {
    /** Is [url] an ad or tracker that should be blocked on a page of [pageHost]? Any thread. */
    fun blocks(pageHost: String?, url: Uri): Boolean
    fun icon(tab: TabModel, icon: Bitmap)
    /** The page's renderer process died; its WebView is unusable. */
    fun rendererGone(tab: TabModel)
    /** Show [view] (a video) over everything, or leave that mode if null. */
    fun fullscreen(view: View?, callback: WebChromeClient.CustomViewCallback?)
    fun progress(tab: TabModel, progress: Int)
    fun started(tab: TabModel, url: String)
    fun finished(tab: TabModel, url: String, title: String?)
    fun title(tab: TabModel, title: String?)
    /** The document of [url] exists: styles can be added. Called more than once per page. */
    fun documentReady(tab: TabModel, url: String)
    /** False for an http:// URL whose host the user has not approved this session. Any thread. */
    fun mayLoad(url: Uri): Boolean
    /** Ask before opening [httpUrl]. [secureFailed]: we got here because https did not work. Any thread. */
    fun insecure(tab: TabModel, httpUrl: Uri, secureFailed: Boolean)
    /** `<input type=file>`: must answer [result] exactly once if this returns true. */
    fun chooseFiles(result: ValueCallback<Array<Uri>>, params: WebChromeClient.FileChooserParams): Boolean
    /** A page asks for the camera, microphone or location: [ask] must be answered. */
    fun permission(ask: PermissionAsk)
    /** WebView withdrew the question that came from [source]. */
    fun permissionGone(tab: TabModel, source: Any)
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
    fun onLongPress(link: String?, image: String?)
    fun onRendererGone()
    fun onFullscreen(view: View?, callback: WebChromeClient.CustomViewCallback?)
    /** [tab]: where it comes from, which need not be the one on screen; null: the one on screen. */
    fun onDownload(url: String, userAgent: String?, contentDisposition: String?, mimeType: String?, tab: TabModel? = null)
    fun onPermission(ask: PermissionAsk)
    /** Withdrawn; [source] null: every question of [tab], because its page is being destroyed. */
    fun onPermissionGone(tab: TabModel, source: Any?)
    fun chooseFiles(result: ValueCallback<Array<Uri>>, params: WebChromeClient.FileChooserParams): Boolean
    fun openExternal(uri: Uri): Boolean
}
