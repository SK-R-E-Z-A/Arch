package com.arch.browser

import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.net.Uri
import android.os.Bundle
import android.text.SpannableString
import android.text.style.ForegroundColorSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.accessibility.AccessibilityManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.annotation.StringRes
import androidx.activity.addCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.PopupMenu
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.marginBottom
import androidx.core.view.marginTop
import androidx.core.view.updateLayoutParams
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import com.arch.browser.data.PageRecord
import com.arch.browser.databinding.ActivityMainBinding
import com.arch.browser.databinding.ItemShortcutBinding
import com.arch.browser.engine.Downloads
import com.arch.browser.engine.PageFile
import com.arch.browser.engine.PageScripts
import com.arch.browser.engine.UserScript
import com.arch.browser.tab.BrowserUiDelegate
import com.arch.browser.tab.PermissionAsk
import com.arch.browser.tab.TabGroups
import com.arch.browser.tab.TabManager
import com.arch.browser.tab.TabModel
import com.arch.browser.tab.WebViewPool
import com.arch.browser.ui.LibraryAdapter
import com.arch.browser.ui.LibraryItem
import com.arch.browser.ui.Look
import com.arch.browser.ui.MenuSheet
import com.arch.browser.ui.Shortcut
import com.arch.browser.ui.TabAdapter
import com.arch.browser.ui.Themes
import com.arch.browser.ui.Unlock
import com.arch.browser.ui.addPasteAndGo
import com.arch.browser.ui.askText
import com.arch.browser.ui.choose
import com.arch.browser.ui.confirm
import com.arch.browser.ui.show
import com.arch.browser.ui.toast
import com.arch.browser.util.BrowsingData
import com.arch.browser.util.ServiceLocator
import com.arch.browser.util.UrlUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.InetAddress

class MainActivity : AppCompatActivity(), BrowserUiDelegate {

    private lateinit var binding: ActivityMainBinding
    private lateinit var tabAdapter: TabAdapter
    private val tabs: TabManager get() = ServiceLocator.tabManager

    private var attachedTabId = -1L
    /** What this screen was built with; see [Look.stamp]. */
    private var look = ""
    private var started = false

    /** A link to open once deferredInit() runs. */
    private var pendingUrl: String? = null

    /** The action of an app-icon shortcut, waiting for the same. */
    private var pendingAction: String? = null

    /** The widget was tapped: put the cursor in the address bar once a blank tab is on screen. */
    private var wantAddress = false

