package com.arch.browser

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.webkit.WebView
import androidx.annotation.StringRes
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.widget.doAfterTextChanged
import com.arch.browser.databinding.ActivityAiBinding
import com.arch.browser.databinding.ItemAiBinding
import com.arch.browser.engine.AiCall
import com.arch.browser.engine.AiClient
import com.arch.browser.engine.AiException
import com.arch.browser.engine.AiMessage
import com.arch.browser.engine.bounded
import com.arch.browser.ui.askText
import com.arch.browser.ui.choose
import com.arch.browser.ui.toast
import com.arch.browser.util.Secrets
import com.arch.browser.util.ServiceLocator
import com.arch.browser.util.UrlUtils
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONTokener
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import kotlin.coroutines.resume

/** Questions to the user's own AI server, with streamed plain text answers. */
class AiActivity : AppCompatActivity() {

    private lateinit var b: ActivityAiBinding
    private val refresh: () -> Unit = { render() }

    /** What the switch says right now, so that is all it can switch on. */
    private var offered: AiThread.Page? = null

    /** Stay at the end of the answer, until the user scrolls up. */
    private var follow = true

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityAiBinding.inflate(layoutInflater)
        setContentView(b.root)
        ViewCompat.setOnApplyWindowInsetsListener(b.root) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime())
            v.setPadding(0, bars.top, 0, bars.bottom)
            insets
        }
        b.back.setOnClickListener { finish() }
        b.fresh.setOnClickListener { AiThread.clear() }
        b.share.setOnClickListener { share() }
        b.settings.setOnClickListener { aiSettings() }
        b.input.doAfterTextChanged { AiThread.draft = it.toString() }
        b.send.setOnClickListener {
            if (AiThread.busy) {
                AiThread.stop(getString(R.string.scripts_ai_stopped))
            } else {
                follow = true
                AiThread.send(applicationContext)
            }
        }
        b.page.setOnCheckedChangeListener { _, on ->
            if (on == (AiThread.page != null)) return@setOnCheckedChangeListener // set by render()
            AiThread.page = if (on) offered?.takeIf { it == AiThread.openPage() } else null
            render()
        }
        b.scroll.setOnScrollChangeListener { v, _, _, _, _ -> follow = !v.canScrollVertically(1) }
        b.scroll.addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
            if (follow) v.scrollTo(0, b.thread.height)
        }
    }

    override fun onStart() {
        super.onStart()
        AiThread.onChange = refresh
        AiThread.checkPage(applicationContext)
        render()
    }

    override fun onStop() {
        if (AiThread.onChange === refresh) AiThread.onChange = null
        super.onStop()
    }

    private fun render() {
        val items = AiThread.items
        val rows = b.thread
        var same = 0
        while (same < rows.childCount && rows.getChildAt(same).tag === items.getOrNull(same)) same++
        rows.removeViews(same, rows.childCount - same)
        items.forEachIndexed { i, item ->
            if (i >= same) addRow(item)
            val text = ItemAiBinding.bind(rows.getChildAt(i)).text
            // Texts only ever grow. Appending spares a new layout of the whole text and keeps a selection.
            if (text.length() < item.text.length) text.append(item.text.substring(text.length()))
        }
        b.empty.visibility = if (items.isEmpty()) View.VISIBLE else View.GONE

        b.send.setImageResource(if (AiThread.busy) R.drawable.ic_close else R.drawable.ic_send)
        b.send.contentDescription = getString(if (AiThread.busy) R.string.stop else R.string.scripts_ai_send)
        if (b.input.text.toString() != AiThread.draft) {
            b.input.setText(AiThread.draft)
            b.input.setSelection(b.input.length())
        }

        // While it is on, it names the page it was switched on for.
        val page = AiThread.page ?: AiThread.openPage()
        offered = page
        b.page.isEnabled = page != null
        b.page.isChecked = AiThread.page != null
        b.page.text = when {
            page == null -> getString(R.string.scripts_ai_page_none)
            page.private -> getString(R.string.scripts_ai_page_private, page.host)
            else -> getString(R.string.scripts_ai_page, page.host)
        }
    }

    private fun addRow(item: AiThread.Item) {
        val row = ItemAiBinding.inflate(layoutInflater, b.thread, true)
        row.root.tag = item
        when (item.role) {
            AiThread.USER -> {
                row.who.setText(R.string.scripts_ai_you)
                row.root.setBackgroundResource(R.drawable.bg_snackbar)
            }
            AiThread.ASSISTANT -> {
                row.who.setText(R.string.scripts_ai_answer)
                row.text.setHint(R.string.scripts_ai_waiting)
            }
            else -> {
                row.who.visibility = View.GONE
                row.text.setTextColor(ContextCompat.getColor(this, R.color.text_secondary))
                row.text.textSize = 14f
            }
        }
    }

    private fun share() {
        val text = AiThread.items.filter { it.role != null && it.text.isNotEmpty() }.joinToString("\n\n") {
            getString(if (it.role == AiThread.USER) R.string.scripts_ai_you else R.string.scripts_ai_answer) + ":\n" + it.text
        }
        if (text.isEmpty()) return toast(R.string.library_empty)
        // An Intent that is too large crashes the app; the end of a thread matters most.
        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text.takeLast(100_000))
        startActivity(Intent.createChooser(send, null))
    }
}

