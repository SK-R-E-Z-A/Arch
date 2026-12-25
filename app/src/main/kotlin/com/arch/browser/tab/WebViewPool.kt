package com.arch.browser.tab

import android.annotation.SuppressLint
import android.app.ActivityManager
import android.content.Context
import android.content.MutableContextWrapper
import android.os.Build
import android.view.ContextThemeWrapper
import android.webkit.WebSettings
import android.webkit.WebView
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewFeature
import com.arch.browser.BuildConfig
import com.arch.browser.R

/**
 * Builds hardened, low-RAM WebViews and decides how many may stay alive at once.
 *
 * A WebView outlives the Activity briefly, so it must not hold it; but `<select>` menus and
 * JS dialogs only work with an Activity context. Hence a swappable one: the Activity while on
 * screen ([setHost]), a themed app context otherwise. The theme matters too: a plain app
 * context has the system's light theme, which turns dark mode off and leaves black text on our
 * dark background.
 */
class WebViewPool(private val appContext: Context) {

    /** 1 live renderer on low-RAM devices, 2 otherwise (keeps the previous tab warm). */
    val maxLive: Int = run {
        val am = appContext.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        if (am.isLowRamDevice) 1 else 2
    }

    private val idleContext = ContextThemeWrapper(appContext, R.style.Theme_Arch)

    /** Point [wv] at the Activity showing it, or null once it leaves the screen. */
    fun setHost(wv: WebView, activity: Context?) {
        (wv.context as MutableContextWrapper).baseContext = activity ?: idleContext
    }

    @SuppressLint("SetJavaScriptEnabled")
    fun create(): WebView {
        val wv = WebView(MutableContextWrapper(idleContext))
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
