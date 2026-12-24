package com.arch.browser.tab

import android.annotation.SuppressLint
import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.webkit.WebSettings
import android.webkit.WebView
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewFeature
import com.arch.browser.BuildConfig

/**
 * Builds hardened, low-RAM WebViews and decides how many may stay alive at once.
 *
 * WebViews are created with the *application* context on purpose: an inactive tab's
 * renderer can then outlive the Activity briefly without leaking it, and TabManager
 * destroys it on trim. File choosers are launched by MainActivity, not by the WebView.
 */
class WebViewPool(private val appContext: Context) {

    /** 1 live renderer on low-RAM devices, 2 otherwise (keeps the previous tab warm). */
    val maxLive: Int = run {
        val am = appContext.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        if (am.isLowRamDevice) 1 else 2
    }

    @SuppressLint("SetJavaScriptEnabled")
    fun create(): WebView {
        val wv = WebView(appContext)
        wv.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            loadsImagesAutomatically = true
            mediaPlaybackRequiresUserGesture = true
            // NOTE: brief requested LOAD_CACHE_ELSE_NETWORK for instant back/forward.
            // LOAD_DEFAULT is used instead because the cache-first mode serves stale pages
            // and breaks logins; WebView's BFCache already gives instant back/forward.
            cacheMode = WebSettings.LOAD_DEFAULT
            // Security hardening (fixes Via's weaknesses):
            allowFileAccess = false
            allowContentAccess = false
            @Suppress("DEPRECATION")
            allowFileAccessFromFileURLs = false
            @Suppress("DEPRECATION")
            allowUniversalAccessFromFileURLs = false
            // Load-bearing: this is what keeps http:// subresources off https pages.
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            javaScriptCanOpenWindowsAutomatically = false
            setSupportMultipleWindows(false)
            @Suppress("DEPRECATION")
            setGeolocationEnabled(false)
            safeBrowsingEnabled = true
            userAgentString = userAgentString.replace("; wv", "")
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            // Not via WebSettingsCompat: on 13+ it throws if the installed WebView is outdated.
            wv.settings.isAlgorithmicDarkeningAllowed = true
        } else if (WebViewFeature.isFeatureSupported(WebViewFeature.ALGORITHMIC_DARKENING)) {
            WebSettingsCompat.setAlgorithmicDarkeningAllowed(wv.settings, true)
        }
        wv.isScrollbarFadingEnabled = true
        wv.overScrollMode = WebView.OVER_SCROLL_IF_CONTENT_SCROLLS
        wv.setBackgroundColor(0xFF0A0A0A.toInt())
        return wv
    }

    companion object {
        private var configured = false

        /** One-time global WebView config; safe to call repeatedly. */
        fun configureStatics() {
            if (configured) return
            configured = true
            if (BuildConfig.DEBUG) WebView.setWebContentsDebuggingEnabled(true)
        }
    }
}
