package com.arch.browser.tab

import android.annotation.SuppressLint
import android.app.ActivityManager
import android.content.Context
import android.content.MutableContextWrapper
import android.os.Build
import android.webkit.CookieManager
import android.webkit.WebSettings
import android.webkit.WebView
import androidx.webkit.ProfileStore
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.arch.browser.BuildConfig
import com.arch.browser.R
import com.arch.browser.ui.PageView
import com.arch.browser.ui.Themes
import com.arch.browser.util.Metered
import com.arch.browser.util.Prefs

/**
 * Builds hardened, low-RAM WebViews and decides how many may stay alive at once.
 *
 * A WebView outlives the Activity briefly, so it must not hold it; but `<select>` menus and
 * JS dialogs only work with an Activity context. Hence a swappable one: the Activity while on
 * screen ([setHost]), a themed app context otherwise. The theme matters too: it tells pages
 * whether to be dark or light, and a plain app context has the system's.
 */
class WebViewPool(
    private val appContext: Context,
    private val prefs: Prefs,
    /** The network changed: [applyPrefs] has to run again for the open pages. */
    private val onNetwork: () -> Unit,
) {

    /** Created, and the network watched, only once "Images on Wi-Fi only" is on. */
    private val metered by lazy { Metered(appContext, onNetwork) }

    /**
     * Tabs that stay loaded, so switching to them is instant. They share one renderer process and
     * are paused off screen; memory pressure drops them (TabManager.trimToActive).
     */
    val maxLive: Int = run {
        val am = appContext.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val memory = ActivityManager.MemoryInfo().also(am::getMemoryInfo)
        when {
            am.isLowRamDevice -> 1
            memory.totalMem < 3_000_000_000L -> 2
            else -> 4
        }
    }

    private var night = true
    private var idleContext = Themes.context(appContext, night)

    /** False if nothing changed. Otherwise WebViews made before are of the wrong theme. */
    fun setNight(value: Boolean): Boolean {
        if (value == night) return false
        night = value
        idleContext = Themes.context(appContext, night)
        return true
    }

    /** Point [wv] at the Activity showing it, or null once it leaves the screen. */
    fun setHost(wv: WebView, activity: Context?) {
        (wv.context as MutableContextWrapper).baseContext = activity ?: idleContext
        // An off-screen page must not compete with the visible one for the CPU.
        if (activity != null) wv.onResume() else wv.onPause()
    }

    @SuppressLint("SetJavaScriptEnabled")
    fun create(profile: String?): WebView {
        val wv = PageView(MutableContextWrapper(idleContext))
        if (profile != null) WebViewCompat.setProfile(wv, profile) // must come before anything else
        wv.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            loadsImagesAutomatically = true
            // Lay pages out as a real browser does: honour the viewport tag, fit wide pages, allow pinch zoom.
            useWideViewPort = true
            loadWithOverviewMode = true
            builtInZoomControls = true
            displayZoomControls = false
            mediaPlaybackRequiresUserGesture = true
            // NOTE: brief requested LOAD_CACHE_ELSE_NETWORK for instant back/forward.
            // LOAD_DEFAULT is used instead because the cache-first mode serves stale pages
            // and breaks logins; the back/forward cache below does it properly.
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
            setGeolocationEnabled(true) // each request still asks: onGeolocationPermissionsShowPrompt
            safeBrowsingEnabled = true
        }
        keepPagesForBack(wv)
        applyPrefs(wv)
        setDesktop(wv, false)
        wv.isScrollbarFadingEnabled = true
        wv.overScrollMode = WebView.OVER_SCROLL_IF_CONTENT_SCROLLS
        wv.setBackgroundColor(idleContext.getColor(R.color.page))
        return wv
    }

    /** Going back shows the page as it was left, at once, instead of loading it again. */
    @androidx.annotation.OptIn(WebSettingsCompat.ExperimentalBackForwardCache::class)
    private fun keepPagesForBack(wv: WebView) {
        if (WebViewFeature.isFeatureSupported(WebViewFeature.BACK_FORWARD_CACHE)) {
            WebSettingsCompat.setBackForwardCacheEnabled(wv.settings, true)
        }
    }

    /** Settings the user can change while the page is open. */
    fun applyPrefs(wv: WebView) {
        wv.settings.textZoom = prefs.textZoom
        // When this goes back to false, WebView fetches the images it left out.
        wv.settings.blockNetworkImage = prefs.imagesOnWifiOnly && metered.now
        CookieManager.getInstance().setAcceptThirdPartyCookies(wv, prefs.thirdPartyCookies) // a setting of wv, not of the jar
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            // Not via WebSettingsCompat: on 13+ it throws if the installed WebView is outdated.
            wv.settings.isAlgorithmicDarkeningAllowed = prefs.darkPages
        } else if (WebViewFeature.isFeatureSupported(WebViewFeature.ALGORITHMIC_DARKENING)) {
            WebSettingsCompat.setAlgorithmicDarkeningAllowed(wv.settings, prefs.darkPages)
        }
    }

    fun setDesktop(wv: WebView, desktop: Boolean) {
        val ua = WebSettings.getDefaultUserAgent(appContext).replace("; wv", "")
        wv.settings.userAgentString =
            if (desktop) ua.replace(Regex("\\(Linux; Android[^)]*\\)"), "(X11; Linux x86_64)").replace(" Mobile", "") else ua
    }

    // ---- private tabs ----

    val supportsPrivate: Boolean by lazy { WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE) }

    fun privateCookies(profile: String): CookieManager? = ProfileStore.getInstance().getProfile(profile)?.cookieManager

    /** Wipe a private profile whose WebViews are all gone. */
    fun clearPrivate(profile: String) {
        val p = ProfileStore.getInstance().getProfile(profile) ?: return
        p.cookieManager.removeAllCookies(null)
        p.webStorage.deleteAllData()
        p.geolocationPermissions.clearAll()
    }

    /** Remove private profiles of earlier runs: one that this process has used can't be deleted. */
    fun deleteOldPrivate() {
        if (!supportsPrivate) return
        val store = ProfileStore.getInstance()
        store.allProfileNames.filter { it.startsWith(PRIVATE) }.forEach { store.deleteProfile(it) }
    }

    companion object {
        const val PRIVATE = "private-"

        private var configured = false

        /** One-time global WebView config; safe to call repeatedly. */
        fun configureStatics() {
            if (configured) return
            configured = true
            if (BuildConfig.DEBUG) WebView.setWebContentsDebuggingEnabled(true)
        }
    }
}