    private val library = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        val url = it.data?.getStringExtra(LibraryActivity.EXTRA_URL) ?: return@registerForActivityResult
        when {
            // Process was killed behind the library: let deferredInit() open it like a cold link.
            !started -> pendingUrl = url
            it.data?.getBooleanExtra(LibraryActivity.EXTRA_NEW_TAB, false) == true -> tabs.newTab(url)
            else -> tabs.loadInActive(url)
        }
    }

    private val tools = PageTools(this) { text, action, onAction -> showSnackbar(getString(text), action, onAction) }

    private val extras = PageExtras(this, tools) { text, action, onAction -> showSnackbar(text, action, onAction) }

    val sitePermissions = SitePermissions(this) { tabs.activeId.value }

    private val pageLogins = PageLogins(this, { tabs.currentTab() }) { text, action, onAction -> showSnackbar(text, action, onAction) }

    private val recent = LibraryAdapter(onOpen = { go(it.url) }, onLongPress = { onLongPress(it.url, null) })
    private val suggestions = LibraryAdapter(onOpen = { go(it.url) }, onLongPress = { onLongPress(it.url, null) })
    private var suggestJob: Job? = null
    private var loading = false
    private var fullscreen = false
    private var keyboardOpen = false
    private var videoCallback: WebChromeClient.CustomViewCallback? = null

    private var fileResult: ValueCallback<Array<Uri>>? = null
    /** Downloads work without it, only unseen; so the answer doesn't matter here. */
    private val notifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) {}
    private val filePicker = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        fileResult?.onReceiveValue(if (it.resultCode == RESULT_OK) pickedUris(it.data) else null)
        fileResult = null
    }

    private val unlock = Unlock(this)
    private val privateLock get() = (application as ArchApplication).privateLock

    private var insecureDialog: AlertDialog? = null
    private var insecureTabId = -1L

    private val hideSnackbar = Runnable { binding.snackbar.visibility = View.GONE }

    private val accessibility by lazy { getSystemService(Context.ACCESSIBILITY_SERVICE) as AccessibilityManager }
    private val touchExploration = AccessibilityManager.TouchExplorationStateChangeListener { layoutPage() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        look = Look.stamp(ServiceLocator.prefs)
        applyLook()
        wireChrome()
        // A recreated Activity still carries its launch intent; don't open that link twice.
        if (savedInstanceState == null) {
            pendingUrl = extractUrl(intent)
            pendingAction = intent.action
            // A new tab on a cold start is the blank page that restore() adds for a link.
            if (pendingAction == AppShortcuts.NEW_TAB || pendingAction == AppShortcuts.SEARCH) {
                pendingUrl = TabManager.HOME
                wantAddress = pendingAction == AppShortcuts.SEARCH
                pendingAction = null
            }
        }
        // Defer every heavy touch (WebView, DB, restore) until the first frame is drawn.
        binding.root.post { deferredInit() }
    }

    private fun deferredInit() {
        if (started) return
        started = true

        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { v, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime()
            )
            v.setPadding(0, bars.top, 0, bars.bottom)
            keyboardOpen = insets.isVisible(WindowInsetsCompat.Type.ime())
            if (keyboardOpen) binding.webContainer.show()
            layoutPage()
            insets
        }
        // The first insets pass ran before this listener existed; ask for another.
        ViewCompat.requestApplyInsets(binding.root)

        WebViewPool.configureStatics()
        lifecycleScope.launch(Dispatchers.IO) {
            ServiceLocator.contentBlocker.ensureLoaded()
            ServiceLocator.filters.ensureLoaded()
            withContext(Dispatchers.Main) { tabs.rulesLoaded() }
            ServiceLocator.filters.refreshOld()
        }

        tabAdapter = TabAdapter(
            onSelect = { id -> tabs.select(id); closeSheet() },
            onClose = ::closeTab,
            onTabMenu = ::showTabGroupMenu,
            onGroupMenu = ::showGroupMenu,
        )
        binding.rvTabs.layoutManager = LinearLayoutManager(this)
        binding.rvTabs.adapter = tabAdapter
        binding.homeRecent.layoutManager = LinearLayoutManager(this)
        binding.homeRecent.adapter = recent
        // Best match next to the keyboard, where the thumb is.
        binding.suggestions.layoutManager = LinearLayoutManager(this, LinearLayoutManager.VERTICAL, !ServiceLocator.prefs.barTop)
        binding.suggestions.adapter = suggestions
        binding.btnNewPrivate.visibility = if (tabs.supportsPrivate) View.VISIBLE else View.GONE

        tabs.delegate = this
        tabs.setNight(Themes.isNight(this))
        ServiceLocator.pageScripts.host = scriptHost
        observeState()
        // The job outlives this Activity, so it must not hold it.
        val app = applicationContext
        // A cold-launch link goes in too, so it opens with the saved tabs (no stray blank one).
        tabs.restore(pendingUrl) {
            if (ServiceLocator.prefs.clearOnStart) BrowsingData.clear(app)
            ServiceLocator.pageScripts.load() // before the first page, or it would miss them
        }
        runAction(pendingAction)
        val private = tabs.supportsPrivate
        lifecycleScope.launch(Dispatchers.IO) { AppShortcuts.publish(app, private) }
    }

    private fun runAction(action: String?) {
        when (action) {
            AppShortcuts.NEW_TAB -> tabs.newTab()
            AppShortcuts.PRIVATE_TAB -> if (tabs.supportsPrivate) tabs.newTab(private = true) else return
            AppShortcuts.SCAN -> extras.scan()
            AppShortcuts.SEARCH -> {
                wantAddress = true
                tabs.newTab()
            }
            else -> return
        }
        closeSheet()
    }

    /** The parts of the Customize screen that are layout rather than theme. */
    private fun applyLook() {
        val prefs = ServiceLocator.prefs
        val bar = resources.getDimensionPixelSize(R.dimen.library_bar)
        if (prefs.barTop) {
            listOf(binding.toolbar, binding.findBar, binding.progress).forEach {
                it.updateLayoutParams<FrameLayout.LayoutParams> { gravity = Gravity.TOP }
            }
            listOf(binding.webContainer, binding.homeOverlay, binding.suggestions, binding.progress).forEach {
                it.updateLayoutParams<ViewGroup.MarginLayoutParams> { bottomMargin = 0; topMargin = bar }
            }
            binding.pullHint.updateLayoutParams<ViewGroup.MarginLayoutParams> { topMargin = bar }
            binding.webContainer.atTop = true
        }
        binding.btnBack.visibility = if (prefs.showBack) View.VISIBLE else View.GONE
        binding.homeTitle.visibility = if (prefs.homeName) View.VISIBLE else View.GONE
        binding.homeSearch.visibility = if (prefs.homeSearch) View.VISIBLE else View.GONE
    }

    private fun wireChrome() {
        binding.btnBack.setOnClickListener { currentWebView()?.takeIf { it.canGoBack() }?.goBack() }
        binding.btnReload.setOnClickListener {
            if (loading) currentWebView()?.stopLoading() else currentWebView()?.reload()
        }
        binding.btnSite.setOnClickListener {
            tabs.currentTab()?.takeIf { it.url.startsWith("http") }?.let { tools.pageInfo(it.webView, it) }
        }
        binding.homeSearch.setOnClickListener { focusAddress() }
        binding.webContainer.bars = listOf(binding.toolbar, binding.progress)
        binding.webContainer.onPull = ::showPull
        binding.webContainer.onReload = { currentWebView()?.takeIf { it.url?.startsWith("http") == true }?.reload() }
        binding.toolbar.onSideways = ::stepTab
        binding.toolbar.onUp = ::openSheet
        binding.videoContainer.page = ::shownWebView
        binding.urlBar.addPasteAndGo { go(ServiceLocator.prefs.toUrl(it)) }
        binding.btnTabs.setOnClickListener { openSheet() }
        binding.btnMenu.setOnClickListener { showMenu() }
        binding.btnNewTab.setOnClickListener { tabs.newTab(); closeSheet() }
        binding.btnCloseSheet.setOnClickListener { closeSheet() }
        binding.btnNewPrivate.setOnClickListener { tabs.newTab(private = true); closeSheet() }
        binding.btnSheetMenu.setOnClickListener { showTabsMenu(it) }
        wireFindBar()
        binding.btnLockedTabs.setOnClickListener { openSheet() }
        binding.btnUnlock.setOnClickListener {
            unlock.run(title = R.string.private_unlock, again = true) {
                privateLock.locked = false
                showLock()
                if (isSheetOpen()) refreshSheet()
            }
        }
        binding.urlBar.setOnEditorActionListener { _, actionId, event ->
            // A keyboard's Enter comes as a key event without an action, once down and once up.
            val enter = event?.keyCode == KeyEvent.KEYCODE_ENTER
            if (actionId == EditorInfo.IME_ACTION_GO || actionId == EditorInfo.IME_ACTION_DONE ||
                actionId == EditorInfo.IME_ACTION_SEARCH || enter
            ) {
                if (!enter || event?.action == KeyEvent.ACTION_DOWN) submitOmnibox()
                true
            } else false
        }
        binding.urlBar.setOnFocusChangeListener { _, hasFocus ->
            val url = tabs.currentTab()?.url.orEmpty()
            if (hasFocus) {
                binding.webContainer.show()
                // At rest the bar shows the site; editing needs the whole address.
                binding.urlBar.setText(if (url == TabManager.HOME) "" else url)
                binding.urlBar.selectAll()
                lookUp(listOf(ServiceLocator.prefs.toUrl("a b")))
            } else {
                binding.suggestions.visibility = View.GONE
                tabs.currentTab()?.let(::updateOmnibox)
            }
        }
        binding.urlBar.doAfterTextChanged { if (binding.urlBar.hasFocus()) suggest(it.toString().trim()) }

        onBackPressedDispatcher.addCallback(this) {
            when {
                binding.videoContainer.visibility == View.VISIBLE -> leaveVideo()
                binding.urlBar.hasFocus() -> stopEditing()
                binding.findBar.visibility == View.VISIBLE -> closeFind()
                isSheetOpen() -> closeSheet()
                binding.privateLock.visibility == View.VISIBLE -> moveTaskToBack(true)
                fullscreen -> setFullscreen(false)
                currentWebView()?.canGoBack() == true -> currentWebView()?.goBack()
                else -> moveTaskToBack(true)
            }
        }
    }

    // ---- state observation ----

    private fun observeState() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch { tabs.tabs.collect { onTabsChanged(it) } }
                launch { tabs.activeId.collect { attachActive(it) } }
                launch { ServiceLocator.downloads.finished.collect(::onDownloadFinished) }
            }
        }
    }

    private fun onTabsChanged(list: List<TabModel>) {
        binding.tvTabCount.text = list.size.toString()
        if (list.isNotEmpty() && list.none { it.isPrivate }) privateLock.locked = false
        if (isSheetOpen()) refreshSheet()
    }

    private fun attachActive(id: Long) {
        val tab = tabs.tab(id) ?: return
        // A video doesn't outlive its tab on screen. Before the new page goes in: leaving talks to the old one.
        // The same id comes again on every return to Arch, which must not end the video.
        if (id != attachedTabId && binding.videoContainer.visibility == View.VISIBLE) leaveVideo()
        closeFind()
        stopEditing()
        val wv = ensureAttached(tab)
        updateOmnibox(tab)
        toggleHome(tab.url)
        showProgress(wv.progress)
        binding.webContainer.show()
        binding.tvTabCount.text = tabs.tabs.value.size.toString()
        sitePermissions.tabChanged()
        extras.tabChanged()
        showLock()
        takeAddress()
    }

    /** The keyboard only comes up for a window that has focus, and a tab change would close it again. */
    private fun takeAddress() {
        if (!wantAddress || !hasWindowFocus() || tabs.currentTab()?.url != TabManager.HOME) return
        wantAddress = false
        binding.urlBar.post(::focusAddress)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && started) takeAddress()
    }

    /** Cover a locked private tab, and keep private pages out of screenshots and the recent apps list. */
    private fun showLock() {
        val private = tabs.currentTab()?.isPrivate == true
        val locked = private && privateLock.locked
        if (locked) {
            if (binding.videoContainer.visibility == View.VISIBLE) leaveVideo()
            closeFind()
            stopEditing()
            binding.snackbar.visibility = View.GONE
        }
        // Not just covered: an invisible page can't be read out, focused or typed into either.
        binding.content.visibility = if (locked) View.INVISIBLE else View.VISIBLE
        binding.privateLock.visibility = if (locked) View.VISIBLE else View.GONE
        if (private && ServiceLocator.prefs.lockPrivate) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
    }

    private fun ensureAttached(tab: TabModel): WebView {
        val wv = tabs.webViewFor(tab)
        if (binding.webContainer.getChildAt(0) !== wv) {
            detachWebView()
            (wv.parent as? ViewGroup)?.removeView(wv)
            tabs.setHost(wv, this)
            binding.webContainer.addView(
                wv,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
            )
        }
        attachedTabId = tab.id
        return wv
    }

    /** Take the live WebView out of this window and make it let go of this Activity. */
    private fun detachWebView() {
        shownWebView()?.let { tabs.setHost(it, null) }
        binding.webContainer.removeAllViews()
    }

    // ---- omnibox ----

    private fun submitOmnibox() {
        val raw = binding.urlBar.text?.toString().orEmpty()
        if (raw.isBlank()) return
        go(ServiceLocator.prefs.toUrl(raw))
    }

    /** Open [url] in the current tab. */
    private fun go(url: String) {
        if (url.startsWith("https://", true) && UserScript.isScriptUrl(url)) {
            stopEditing()
            ScriptsActivity.install(this, url)
            return
        }
        val tab = tabs.currentTab() ?: return
        val existed = tab.isLive
        tab.url = url
        tab.savedState = null
        val wv = ensureAttached(tab)
        if (existed) tabs.load(wv, url) // a freshly created WebView already loaded tab.url
        toggleHome(url)
        stopEditing()
    }

    private fun focusAddress() {
        binding.urlBar.requestFocus()
        inputMethods().showSoftInput(binding.urlBar, 0)
    }

    private fun stopEditing() {
        binding.urlBar.clearFocus()
        inputMethods().hideSoftInputFromWindow(binding.urlBar.windowToken, 0)
    }

    private fun suggest(query: String) {
        suggestJob?.cancel()
        if (query.isEmpty() || query == tabs.currentTab()?.url) {
            binding.suggestions.visibility = View.GONE
            return
        }
        suggestJob = lifecycleScope.launch {
            val pages = withContext(Dispatchers.IO) { ServiceLocator.database.suggest(query, 6) }
            suggestions.submit(pages.map { LibraryItem.Page(it) })
            binding.suggestions.visibility = if (pages.isEmpty()) View.GONE else View.VISIBLE
        }
    }

    /** Resolve hosts likely to be opened next. On a slow network a lookup costs a second or more. */
    private fun lookUp(urls: List<String>) {
        lifecycleScope.launch(Dispatchers.IO) {
            urls.mapNotNull(UrlUtils::host).distinct().forEach { runCatching { InetAddress.getByName(it) } }
        }
    }

    private fun updateOmnibox(tab: TabModel) {
        if (binding.urlBar.hasFocus()) return
        binding.urlBar.setText(UrlUtils.displayLabel(tab.url))
        val web = tab.url.startsWith("http")
        binding.btnReload.visibility = if (web) View.VISIBLE else View.GONE
        binding.btnSite.setImageResource(
            when {
                tab.isPrivate -> R.drawable.ic_private
                !web -> R.drawable.ic_search
                tab.url.startsWith("https:") -> R.drawable.ic_lock
                else -> R.drawable.ic_warning
            }
        )
    }

    private fun toggleHome(url: String) {
        val home = url.isEmpty() || url == TabManager.HOME
        val private = tabs.currentTab()?.isPrivate == true
        binding.homeOverlay.visibility = if (home) View.VISIBLE else View.GONE
        if (home) lifecycleScope.launch { fillHome(private) }
    }

    private suspend fun fillHome(private: Boolean) {
        val db = ServiceLocator.database
        val (saved, visited) = withContext(Dispatchers.IO) {
            if (private) emptyList<PageRecord>() to emptyList() else db.bookmarks().take(4) to db.recent(4)
        }
        binding.homeTitle.text = if (private) getString(R.string.private_title) else wordmark()
        binding.homePrivate.visibility = if (private) View.VISIBLE else View.GONE
        // Until something is pinned, the first bookmarks stand in.
        val pinned = if (private) emptyList() else ServiceLocator.prefs.pinned()
        val sites = pinned.ifEmpty { saved.map { it.url to it.title } }
        showShortcuts(if (ServiceLocator.prefs.homeSites) sites else emptyList())
        val shown = if (ServiceLocator.prefs.homeRecent) visited else emptyList()
        binding.homeRecentTitle.visibility = if (shown.isEmpty()) View.GONE else View.VISIBLE
        recent.submit(shown.map { LibraryItem.Page(it) })
        lookUp(pinned.map { it.first }.ifEmpty { saved.map { it.url } })
    }

    /** "Arch." with the dot in the accent colour. */
    private fun wordmark(): CharSequence {
        val accent = TypedValue().also { theme.resolveAttribute(R.attr.archAccent, it, true) }.data
        val name = getString(R.string.app_name)
        return SpannableString("$name.").apply { setSpan(ForegroundColorSpan(accent), name.length, length, 0) }
    }

    /** Tiles of the start page, four to a row. */
    private fun showShortcuts(sites: List<Pair<String, String>>) {
        binding.homeShortcuts.visibility = if (sites.isEmpty()) View.GONE else View.VISIBLE
        binding.homeShortcuts.removeAllViews()
        for (chunk in sites.chunked(4)) {
            val row = LinearLayout(this)
            binding.homeShortcuts.addView(row, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            for ((url, title) in chunk) {
                val b = ItemShortcutBinding.inflate(layoutInflater, row, true)
                b.site.show(url)
                b.label.text = title.ifEmpty { UrlUtils.displayLabel(url) }
                b.root.setOnClickListener { go(url) }
                b.root.setOnLongClickListener { onLongPress(url, null); true }
            }
            // A second row keeps the tile width of the first.
            if (sites.size > 4) repeat(4 - chunk.size) { row.addView(View(this), LinearLayout.LayoutParams(0, 0, 1f)) }
        }
    }

    private fun togglePin(url: String, title: String = "") {
        val prefs = ServiceLocator.prefs
        val was = prefs.isPinned(url)
        val done = prefs.togglePin(url, title)
        showSnackbar(
            getString(
                when {
                    !done -> R.string.pins_full
                    was -> R.string.unpinned
                    else -> R.string.pinned
                }
            )
        )
        if (binding.homeOverlay.visibility == View.VISIBLE) toggleHome(TabManager.HOME)
    }

    private fun showPull(amount: Float) {
        binding.pullHint.visibility = if (amount > 0f) View.VISIBLE else View.GONE
        binding.pullHint.translationY = amount * 64 * resources.displayMetrics.density
        binding.pullHint.rotation = amount * 270
        // Faint until letting go will reload.
        binding.pullHint.alpha = if (amount >= 1f) 1f else 0.3f + amount * 0.4f
    }

    // ---- find in page ----

    private fun wireFindBar() {
        binding.findText.doAfterTextChanged { currentWebView()?.findAllAsync(it.toString()) }
        binding.findText.setOnEditorActionListener { _, _, _ -> currentWebView()?.findNext(true); true }
        binding.findNext.setOnClickListener { currentWebView()?.findNext(true) }
        binding.findPrevious.setOnClickListener { currentWebView()?.findNext(false) }
        binding.findClose.setOnClickListener { closeFind() }
    }

    private fun openFind() {
        val wv = currentWebView() ?: return
        wv.setFindListener { active, count, _ ->
            binding.findCount.text = if (binding.findText.text.isEmpty()) "" else "${if (count == 0) 0 else active + 1}/$count"
        }
        binding.toolbar.visibility = View.GONE
        binding.findBar.visibility = View.VISIBLE
        binding.findText.requestFocus()
        inputMethods().showSoftInput(binding.findText, 0)
    }

    private fun closeFind() {
        if (binding.findBar.visibility != View.VISIBLE) return
        inputMethods().hideSoftInputFromWindow(binding.findText.windowToken, 0)
        shownWebView()?.clearMatches()
        binding.findText.setText("")
        binding.findBar.visibility = View.GONE
        binding.toolbar.visibility = if (fullscreen) View.GONE else View.VISIBLE
        binding.webContainer.show()
    }

    // ---- full screen ----

    private fun setFullscreen(on: Boolean) {
        fullscreen = on
        binding.toolbar.visibility = if (on) View.GONE else View.VISIBLE
        layoutPage()
        showSystemBars(!on)
        if (on) showSnackbar(getString(R.string.exit_full_screen))
    }

    /** Whether the page ends above the bar or runs on below it. Never called while scrolling. */
    private fun layoutPage() {
        // TalkBack would still find buttons that are out of sight, so for it the bar stays.
        val hides = ServiceLocator.prefs.autoHide && !fullscreen && !accessibility.isTouchExplorationEnabled
        val bar = resources.getDimensionPixelSize(R.dimen.library_bar)
        // While typing into a page the bar stays, and must not cover the field.
        setBarMargin(binding.webContainer, if (fullscreen || (hides && !keyboardOpen)) 0 else bar)
        setBarMargin(binding.progress, if (fullscreen) 0 else bar)
        binding.webContainer.active = hides
    }

    private fun setBarMargin(view: View, margin: Int) {
        val top = ServiceLocator.prefs.barTop
        if ((if (top) view.marginTop else view.marginBottom) == margin) return
        view.updateLayoutParams<ViewGroup.MarginLayoutParams> { if (top) topMargin = margin else bottomMargin = margin }
    }

    private fun showSystemBars(show: Boolean) {
        WindowInsetsControllerCompat(window, binding.root).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            if (show) show(WindowInsetsCompat.Type.systemBars()) else hide(WindowInsetsCompat.Type.systemBars())
        }
    }

    override fun onFullscreen(view: View?, callback: WebChromeClient.CustomViewCallback?) {
        binding.videoContainer.removeAllViews()
        videoCallback = callback
        view?.let(binding.videoContainer::addView)
        binding.videoContainer.visibility = if (view != null) View.VISIBLE else View.GONE
        if (view != null) extras.videoShown(currentWebView())
        showSystemBars(view == null && !fullscreen)
    }

    /** Tell the page to leave video full screen; it answers through [onFullscreen]. */
    private fun leaveVideo() {
        val callback = videoCallback
        onFullscreen(null, null)
        callback?.onCustomViewHidden()
    }

    // ---- menu ----

    private fun showMenu() {
        val tab = tabs.currentTab() ?: return
        lifecycleScope.launch {
            val bookmarked = withContext(Dispatchers.IO) { ServiceLocator.database.isBookmarked(tab.url) }
            if (!isFinishing) menu(tab, bookmarked).show()
        }
    }

    private fun menu(tab: TabModel, bookmarked: Boolean): MenuSheet {
        val wv = tab.webView
        val url = tab.url
        val web = wv != null && url.startsWith("http")
        val prefs = ServiceLocator.prefs
        val host = UrlUtils.host(url)
        val blocking = prefs.blockAds && !prefs.adsAllowedOn(host)
        val saveLabel = if (bookmarked) R.string.action_unbookmark else R.string.action_bookmark
        val quick = listOf(
            MenuSheet.Action(R.drawable.ic_forward, R.string.forward, enabled = wv?.canGoForward() == true) { wv?.goForward() },
            MenuSheet.Action(R.drawable.ic_bookmark, saveLabel, on = bookmarked, enabled = web) { toggleBookmark(url, tab.title) },
            MenuSheet.Action(R.drawable.ic_search, R.string.find, enabled = web) { openFind() },
            MenuSheet.Action(R.drawable.ic_share, R.string.action_share, enabled = web) { tools.share(url) },
            MenuSheet.Action(R.drawable.ic_link, R.string.action_copy, enabled = web) { tools.copy(url) },
        )
        val tiles = buildList {
            add(MenuSheet.Action(R.drawable.ic_add, R.string.new_tab) { tabs.newTab() })
            if (tabs.supportsPrivate) {
                add(MenuSheet.Action(R.drawable.ic_private, R.string.private_tab) { tabs.newTab(private = true) })
            }
            add(MenuSheet.Action(R.drawable.ic_bookmark, R.string.bookmarks) { openLibrary(history = false) })
            add(MenuSheet.Action(R.drawable.ic_history, R.string.history) { openLibrary(history = true) })
            add(MenuSheet.Action(R.drawable.ic_download, R.string.downloads) { tools.downloads() })
            if (web) {
                if (prefs.blockAds && host != null) {
                    add(MenuSheet.Action(R.drawable.ic_shield, R.string.block_ads, on = blocking) {
                        prefs.setAdsAllowed(host, blocking)
                        wv?.reload()
                    })
                }
                add(MenuSheet.Action(R.drawable.ic_desktop, R.string.desktop_site, on = tab.desktop) {
                    tabs.setDesktop(tab, !tab.desktop)
                })
                add(MenuSheet.Action(R.drawable.ic_text_size, R.string.text_size) { chooseTextSize() })
                add(MenuSheet.Action(R.drawable.ic_speak, R.string.read_aloud, on = tools.isReading) {
                    if (tools.isReading) tools.stopReading() else tools.readAloud(wv!!)
                })
                add(MenuSheet.Action(R.drawable.ic_translate, R.string.translate) { go(tools.translated(url)) })
                add(MenuSheet.Action(R.drawable.ic_pdf, R.string.save_pdf) { tools.print(wv!!, tab.title) })
                add(MenuSheet.Action(R.drawable.ic_home, R.string.add_to_home) { tools.addToHome(tab) })
                add(MenuSheet.Action(R.drawable.ic_fullscreen, R.string.full_screen) { setFullscreen(true) })
            }
            add(MenuSheet.Action(R.drawable.ic_page_tools, R.string.page_tools) {
                choose(getString(R.string.page_tools), pageTools(tab))
            })
            add(MenuSheet.Action(R.drawable.ic_ai, R.string.scripts_ai_title) {
                startActivity(Intent(this@MainActivity, AiActivity::class.java))
            })
            add(MenuSheet.Action(R.drawable.ic_settings, R.string.settings) {
                startActivity(Intent(this@MainActivity, SettingsActivity::class.java))
            })
        }
        val hidden = prefs.hiddenTiles.split(' ')
        return MenuSheet(this, quick, tiles.filterNot { resources.getResourceEntryName(it.label) in hidden })
    }

    /** The lines behind the "Page tools" tile. */
    private fun pageTools(tab: TabModel): List<Pair<String, () -> Unit>> = buildList {
        val wv = tab.webView
        if (wv != null && tab.url.startsWith("http")) {
            val pin = if (ServiceLocator.prefs.isPinned(tab.url)) R.string.unpin else R.string.pin
            add(getString(pin) to { togglePin(tab.url, tab.title) })
            add(getString(R.string.offline_save) to { saveOffline(tab, wv) })
            addAll(extras.list(tab, wv))
        }
        add(getString(R.string.offline_title) to { startActivity(Intent(this@MainActivity, OfflineActivity::class.java)) })
        addAll(pageLogins.list(tab))
        add(getString(R.string.page_qr_title) to { extras.scan() })
        if (wv != null && ServiceLocator.pageScripts.hasCommands(wv)) add(getString(R.string.scripts_commands) to {
            ServiceLocator.pageScripts.commands(wv) { list ->
                if (list.isEmpty()) toast(R.string.scripts_no_commands)
                else choose(getString(R.string.scripts_commands), list.map { it.label to it.run })
            }
        })
        add(getString(R.string.scripts_title) to { startActivity(Intent(this@MainActivity, ScriptsActivity::class.java)) })
    }

    private fun saveOffline(tab: TabModel, wv: WebView) {
        val pages = offlinePages()
        val file = pages.newFile()
        // Taken now: the tab may be elsewhere by the time the archive is written.
        val url = tab.url
        val title = tab.title
        wv.saveWebArchive(file.path, false) { written ->
            if (written != null) pages.keep(file, url, title) else file.delete()
            showSnackbar(getString(if (written != null) R.string.offline_saved else R.string.offline_failed))
        }
    }

    private fun openLibrary(history: Boolean) = library.launch(LibraryActivity.intent(this, history))

    private fun chooseTextSize() {
        val sizes = listOf(80, 100, 120, 140, 160, 200)
        AlertDialog.Builder(this)
            .setTitle(R.string.text_size)
            .setSingleChoiceItems(sizes.map { "$it%" }.toTypedArray(), sizes.indexOf(ServiceLocator.prefs.textZoom)) { d, i ->
                ServiceLocator.prefs.textZoom = sizes[i]
                tabs.applyPrefs()
                d.dismiss()
            }
            .show()
    }

    private fun toggleBookmark(url: String, title: String) {
        if (!url.startsWith("http")) return
        lifecycleScope.launch {
            val db = ServiceLocator.database
            val now = System.currentTimeMillis()
            val added = withContext(Dispatchers.IO) {
                val add = !db.isBookmarked(url)
                if (add) db.addBookmark(url, title, now) else db.removeBookmark(url)
                add
            }
            showSnackbar(getString(if (added) R.string.bookmark_added else R.string.bookmark_removed))
        }
    }

    // ---- tab switcher sheet ----

    private fun openSheet() {
        refreshSheet()
        binding.rvTabs.scrollToPosition(tabAdapter.position(tabs.activeId.value).coerceAtLeast(0))
        binding.tabSheet.visibility = View.VISIBLE
        binding.tabSheet.alpha = 0f
        binding.tabSheet.animate().alpha(1f).setDuration(140).start()
    }

    private fun closeSheet() {
        if (!isSheetOpen()) return
        binding.tabSheet.animate().alpha(0f).setDuration(120)
            .withEndAction { binding.tabSheet.visibility = View.GONE }.start()
    }

    /** Go to the tab [step] places further, round and round. */
    private fun stepTab(step: Int) {
        val list = TabGroups.order(tabs.tabs.value)
        if (list.size < 2) return
        tabs.select(list[(list.indexOfFirst { it.id == tabs.activeId.value } + step).mod(list.size)].id)
    }

    private fun isSheetOpen(): Boolean = binding.tabSheet.visibility == View.VISIBLE

    private fun refreshSheet() {
        val list = tabs.tabs.value
        binding.sheetTitle.text = resources.getQuantityString(R.plurals.tab_count, list.size, list.size)
        tabAdapter.hidePrivate = privateLock.locked
        tabAdapter.submit(list, tabs.activeId.value)
    }

    private fun closeTab(id: Long) {
        val private = tabs.tab(id)?.isPrivate == true
        tabs.closeTab(id)
        refreshSheet()
        if (!private) showSnackbar(getString(R.string.tab_closed), R.string.undo) { tabs.reopenClosed() }
    }

    /** Long press on a tab: which group it belongs to. */
    private fun showTabGroupMenu(tab: TabModel) {
        fun move(name: String) {
            tabs.setGroup(tab.id, name)
            refreshSheet()
        }
        val names = tabs.tabs.value.filter { it.isPrivate == tab.isPrivate }.map { it.group }
            .filter { it.isNotEmpty() && it != tab.group }.distinct()
        choose(getString(R.string.group_move), buildList {
            add(getString(R.string.group_new) to { askText(getString(R.string.group_new), hint = getString(R.string.group_name)) { move(it) } })
            names.forEach { name -> add(name to { move(name) }) }
            if (tab.group.isNotEmpty()) add(getString(R.string.group_remove) to { move("") })
        })
    }

    private fun showGroupMenu(members: List<TabModel>) {
        val name = members[0].group
        fun rename(to: String) {
            members.forEach { tabs.setGroup(it.id, to) }
            refreshSheet()
        }
        choose(getString(R.string.group_header, name, members.size), listOf(
            getString(R.string.group_new_tab) to { tabs.newTab(private = members[0].isPrivate, group = name); closeSheet() },
            getString(R.string.group_rename) to {
                askText(getString(R.string.group_rename), name) { if (it.isNotEmpty()) rename(it) }
            },
            getString(R.string.group_ungroup) to { rename("") },
            getString(R.string.group_close) to {
                confirm(getString(R.string.group_close), resources.getQuantityString(R.plurals.tab_count, members.size, members.size), R.string.group_close_ok) {
                    // The one on screen last, so no neighbour gets loaded on the way.
                    members.sortedBy { it.id == tabs.activeId.value }.forEach { tabs.closeTab(it.id) }
                    refreshSheet()
                }
            },
        ))
    }

    private fun showTabsMenu(anchor: View) {
        val active = tabs.currentTab() ?: return
        val actions = listOf(
            R.string.duplicate_tab to { tabs.newTab(active.url, active.isPrivate, group = active.group); closeSheet() },
            R.string.reopen_tab to { tabs.reopenClosed(); closeSheet() },
            R.string.close_others to { tabs.closeOthers(active.id); refreshSheet() },
            R.string.close_all to { tabs.closeAll(); closeSheet() },
        )
        PopupMenu(this, anchor).apply {
            actions.forEachIndexed { i, (label, _) -> menu.add(0, i, i, label) }
            setOnMenuItemClickListener { actions[it.itemId].second(); true }
            show()
        }
    }

    // ---- BrowserUiDelegate ----

    override fun onProgress(tabId: Long, progress: Int) {
        if (tabId != tabs.activeId.value) return
        val done = loading && progress == 100 // once per load, for the password offer
        showProgress(progress)
        if (done) pageLogins.offer()
    }

    private fun showProgress(progress: Int) {
        val now = progress < 100
        binding.progress.progress = progress
        binding.progress.visibility = if (now && binding.homeOverlay.visibility != View.VISIBLE) View.VISIBLE else View.GONE
        if (now == loading) return
        loading = now
        if (now) binding.webContainer.show()
        binding.btnReload.setImageResource(if (now) R.drawable.ic_close else R.drawable.ic_reload)
        binding.btnReload.contentDescription = getString(if (now) R.string.stop else R.string.action_reload)
    }

    override fun onUrlChanged(tabId: Long, url: String) {
        if (tabId != tabs.activeId.value) return
        tabs.tab(tabId)?.let { updateOmnibox(it) }
        toggleHome(url)
    }

    override fun onTabMetaChanged() {
        if (isSheetOpen()) refreshSheet()
    }

    override fun onRendererGone() {
        onFullscreen(null, null) // a dead page can't be asked to leave
        attachActive(tabs.activeId.value)
        showSnackbar(getString(R.string.page_crashed))
    }

    /** Long press on a link and/or image of a page, or on a saved page. Both come from the web: open http(s) only. */
    override fun onLongPress(link: String?, image: String?) {
        fun web(url: String?) = url?.takeIf { it.startsWith("http:") || it.startsWith("https:") }
        val private = tabs.currentTab()?.isPrivate == true
        // A link opened from a grouped tab belongs with it.
        val group = tabs.currentTab()?.group.orEmpty()
        val actions = buildList<Pair<Int, () -> Unit>> {
            web(link)?.let { url ->
                add(R.string.open_background to {
                    tabs.newTab(url, private, background = true, group = group)
                    showSnackbar(getString(R.string.opened_background))
                })
                if (!private && tabs.supportsPrivate) add(R.string.open_private to { tabs.newTab(url, private = true) })
                add(R.string.action_copy to { tools.copy(url) })
                add(R.string.action_share to { tools.share(url) })
                add((if (ServiceLocator.prefs.isPinned(url)) R.string.unpin else R.string.pin) to { togglePin(url) })
            }
            web(image)?.let { url ->
                add(R.string.open_image to { tabs.newTab(url, private) })
                add(R.string.save_image to { onDownload(url, currentWebView()?.settings?.userAgentString, null, null) })
                add(R.string.share_image to { tools.share(url) })
            }
        }
        if (actions.isEmpty() || isFinishing) return
        AlertDialog.Builder(this)
            .setTitle((web(link) ?: image).orEmpty().take(120))
            .setItems(actions.map { getString(it.first) }.toTypedArray()) { _, i -> actions[i].second() }
            .show()
    }

    override fun onInsecure(tabId: Long, httpUrl: Uri, secureFailed: Boolean) {
        // One blocked load can be reported by several WebView callbacks; ask once.
        if (isFinishing || (insecureDialog?.isShowing == true && insecureTabId == tabId)) return
        insecureDialog?.cancel() // another tab's question: decline it rather than leave a blank page
        insecureTabId = tabId
        val message = if (secureFailed) R.string.insecure_failed_message else R.string.insecure_message
        insecureDialog = AlertDialog.Builder(this)
            .setTitle(R.string.insecure_title)
            .setMessage(getString(message, httpUrl.host.orEmpty()))
            .setPositiveButton(R.string.insecure_back) { d, _ -> d.cancel() }
            .setNegativeButton(R.string.insecure_open) { _, _ -> tabs.openInsecure(tabId, httpUrl) }
            .setOnCancelListener { tabs.declineInsecure(tabId, httpUrl, secureFailed) }
            .show()
    }

    override fun onPermission(ask: PermissionAsk) = sitePermissions.ask(ask)

    override fun onPermissionGone(tab: TabModel, source: Any?) = sitePermissions.withdraw(tab, source)

    override fun onDownload(url: String, userAgent: String?, contentDisposition: String?, mimeType: String?, tab: TabModel?) {
        val from = tab ?: tabs.currentTab()
        val private = from?.isPrivate == true
        when {
            url.startsWith("data:", ignoreCase = true) -> savePageFile { ServiceLocator.downloads.saveData(url, private) }
            url.startsWith("blob:", ignoreCase = true) -> {
                val wv = from?.webView
                if (wv == null || !PageFile.readable(url, wv.url)) showSnackbar(getString(R.string.download_unsupported))
                else savePageFile { PageFile.save(wv, url, private, ServiceLocator.downloads) }
            }
            else -> startDownload(url, userAgent, contentDisposition, mimeType, private)
        }
    }

    /** Success is told by [onDownloadFinished]. */
    private fun savePageFile(save: suspend () -> Downloads.Item?) {
        askNotifications()
        lifecycleScope.launch { if (save() == null) showSnackbar(getString(R.string.downloads_page_file_failed)) }
    }

    private fun startDownload(url: String, userAgent: String?, contentDisposition: String?, mimeType: String?, private: Boolean, suggested: String = "") {
        if (!tabs.mayLoad(Uri.parse(url))) {
            showSnackbar(getString(R.string.insecure_download))
            return
        }
        val name = ServiceLocator.downloads.start(url, userAgent, contentDisposition, mimeType, private, suggested, tabs.cookies(private))
        if (name != null) askNotifications()
        showSnackbar(
            if (name == null) getString(R.string.download_unsupported)
            else getString(R.string.download_started, name)
        )
    }

    private fun askNotifications() {
        val permission = "android.permission.POST_NOTIFICATIONS"
        if (android.os.Build.VERSION.SDK_INT < 33 || ServiceLocator.prefs.askedNotifications) return
        if (checkSelfPermission(permission) == android.content.pm.PackageManager.PERMISSION_GRANTED) return
        ServiceLocator.prefs.askedNotifications = true
        notifications.launch(permission)
    }

    private fun onDownloadFinished(item: Downloads.Item) {
        if (item.state == Downloads.State.FAILED) {
            showSnackbar(getString(R.string.download_failed, item.name), R.string.downloads) { tools.downloads() }
        } else {
            showSnackbar(getString(R.string.download_done, item.name), R.string.open) { tools.start(ServiceLocator.downloads.view(item)) }
        }
    }

    private val scriptHost = object : PageScripts.Host {
        override fun copy(text: String) = tools.copy(text)
        override fun openTab(url: String, background: Boolean) = tabs.newTab(url, background = background)
        override fun download(url: String, name: String) =
            startDownload(url, currentWebView()?.settings?.userAgentString, null, null, private = false, suggested = name)
    }

    override fun chooseFiles(
        result: ValueCallback<Array<Uri>>,
        params: WebChromeClient.FileChooserParams,
    ): Boolean {
        fileResult?.onReceiveValue(null) // the page must get an answer for every request
        fileResult = result
        // The picker takes MIME types only; for extensions or several types show everything.
        val type = params.acceptTypes.singleOrNull()?.takeIf { '/' in it } ?: "*/*"
        val pick = Intent(Intent.ACTION_GET_CONTENT)
            .addCategory(Intent.CATEGORY_OPENABLE)
            .setType(type)
            .putExtra(
                Intent.EXTRA_ALLOW_MULTIPLE,
                params.mode == WebChromeClient.FileChooserParams.MODE_OPEN_MULTIPLE,
            )
        return try {
            filePicker.launch(pick)
            true
        } catch (e: Exception) { // no picker installed
            fileResult = null
            false
        }
    }

    /**
     * Files the user picked. Only foreign content: URIs pass: a hostile picker app could otherwise
     * return a file: path (or our own provider) and have the page upload Arch's private data.
     */
    private fun pickedUris(data: Intent?): Array<Uri>? {
        val clip = data?.clipData
        val uris = if (clip != null) (0 until clip.itemCount).map { clip.getItemAt(it).uri } else listOf(data?.data)
        return uris.filterNotNull()
            .filter { UrlUtils.isForeign(it, packageName) }
            .toTypedArray()
            .ifEmpty { null }
    }

    private fun showSnackbar(text: String, @StringRes action: Int = 0, onAction: (() -> Unit)? = null) {
        binding.snackbarText.text = text
        binding.snackbarAction.visibility = if (onAction == null) View.GONE else View.VISIBLE
        if (action != 0) binding.snackbarAction.setText(action)
        binding.snackbarAction.setOnClickListener {
            hideSnackbar.run()
            onAction?.invoke()
        }
        binding.snackbar.visibility = View.VISIBLE
        binding.snackbar.removeCallbacks(hideSnackbar)
        // Two lines take longer to read, and an action takes time to reach.
        binding.snackbar.postDelayed(hideSnackbar, if (onAction == null && text.length <= 40) 2500L else 6000L)
    }

    override fun openExternal(uri: Uri): Boolean {
        return try {
            val intent = if (uri.scheme == "intent") {
                // Harden against intent redirection (CWE-926): a web page must never be
                // able to target our own (or arbitrary explicit) components, nor grant URI
                // permissions through us.
                Intent.parseUri(uri.toString(), Intent.URI_INTENT_SCHEME).apply {
                    component = null
                    selector = null
                    addCategory(Intent.CATEGORY_BROWSABLE)
                    flags = flags and (
                        Intent.FLAG_GRANT_READ_URI_PERMISSION or
                            Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                            Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or
                            Intent.FLAG_GRANT_PREFIX_URI_PERMISSION
                        ).inv()
                }
            } else {
                Intent(Intent.ACTION_VIEW, uri)
            }
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            startActivity(intent)
            true
        } catch (e: Exception) {
            false
        }
    }

    // ---- intents ----

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (started) runAction(intent.action) else pendingAction = intent.action
        val url = extractUrl(intent) ?: return
        if (started) tabs.newTab(url) else pendingUrl = url
    }

    /** Normalized URL from a VIEW/SEND intent, or null if there is none. */
    private fun extractUrl(intent: Intent?): String? {
        intent ?: return null
        val raw = when (intent.action) {
            Intent.ACTION_VIEW -> intent.dataString
            Intent.ACTION_SEND -> intent.getStringExtra(Intent.EXTRA_TEXT)
            else -> null
        }?.trim().orEmpty()
        return if (raw.isNotEmpty()) ServiceLocator.prefs.toUrl(raw) else null
    }

    // ---- hardware keyboard ----

    // Before the views: a page would swallow the keys.
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val shortcut = Shortcut.of(event)
        if (shortcut == null || !started || binding.privateLock.visibility == View.VISIBLE) return super.dispatchKeyEvent(event)
        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) run(shortcut)
        return true
    }

    private fun run(shortcut: Shortcut) {
        val tab = tabs.currentTab() ?: return
        when (shortcut) {
            Shortcut.NEW_TAB -> { tabs.newTab(); closeSheet() }
            Shortcut.REOPEN_TAB -> tabs.reopenClosed()
            Shortcut.CLOSE_TAB -> closeTab(tab.id)
            Shortcut.NEXT_TAB -> stepTab(1)
            Shortcut.PREVIOUS_TAB -> stepTab(-1)
            Shortcut.ADDRESS -> {
                closeFind()
                closeSheet()
                if (fullscreen) setFullscreen(false)
                focusAddress()
            }
            Shortcut.RELOAD -> tab.webView?.reload()
            Shortcut.FIND -> if (tab.url.startsWith("http")) openFind()
            Shortcut.BOOKMARK -> toggleBookmark(tab.url, tab.title)
            Shortcut.HISTORY -> openLibrary(history = true)
            Shortcut.DOWNLOADS -> tools.downloads()
        }
    }

    // ---- lifecycle ----

    // The volume keys switch TalkBack on over an open app, with no onResume.
    override fun onStart() {
        super.onStart()
        accessibility.addTouchExplorationStateChangeListener(touchExploration)
        if (started) showLock() // before the page is drawn again
    }

    override fun onStop() {
        accessibility.removeTouchExplorationStateChangeListener(touchExploration)
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        if (look != Look.stamp(ServiceLocator.prefs)) return recreate()
        layoutPage() // the setting may have changed
    }

    /** Going home during a full-screen video keeps it playing in a small window. */
    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (binding.videoContainer.visibility == View.VISIBLE) extras.enterPip()
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        // Already stopped: the window was closed rather than enlarged.
        if (!isInPictureInPictureMode && !lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) extras.pipClosed(shownWebView())
    }

    override fun onDestroy() {
        extras.stopPicking()
        if (ServiceLocator.pageScripts.host === scriptHost) ServiceLocator.pageScripts.host = null
        fileResult?.onReceiveValue(null)
        insecureDialog?.dismiss()
        sitePermissions.denyAll()
        tools.stopReading()
        detachWebView()
        if (isFinishing) tabs.destroyAll()
        super.onDestroy()
    }

    // ---- helpers ----

    private fun currentWebView(): WebView? = tabs.currentTab()?.webView

    /** The page in this window. While tabs change it is still the old one, unlike [currentWebView]. */
    private fun shownWebView(): WebView? = binding.webContainer.getChildAt(0) as? WebView

    private fun inputMethods() = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
}
