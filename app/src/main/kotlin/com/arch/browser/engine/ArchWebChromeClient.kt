package com.arch.browser.engine

import android.net.Uri
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebView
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

    override fun onReceivedTitle(view: WebView, title: String?) {
        if (!title.isNullOrEmpty()) tab.title = title
        cb.title(tab, title)
    }

    override fun onShowFileChooser(
        view: WebView,
        filePathCallback: ValueCallback<Array<Uri>>,
        fileChooserParams: FileChooserParams,
    ): Boolean = cb.chooseFiles(filePathCallback, fileChooserParams)
}
