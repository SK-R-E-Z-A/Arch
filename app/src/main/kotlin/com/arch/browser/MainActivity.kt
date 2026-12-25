package com.arch.browser

import android.app.DownloadManager
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.widget.FrameLayout
import androidx.activity.addCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.PopupMenu
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import com.arch.browser.databinding.ActivityMainBinding
import com.arch.browser.engine.Downloader
import com.arch.browser.tab.BrowserUiDelegate
import com.arch.browser.tab.TabManager
import com.arch.browser.tab.TabModel
import com.arch.browser.tab.WebViewPool
import com.arch.browser.ui.TabAdapter
import com.arch.browser.util.ServiceLocator
import com.arch.browser.util.UrlUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : AppCompatActivity(), BrowserUiDelegate {

    private lateinit var binding: ActivityMainBinding
    private lateinit var tabAdapter: TabAdapter
    private val tabs: TabManager get() = ServiceLocator.tabManager

    private var attachedTabId = -1L
    private var started = false

    /** A link to open once deferredInit() runs. */
    private var pendingUrl: String? = null

    private val library = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        val url = it.data?.getStringExtra(LibraryActivity.EXTRA_URL) ?: return@registerForActivityResult
        when {
            // Process was killed behind the library: let deferredInit() open it like a cold link.
            !started -> pendingUrl = url
            it.data?.getBooleanExtra(LibraryActivity.EXTRA_NEW_TAB, false) == true -> tabs.newTab(url)
            else -> tabs.loadInActive(url)
        }
    }

    private val downloader by lazy { Downloader(this) }
    private val downloadDone = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) =
            onDownloadFinished(intent.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -1L))
    }

    private var fileResult: ValueCallback<Array<Uri>>? = null
    private val filePicker = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        fileResult?.onReceiveValue(if (it.resultCode == RESULT_OK) pickedUris(it.data) else null)
        fileResult = null
    }

    private var insecureDialog: AlertDialog? = null
    private var insecureTabId = -1L

    private val hideSnackbar = Runnable { binding.snackbar.visibility = View.GONE }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        wireChrome()
        // A recreated Activity still carries its launch intent; don't open that link twice.
        if (savedInstanceState == null) pendingUrl = extractUrl(intent)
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
            insets
        }
        // The first insets pass ran before this listener existed; ask for another.
        ViewCompat.requestApplyInsets(binding.root)

        WebViewPool.configureStatics()
        lifecycleScope.launch(Dispatchers.IO) { ServiceLocator.contentBlocker.ensureLoaded() }

        tabAdapter = TabAdapter(
            items = emptyList(),
            activeId = -1L,
            onSelect = { id -> tabs.select(id); closeSheet() },
            onClose = { id -> tabs.closeTab(id); refreshSheet() },
        )
        binding.rvTabs.layoutManager = LinearLayoutManager(this)
        binding.rvTabs.adapter = tabAdapter

        // Exported because DownloadManager broadcasts from its own process; ids are checked against ours.
        ContextCompat.registerReceiver(
            this,
            downloadDone,
            IntentFilter(DownloadManager.ACTION_DOWNLOAD_COMPLETE),
            ContextCompat.RECEIVER_EXPORTED,
        )

        tabs.delegate = this
        observeState()
        // Fold any cold-launch URL into restore() so it runs as one coroutine (no stray tab).
        tabs.restore(pendingUrl)
    }

    private fun wireChrome() {
        binding.btnBack.setOnClickListener { currentWebView()?.takeIf { it.canGoBack() }?.goBack() }
        binding.btnTabs.setOnClickListener { openSheet() }
        binding.btnMenu.setOnClickListener { showMenu(it) }
        binding.btnNewTab.setOnClickListener { tabs.newTab(); closeSheet() }
        binding.btnCloseSheet.setOnClickListener { closeSheet() }
        binding.sheetScrim.setOnClickListener { closeSheet() }

        binding.urlBar.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_GO || actionId == EditorInfo.IME_ACTION_DONE ||
                actionId == EditorInfo.IME_ACTION_SEARCH
            ) {
                submitOmnibox()
                true
            } else false
        }
        binding.urlBar.setOnFocusChangeListener { _, hasFocus ->
            if (hasFocus) binding.urlBar.selectAll()
        }

        onBackPressedDispatcher.addCallback(this) {
            when {
                isSheetOpen() -> closeSheet()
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
            }
        }
    }

    private fun onTabsChanged(list: List<TabModel>) {
        binding.tvTabCount.text = list.size.toString()
        if (isSheetOpen()) refreshSheet()
    }

    private fun attachActive(id: Long) {
        if (id < 0) return
        val tab = tabs.tab(id) ?: return
        ensureAttached(tab)
        updateOmnibox(tab)
        toggleHome(tab.url)
        binding.tvTabCount.text = tabs.tabs.value.size.toString()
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
        (binding.webContainer.getChildAt(0) as? WebView)?.let { tabs.setHost(it, null) }
        binding.webContainer.removeAllViews()
    }

    // ---- omnibox ----

    private fun submitOmnibox() {
        val raw = binding.urlBar.text?.toString().orEmpty()
        if (raw.isBlank()) return
        val url = UrlUtils.toUrlOrSearch(raw)
        val tab = tabs.currentTab() ?: return
        val existed = tab.isLive
        tab.url = url
        tab.savedState = null
        val wv = ensureAttached(tab)
        if (existed) wv.loadUrl(url) // a freshly created WebView already loaded tab.url
        toggleHome(url)
        binding.urlBar.clearFocus()
        hideKeyboard()
    }

    private fun updateOmnibox(tab: TabModel) {
        if (binding.urlBar.hasFocus()) return
        binding.urlBar.setText(if (tab.url == TabManager.HOME) "" else tab.url)
    }

    private fun toggleHome(url: String) {
        binding.homeOverlay.visibility =
            if (url.isEmpty() || url == TabManager.HOME) View.VISIBLE else View.GONE
    }

    // ---- menu ----

    private fun showMenu(anchor: View) {
        val wv = currentWebView()
        val url = tabs.currentTab()?.url.orEmpty()
        lifecycleScope.launch {
            val bookmarked = withContext(Dispatchers.IO) { ServiceLocator.database.isBookmarked(url) }
            showMenu(anchor, wv, url, bookmarked)
        }
    }

    private fun showMenu(anchor: View, wv: WebView?, url: String, bookmarked: Boolean) {
        PopupMenu(this, anchor, Gravity.END).apply {
            menuInflater.inflate(R.menu.menu_main, menu)
            menu.findItem(R.id.action_bookmark).apply {
                isVisible = url.startsWith("http")
                if (bookmarked) setTitle(R.string.action_unbookmark)
            }
            setOnMenuItemClickListener { item ->
                when (item.itemId) {
                    R.id.action_new_tab -> tabs.newTab()
                    R.id.action_reload -> wv?.reload()
                    R.id.action_bookmark -> toggleBookmark(url, tabs.currentTab()?.title.orEmpty())
                    R.id.action_bookmarks -> library.launch(LibraryActivity.intent(this@MainActivity, history = false))
                    R.id.action_history -> library.launch(LibraryActivity.intent(this@MainActivity, history = true))
                    R.id.action_share -> shareUrl(url)
                    R.id.action_copy -> copyUrl(url)
                    else -> return@setOnMenuItemClickListener false
                }
                true
            }
            show()
        }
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

    private fun shareUrl(url: String) {
        if (url.isBlank()) return
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, url)
        }
        startActivity(Intent.createChooser(send, null))
    }

    private fun copyUrl(url: String) {
        if (url.isBlank()) return
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("url", url))
    }

    // ---- tab switcher sheet ----

    private fun openSheet() {
        refreshSheet()
        binding.rvTabs.scrollToPosition(tabs.tabs.value.indexOfFirst { it.id == tabs.activeId.value }.coerceAtLeast(0))
        binding.tabSheet.visibility = View.VISIBLE
        binding.tabSheet.alpha = 0f
        binding.tabSheet.animate().alpha(1f).setDuration(140).start()
    }

    private fun closeSheet() {
        if (!isSheetOpen()) return
        binding.tabSheet.animate().alpha(0f).setDuration(120)
            .withEndAction { binding.tabSheet.visibility = View.GONE }.start()
    }

    private fun isSheetOpen(): Boolean = binding.tabSheet.visibility == View.VISIBLE

    private fun refreshSheet() {
        tabAdapter.submit(tabs.tabs.value, tabs.activeId.value)
    }

    // ---- BrowserUiDelegate ----

    override fun onProgress(tabId: Long, progress: Int) {
        if (tabId != tabs.activeId.value) return
        val pb = binding.progress
        if (progress >= 100) {
            pb.progress = 100
            pb.postDelayed({ pb.visibility = View.GONE; pb.progress = 0 }, 180)
        } else {
            pb.visibility = View.VISIBLE
            pb.progress = progress
        }
    }

    override fun onUrlChanged(tabId: Long, url: String) {
        if (tabId != tabs.activeId.value) return
        tabs.tab(tabId)?.let { updateOmnibox(it) }
        toggleHome(url)
    }

    override fun onTabMetaChanged() {
        if (isSheetOpen()) refreshSheet()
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

    override fun onDownload(url: String, userAgent: String?, contentDisposition: String?, mimeType: String?) {
        if (!tabs.mayLoad(Uri.parse(url))) {
            showSnackbar(getString(R.string.insecure_download))
            return
        }
        val name = downloader.start(url, userAgent, contentDisposition, mimeType)
        showSnackbar(
            if (name == null) getString(R.string.download_unsupported)
            else getString(R.string.download_started, name)
        )
    }

    private fun onDownloadFinished(id: Long) {
        val name = downloader.finish(id) ?: return
        lifecycleScope.launch {
            val view = withContext(Dispatchers.IO) { downloader.openIntent(id) }
            if (view == null) {
                showSnackbar(getString(R.string.download_failed, name))
            } else {
                showSnackbar(getString(R.string.download_done, name)) {
                    try {
                        startActivity(view)
                    } catch (e: Exception) { // no viewer for this type
                        showSnackbar(getString(R.string.no_app))
                    }
                }
            }
        }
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
            .filter { it.scheme == "content" && it.authority != "$packageName.provider" }
            .toTypedArray()
            .ifEmpty { null }
    }

    private fun showSnackbar(text: String, onOpen: (() -> Unit)? = null) {
        binding.snackbarText.text = text
        binding.snackbarAction.visibility = if (onOpen == null) View.GONE else View.VISIBLE
        binding.snackbarAction.setOnClickListener {
            hideSnackbar.run()
            onOpen?.invoke()
        }
        binding.snackbar.visibility = View.VISIBLE
        binding.snackbar.removeCallbacks(hideSnackbar)
        binding.snackbar.postDelayed(hideSnackbar, if (onOpen == null) 2500L else 8000L)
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
        return if (raw.isNotEmpty()) UrlUtils.toUrlOrSearch(raw) else null
    }

    // ---- memory + lifecycle ----

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) {
            ServiceLocator.tabManagerOrNull?.onBackgrounded()
        }
    }

    override fun onDestroy() {
        if (started) unregisterReceiver(downloadDone)
        fileResult?.onReceiveValue(null)
        insecureDialog?.dismiss()
        detachWebView()
        if (isFinishing) tabs.destroyAll()
        super.onDestroy()
    }

    // ---- helpers ----

    private fun currentWebView(): WebView? = tabs.currentTab()?.webView

    private fun hideKeyboard() {
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        imm.hideSoftInputFromWindow(binding.urlBar.windowToken, 0)
    }
}
