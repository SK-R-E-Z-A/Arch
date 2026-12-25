package com.arch.browser

import android.os.Bundle
import android.webkit.CookieManager
import androidx.appcompat.app.AlertDialog
import androidx.webkit.CookieManagerCompat
import androidx.webkit.WebViewFeature
import com.arch.browser.ui.ListScreen
import com.arch.browser.ui.confirm
import com.arch.browser.ui.toast
import com.arch.browser.util.Cookie
import com.arch.browser.util.ServiceLocator
import com.arch.browser.util.UrlUtils

/**
 * The cookies the page of the active tab gets, HttpOnly and domain cookies included.
 * ponytail: WebView lists cookies by address only, so those of other paths or subdomains do not show.
 */
class CookiesActivity : ListScreen(R.string.site_cookies, R.string.site_cookies_empty, searchable = true) {

    private lateinit var url: String
    private lateinit var jar: CookieManager

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // From the tab, not an intent extra: the system would keep a private tab's address.
        val manager = ServiceLocator.tabManagerOrNull ?: return finish()
        val tab = manager.currentTab()?.takeIf { it.url.startsWith("http") } ?: return finish()
        jar = manager.cookieJar(tab.isPrivate) ?: return finish()
        url = tab.url
        button(R.drawable.ic_close, R.string.site_cookies_delete_all) {
            val all = cookies()
            if (all.isNotEmpty()) confirm(
                getString(R.string.site_cookies_delete_all),
                getString(R.string.site_cookies_delete_all_message, UrlUtils.displayLabel(url)),
                R.string.delete,
            ) { delete(all) }
        }
        refresh()
    }

    private fun cookies(): List<Cookie> =
        if (WebViewFeature.isFeatureSupported(WebViewFeature.GET_COOKIE_INFO)) {
            CookieManagerCompat.getCookieInfo(jar, url).map(Cookie::parse)
        } else {
            Cookie.parseHeader(jar.getCookie(url).orEmpty())
        }

    private fun refresh() = show(cookies().map { c ->
        Row(
            title = c.name,
            detail = listOfNotNull(c.value, c.domain?.plus(c.path.orEmpty())).joinToString("\n"),
            button = R.drawable.ic_close,
            buttonLabel = R.string.delete,
            onButton = { delete(listOf(c)) },
            onClick = {
                AlertDialog.Builder(this).setTitle(c.name).setMessage(c.value).setPositiveButton(R.string.done, null).show()
            },
        )
    })

    private fun delete(gone: List<Cookie>) {
        val lines = gone.flatMap { it.deletion(url) }
        var left = lines.size
        lines.forEach { line ->
            jar.setCookie(url, line) {
                if (--left > 0) return@setCookie
                jar.flush()
                if (isDestroyed) return@setCookie
                refresh()
                val keys = gone.map { Triple(it.name, it.domain, it.path) }.toSet()
                if (cookies().any { Triple(it.name, it.domain, it.path) in keys }) toast(R.string.site_cookies_kept)
            }
        }
    }
}
