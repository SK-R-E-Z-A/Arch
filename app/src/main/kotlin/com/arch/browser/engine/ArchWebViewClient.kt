package com.arch.browser.engine

import android.graphics.Bitmap
import android.net.Uri
import android.net.http.SslError
import android.webkit.RenderProcessGoneDetail
import android.webkit.SslErrorHandler
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import com.arch.browser.ScriptsActivity
import com.arch.browser.tab.PageLog
import com.arch.browser.tab.TabModel
import com.arch.browser.tab.WebCallbacks
import java.io.ByteArrayInputStream

/**
 * Per-tab client: ad/tracker interception, navigation, external-scheme routing and the http:// gate.
 *
 * No single WebView callback sees every main-frame load, so the gate sits in three:
 * shouldInterceptRequest (loadUrl, back/forward, POST), shouldOverrideUrlLoading (links and
 * redirects) and onPageStarted (backstop).
 * ponytail: a 307/308 redirect of a POST from https to http is only caught by the backstop, after
 * the request went out. WebView exposes no earlier hook.
 */
class ArchWebViewClient(
    private val tab: TabModel,
    private val cb: WebCallbacks,
) : WebViewClient() {

    /**
     * Host of the page on screen, or of the main-frame load in progress: the first subresource can come
     * before the commit callback. Written on a WebView worker thread and on the main thread.
     */
    @Volatile private var mainHost: String? = null

    /** Host of the page on screen. Main thread. */
    private var shownHost: String? = null

    override fun shouldInterceptRequest(
        view: WebView,
        request: WebResourceRequest,
    ): WebResourceResponse? {
        if (request.isForMainFrame) {
            mainHost = request.url.host
            val allowed = cb.mayLoad(request.url)
            tab.log.clear()
            tab.log.requests.add(PageLog.Request(request.method, request.url.toString(), blocked = !allowed))
            if (allowed) return null
            cb.insecure(tab, request.url, secureFailed = false)
            return WebResourceResponse("text/html", "utf-8", ByteArrayInputStream(ByteArray(0)))
        }
        val blocked = cb.blocks(mainHost, request.url)
        tab.log.requests.add(PageLog.Request(request.method, request.url.toString(), blocked))
        return if (blocked) blockedResponse() else null
    }

    override fun shouldOverrideUrlLoading(
        view: WebView,
        request: WebResourceRequest,
    ): Boolean {
        val scheme = request.url.scheme?.lowercase()
        if (request.isForMainFrame) {
            if (!cb.mayLoad(request.url)) {
                cb.insecure(tab, request.url, secureFailed = false)
                return true
            }
            // Only for a tap, or a page could open the install screen again and again. Before mainHost changes,
            // because the open page stays. Attached: only then is there an Activity to open the screen from.
            val url = request.url.toString()
            if (request.hasGesture() && view.isAttachedToWindow && url.startsWith("https://", true) && UserScript.isScriptUrl(url)) {
                ScriptsActivity.install(view.context, url)
                return true
            }
            // Here too: redirects skip shouldInterceptRequest. Not for tel:, intent: and the like, which load no page.
            if (scheme == "http" || scheme == "https") mainHost = request.url.host
        }
        return when (scheme) {
            "http", "https", "about", "data", "javascript" -> false // WebView handles it
            else -> cb.openExternal(request.url)                    // intent:, tel:, mailto:, market:, …
        }
    }

    /** Never proceeds past a bad certificate; at most offers the plain-http version. */
    override fun onReceivedSslError(view: WebView, handler: SslErrorHandler, error: SslError) {
        handler.cancel()
        offerHttp(Uri.parse(error.url))
    }

    override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
        // ERROR_CONNECT: http-only servers usually have nothing listening on the https port.
        if (request.isForMainFrame &&
            (error.errorCode == ERROR_FAILED_SSL_HANDSHAKE || error.errorCode == ERROR_CONNECT)
        ) {
            offerHttp(request.url)
        }
    }

    private fun offerHttp(url: Uri) {
        if (url.scheme != "https" || url.port != -1 || url.host != mainHost) return
        cb.insecure(tab, url.buildUpon().scheme("http").build(), secureFailed = true)
    }

    override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
        val uri = Uri.parse(url)
        if (!cb.mayLoad(uri)) {
            view.stopLoading()
            cb.insecure(tab, uri, secureFailed = false)
        }
        tab.url = url
        cb.started(tab, url)
    }

    override fun onPageFinished(view: WebView, url: String) {
        tab.url = url
        cb.finished(tab, url, view.title)
        cb.documentReady(tab, url)
    }

    /** The request became a download, not a page: the open one stays. */
    fun stays() {
        mainHost = shownHost
    }

    /** Also fires for in-page navigation (YouTube, X, …), which never reaches onPageStarted. */
    override fun doUpdateVisitedHistory(view: WebView, url: String, isReload: Boolean) {
        // The back/forward cache shows a page without requesting it. But a page moving within itself while the
        // next one loads must not take that one's place: its first requests can come before its commit.
        // ponytail: going back within the same host keeps the log of the page that was left, because WebView
        // does not say whether a commit came from the cache.
        val host = Uri.parse(url).host
        if (host != mainHost && (host != shownHost || view.progress == 100)) {
            mainHost = host
            tab.log.clear()
        }
        shownHost = host
        tab.url = url
        cb.started(tab, url)
        cb.documentReady(tab, url)
    }

    /** Unhandled, this kills the whole app. */
    override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
        cb.rendererGone(tab)
        return true
    }

    private fun blockedResponse(): WebResourceResponse =
        WebResourceResponse("text/plain", "utf-8", null)
}
