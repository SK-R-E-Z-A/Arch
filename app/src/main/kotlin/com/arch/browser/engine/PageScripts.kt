package com.arch.browser.engine

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.util.Base64
import android.webkit.WebView
import androidx.webkit.JavaScriptReplyProxy
import androidx.webkit.ScriptHandler
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.arch.browser.data.ArchDatabase
import com.arch.browser.util.Http
import com.arch.browser.util.Prefs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.security.SecureRandom
import java.util.WeakHashMap

/** Everything Arch runs inside pages before their own scripts: small tweaks and userscripts. Main thread. */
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

    class Command(val label: String, val run: () -> Unit)

    var host: Host? = null
    var scripts: List<UserScript> = emptyList()
        private set

    val supported = WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)
    val supportsUserScripts = supported && WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)

    private val installed = WeakHashMap<WebView, List<ScriptHandler>>()
    private val commands = WeakHashMap<WebView, LinkedHashMap<String, Command>>()
    private val template by lazy { context.assets.open("userscript.js").bufferedReader().use { it.readText() } }

    /** One secret per script and run; see userscript.js. */
    private val tokens = HashMap<String, Long>()

    suspend fun load() {
        scripts = withContext(Dispatchers.IO) {
            db.all("scripts", "_id") { c ->
                UserScript(c.getLong(0), c.getString(1), c.getInt(2) == 1, c.getString(3), c.getString(4))
            }
        }
    }

    /** Private tabs get no userscripts: a script could remember what was done there. */
    fun install(wv: WebView, private: Boolean) {
        if (!supported) return
        installed.remove(wv)?.forEach { it.remove() }
        val add = ArrayList<ScriptHandler>()
        fun put(js: String) = add.add(WebViewCompat.addDocumentStartJavaScript(wv, js, setOf("*")))
        tweaks().takeIf { it.isNotEmpty() }?.let(::put)
        val active = if (private || !supportsUserScripts) emptyList() else scripts.filter { it.enabled }
        if (supportsUserScripts) {
            WebViewCompat.removeWebMessageListener(wv, BRIDGE)
            if (active.isNotEmpty()) {
                WebViewCompat.addWebMessageListener(wv, BRIDGE, setOf("*")) { view, message, origin, _, reply ->
                    message.data?.let { onMessage(view, it, origin, reply) }
                }
                active.forEach { put(wrap(it)) }
                put("delete window.$BRIDGE;") // last: every script has taken it by now
            }
        }
        installed[wv] = add
    }

    /** Settings or scripts changed; open pages follow on their next load. */
    fun refresh(privateTabs: Set<WebView>) = installed.keys.toList().forEach { install(it, it in privateTabs) }

    fun commands(wv: WebView?): List<Command> = commands[wv]?.values.orEmpty().toList()
    fun pageStarted(wv: WebView) { commands.remove(wv) }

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

    private fun wrap(s: UserScript): String {
        val token = ByteArray(TOKEN / 2).also(SecureRandom()::nextBytes).joinToString("") { "%02x".format(it) }
        tokens[token] = s.id
        val resources = JSONObject(s.resources)
        val config = JSONObject()
            .put("id", s.id).put("token", token).put("noFrames", s.noFrames).put("runAt", s.runAt)
            .put("include", JSONArray(s.include)).put("exclude", JSONArray(s.exclude))
            .put("values", JSONObject(s.data))
            .put("resources", JSONObject(s.namedResources.associate { (n, url) -> n to resources.optString(url) }))
            .put(
                "info", JSONObject().put("scriptHandler", "Arch").put(
                    "script", JSONObject().put("name", s.name).put("version", s.version).put("description", s.description)
                )
            )
        val code = s.requires.joinToString("") { "\n" + resources.optString(it) + "\n;" } + "\n" + s.source + "\n"
        val (before, middle) = template.substringAfter("(() => {").split("__CONFIG__")
        val (start, end) = middle.split("__CODE__")
        return "(() => {" + before + config + start + code + end
    }

    private fun onMessage(wv: WebView, text: String, origin: Uri, reply: JavaScriptReplyProxy) {
        val script = tokens[text.take(TOKEN)]?.let { id -> scripts.firstOrNull { it.id == id && it.enabled } } ?: return
        val m = JSONObject(text.substring(TOKEN))
        when (m.getString("op")) {
            "set" -> store(script) { put(m.getString("key"), m.get("value")) }
            "delete" -> store(script) { remove(m.getString("key")) }
            "clipboard" -> host?.copy(m.getString("text"))
            "open" -> web(m.getString("url"))?.let { host?.openTab(it, m.optBoolean("background")) }
            "download" -> web(m.getString("url"))?.let { host?.download(it, m.optString("name")) }
            "menu" -> {
                val id = m.getString("id")
                commands.getOrPut(wv) { LinkedHashMap() }["${script.id}/$id"] =
                    Command("${script.name}: ${m.getString("label")}".take(80)) {
                        reply.postMessage(JSONObject().put("script", script.id).put("command", id).toString())
                    }
            }
            "unmenu" -> commands[wv]?.remove("${script.id}/${m.getString("id")}")
            "request" -> scope.launch {
                val answer = withContext(Dispatchers.IO) { request(script, m, origin.host.orEmpty()) }
                runCatching { reply.postMessage(answer.put("script", script.id).put("call", m.getString("call")).toString()) }
            }
        }
    }

    private fun web(url: String) = url.takeIf { it.startsWith("https://") || it.startsWith("http://") }

    private fun store(script: UserScript, change: JSONObject.() -> Unit) {
        val data = JSONObject(script.data).apply(change).toString()
        if (data.length > 5_000_000) return
        script.data = data
        scope.launch(Dispatchers.IO.limitedParallelism(1)) {
            db.put("scripts", script.id, ContentValues().apply { put("data", script.data) })
        }
    }

    /** GM_xmlhttpRequest: no cookies, https only, and just the hosts the script declared, on every redirect. */
    private fun request(script: UserScript, m: JSONObject, pageHost: String): JSONObject = try {
        val headers = m.getJSONObject("headers").let { h -> h.keys().asSequence().associateWith(h::getString) }
        val body = if (m.isNull("data")) null else m.getString("data").toByteArray()
        val c = Http.open(m.getString("url"), m.getString("method").uppercase(), headers, body) {
            it.protocol == "https" && script.mayConnect(it.host.lowercase(), pageHost)
        }
        val bytes = Http.read((if (c.responseCode >= 400) c.errorStream else c.inputStream) ?: ByteArray(0).inputStream(), 20_000_000)
        JSONObject().put("status", c.responseCode).put("url", c.url.toString()).put("type", c.contentType.orEmpty())
            .put("headers", c.headerFields.entries.filter { it.key != null }.joinToString("\r\n") { (k, v) -> "$k: ${v.joinToString(", ")}" })
            .put("body", if (m.getBoolean("binary")) Base64.encodeToString(bytes, Base64.NO_WRAP) else String(bytes, charsetOf(c.contentType)))
    } catch (e: IOException) {
        JSONObject().put("error", e.message ?: "failed")
    } catch (e: IllegalArgumentException) {
        JSONObject().put("error", e.message ?: "failed")
    }

    // ---- managing scripts ----

    /** Fetch what [source] needs and save it; replaces the script with id [id], or one of the same name. */
    suspend fun save(source: String, id: Long = 0) {
        val s = UserScript(0, source, true, "{}", "{}")
        val old = scripts.firstOrNull { it.id == id } ?: scripts.firstOrNull { it.name == s.name }
        withContext(Dispatchers.IO) {
            val resources = JSONObject()
            (s.requires + s.namedResources.map { it.second }).distinct().forEach { resources.put(it, Http.text(it)) }
            db.put("scripts", old?.id ?: 0, ContentValues().apply {
                put("source", source)
                put("resources", resources.toString())
            })
        }
        load()
    }

    suspend fun setEnabled(id: Long, enabled: Boolean) {
        withContext(Dispatchers.IO) { db.put("scripts", id, ContentValues().apply { put("enabled", if (enabled) 1 else 0) }) }
        load()
    }

    suspend fun delete(id: Long) {
        withContext(Dispatchers.IO) { db.delete("scripts", id) }
        load()
    }

    companion object {
        private const val BRIDGE = "archBridge"
        private const val TOKEN = 32

        private fun charsetOf(type: String?): java.nio.charset.Charset = runCatching {
            charset(type.orEmpty().substringAfter("charset=", "utf-8").substringBefore(';').trim(' ', '"'))
        }.getOrDefault(Charsets.UTF_8)

        /** Add [css] to the page once per [name]. A constructed sheet, because a page's CSP can forbid <style>. */
        fun styleJs(css: String, name: String): String =
            "(()=>{const k=Symbol.for('arch-$name');if(document[k])return;document[k]=1;const s=new CSSStyleSheet();" +
                "s.replaceSync(${JSONObject.quote(css)});document.adoptedStyleSheets=[...document.adoptedStyleSheets,s]})();"
    }
}
