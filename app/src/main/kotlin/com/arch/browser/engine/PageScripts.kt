package com.arch.browser.engine

import android.annotation.SuppressLint
import android.content.ContentValues
import android.content.Context
import android.database.SQLException
import android.net.Uri
import android.os.SystemClock
import android.util.Base64
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.webkit.JavaScriptReplyProxy
import androidx.webkit.ScriptHandler
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.arch.browser.R
import com.arch.browser.data.ArchDatabase
import com.arch.browser.util.Http
import com.arch.browser.util.LocalNet
import com.arch.browser.util.Prefs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.json.JSONTokener
import java.io.IOException
import java.net.InetAddress
import java.net.URL
import java.security.SecureRandom
import java.util.WeakHashMap
import kotlin.coroutines.resume

/**
 * Everything Arch runs inside pages before their own scripts: small tweaks and userscripts. Main thread.
 *
 * Pages are hostile and share a JavaScript world with the scripts, so userscript.js guards its token, and
 * nothing that arrives here is trusted: a token counts only in the WebView it was made for, only for sites its
 * script is meant for, and with limits on size and number.
 */
class PageScripts(
    private val context: Context,
    private val db: ArchDatabase,
    private val prefs: Prefs,
    private val scope: CoroutineScope,
) {
    /** What a script may ask of the browser. */
    interface Host {
        fun copy(text: String)
        fun openTab(url: String, background: Boolean)
        fun download(url: String, name: String)
    }

    /** A menu entry that a script registered in the document [doc]. */
    class Command internal constructor(val label: String, internal val doc: String, val run: () -> Unit)

    /** What was installed into one WebView. */
    private class Page(val private: Boolean) {
        val handlers = HashMap<Long, ScriptHandler>()
        /** One secret per script; see userscript.js. */
        val tokens = HashMap<Long, String>()
        val commands = LinkedHashMap<String, Command>()
        var listening = false
        var requests = 0
    }

    var host: Host? = null
    var scripts: List<UserScript> = emptyList()
        private set

    val supported = WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)
    val supportsUserScripts = supported && WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)

    private val pages = WeakHashMap<WebView, Page>()
    private val template by lazy {
        context.assets.open("userscript.js").bufferedReader().use { it.readText() }
            .split("__TOKEN__", "__SITES__", "__CONFIG__", "__REQUIRES__", "__CODE__")
    }

    /** One at a time, so that an older write can't overtake a newer one. */
    private val storage = Dispatchers.IO.limitedParallelism(1)
    private val network = Dispatchers.IO.limitedParallelism(4)

    /** Scripts whose stored values are not in the database yet. */
    private val dirty = HashSet<Long>()

    /** When a script last did something the user notices, by script id. */
    private val actions = HashMap<Long, ArrayDeque<Long>>()

    suspend fun load() {
        val rows = withContext(storage) { read() }
        val old = scripts.associateBy { it.id }
        // Values in memory are newer than the saved ones, and open pages keep changing them.
        scripts = rows.map { r -> UserScript(r.id, r.source, r.enabled, json(r.resources), old[r.id]?.values ?: json(r.data)) }
    }

    private class Saved(val id: Long, val enabled: Boolean, val source: String, val resources: String, val data: String)

    private fun read(): List<Saved> =
        db.readableDatabase.rawQuery("SELECT _id,enabled FROM scripts ORDER BY _id", null).use { c ->
            buildList {
                while (c.moveToNext()) {
                    val id = c.getLong(0)
                    add(Saved(id, c.getInt(1) == 1, column(id, "source"), column(id, "resources"), column(id, "data")))
                }
            }
        }

    /** In pieces: a row of more than 2 MB does not fit a cursor window and would throw at every start. */
    private fun column(id: Long, name: String): String = buildString {
        var at = 1
        while (true) {
            val part = db.readableDatabase.rawQuery("SELECT substr($name,$at,$PIECE) FROM scripts WHERE _id=$id", null).use { c ->
                if (c.moveToFirst()) c.getString(0).orEmpty() else ""
            }
            if (part.isEmpty()) break
            append(part)
            at += PIECE
        }
    }

    private fun json(text: String) = runCatching { JSONObject(text) }.getOrElse { JSONObject() }

    // ---- putting scripts into WebViews ----

    /** Private tabs get no userscripts: a script could remember what was done there. */
    fun install(wv: WebView, private: Boolean) {
        if (!supported) return
        val page = pages.getOrPut(wv) { Page(private) }
        val old = HashMap(page.handlers)
        page.handlers.clear()
        tweaks().takeIf { it.isNotEmpty() }?.let { put(wv, page, TWEAKS, it) }
        val active = if (page.private || !supportsUserScripts) emptyList() else scripts.filter { it.enabled }
        if (active.isNotEmpty()) {
            // Not anew each time: that would cut off the scripts of the open page.
            if (!page.listening) {
                WebViewCompat.addWebMessageListener(wv, BRIDGE, setOf("*")) { view, message, origin, mainFrame, reply ->
                    // .data throws for a binary message, which a page can send from a frame no script ran in.
                    runCatching { message.data }.getOrNull()?.let { onMessage(view, page, it, origin, mainFrame, reply) }
                }
                page.listening = true
            }
            active.forEach { put(wv, page, it.id, wrap(page, it.id, rest(it))) }
        } else if (page.listening) {
            WebViewCompat.removeWebMessageListener(wv, BRIDGE)
            page.listening = false
        }
        // Without scripts too: one may be switched on while the page is open.
        if (!page.private && supportsUserScripts) putLast(wv, page)
        // Afterwards: a page that starts in between has the old scripts rather than none.
        old.values.forEach { it.remove() }
    }

    private fun put(wv: WebView, page: Page, key: Long, js: String) {
        page.handlers[key] = WebViewCompat.addDocumentStartJavaScript(wv, js, setOf("*"))
    }

    /**
     * Scripts run in the order they were added. When this one does, every userscript has taken the bridge.
     * Its name stays taken for good: document.open() makes WebView run the scripts again in the same window, and
     * a page could have put a bridge of its own there, which would be handed the tokens.
     */
    private fun putLast(wv: WebView, page: Page) = put(wv, page, LAST, LOCK)

    /** Settings or scripts changed; open pages follow on their next load. */
    fun refresh() = pages.entries.map { it.key to it.value.private }.forEach { (wv, private) -> install(wv, private) }

    /** [wv] is about to be destroyed. */
    fun forget(wv: WebView) { pages.remove(wv) }

    private fun tweaks(): String = buildString {
        if (prefs.doNotTrack) append(
            "for(const[k,v]of[['doNotTrack','1'],['globalPrivacyControl',true]])" +
                "Object.defineProperty(Navigator.prototype,k,{get:()=>v,configurable:true});"
        )
        if (prefs.forceZoom) append(
            "addEventListener('DOMContentLoaded',()=>{for(const m of document.querySelectorAll('meta[name=viewport]'))" +
                "m.content=m.content.replace(/(maximum-scale|user-scalable|minimum-scale)\\s*=\\s*[^,;]+[,;]?/gi,'')});"
        )
        if (prefs.pageCss.isNotBlank()) append(styleJs(prefs.pageCss, "user"))
    }

    private fun wrap(page: Page, id: Long, rest: String): String {
        val token = page.tokens.getOrPut(id) {
            ByteArray(TOKEN / 2).also(SecureRandom()::nextBytes).joinToString("") { "%02x".format(it) }
        }
        return template[0] + JSONObject.quote(token) + rest
    }

    /** The script's text after the token, the same for every page. Off the main thread [values] must be a copy. */
    private fun rest(s: UserScript, values: JSONObject = s.values): String {
        val sites = JSONObject().put("noFrames", s.noFrames)
            .put("include", JSONArray(s.include)).put("exclude", JSONArray(s.exclude))
        val config = JSONObject()
            .put("id", s.id).put("runAt", s.runAt)
            .put("values", values)
            .put("resources", JSONObject(s.namedResources.associate { (n, url) -> n to s.resources.optString(url) }))
            .put(
                "info", JSONObject().put("scriptHandler", "Arch").put(
                    "script", JSONObject().put("name", s.name).put("namespace", s.namespace)
                        .put("version", s.version).put("description", s.description)
                )
            )
        val (sites0, config0, requires, code, end) = template.drop(1)
        return sites0 + JSONObject.quote(sites.toString()) + config0 + JSONObject.quote(config.toString()) +
            requires + required(s, s.resources) + code + s.source + end
    }

    private fun required(s: UserScript, resources: JSONObject) =
        s.requires.joinToString("") { "\n" + resources.optString(it) + "\n;" }

    // ---- menu commands ----

    /** May say yes for a page that was just left; [commands] knows for sure. */
    fun hasCommands(wv: WebView?): Boolean = pages[wv]?.commands?.isNotEmpty() == true

    /** The commands of the document now open. The page itself is asked which one that is, as no callback order can tell. */
    fun commands(wv: WebView, then: (List<Command>) -> Unit) = wv.evaluateJavascript(bounded("''+performance.timeOrigin", 40)) { json ->
        val doc = runCatching { JSONTokener(json).nextValue() as? String }.getOrNull()
        then(pages[wv]?.commands?.values.orEmpty().filter { it.doc == doc })
    }

    // ---- messages from scripts ----

    private fun onMessage(wv: WebView, page: Page, text: String, origin: Uri, mainFrame: Boolean, reply: JavaScriptReplyProxy) {
        if (text.length !in TOKEN..MAX_MESSAGE) return
        val token = text.substring(0, TOKEN)
        val id = page.tokens.entries.firstOrNull { it.value == token }?.key ?: return
        val script = scripts.firstOrNull { it.id == id && it.enabled } ?: return
        if (!script.mayRunAt(origin.toString())) return
        try {
            handle(wv, page, script, JSONObject(text.substring(TOKEN)), origin, mainFrame, reply)
        } catch (e: JSONException) {
            // not one of ours
        } catch (e: StackOverflowError) {
            // nested too deeply to be one of ours
        }
    }

    private fun handle(
        wv: WebView, page: Page, script: UserScript, m: JSONObject, origin: Uri, mainFrame: Boolean, reply: JavaScriptReplyProxy,
    ) {
        when (m.getString("op")) {
            "set" -> store(script, m.getString("key"), m.getString("value"))
            "delete" -> store(script, m.getString("key"), null)
            "clipboard" -> if (mayAct(wv, script)) host?.copy(m.getString("text").take(MAX_CLIP))
            "open" -> web(m.getString("url"))?.let { if (mayAct(wv, script)) host?.openTab(it, m.optBoolean("background")) }
            "download" -> web(m.getString("url"))?.let { if (mayAct(wv, script)) host?.download(it, m.optString("name").take(200)) }
            "menu" -> if (mainFrame) {
                val doc = m.getString("doc")
                val id = m.getString("id")
                page.commands.values.removeAll { it.doc != doc } // of a page that is gone
                if (page.commands.size < 200) page.commands["${script.id}/$id"] =
                    Command("${script.name.take(40)}: ${m.getString("label")}".take(80), doc) {
                        runCatching { reply.postMessage(JSONObject().put("script", script.id).put("command", id).toString()) }
                    }
            }
            "unmenu" -> if (mainFrame) page.commands.remove("${script.id}/${m.getString("id")}")
            "request" -> {
                val call = m.getString("call")
                fun answer(a: JSONObject) =
                    runCatching { reply.postMessage(a.put("script", script.id).put("call", call).toString()) }
                if (page.requests >= 200) {
                    answer(JSONObject().put("error", "Too many requests"))
                    return
                }
                page.requests++
                scope.launch {
                    val a = withContext(network) { request(script, m, origin.host.orEmpty().lowercase()) }
                    page.requests--
                    answer(a)
                }
            }
        }
    }

    private fun web(url: String) = url.takeIf { it.startsWith("https://") || it.startsWith("http://") }

    /** Opening tabs, downloads and the clipboard: only from the tab on screen, and ten times in ten seconds at most. */
    private fun mayAct(wv: WebView, script: UserScript): Boolean {
        if (!wv.isAttachedToWindow) return false
        val now = SystemClock.elapsedRealtime()
        val times = actions.getOrPut(script.id) { ArrayDeque() }
        while (times.isNotEmpty() && now - times.first() > 10_000) times.removeFirst()
        if (times.size >= 10) return false
        times.addLast(now)
        return true
    }

    /** [value] is JSON text; null deletes. */
    private fun store(script: UserScript, key: String, value: String?) {
        val before = if (script.values.has(key)) key.length + script.values.optString(key).length else 0
        val size = script.stored - before + if (value == null) 0 else key.length + value.length
        if (value != null && size > MAX_VALUES) return
        script.stored = size
        script.values.put(key, value) // null removes the key
        if (!dirty.add(script.id)) return
        scope.launch {
            delay(300) // scripts like to save many values in a row
            dirty.remove(script.id)
            // The current one: the script may have been edited meanwhile, and its values went along.
            val s = scripts.firstOrNull { it.id == script.id } ?: return@launch
            // A copy, as pages go on changing the original on this thread. The texts in it are shared, so it is cheap.
            val values = JSONObject(s.values, s.values.keys().asSequence().toList().toTypedArray())
            // Megabytes, for some scripts. On `storage`, so that an older text can't come after a newer one.
            val rest = withContext(storage) { rest(s, values) }
            if (scripts.none { it === s }) refresh() // edited, switched off or loaded again meanwhile
            // Values are part of the installed text, so the next page needs a new one.
            // ponytail: WebView takes the text on this thread only, one copy for each open page.
            else pages.entries.map { it.key to it.value }.forEach { (wv, page) ->
                val old = page.handlers[s.id] ?: return@forEach
                val last = page.handlers[LAST]
                put(wv, page, s.id, wrap(page, s.id, rest))
                putLast(wv, page)
                old.remove()
                last?.remove()
            }
            withContext(storage) { runCatching { db.put("scripts", s.id, ContentValues().apply { put("data", values.toString()) }) } }
        }
    }

    /** GM_xmlhttpRequest: no cookies, https only, and just the hosts the script declared, on every redirect. */
    private fun request(script: UserScript, m: JSONObject, pageHost: String): JSONObject = try {
        // Host would reach a server that was not allowed; scripts get no cookies, not even written by hand.
        // A false length would make the rest of the body look like another request.
        val headers = m.getJSONObject("headers").let { h -> h.keys().asSequence().associateWith(h::getString) }
            .filterKeys { it.trim().lowercase() !in NO_HEADERS }
        val body = if (m.isNull("data")) null else m.getString("data").toByteArray()
        val c = Http.open(m.getString("url"), m.getString("method").uppercase(), headers, body) { mayRequest(script, it, pageHost) }
        try {
            val bytes = Http.read((if (c.responseCode >= 400) c.errorStream else c.inputStream) ?: ByteArray(0).inputStream(), MAX_ANSWER)
            JSONObject().put("status", c.responseCode).put("url", c.url.toString()).put("type", c.contentType.orEmpty())
                .put("headers", c.headerFields.entries.filter { it.key != null }.joinToString("\r\n") { (k, v) -> "$k: ${v.joinToString(", ")}" })
                .put("body", if (m.getBoolean("binary")) Base64.encodeToString(bytes, Base64.NO_WRAP) else String(bytes, charsetOf(c.contentType)))
        } finally {
            c.disconnect()
        }
    } catch (e: Exception) { // whatever a page's input makes the HTTP client throw must not end Arch
        JSONObject().put("error", e.message ?: "failed")
    } catch (e: OutOfMemoryError) {
        JSONObject().put("error", "Too large")
    }

    /**
     * A public name can point into the user's own network; only a script that names the host may follow it there.
     * ponytail: the connection looks the name up again, so a server that changes its answer in between gets past.
     * It still has to present a valid certificate for its name.
     */
    private fun mayRequest(script: UserScript, url: URL, pageHost: String): Boolean {
        val host = url.host.lowercase()
        // A backslash ends the host for the HTTP client but not for URL: a redirect could name two hosts at once.
        return url.protocol == "https" && '\\' !in url.toString() && script.mayConnect(host, pageHost) &&
            (script.namesHost(host, pageHost) || InetAddress.getAllByName(host).none { LocalNet.isLocal(it) })
    }

    // ---- managing scripts ----

    /** The script that installing [s] would overwrite. */
    fun replacedBy(s: UserScript): UserScript? = scripts.firstOrNull { it.name == s.name && it.namespace == s.namespace }

    /**
     * Fetch what [source] needs and save it over the script [id], or the one it replaces.
     * Throws IOException or IllegalArgumentException with a message for the user.
     */
    suspend fun save(source: String, id: Long = 0) {
        require(UserScript.isScript(source)) { context.getString(R.string.scripts_not_a_script) }
        require(source.length <= UserScript.MAX_SOURCE) { context.getString(R.string.scripts_too_large) }
        val s = withContext(Dispatchers.Default) { UserScript.preview(source) }
        val resources = withContext(Dispatchers.IO) {
            val files = JSONObject()
            var left = MAX_RESOURCES
            (s.requires + s.namedResources.map { it.second }).distinct().forEach { url ->
                val text = Http.text(url, left)
                left -= text.length
                files.put(url, text)
            }
            files
        }
        // Each on its own: code with one brace too many would end the wrapper and run on every site.
        checkSyntax(required(s, resources))
        checkSyntax(source)
        val old = scripts.firstOrNull { it.id == id } ?: replacedBy(s)
        try {
            withContext(storage) {
                db.put("scripts", old?.id ?: 0, ContentValues().apply {
                    put("source", source)
                    put("resources", resources.toString())
                })
            }
        } catch (e: SQLException) {
            throw IOException(e.message, e)
        }
        load()
        refresh()
    }

    suspend fun setEnabled(id: Long, enabled: Boolean) {
        withContext(storage) { db.put("scripts", id, ContentValues().apply { put("enabled", if (enabled) 1 else 0) }) }
        load()
        refresh()
    }

    suspend fun delete(id: Long) {
        withContext(storage) { db.delete("scripts", id) }
        load()
        refresh()
    }

    /** Compile [code] as a function body, without running it, in a WebView of its own. No answer counts as an error. */
    @SuppressLint("SetJavaScriptEnabled")
    private suspend fun checkSyntax(code: String) {
        val wv = WebView(context)
        val error = try {
            withTimeoutOrNull(10_000) {
                suspendCancellableCoroutine<String?> { c ->
                    wv.settings.javaScriptEnabled = true
                    wv.webViewClient = object : WebViewClient() {
                        override fun onPageFinished(view: WebView, url: String) {
                            view.evaluateJavascript("(()=>{try{new Function(${JSONObject.quote(code)});return'ok'}catch(e){return''+e}})()") {
                                if (c.isActive) c.resume(runCatching { JSONTokener(it).nextValue() as? String }.getOrNull())
                            }
                        }

                        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                            if (c.isActive) c.resume(null)
                            return true
                        }
                    }
                    wv.loadUrl("about:blank")
                }
            }
        } finally {
            wv.destroy()
        }
        require(error == "ok") { error ?: context.getString(R.string.scripts_check_failed) }
    }

    companion object {
        private const val BRIDGE = "archBridge"
        private const val TOKEN = 32
        private const val TWEAKS = -1L
        private const val LAST = -2L
        private const val LOCK = "Object.defineProperty(window,'$BRIDGE'," +
            "{value:undefined,writable:false,enumerable:false,configurable:false});"
        private val NO_HEADERS = setOf("host", "cookie", "content-length", "transfer-encoding")

        /** Characters, which can take four bytes each: a piece must fit a cursor window of 2 MB. */
        private const val PIECE = 400_000
        private const val MAX_MESSAGE = 10_000_000
        private const val MAX_VALUES = 5_000_000
        private const val MAX_RESOURCES = 5_000_000
        private const val MAX_ANSWER = 10_000_000
        private const val MAX_CLIP = 100_000 // more does not fit the call to the clipboard service

        private fun charsetOf(type: String?): java.nio.charset.Charset = runCatching {
            charset(type.orEmpty().substringAfter("charset=", "utf-8").substringBefore(';').trim(' ', '"'))
        }.getOrDefault(Charsets.UTF_8)

        /** Add [css] to the page once per [name]. A constructed sheet, because a page's CSP can forbid <style>. */
        fun styleJs(css: String, name: String): String =
            "(()=>{const k=Symbol.for('arch-$name');if(document[k])return;document[k]=1;const s=new CSSStyleSheet();" +
                "s.replaceSync(${JSONObject.quote(css)});document.adoptedStyleSheets=[...document.adoptedStyleSheets,s]})();"
    }
}