/**
 * The conversation. It lives in memory only, outside the screen so that an answer survives a theme change
 * or a look at the page. Main thread only.
 */
internal object AiThread {

    const val USER = "user"
    const val ASSISTANT = "assistant"

    /** [role] is null for Arch's own remarks, which the model never sees. */
    class Item(val role: String?, var text: String) {
        /** False for a question that got no answer: the user is about to send it again. */
        var kept = true
    }

    /** The document whose text the user agreed to send. */
    data class Page(val tab: Long, val url: String, val host: String, val private: Boolean)

    private class Run(val question: Item, val answer: Item) {
        /** Filled by the network thread. */
        val received = StringBuffer()
        var call: AiCall? = null
        lateinit var job: Job
    }

    val items = ArrayList<Item>()
    var draft = ""
    /** Not null while the switch is on. */
    var page: Page? = null
    var onChange: (() -> Unit)? = null
    private var running: Run? = null
    val busy get() = running != null

    fun openPage(): Page? {
        val tab = ServiceLocator.tabManagerOrNull?.currentTab() ?: return null
        val url = tab.webView?.url ?: tab.url
        if (!url.startsWith("https://") && !url.startsWith("http://")) return null
        return UrlUtils.host(url)?.takeIf { it.isNotEmpty() }?.let { Page(tab.id, url, it.lowercase(), tab.isPrivate) }
    }

    /** Switch page text off if the user has moved on to another page. */
    fun checkPage(app: Context) {
        if (page == null || page == openPage()) return
        page = null
        items += Item(null, app.getString(R.string.scripts_ai_page_off))
    }

    fun clear() {
        running?.let(::cancel)
        items.clear()
        page = null
        draft = ""
        onChange?.invoke()
    }

    fun stop(remark: String) {
        running?.let { end(it, remark) }
    }

    fun send(app: Context) {
        val text = draft.trim()
        if (busy || text.isEmpty()) return
        val run = Run(Item(USER, text), Item(ASSISTANT, ""))
        items += run.question
        items += run.answer
        draft = ""
        running = run
        run.job = ServiceLocator.scope.launch(start = CoroutineStart.LAZY) {
            val remark = try {
                val whole = ask(app, run)
                when {
                    run.received.length == 0 -> app.getString(R.string.scripts_ai_no_answer)
                    whole -> null
                    else -> app.getString(R.string.scripts_ai_cut)
                }
            } catch (e: CancellationException) {
                throw e // stopped; end() has run
            } catch (e: Exception) {
                explain(app, e)
            }
            end(run, remark)
        }
        onChange?.invoke()
        run.job.start()
    }

    /** Does not wait for the network, which may take its time to notice. */
    private fun cancel(run: Run) {
        running = null
        run.job.cancel()
        run.call?.let { ServiceLocator.scope.launch(Dispatchers.IO) { runCatching { it.stop() } } }
    }

