package com.arch.browser.engine

import android.graphics.Bitmap
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import com.arch.browser.tab.TabModel
import com.arch.browser.tab.WebCallbacks
import java.io.ByteArrayInputStream

/** Per-tab client: ad/tracker interception + navigation + external-scheme routing. */
class ArchWebViewClient(
    private val tab: TabModel,
    private val cb: WebCallbacks,
) : WebViewClient() {

    override fun shouldInterceptRequest(
        view: WebView,
        request: WebResourceRequest,
    ): WebResourceResponse? {
        if (cb.blocker.isBlocked(request.url.host)) return blockedResponse()
        return null
    }

    override fun shouldOverrideUrlLoading(
        view: WebView,
        request: WebResourceRequest,
    ): Boolean {
        return when (request.url.scheme?.lowercase()) {
            "http", "https", "about", "data", "javascript" -> false // WebView handles it
            else -> cb.openExternal(request.url)                    // intent:, tel:, mailto:, market:, …
        }
    }

    override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
        tab.url = url
        cb.started(tab, url)
    }

    override fun onPageFinished(view: WebView, url: String) {
        tab.url = url
        cb.finished(tab, url, view.title)
    }

    private fun blockedResponse(): WebResourceResponse =
        WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(EMPTY))

    companion object {
        private val EMPTY = ByteArray(0)
    }
}
