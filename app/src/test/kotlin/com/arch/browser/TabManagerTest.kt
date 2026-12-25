package com.arch.browser

import android.net.Uri
import android.webkit.WebResourceRequest
import com.arch.browser.data.ArchDatabase
import com.arch.browser.engine.ArchWebViewClient
import com.arch.browser.engine.ContentBlocker
import com.arch.browser.tab.TabManager
import com.arch.browser.tab.TabModel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf

@RunWith(RobolectricTestRunner::class)
class TabManagerTest {

    private val app = RuntimeEnvironment.getApplication()
    private val db = ArchDatabase(app)
    private val tabs = TabManager(app, db, ContentBlocker(app))

    @After fun tearDown() = db.close()

    /** Open [n] tabs and make each one live in turn, as MainActivity does on selection. */
    private fun openLive(n: Int): List<TabModel> {
        repeat(n) { i ->
            tabs.newTab("https://site$i.example/")
            waitUntil("tab $i") { tabs.tabs.value.size == i + 1 && tabs.currentTab()?.url == "https://site$i.example/" }
            tabs.webViewFor(tabs.currentTab()!!)
        }
        return tabs.tabs.value
    }

    private fun live() = tabs.tabs.value.filter { it.isLive }

    @Test fun `never keeps more than maxLive WebViews and evicts the least recent`() {
        assertEquals(2, tabs.maxLive)
        val list = openLive(4)
        assertEquals(list.takeLast(2), live())

        val evicted = list[0]
        assertNull(evicted.webView)
        assertNotNull("navigation state is serialized", evicted.savedState)
    }

    @Test fun `eviction destroys the WebView and reopening the tab rebuilds it`() {
        val list = openLive(2)
        val first = list[0].webView!!
        openThird()
        assertTrue(shadowOf(first).wasDestroyCalled())

        assertNotSame(first, tabs.webViewFor(list[0]))
        assertEquals(2, live().size)
    }

    private fun openThird() {
        tabs.newTab("https://third.example/")
        waitUntil("third tab") { tabs.tabs.value.size == 3 }
        tabs.webViewFor(tabs.tabs.value[2])
    }

    @Test fun `backgrounding keeps only the active tab live`() {
        openLive(3)
        tabs.onBackgrounded()
        assertEquals(listOf(tabs.currentTab()), live())
    }

    @Test fun `tabs and the active tab survive a restart`() {
        openLive(3)
        val active = tabs.tabs.value[1].id
        tabs.select(active)
        waitUntil("active tab saved") { db.loadTabs().firstOrNull { it.active }?.id == active }

        val reborn = TabManager(app, db, ContentBlocker(app))
        reborn.restore()
        waitUntil("restore") { reborn.tabs.value.size == 3 }
        assertEquals(tabs.tabs.value.map { it.url }, reborn.tabs.value.map { it.url })
        assertEquals(active, reborn.activeId.value)
    }

    /** Froze the app on a real phone: the second restore replaced the first one's tab. */
    @Test fun `overlapping restores and new tabs lose nothing`() {
        tabs.restore()
        tabs.restore()
        tabs.newTab("https://a.example/")
        tabs.restore("https://b.example/")
        waitUntil("3 tabs") { tabs.tabs.value.size == 3 }
        assertEquals(
            setOf("about:blank", "https://a.example/", "https://b.example/"),
            tabs.tabs.value.map { it.url }.toSet(),
        )
        assertEquals(3, db.loadTabs().size)
        tabs.tabs.value.forEach { tabs.webViewFor(it) }
        assertEquals(2, live().size)
    }

    @Test fun `http is refused until the host is approved, and only for that host and session`() {
        val tab = openLive(1)[0]
        val page = Uri.parse("http://plain.example/a")
        assertTrue(tabs.mayLoad(Uri.parse("https://plain.example/")))
        assertFalse(tabs.mayLoad(page))
        assertFalse(tabs.mayLoad(Uri.parse("HTTP://plain.example/a")))
        assertFalse(tabs.mayLoad(Uri.parse("http:///nohost")))

        tabs.openInsecure(tab.id, page)
        assertTrue(tabs.mayLoad(page))
        assertEquals("http://plain.example/a", shadowOf(tab.webView).lastLoadedUrl)
        assertFalse(tabs.mayLoad(Uri.parse("http://other.example/")))
        assertFalse(tabs.mayLoad(Uri.parse("http://sub.plain.example/")))

        tabs.destroyAll()
        assertFalse(tabs.mayLoad(page))
    }

    @Test fun `web client blocks http pages and ads but not the site's own host`() {
        val tab = openLive(1)[0]
        val wv = tab.webView!!
        val client = ArchWebViewClient(tab, tabs)

        assertNotNull(client.shouldInterceptRequest(wv, request("http://plain.example/", main = true)))
        assertTrue(client.shouldOverrideUrlLoading(wv, request("http://plain.example/", main = true)))
        assertFalse(client.shouldOverrideUrlLoading(wv, request("https://ok.example/", main = true)))

        assertNull(client.shouldInterceptRequest(wv, request("https://news.example/", main = true)))
        assertNull(client.shouldInterceptRequest(wv, request("https://cdn.example/app.js", main = false)))
        val ad = client.shouldInterceptRequest(wv, request("https://criteo.com/ad.js", main = false))
        assertNotNull(ad)
        assertNull(ad!!.data)

        assertNull(client.shouldInterceptRequest(wv, request("https://criteo.com/", main = true)))
        assertNull(client.shouldInterceptRequest(wv, request("https://criteo.com/site.css", main = false)))
    }

    private fun request(url: String, main: Boolean) = object : WebResourceRequest {
        override fun getUrl(): Uri = Uri.parse(url)
        override fun isForMainFrame() = main
        override fun isRedirect() = false
        override fun hasGesture() = false
        override fun getMethod() = "GET"
        override fun getRequestHeaders() = emptyMap<String, String>()
    }
}
