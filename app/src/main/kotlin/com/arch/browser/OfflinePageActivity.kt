package com.arch.browser

import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.arch.browser.util.ServiceLocator

/**
 * Shows one saved page. This WebView alone may read files, because an archive is one; so it runs no
 * scripts and reaches no network, and a tapped link leaves for the browser.
 */
class OfflinePageActivity : AppCompatActivity() {

    private var page: WebView? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val saved = offlinePages().find(intent.getStringExtra(NAME).orEmpty()) ?: return finish()
        title = saved.title
        val wv = WebView(this).apply {
            settings.javaScriptEnabled = false
            settings.allowFileAccess = true
            settings.allowContentAccess = false
            settings.blockNetworkLoads = true
            settings.builtInZoomControls = true
            settings.displayZoomControls = false
            // Pages that set no colour of their own expect white paper.
            setBackgroundColor(Color.WHITE)
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                    if (request.hasGesture()) open(request.url)
                    return true
                }
            }
        }
        page = wv
        val root = FrameLayout(this)
        root.setBackgroundColor(if (ServiceLocator.prefs.blackBackground) getColor(R.color.black_bg) else getColor(R.color.background))
        root.addView(wv)
        setContentView(root)
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(0, bars.top, 0, bars.bottom)
            insets
        }
        wv.loadUrl(Uri.fromFile(saved.file).toString())
    }

    private fun open(url: Uri) {
        if (url.scheme != "http" && url.scheme != "https") return
        startActivity(Intent(Intent.ACTION_VIEW, url, this, MainActivity::class.java))
    }

    override fun onDestroy() {
        page?.destroy()
        super.onDestroy()
    }

    companion object {
        const val NAME = "name"
    }
}
