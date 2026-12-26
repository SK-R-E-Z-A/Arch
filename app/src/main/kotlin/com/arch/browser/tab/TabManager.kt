package com.arch.browser.tab

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.webkit.CookieManager
import android.view.ViewGroup
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebView
import com.arch.browser.data.ArchDatabase
import com.arch.browser.data.TabRecord
import com.arch.browser.engine.ArchWebChromeClient
import com.arch.browser.engine.ArchWebViewClient
import com.arch.browser.engine.ContentBlocker
import com.arch.browser.engine.Filters
import com.arch.browser.engine.PageScripts
import com.arch.browser.util.Prefs
import com.arch.browser.util.SiteIcons
import com.arch.browser.util.UrlUtils
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

/**
 * Owns the tab list and every live WebView, and enforces the low-RAM policy:
 * at most [maxLive] renderers exist at once; inactive ones are serialized to a
 * saved-state Bundle (+ URL/scroll to SQLite) and destroyed to reclaim renderer RAM.
 *
 * State is exposed as [StateFlow]s; the Activity observes and attaches the active WebView.
 * App-scoped (held by ServiceLocator), so it survives config changes and background trims.
 */
class TabManager(
    private val appContext: Context,
    private val db: ArchDatabase,
    private val blocker: ContentBlocker,
    private val prefs: Prefs = Prefs(appContext),
    private val filters: Filters = Filters(appContext, prefs),
    private val scripts: PageScripts? = null,
) : WebCallbacks {

    private val pool = WebViewPool(appContext, prefs, ::applyToOpenPages)
    val maxLive: Int get() = pool.maxLive

    // Main.immediate: StateFlow mutation + WebView work stay on the UI thread; I/O hops to IO.
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val _tabs = MutableStateFlow<List<TabModel>>(emptyList())
    val tabs: StateFlow<List<TabModel>> = _tabs

    private val _activeId = MutableStateFlow(-1L)
    val activeId: StateFlow<Long> = _activeId

    /** Set by the Activity while it is alive; cleared in [destroyAll]. */
    var delegate: BrowserUiDelegate? = null

    /** LRU of tab ids that currently hold a live WebView (most-recent at the end). */
    private val liveLru = ArrayDeque<Long>()

    /** Hosts the user chose to open over plain http. Memory only, so it ends with the session. */
    private val httpHosts: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** Browser profile shared by the open private tabs, and the next private tab id (never in the DB). */
    private var privateProfile: String? = null
    private var nextPrivateId = -2L
    val supportsPrivate: Boolean get() = pool.supportsPrivate

    /** The last closed tab, for undo. Never a private one. */
    private var closed: TabModel? = null

    /** Set once restore() starts. Anything that adds tabs waits for it, or restore would drop them. */
    private var restoreJob: Job? = null

    // ---- lifecycle / restore ----

    /**
     * Load saved tabs and, in the SAME coroutine, open [pendingUrl] if the app was
     * cold-launched from a link — so restore() can't race a separate newTab() and leave
     * a stray blank tab or a null active tab.
     *
     * [first] runs before anything is loaded; tabs opened meanwhile wait for it. It runs in the
     * restore job, so once per process.
     */
    fun restore(pendingUrl: String? = null, first: suspend () -> Unit = {}) {
        // The Activity can be recreated while the first restore is still reading the DB.
        if (restoreJob != null || _tabs.value.isNotEmpty()) {
            if (pendingUrl != null) newTab(pendingUrl) // warm start: just open it
            return
        }
        restoreJob = scope.launch {
            first()
            pool.deleteOldPrivate()
            val recs = withContext(Dispatchers.IO) { db.loadTabs() }
            val models = recs.map { rec ->
                TabModel(rec.id, rec.url, rec.title, rec.scrollY, rec.position).apply { group = rec.group }
            }.toMutableList()
            var active = recs.firstOrNull { it.active }?.id ?: recs.firstOrNull()?.id ?: -1L
            if (models.isEmpty() && pendingUrl == null) {
                val id = withContext(Dispatchers.IO) { db.upsertTab(TabRecord(-1, HOME, "", 0, 0, true)) }
                models.add(TabModel(id, HOME, "", 0, 0))
                active = id
            }
            if (pendingUrl != null) {
                val position = models.size
                val id = withContext(Dispatchers.IO) {
                    db.upsertTab(TabRecord(-1, pendingUrl, "", 0, position, true))
                }
                models.add(TabModel(id, pendingUrl, "", 0, position))
                active = id
            }
            _tabs.value = models
            _activeId.value = active
        }
    }

    fun currentTab(): TabModel? = _tabs.value.firstOrNull { it.id == _activeId.value }
    fun tab(id: Long): TabModel? = _tabs.value.firstOrNull { it.id == id }

    // ---- tab operations ----

    fun newTab(url: String = HOME, private: Boolean = false, background: Boolean = false, group: String = "") {
        scope.launch { addTab(url, "", private && supportsPrivate, background, group) }
    }

    /** Put a tab into the group [name], or take it out of any with an empty one. */
    fun setGroup(id: Long, name: String) {
        val tab = tab(id) ?: return
        tab.group = name.replace(Regex("\\s+"), " ").trim().take(40)
        val group = tab.group
        if (!tab.isPrivate) scope.launch(Dispatchers.IO) { db.setTabGroup(id, group) }
    }

    private suspend fun addTab(url: String, title: String, private: Boolean, background: Boolean, group: String = ""): TabModel {
        restoreJob?.join()
        val position = _tabs.value.size
        val id = if (private) {
            nextPrivateId--
        } else {
            withContext(Dispatchers.IO) { db.upsertTab(TabRecord(-1, url, title, 0, position, !background, group)) }
        }
        val tab = TabModel(id, url, title, 0, position, private)
        tab.group = group
        _tabs.value = _tabs.value + tab
        if (!background) selectInternal(id)
        return tab
    }

    /** Bring back the last closed tab with its back/forward history. */
    fun reopenClosed() {
        val old = closed ?: return
        closed = null
        scope.launch {
            val tab = addTab(old.url, old.title, private = false, background = true, group = old.group)
            tab.savedState = old.savedState
            tab.scrollY = old.scrollY
            selectInternal(tab.id)
        }
    }

    fun closeOthers(id: Long) = _tabs.value.filter { it.id != id }.forEach { closeTab(it.id) }

    /** Ends on one blank tab. */
    fun closeAll() {
        val active = _activeId.value
        closeOthers(active) // the active one last, so no neighbour gets selected and loaded on the way
        closeTab(active)
    }

    fun select(id: Long) = selectInternal(id)

    private fun selectInternal(id: Long) {
        if (_activeId.value == id && _tabs.value.any { it.id == id }) return
        _activeId.value = id
        if (id > 0) scope.launch(Dispatchers.IO) { db.setActiveTab(id) }
    }

    fun closeTab(id: Long) {
        val list = _tabs.value.toMutableList()
        val idx = list.indexOfFirst { it.id == id }
        if (idx < 0) return
        val tab = list.removeAt(idx)
        if (tab.isPrivate) {
            tab.webView?.clearCache(true)
            destroyWebView(tab, save = false)
            if (list.none { it.isPrivate }) {
                privateProfile?.let(pool::clearPrivate)
                privateProfile = null
            }
        } else {
            destroyWebView(tab, save = true)
            closed = tab
            scope.launch(Dispatchers.IO) { db.deleteTab(id) }
        }

        if (list.isEmpty()) {
            _tabs.value = emptyList()
            newTab() // always keep at least one tab
            return
        }
        _tabs.value = list
        if (_activeId.value == id) {
            selectInternal(list[idx.coerceAtMost(list.size - 1)].id)
        }
    }

    /** Load [input] into the active tab (creating its WebView on demand). */
    fun loadInActive(url: String) {
        val tab = currentTab() ?: return
        tab.url = url
        tab.savedState = null
        tab.webView?.let { load(it, url) } // if not yet attached, Activity's webViewFor() will load it
    }

    // ---- http:// gate ----

    override fun mayLoad(url: Uri): Boolean =
        !url.scheme.equals("http", ignoreCase = true) || url.host?.let { it.lowercase() in httpHosts } == true

    override fun insecure(tab: TabModel, httpUrl: Uri, secureFailed: Boolean) {
        scope.launch { delegate?.onInsecure(tab.id, httpUrl, secureFailed) }
    }

    /** "Open anyway": allow this host over http until the session ends, and load it. */
    fun openInsecure(id: Long, httpUrl: Uri) {
        val tab = tab(id) ?: return
        httpUrl.host?.let { httpHosts.add(it.lowercase()) }
        tab.url = httpUrl.toString()
        tab.savedState = null
        tab.webView?.let { load(it, tab.url) }
    }

    /** Every load Arch starts goes through here, also of saved, restored and script-opened addresses. */
    fun load(wv: WebView, url: String) =
        if (UrlUtils.isLoadable(url)) wv.loadUrl(url, prefs.pageHeaders) else wv.loadUrl(HOME)

    /** "Go back": leave the blocked page if the tab is on it; stay put if a link was refused. */
    fun declineInsecure(id: Long, httpUrl: Uri, secureFailed: Boolean) {
        val tab = tab(id) ?: return
        val wv = tab.webView ?: return
        val current = wv.url?.let(Uri::parse)
        val onBlockedPage = current == null || !mayLoad(current) ||
            (secureFailed && current.host == httpUrl.host)
        if (!onBlockedPage) return
        if (wv.canGoBack()) {
            wv.goBack()
        } else {
            tab.url = HOME
            wv.loadUrl(HOME)
            delegate?.onUrlChanged(id, HOME)
        }
    }

    // ---- WebView provisioning + eviction ----

    /** Returns the live WebView for [tab], creating + loading it if necessary. */
    fun webViewFor(tab: TabModel): WebView {
        var wv = tab.webView
        if (wv == null) {
            wv = pool.create(if (tab.isPrivate) privateProfileName() else null)
            if (tab.desktop) pool.setDesktop(wv, true)
            val client = ArchWebViewClient(tab, this)
            wv.webViewClient = client
            wv.webChromeClient = ArchWebChromeClient(tab, this)
            wv.setDownloadListener { url, ua, disposition, mime, _ ->
                client.stays()
                delegate?.onDownload(url, ua, disposition, mime, tab)
            }
            wv.setOnLongClickListener { reportLongPress(it as WebView) }
            scripts?.install(wv, tab.isPrivate)
            tab.webView = wv
            tab.pendingScrollY = tab.scrollY // restore saved scroll once, on first page finish
            val saved = tab.savedState
            // Null: nothing was saved, because the first page had not arrived yet.
            if (saved == null || wv.restoreState(saved) == null) load(wv, tab.url)
        }
        touch(tab.id)
        enforceCap(keep = tab.id)
        return wv
    }

    /** Cookies a private or normal tab would send to an address. Usable from any thread, also after the tab has changed. */
    fun cookies(private: Boolean): (String) -> String? {
        val jar = cookieJar(private)
        return { url -> jar?.getCookie(url) }
    }

    /** Null if no private tab is open. */
    fun cookieJar(private: Boolean): CookieManager? =
        if (private) privateProfile?.let(pool::privateCookies) else CookieManager.getInstance()

    private fun privateProfileName(): String =
        privateProfile ?: (WebViewPool.PRIVATE + System.currentTimeMillis()).also { privateProfile = it }

    private fun reportLongPress(wv: WebView): Boolean {
        val hit = wv.hitTestResult
        when (hit.type) {
            WebView.HitTestResult.IMAGE_TYPE -> delegate?.onLongPress(null, hit.extra)
            WebView.HitTestResult.SRC_ANCHOR_TYPE, WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE ->
                wv.requestFocusNodeHref(Handler(Looper.getMainLooper()) {
                    delegate?.onLongPress(it.data.getString("url"), it.data.getString("src"))
                    true
                }.obtainMessage())
            else -> return false // text selection
        }
        return true
    }

    fun setDesktop(tab: TabModel, desktop: Boolean) {
        tab.desktop = desktop
        tab.webView?.let {
            pool.setDesktop(it, desktop)
            it.reload()
        }
    }

    fun applyPrefs() {
        applyToOpenPages()
        refreshScripts()
    }

    private fun applyToOpenPages() {
        _tabs.value.forEach { it.webView?.let(pool::applyPrefs) }
    }

    /** Page tweaks or userscripts changed; open pages follow on their next load. */
    fun refreshScripts() {
        scripts?.refresh()
    }

    fun setHost(wv: WebView, activity: Context?) = pool.setHost(wv, activity)

    /** Arch turned dark or light. A WebView keeps the theme it was made with, so open pages are made anew. */
    fun setNight(night: Boolean) {
        if (pool.setNight(night)) _tabs.value.forEach { if (it.isLive) destroyWebView(it, save = true) }
    }

    private fun touch(id: Long) {
        liveLru.remove(id)
        liveLru.addLast(id)
    }

    private fun enforceCap(keep: Long) {
        while (liveLru.size > maxLive) {
            val evictId = liveLru.firstOrNull { it != keep } ?: break
            tab(evictId)?.let { destroyWebView(it, save = true) }
            liveLru.remove(evictId) // even if the tab is gone, or this loop never ends
        }
    }

    private fun destroyWebView(tab: TabModel, save: Boolean) {
        val wv = tab.webView ?: return
        delegate?.onPermissionGone(tab, null) // while the WebView can still take the answers
        if (save) {
            val b = Bundle()
            wv.saveState(b)
            tab.savedState = b
            tab.scrollY = wv.scrollY
            persist(tab)
        }
        wv.stopLoading()
        (wv.parent as? ViewGroup)?.removeView(wv)
        scripts?.forget(wv)
        wv.removeAllViews()
        wv.destroy()
        tab.webView = null
        tab.log.clear()
        liveLru.remove(tab.id)
    }

    // ---- memory pressure ----

    /** Left the app: save the active tab. Pages stay loaded, or coming back would reload them all. */
    fun onBackgrounded() {
        val tab = currentTab() ?: return
        tab.webView?.let { tab.scrollY = it.scrollY }
        persist(tab)
    }

    /** The system is short of memory: destroy every inactive WebView. */
    fun trimToActive() {
        val active = _activeId.value
        _tabs.value.forEach { if (it.id != active && it.isLive) destroyWebView(it, save = true) }
    }

    /** Called from the Activity's onDestroy(isFinishing): drop everything, release the delegate. */
    fun destroyAll() {
        delegate = null
        _tabs.value.forEach { if (it.isLive) destroyWebView(it, save = true) }
        liveLru.clear()
        httpHosts.clear()
    }

    private fun persist(tab: TabModel) {
        if (tab.isPrivate) return
        val id = tab.id
        val url = tab.url
        val title = tab.title
        val scrollY = tab.scrollY
        scope.launch(Dispatchers.IO) { db.updateTab(id, url, title, scrollY) }
    }

    // ---- WebCallbacks ----

    override fun blocks(pageHost: String?, url: Uri): Boolean {
        if (!prefs.blockAds || prefs.adsAllowedOn(pageHost)) return false
        filters.ensureLoaded() // a WebView worker thread: at a cold start the request waits for the rules
        // A site's own host is never an ad on that site (visiting segment.com has to work), unless the user says so.
        return filters.rules.check(url, UrlUtils.sameSite(pageHost, url.host))
            ?: (url.host != pageHost && blocker.isBlocked(url.host))
    }

    override fun documentReady(tab: TabModel, url: String) {
        val host = UrlUtils.host(url) ?: return
        if (!prefs.blockAds || prefs.adsAllowedOn(host)) return
        val css = filters.rules.css(host)
        if (css.isNotEmpty()) tab.webView?.evaluateJavascript(PageScripts.styleJs(css, "ads"), null)
    }

    /** The rules came after some pages had already asked for them. Main thread. */
    fun rulesLoaded() = _tabs.value.forEach { tab -> tab.webView?.url?.let { documentReady(tab, it) } }

    override fun icon(tab: TabModel, icon: Bitmap) {
        if (!tab.takeIcon(icon)) return
        delegate?.onTabMetaChanged()
        val host = UrlUtils.host(tab.url) ?: return
        if (tab.isPrivate) return
        SiteIcons.remember(host, icon)
        scope.launch(Dispatchers.IO) { runCatching { SiteIcons.save(appContext, host, icon) } } // cosmetic; disk may be full
    }

    override fun rendererGone(tab: TabModel) {
        destroyWebView(tab, save = false)
        tab.savedState = null
        if (tab.id != _activeId.value) return // reloads when selected
        val now = SystemClock.elapsedRealtime()
        if (tab.crashedAt != 0L && now - tab.crashedAt < 30_000) tab.url = HOME // don't loop on a page that always dies
        tab.crashedAt = now
        delegate?.onRendererGone()
    }

    override fun fullscreen(view: View?, callback: WebChromeClient.CustomViewCallback?) {
        delegate?.onFullscreen(view, callback)
    }

    override fun progress(tab: TabModel, progress: Int) {
        delegate?.onProgress(tab.id, progress)
    }

    override fun started(tab: TabModel, url: String) {
        delegate?.onUrlChanged(tab.id, url)
    }

    override fun finished(tab: TabModel, url: String, title: String?) {
        if (!title.isNullOrEmpty()) tab.title = title
        // One-shot scroll restore for a tab we just re-created; never on in-tab navigation.
        val restoreY = tab.pendingScrollY
        if (restoreY > 0) {
            tab.pendingScrollY = 0
            tab.webView?.let { wv -> wv.post { wv.scrollTo(0, restoreY) } }
        }
        delegate?.onUrlChanged(tab.id, url)
        delegate?.onTabMetaChanged()
        if (!tab.isPrivate && url.startsWith("http") && mayLoad(Uri.parse(url))) {
            val label = if (title.isNullOrEmpty()) url else title
            val sy = tab.scrollY
            scope.launch(Dispatchers.IO) {
                db.addHistory(url, label, System.currentTimeMillis())
                db.updateTab(tab.id, url, label, sy)
            }
        }
    }

    override fun title(tab: TabModel, title: String?) {
        delegate?.onTabMetaChanged()
    }

    override fun chooseFiles(
        result: ValueCallback<Array<Uri>>,
        params: WebChromeClient.FileChooserParams,
    ): Boolean = delegate?.chooseFiles(result, params) ?: false

    override fun permission(ask: PermissionAsk) {
        delegate?.onPermission(ask) ?: ask.answer(false)
    }

    override fun permissionGone(tab: TabModel, source: Any) {
        delegate?.onPermissionGone(tab, source)
    }

    override fun openExternal(uri: Uri): Boolean = delegate?.openExternal(uri) ?: false

    companion object {
        const val HOME = "about:blank"
    }
}
