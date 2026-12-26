package com.arch.browser

import android.net.Uri
import android.webkit.WebResourceRequest
import com.arch.browser.data.ArchDatabase
import com.arch.browser.data.TabRecord
import com.arch.browser.engine.ArchWebViewClient
import com.arch.browser.engine.ContentBlocker
import com.arch.browser.tab.TabManager
import com.arch.browser.tab.TabModel
import kotlinx.coroutines.CompletableDeferred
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

    @Test fun `a tab whose page never arrived is loaded again`() {
        openLive(3)
        val evicted = tabs.tabs.value[0]
        evicted.savedState = android.os.Bundle() // saveState() before the first commit writes nothing
        assertEquals("https://site0.example/", shadowOf(tabs.webViewFor(evicted)).lastLoadedUrl)
    }

    /** A saved tab, bookmark or library entry reaches the WebView without passing the address bar. */
    @Test fun `an address that is not a web page is never loaded`() {
        val wv = openLive(1)[0].webView!!
        for (url in listOf("javascript:alert(1)", "file:///sdcard/a.html", "content://a/b", "data:text/html,x")) {
            tabs.loadInActive(url)
            assertEquals(url, "about:blank", shadowOf(wv).lastLoadedUrl)
        }
        tabs.loadInActive("https://a.example/")
        assertEquals("https://a.example/", shadowOf(wv).lastLoadedUrl)
    }

    private fun openThird() {
        tabs.newTab("https://third.example/")
        waitUntil("third tab") { tabs.tabs.value.size == 3 }
        tabs.webViewFor(tabs.tabs.value[2])
    }

    @Test fun `leaving the app keeps tabs loaded, low memory keeps only the active one`() {
        openLive(3)
        tabs.onBackgrounded()
        assertEquals(2, live().size)
        tabs.trimToActive()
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

    @Test fun `undo brings back the closed tab, and closing all leaves one blank tab`() {
        val list = openLive(3)
        tabs.closeTab(list[1].id)
        tabs.reopenClosed()
        waitUntil("reopened") { tabs.currentTab()?.url == "https://site1.example/" }
        assertEquals(3, tabs.tabs.value.size)

        tabs.closeAll()
        waitUntil("one blank tab") { tabs.tabs.value.singleOrNull()?.url == TabManager.HOME }
        waitUntil("rows deleted") { db.loadTabs().size == 1 }
    }

    @Test fun `private pages leave no trace in the database`() {
        val tab = TabModel(-2, "https://secret.example/", "", isPrivate = true)
        tabs.finished(tab, tab.url, "Secret")
        val normal = openLive(1)[0]
        tabs.finished(normal, normal.url, "Normal")
        waitUntil("normal page saved") { db.history().isNotEmpty() }
        assertEquals(listOf("Normal"), db.history().map { it.title })
    }

    @Test fun `a page that keeps crashing is not reloaded forever`() {
        val tab = openLive(1)[0]
        tabs.rendererGone(tab)
        assertNull(tab.webView)
        assertEquals("https://site0.example/", tab.url)
        tabs.webViewFor(tab)
        tabs.rendererGone(tab)
        assertEquals(TabManager.HOME, tab.url)
    }

    @Test fun `ad blocking can be switched off for one site`() {
        assertTrue(tabs.blocks("news.example", Uri.parse("https://criteo.com/ad.js")))
        val prefs = com.arch.browser.util.Prefs(app)
        prefs.setAdsAllowed("news.example", true)
        assertFalse(tabs.blocks("news.example", Uri.parse("https://criteo.com/ad.js")))
        assertTrue(tabs.blocks("other.example", Uri.parse("https://criteo.com/ad.js")))
        prefs.setAdsAllowed("news.example", false)
        assertTrue(tabs.blocks("news.example", Uri.parse("https://criteo.com/ad.js")))
    }

    @Test fun `own rules count from the first request`() {
        com.arch.browser.util.Prefs(app).adRules = "||mine.example^"
        assertTrue(tabs.blocks("news.example", Uri.parse("https://mine.example/x.js")))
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

    @Test fun `a link that arrives while the app is starting keeps the saved tabs`() {
        db.upsertTab(TabRecord(-1, "https://saved.example/", "", 0, 0, true))
        val gate = CompletableDeferred<Unit>()
        tabs.restore { gate.await() }
        tabs.newTab("https://link.example/")
        gate.complete(Unit)
        waitUntil("2 tabs") { tabs.tabs.value.size == 2 }
        assertEquals(listOf("https://saved.example/", "https://link.example/"), tabs.tabs.value.map { it.url })
        assertEquals("https://link.example/", tabs.currentTab()?.url)
        assertEquals(listOf(0, 1), db.loadTabs().map { it.position })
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

    @Test fun `web client's page host follows the page on screen, not the last request`() {
        val tab = openLive(1)[0]
        val wv = tab.webView!!
        val client = ArchWebViewClient(tab, tabs)
        com.arch.browser.util.Prefs(app).setAdsAllowed("news.example", true)
        fun main(url: String) = client.shouldInterceptRequest(wv, request(url, main = true))
        fun ad() = client.shouldInterceptRequest(wv, request("https://criteo.com/ad.js", main = false))

        fun commit(url: String) = client.doUpdateVisitedHistory(wv, url, false)

        main("https://news.example/")
        commit("https://news.example/")
        assertNull(ad())
        client.shouldOverrideUrlLoading(wv, request("tel:123", main = true)) // handed to another app
        assertNull(ad())

        main("https://other.example/")
        commit("https://news.example/#2") // the old page moves within itself while the next one loads
        assertNotNull(ad())
        commit("https://other.example/")
        assertNotNull(ad())
        commit("https://news.example/") // back, from the cache: no request
        assertNull(ad())
        assertFalse(tab.log.requests.toList().any { "other.example" in it.url })

        main("https://files.example/a.zip") // becomes a download
        client.stays()
        assertNull(ad())
    }

    private fun request(url: String, main: Boolean) = object : WebResourceRequest {
        override fun getUrl(): Uri = Uri.parse(url)
        override fun isForMainFrame() = main
        override fun isRedirect() = false
        override fun hasGesture() = false
        override fun getMethod() = "GET"
        override fun getRequestHeaders() = emptyMap<String, String>()
    }

    @Test
    fun `the last site's icon is not taken for the next site`() {
        val icon = android.graphics.Bitmap.createBitmap(4, 4, android.graphics.Bitmap.Config.ARGB_8888)
        val tab = com.arch.browser.tab.TabModel(1, "https://one.example/", "")
        assertTrue(tab.takeIcon(icon))
        tab.url = "https://two.example/"
        assertNull(tab.pageIcon)
        org.junit.Assert.assertFalse(tab.takeIcon(icon))
        assertNull(tab.pageIcon)
    }
}