    private fun end(run: Run, remark: String?) {
        if (run !== running) return
        cancel(run)
        run.answer.text = run.received.toString()
        if (run.answer.text.isEmpty()) {
            items -= run.answer
            run.question.kept = false
            if (draft.isBlank()) draft = run.question.text
        }
        if (remark != null) items += Item(null, remark)
        onChange?.invoke()
    }

    /** False if the answer was cut off. */
    private suspend fun ask(app: Context, run: Run): Boolean {
        val prefs = ServiceLocator.prefs
        // All read at once: the key must be the one that belongs to this address.
        val address = prefs.aiUrl
        val model = prefs.aiModel
        val prompt = prefs.aiPrompt
        val secret = prefs.aiKey
        if (address.isBlank() || model.isBlank()) throw AiException(app.getString(R.string.scripts_ai_unset))
        val url = AiClient.endpoint(address) ?: throw AiException(app.getString(R.string.scripts_ai_bad_address))
        val key = if (secret.isEmpty()) "" else withContext(Dispatchers.IO) { Secrets.decrypt(secret) }
            ?: throw AiException(app.getString(R.string.scripts_ai_key_lost))

        val from = page
        // Switched off while the page was being read: ask without it.
        val pageText = from?.let { readPage(app, it) }?.takeIf { page == from }
        if (from != null && pageText != null) {
            items.add(items.indexOf(run.answer), Item(null, app.getString(R.string.scripts_ai_page_sent, from.host, pageText.length)))
            onChange?.invoke()
        }

        val history = items.filter { it.role != null && it.kept && it.text.isNotEmpty() }.map { AiMessage(it.role!!, it.text) }
        val call = AiCall(url, key, AiClient.body(model, prompt, history, pageText))
        run.call = call
        // Outside this coroutine, so that a stop does not have to wait until the blocking read gives up.
        val answer = ServiceLocator.scope.async(Dispatchers.IO) { call.send { run.received.append(it) } }
        return coroutineScope {
            val ticker = launch {
                while (true) {
                    // At most ten layouts a second, fewer for a long answer, which takes longer to lay out.
                    delay(100L + run.received.length / 100)
                    if (run.received.length > run.answer.text.length) {
                        run.answer.text = run.received.toString()
                        onChange?.invoke()
                    }
                }
            }
            answer.await().also { ticker.cancel() }
        }
    }

    private suspend fun readPage(app: Context, page: Page): String {
        if (openPage() != page) throw pageChanged(app)
        val wv = ServiceLocator.tabManagerOrNull?.currentTab()?.webView
            ?: throw AiException(app.getString(R.string.scripts_ai_page_failed))
        // A hung page never answers.
        val json = withTimeoutOrNull(5_000) { evaluate(wv, READ_PAGE) }
        val read = runCatching { JSONTokener(json ?: "null").nextValue() as? String }.getOrNull()?.split('\n', limit = 2)
        // The address comes from the document that gave the text: while the next page loads, the tab already
        // shows its address but still holds the old document.
        if (openPage() != page || (read != null && read[0] != page.url)) throw pageChanged(app)
        return read?.getOrNull(1)?.take(AiClient.MAX_PAGE)?.ifBlank { null }
            ?: throw AiException(app.getString(R.string.scripts_ai_page_failed))
    }

    private fun pageChanged(app: Context): AiException {
        page = null
        return AiException(app.getString(R.string.scripts_ai_page_changed))
    }

    private suspend fun evaluate(wv: WebView, js: String): String? = suspendCancellableCoroutine { c ->
        wv.evaluateJavascript(js) { if (c.isActive) c.resume(it) }
    }

    /** The address and the text, one string so that [bounded] can limit it. */
    private val READ_PAGE = bounded(
        "location.href+'\\n'+(document.body?document.body.innerText.slice(0,${AiClient.MAX_PAGE}):'')",
        AiClient.MAX_PAGE + 10_000,
    )

