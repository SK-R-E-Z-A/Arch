package com.arch.browser

import android.app.PictureInPictureParams
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.util.Rational
import android.view.Gravity
import android.view.ViewGroup
import android.webkit.WebView
import android.widget.FrameLayout
import android.widget.ImageView
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.lifecycleScope
import com.arch.browser.databinding.BarPickerBinding
import com.arch.browser.engine.HidingRule
import com.arch.browser.engine.Media
import com.arch.browser.engine.PageScripts
import com.arch.browser.engine.QrCodes
import com.arch.browser.engine.bounded
import com.arch.browser.tab.TabModel
import com.arch.browser.ui.choose
import com.arch.browser.util.ServiceLocator
import com.arch.browser.util.UrlUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.json.JSONTokener

/**
 * The "Page tools" list: reader, source, log, media, element picker and QR codes; also picture-in-picture.
 * Whatever a script reports back comes from the page's own world, so the page may have made it up.
 */
class PageExtras(
    private val activity: MainActivity,
    private val tools: PageTools,
    private val say: (text: String, action: Int, onAction: (() -> Unit)?) -> Unit,
) {
    private val tabs get() = ServiceLocator.tabManager

    private val scanner = activity.registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        it.data?.getStringExtra(QrScanActivity.EXTRA_TEXT)?.let(::scanned)
    }

    /** For a tab with a web page in [wv]. */
    fun list(tab: TabModel, wv: WebView): List<Pair<String, () -> Unit>> = listOf(
        text(R.string.page_reader) to { reader(wv) },
        text(R.string.page_hide) to { pick(tab, wv) },
        text(R.string.page_media) to { media(tab, wv) },
        text(R.string.page_qr) to { showQr(tab.url) },
        text(R.string.page_source) to { source(tab, wv) },
        text(R.string.page_log) to { LogActivity.open(activity, tab.id) },
    )

    private fun text(id: Int) = activity.getString(id)
    private fun tell(id: Int) = say(text(id), 0, null)
    private fun asset(name: String) = activity.assets.open(name).bufferedReader().use { it.readText() }

    private fun reader(wv: WebView) = wv.evaluateJavascript(asset("reader.js")) { answer ->
        when (answer) {
            "\"on\"" -> say(text(R.string.page_reader_on), R.string.page_reader_exit) { wv.reload() }
            "\"already\"" -> wv.reload()
            else -> tell(R.string.page_reader_none)
        }
    }

    /** The page as it is now, scripts included, not as the server sent it. */
    private fun source(tab: TabModel, wv: WebView) =
        wv.evaluateJavascript(bounded("document.documentElement.outerHTML.slice(0,3000000)", 3_000_000)) { json ->
            activity.lifecycleScope.launch {
                val html = withContext(Dispatchers.Default) { value(json) as? String }.orEmpty()
                SourceActivity.open(activity, text(R.string.page_source), html, tab.isPrivate)
            }
        }

    // ---- media ----

    private fun media(tab: TabModel, wv: WebView) = wv.evaluateJavascript(PLAYERS) { json ->
        val players = (value(json) as? String)?.split('\n').orEmpty()
        val found = Media.find(tab.log.requests.toList().map { it.url }, players)
        if (found.isEmpty()) tell(R.string.page_media_none)
        else activity.choose(text(R.string.page_media), found.map { m -> m.name.take(100) to { choose(tab, m) } })
    }

    private fun choose(tab: TabModel, media: Media) = activity.choose(media.url.take(300), buildList {
        add(text(R.string.page_media_play) to {
            tools.start(Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse(media.url), media.mime))
        })
        if (!media.isStream) add(text(R.string.page_media_download) to {
            activity.onDownload(media.url, tab.webView?.settings?.userAgentString, null, null, tab)
        })
        add(text(R.string.action_copy) to { tools.copy(media.url) })
        add(text(R.string.action_share) to { tools.share(media.url) })
    })

    // ---- element picker ----

    private class Picking(val tab: TabModel, val wv: WebView, val bar: BarPickerBinding, val back: OnBackPressedCallback)

    private var picking: Picking? = null

    private fun pick(tab: TabModel, wv: WebView) {
        stopPicking()
        wv.evaluateJavascript(asset("picker.js")) { ok ->
            when {
                activity.isDestroyed || picking != null -> Unit
                ok != "true" -> tell(R.string.page_pick_failed)
                tab.webView !== wv || tab.id != tabs.activeId.value -> wv.evaluateJavascript(STOP, null)
                else -> showBar(tab, wv)
            }
        }
    }

    private fun showBar(tab: TabModel, wv: WebView) {
        val bar = BarPickerBinding.inflate(activity.layoutInflater)
        val back = object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = stopPicking()
        }
        bar.hide.setOnClickListener { picked { hide(tab, wv, it[0]) } }
        bar.inspect.setOnClickListener { picked { inspect(tab, it) } }
        bar.close.setOnClickListener { stopPicking() }
        // In the activity's own root, which keeps clear of the system bars. It covers the toolbar.
        val root = activity.findViewById<ViewGroup>(android.R.id.content).getChildAt(0) as ViewGroup
        root.addView(bar.root, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))
        activity.onBackPressedDispatcher.addCallback(back)
        picking = Picking(tab, wv, bar, back)
    }

    /** The element chosen so far. */
    private fun picked(use: (List<String>) -> Unit) {
        val now = picking ?: return
        now.wv.evaluateJavascript(READ) { json ->
            if (picking !== now) return@evaluateJavascript
            val answer = value(json) as? String
            val parts = answer?.split('\n', limit = 5) // selector, tag, width, height, html
            when {
                answer == "" -> now.bar.hint.setText(R.string.page_pick_first)
                parts?.size == 5 -> use(parts)
                else -> { // the page went elsewhere and took the picker with it
                    stopPicking()
                    tell(R.string.page_pick_failed)
                }
            }
        }
    }

    private fun hide(tab: TabModel, wv: WebView, selector: String) {
        val host = UrlUtils.host(tab.url)
        val rule = HidingRule.of(host, selector) ?: return tell(R.string.page_hide_refused)
        stopPicking()
        // The page has its hiding sheet already; this one covers it until the next load.
        wv.evaluateJavascript(PageScripts.styleJs("$selector{display:none!important}", "hide-${System.nanoTime()}"), null)
        if (tab.isPrivate) return tell(R.string.page_hidden_private) // a rule would name the site
        val prefs = ServiceLocator.prefs
        val rules = prefs.adRules.lines().filter { it.isNotBlank() }
        if (rule !in rules) setRules(rules + rule)
        val message = if (prefs.blockAds && !prefs.adsAllowedOn(host)) R.string.page_hidden else R.string.page_hidden_off
        say(text(message), R.string.undo) {
            setRules(ServiceLocator.prefs.adRules.lines().filter { it != rule }, then = { if (tab.webView === wv) wv.reload() })
        }
    }

    private fun setRules(lines: List<String>, then: () -> Unit = {}) {
        ServiceLocator.prefs.adRules = lines.joinToString("\n")
        ServiceLocator.scope.launch {
            withContext(Dispatchers.IO) { ServiceLocator.filters.reload() }
            then()
        }
    }

    private fun inspect(tab: TabModel, parts: List<String>) {
        val (selector, tag, width, height, html) = parts
        val size = "${width.toIntOrNull() ?: 0} × ${height.toIntOrNull() ?: 0}"
        val about = "<${tag.take(60)}>  $size\n${selector.take(500)}\n\n"
        SourceActivity.open(activity, text(R.string.page_inspect), about + html, tab.isPrivate)
    }

    /** Coming back to the same page keeps the picker. */
    fun tabChanged() {
        val now = picking ?: return
        if (now.tab.id != tabs.activeId.value || now.tab.webView !== now.wv) stopPicking()
    }

    fun stopPicking() {
        val now = picking ?: return
        picking = null
        now.back.remove()
        (now.bar.root.parent as? ViewGroup)?.removeView(now.bar.root)
        if (now.tab.webView === now.wv) now.wv.evaluateJavascript(STOP, null)
    }

    // ---- QR codes ----

    private fun showQr(url: String) {
        val screen = activity.resources.displayMetrics
        val code = QrCodes.encode(url, minOf(screen.widthPixels, screen.heightPixels) * 2 / 3) ?: return tell(R.string.page_qr_too_long)
        val pad = (20 * screen.density).toInt()
        AlertDialog.Builder(activity)
            .setTitle(UrlUtils.displayLabel(url))
            .setView(ImageView(activity).apply {
                setImageBitmap(code)
                setPadding(pad, pad, pad, 0)
                contentDescription = text(R.string.page_qr)
            })
            .setPositiveButton(R.string.done, null)
            .show()
    }

    fun scan() = scanner.launch(Intent(activity, QrScanActivity::class.java))

    /** Anyone can print a code, so show all of it and let the user decide. */
    private fun scanned(code: String) {
        val web = QrCodes.webAddress(code)
        val private = tabs.currentTab()?.isPrivate == true
        AlertDialog.Builder(activity)
            .setTitle(R.string.page_qr_found)
            .setMessage(code.take(3000))
            .setPositiveButton(if (web != null) R.string.open else R.string.page_qr_search) { _, _ ->
                val engine = UrlUtils.ENGINES.getOrElse(ServiceLocator.prefs.searchEngine) { UrlUtils.ENGINES[0] }.second
                tabs.newTab(web ?: (engine + Uri.encode(code.take(1000))), private)
            }
            .setNeutralButton(R.string.page_copy) { _, _ -> activity.copyText(code) }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    // ---- picture-in-picture ----

    private var ratio = DEFAULT_RATIO

    /** A video went full screen: ask for its shape now, there is no time when the user leaves. */
    fun videoShown(wv: WebView?) {
        ratio = DEFAULT_RATIO
        wv?.evaluateJavascript(VIDEO_SIZE) { json ->
            val size = (value(json) as? String)?.split('x')?.mapNotNull { it.toIntOrNull() }
            if (size?.size == 2) ratio = pipRatio(size[0], size[1])
        }
    }

    fun enterPip() {
        if (!activity.packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)) return
        val params = PictureInPictureParams.Builder().setAspectRatio(Rational(ratio.first, ratio.second)).build()
        runCatching { activity.enterPictureInPictureMode(params) } // refused if the user switched it off for Arch
    }

    /** The little window was closed, not enlarged. ponytail: a player in another site's frame can't be reached. */
    fun pipClosed(wv: WebView?) = wv?.evaluateJavascript("document.querySelectorAll('video').forEach(v=>v.pause())", null)

    companion object {
        private val DEFAULT_RATIO = 16 to 9

        /** Android throws outside 1:2.39 to 2.39:1. */
        fun pipRatio(width: Int, height: Int): Pair<Int, Int> = when {
            width <= 0 || height <= 0 -> DEFAULT_RATIO
            width * 100L > height * 239L -> 239 to 100
            height * 100L > width * 239L -> 100 to 239
            else -> width to height
        }

        /** What evaluateJavascript hands back, as an object; null for null or nonsense. */
        private fun value(json: String?): Any? =
            runCatching { JSONTokener(json ?: "null").nextValue() }.getOrNull().takeIf { it != JSONObject.NULL }

        private const val PICKER = "window[Symbol.for('arch-picker')]"
        // What the page can influence comes back bounded. READ: "" while nothing is chosen, null without a picker.
        private val READ = bounded("(()=>{const p=$PICKER;return p?p.read()||'':null})()", 101_000)
        private const val STOP = "(()=>{const p=$PICKER;if(p)p.stop()})()"
        // Filtered before the limit, so that one huge data: address doesn't lose the whole list.
        private val PLAYERS = bounded(
            "[...document.querySelectorAll('video,audio,video source,audio source')]" +
                ".flatMap(e=>[e.currentSrc,e.src]).map(String)" +
                ".filter(u=>/^https?:/.test(u)&&u.length<=8000).slice(0,100).join('\\n')",
            1_000_000,
        )
        private val VIDEO_SIZE = bounded(
            "(()=>{const a=[...document.querySelectorAll('video')]," +
                "v=a.find(v=>!v.paused)||a[0];return v?v.videoWidth+'x'+v.videoHeight:null})()",
            20,
        )
    }
}
