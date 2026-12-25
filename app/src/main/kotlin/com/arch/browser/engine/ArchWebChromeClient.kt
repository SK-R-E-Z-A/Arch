package com.arch.browser.engine

import android.graphics.Bitmap
import android.net.Uri
import android.view.View
import android.webkit.ConsoleMessage
import android.webkit.GeolocationPermissions
import android.webkit.PermissionRequest
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebView
import com.arch.browser.tab.PageLog
import com.arch.browser.tab.PermissionAsk
import com.arch.browser.tab.TabModel
import com.arch.browser.tab.WebCallbacks

/** Per-tab chrome client: load progress, title updates, file uploads. */
class ArchWebChromeClient(
    private val tab: TabModel,
    private val cb: WebCallbacks,
) : WebChromeClient() {

    override fun onProgressChanged(view: WebView, newProgress: Int) {
        cb.progress(tab, newProgress)
    }

    /** Handled here, so what pages say (private ones too) stays out of the system log. */
    override fun onConsoleMessage(message: ConsoleMessage): Boolean {
        tab.log.console.add(
            PageLog.Message(message.messageLevel().name, message.message().orEmpty(), message.sourceId().orEmpty(), message.lineNumber())
        )
        return true
    }

    override fun onReceivedTitle(view: WebView, title: String?) {
        if (!title.isNullOrEmpty()) tab.title = title
        cb.title(tab, title)
    }

    override fun onReceivedIcon(view: WebView, icon: Bitmap?) {
        if (icon != null) cb.icon(tab, icon)
    }

    override fun onShowCustomView(view: View, callback: CustomViewCallback) = cb.fullscreen(view, callback)

    override fun onHideCustomView() = cb.fullscreen(null, null)

    override fun onPermissionRequest(request: PermissionRequest) = cb.permission(
        PermissionAsk(tab, request.origin, PermissionAsk.wants(request.resources), request) { allowed ->
            if (allowed) request.grant(request.resources) else request.deny()
        }
    )

    override fun onPermissionRequestCanceled(request: PermissionRequest) = cb.permissionGone(tab, request)

    /** Never retained by WebView: Arch remembers the answer itself, where it can be changed. */
    override fun onGeolocationPermissionsShowPrompt(origin: String, callback: GeolocationPermissions.Callback) = cb.permission(
        PermissionAsk(tab, Uri.parse(origin), listOf(PermissionAsk.LOCATION), PermissionAsk.LOCATION) { allowed ->
            callback.invoke(origin, allowed, false)
        }
    )

    override fun onGeolocationPermissionsHidePrompt() = cb.permissionGone(tab, PermissionAsk.LOCATION)

    override fun onShowFileChooser(
        view: WebView,
        filePathCallback: ValueCallback<Array<Uri>>,
        fileChooserParams: FileChooserParams,
    ): Boolean = cb.chooseFiles(filePathCallback, fileChooserParams)
}
