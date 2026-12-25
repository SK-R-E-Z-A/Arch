package com.arch.browser.engine

import android.util.Base64
import android.webkit.WebView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import org.json.JSONTokener
import java.io.IOException
import java.net.URL
import java.util.UUID
import kotlin.coroutines.resume

/**
 * Saves a blob: address, which exists only inside its page: the page reads it, Arch fetches the
 * result in pieces with evaluateJavascript. The page may answer whatever it likes; all it can gain
 * is a file with contents of its choice, which any download gives it anyway.
 *
 * ponytail: fails if the page revokes the address right after the click or its CSP forbids
 * fetching blob:. Catching those needs a hook on URL.createObjectURL in every page.
 */
object PageFile {

    /** Largest file taken from a page. */
    const val MAX = 30_000_000

    /** Base64 characters per piece; whole groups of four, so each piece decodes by itself. */
    private const val PIECE = 1 shl 20

    /** Only the page's own origin can read a blob, and we can only ask its main frame. */
    fun readable(blob: String, page: String?): Boolean {
        val from = blob.takeIf { it.startsWith("blob:") }?.let { origin(it.substring(5)) }
        return from != null && from == origin(page.orEmpty())
    }

    private fun origin(url: String): String? = runCatching { URL(url) }.getOrNull()
        ?.takeIf { (it.protocol == "https" || it.protocol == "http") && it.host.isNotEmpty() }
        ?.let { "${it.protocol}://${it.host.lowercase()}:${if (it.port >= 0) it.port else it.defaultPort}" }

    /** Main thread. Null if it can't be read or is larger than [MAX]. */
    suspend fun save(wv: WebView, url: String, private: Boolean, downloads: Downloads): Downloads.Item? {
        val key = "arch" + UUID.randomUUID().toString().replace("-", "")
        try {
            ask(wv, start(key, JSONObject.quote(url)))
            val (_, size, type, name) = withTimeoutOrNull(60_000) { ready(wv, key) } ?: return null
            val length = size.toIntOrNull() ?: -1
            if (length < 0 || length % 4 != 0 || length > MAX / 3 * 4 + 4) return null
            return downloads.save(name.take(500), type.take(100), private) { out ->
                var at = 0
                while (at < length) {
                    val js = bounded("window.$key.data.slice($at,${at + PIECE})", PIECE)
                    val piece = withContext(Dispatchers.Main) { ask(wv, js) } as? String
                    if (piece == null || piece.length != minOf(PIECE, length - at)) throw IOException("The page is gone")
                    out.write(Base64.decode(piece, Base64.DEFAULT))
                    at += piece.length
                }
            }
        } finally {
            runCatching { wv.evaluateJavascript("delete window.$key", null) }
        }
    }

    private fun start(key: String, url: String) =
        "(()=>{const u=$url,s=window.$key={};" +
            "const a=[...document.querySelectorAll('a[download]')].find(a=>a.href===u);s.name=a?a.download:'';" +
            "fetch(u).then(r=>r.blob()).then(b=>{if(b.size>$MAX)throw 0;s.type=b.type;const r=new FileReader();" +
            "r.onload=()=>{s.data=b.size?r.result.slice(r.result.indexOf(',')+1):'';s.state='ready'};" +
            "r.onerror=()=>{s.state='failed'};r.readAsDataURL(b)}).catch(()=>{s.state='failed'})})()"

    /**
     * Wait for the page to finish reading; null if it failed or has gone away. Else state, length, type and name,
     * one string so that [bounded] can limit it. The name is last: it may hold a line break.
     */
    private suspend fun ready(wv: WebView, key: String): List<String>? {
        suspend fun state() = (ask(
            wv,
            bounded(
                "(()=>{const s=window.$key;return s?[s.state||'',s.data?s.data.length:0," +
                    "(''+(s.type||'')).slice(0,100),(''+(s.name||'')).slice(0,500)].join('\\n'):null})()",
                1_000,
            ),
        ) as? String)?.split('\n', limit = 4)
        var s = state()
        while (s != null && s[0].isEmpty()) {
            delay(150)
            s = state()
        }
        return s?.takeIf { it.size == 4 && it[0] == "ready" }
    }

    /** Never answered once the WebView is destroyed, hence the time limit. */
    private suspend fun ask(wv: WebView, js: String): Any? {
        val json = withTimeoutOrNull(20_000) {
            suspendCancellableCoroutine<String?> { c -> wv.evaluateJavascript(js) { if (c.isActive) c.resume(it) } }
        } ?: return null
        return runCatching { JSONTokener(json).nextValue() }.getOrNull()
    }
}
