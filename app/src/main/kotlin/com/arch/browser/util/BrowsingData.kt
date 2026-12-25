package com.arch.browser.util

import android.content.Context
import android.webkit.CookieManager
import android.webkit.WebStorage
import android.webkit.WebView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume

object BrowsingData {

    /** History, cookies, site data and cache of normal tabs. Main thread; returns once cookies are gone. */
    suspend fun clear(context: Context) {
        withContext(Dispatchers.IO) {
            ServiceLocator.database.clearHistory()
            SiteIcons.clear(context)
        }
        WebView(context).apply { // the HTTP cache is shared, but only a WebView can clear it
            clearCache(true)
            destroy()
        }
        WebStorage.getInstance().deleteAllData()
        suspendCancellableCoroutine { done ->
            CookieManager.getInstance().removeAllCookies { done.resume(Unit) }
        }
        CookieManager.getInstance().flush()
    }
}