    private fun explain(app: Context, e: Exception): String {
        val host = AiClient.endpoint(ServiceLocator.prefs.aiUrl)?.host.orEmpty()
        return when (e) {
            is AiException -> e.message.orEmpty()
            is SocketTimeoutException -> app.getString(R.string.scripts_ai_timeout, host)
            is UnknownHostException, is ConnectException, is NoRouteToHostException ->
                app.getString(R.string.scripts_ai_unreachable, host)
            else -> app.getString(R.string.scripts_ai_failed, e.message ?: e.javaClass.simpleName)
        }
    }
}

/** Address, model, instructions and key of the assistant. */
fun Activity.aiSettings() {
    val prefs = ServiceLocator.prefs
    fun line(@StringRes text: Int, value: String) = getString(text, value.ifBlank { getString(R.string.scripts_ai_not_set) })
    choose(
        getString(R.string.scripts_ai_settings),
        listOf(
            line(R.string.scripts_ai_address, prefs.aiUrl) to { editAddress(prefs.aiUrl) },
            line(R.string.scripts_ai_model, prefs.aiModel) to {
                askText(getString(R.string.scripts_ai_edit_model), prefs.aiModel) { prefs.aiModel = it }
            },
            line(R.string.scripts_ai_prompt, prefs.aiPrompt.lineSequence().first().take(60)) to {
                EditorActivity.open(this, R.string.scripts_ai_edit_prompt, R.string.scripts_ai_prompt_help, prefs.aiPrompt) {
                    prefs.aiPrompt = it.trim()
                }
            },
            line(R.string.scripts_ai_key, if (prefs.aiKey.isEmpty()) "" else getString(R.string.scripts_ai_set)) to { editKey() },
        ),
    )
}

private fun Activity.editAddress(value: String) {
    askText(getString(R.string.scripts_ai_edit_address), value, "https://api.example.com/v1") { text ->
        val url = AiClient.endpoint(text)
        if (url == null && text.isNotEmpty()) {
            toast(R.string.scripts_ai_bad_address)
            return@askText editAddress(text)
        }
        val prefs = ServiceLocator.prefs
        val old = AiClient.endpoint(prefs.aiUrl)
        val remarks = ArrayList<String>()
        // The key was meant for the old server only. It goes first, so the two are never stored together.
        if (prefs.aiKey.isNotEmpty() && (old == null || url == null || !AiClient.sameServer(old, url))) {
            prefs.aiKey = ""
            remarks += getString(R.string.scripts_ai_key_dropped)
        }
        prefs.aiUrl = text
        if (url?.protocol == "http" && url.host !in listOf("localhost", "127.0.0.1", "[::1]")) remarks += getString(R.string.scripts_ai_plain)
        if (remarks.isNotEmpty()) toast(remarks.joinToString("\n"))
    }
}

private fun Activity.editKey() {
    val prefs = ServiceLocator.prefs
    when {
        prefs.aiUrl.isEmpty() -> toast(R.string.scripts_ai_address_first)
        prefs.aiKey.isEmpty() -> enterKey()
        else -> choose(
            getString(R.string.scripts_ai_edit_key),
            listOf(
                getString(R.string.scripts_ai_replace_key) to { enterKey() },
                getString(R.string.scripts_ai_remove_key) to {
                    prefs.aiKey = ""
                    toast(R.string.scripts_ai_key_removed)
                },
            ),
        )
    }
}

private fun Activity.enterKey() = askText(getString(R.string.scripts_ai_edit_key), secret = true) { key ->
    if (key.isEmpty()) return@askText
    // Anything else can't be sent in a header.
    if (key.any { it !in '!'..'~' }) return@askText toast(R.string.scripts_ai_key_bad)
    val prefs = ServiceLocator.prefs
    val address = prefs.aiUrl
    ServiceLocator.scope.launch {
        val secret = withContext(Dispatchers.IO) { runCatching { Secrets.encrypt(key) }.getOrNull() }
        // The address may have changed meanwhile, and the key is not for another server.
        val saved = secret != null && prefs.aiUrl == address
        if (saved) prefs.aiKey = secret!!
        toast(if (saved) R.string.scripts_ai_key_saved else R.string.scripts_ai_key_failed)
    }
}
