package com.arch.browser.engine

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.util.Base64
import android.webkit.CookieManager
import android.webkit.MimeTypeMap
import android.webkit.URLUtil
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.arch.browser.data.ArchDatabase
import com.arch.browser.util.Http
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.net.HttpURLConnection
import java.nio.charset.Charset
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.coroutineContext

/**
 * Downloads that can be paused and survive a dropped connection: the file is written in place and
 * continued with a Range request, guarded by If-Range so a changed file starts over.
 * [DownloadService] keeps the process alive while any of them runs.
 *
 * Call from the main thread. A download's state only changes there, so a cancelled job can never
 * overwrite what the user just chose; the work itself runs on Dispatchers.IO.
 */
class Downloads(
    private val context: Context,
    private val db: ArchDatabase,
    private val scope: CoroutineScope,
    /** Plain http only for hosts the user approved. */
    private val mayLoad: (Uri) -> Boolean,
) {
    /** Stored by position: only ever add at the end. WAITING: for one of the [MAX_RUNNING] places. */
    enum class State { RUNNING, PAUSED, FAILED, DONE, WAITING }

    data class Item(
        val id: Long,
        /** Empty for a file the page made itself; that can't be fetched again. */
        val url: String,
        val name: String,
        val mime: String?,
        val agent: String?,
        /** content: URI in the Downloads folder, or a path on Android 8-9. */
        val target: String,
        val total: Long = -1,
        val done: Long = 0,
        /** ETag or Last-Modified of what we have so far. */
        val tag: String? = null,
        val state: State = State.WAITING,
        /** Why it failed; not kept across restarts. */
        val error: String? = null,
    ) {
        /** From a private tab: not in the database, so gone from the list when Arch closes. */
        val private get() = id < 0
        val active get() = state == State.RUNNING || state == State.WAITING
    }

    private val _items = MutableStateFlow<List<Item>>(emptyList())
    val items: StateFlow<List<Item>> = _items

    private val _finished = MutableSharedFlow<Item>(extraBufferCapacity = 8)
    /** Downloads that just ended, DONE or FAILED. */
    val finished: SharedFlow<Item> = _finished

    private val jobs = HashMap<Long, Job>()
    private val cookies = HashMap<Long, (String) -> String?>()
    private val nextPrivate = AtomicLong(-1)
    private val slots = Semaphore(MAX_RUNNING)
    private val writes = Dispatchers.IO.limitedParallelism(1)

    private val loading = scope.launch {
        val saved = withContext(Dispatchers.IO) {
            db.all("downloads", "_id DESC") { c ->
                val item = Item(
                    c.getLong(0), c.getString(1), c.getString(2), c.getString(3), c.getString(4), c.getString(5), c.getLong(6),
                    c.getLong(7), c.getString(8), State.entries.getOrElse(c.getInt(9)) { State.FAILED },
                )
                if (item.active) item.copy(state = State.PAUSED) else item // Arch was closed or killed meanwhile
            }
        }
        _items.update { it + saved }
    }

    /** Returns the file name, or null if [url] is not something we can fetch. */
    fun start(url: String, agent: String?, disposition: String?, mime: String?, private: Boolean, name: String = "", cookies: (String) -> String?): String? {
        if (!URLUtil.isNetworkUrl(url)) return null
        val file = safeName(name).ifEmpty { fileName(url, disposition, mime) }
        scope.launch {
            loading.join()
            val item = withContext(Dispatchers.IO) {
                runCatching { insert(Item(0, url, file, mime, agent, newTarget(file, mime)), private) }.getOrNull()
            }
            if (item == null) return@launch report(Item(if (private) -1 else 0, url, file, mime, agent, "", state = State.FAILED))
            this@Downloads.cookies[item.id] = cookies
            _items.update { listOf(item) + it }
            run(item.id)
        }
        return file
    }

    /** A page-made file (data: address). Null if it is broken, too large or can't be written. */
    suspend fun saveData(data: String, private: Boolean): Item? {
        if (!data.startsWith("data:", ignoreCase = true) || ',' !in data || data.length > PageFile.MAX / 3 * 4 + 200) return null
        val head = data.substring(5, data.indexOf(','))
        val mime = head.substringBefore(';').ifEmpty { "text/plain" }
        return save(nameFor(mime), mime, private) { out ->
            val bytes = percentDecode(data, data.indexOf(',') + 1)
            out.write(if (head.endsWith(";base64", ignoreCase = true)) Base64.decode(bytes, Base64.DEFAULT) else bytes)
        }
    }

    /** Create a file and fill it; [write] runs on Dispatchers.IO. If that throws, the file is removed and null returned. */
    suspend fun save(name: String, mime: String?, private: Boolean, write: suspend (OutputStream) -> Unit): Item? {
        loading.join()
        val file = safeName(name).ifEmpty { nameFor(mime) }
        val item = withContext(Dispatchers.IO) {
            var target: String? = null
            try {
                val new = Item(0, "", file, mime, null, newTarget(file, mime).also { target = it }, state = State.DONE)
                ParcelFileDescriptor.AutoCloseOutputStream(open(new)).use { write(it) }
                publish(new)
                val size = size(new)
                insert(new.copy(total = size, done = size), private)
            } catch (e: Exception) {
                target?.let(::deleteFile)
                if (e is CancellationException) throw e
                null
            }
        } ?: return null
        _items.update { listOf(item) + it }
        report(item)
        return item
    }

    fun pause(id: Long) {
        jobs[id]?.cancel()
        set(id) { if (it.active) it.copy(state = State.PAUSED) else it }
    }

    fun pauseAll() = _items.value.filter { it.active }.forEach { pause(it.id) }

    /** Continue a paused download, or try a failed one again. */
    fun resume(id: Long) {
        val item = find(id) ?: return
        if (item.active || item.state == State.DONE || item.url.isEmpty()) return
        run(id)
    }

    /** Forget the download; an unfinished file goes too, a finished one only if [file]. */
    fun remove(id: Long, file: Boolean) {
        val item = find(id) ?: return
        val job = jobs.remove(id)
        cookies.remove(id)
        _items.update { list -> list.filter { it.id != id } }
        DownloadService.forget(context, id)
        scope.launch(Dispatchers.IO) {
            job?.cancelAndJoin()
            if (file || item.state != State.DONE) deleteFile(item.target)
            if (!item.private) withContext(writes) { db.delete("downloads", id) }
        }
    }

    /**
     * Open with another app, which may read just this file. Arch itself takes no content: links, so a
     * downloaded web page never runs inside the browser.
     */
    fun view(item: Item): Intent =
        Intent(Intent.ACTION_VIEW).setDataAndType(uri(item), openType(item)).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)

    fun send(item: Item): Intent = Intent.createChooser(
        Intent(Intent.ACTION_SEND).setType(openType(item)).putExtra(Intent.EXTRA_STREAM, uri(item)).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), null,
    )

    /** Servers often send no useful type; then the extension decides. */
    private fun openType(item: Item): String = cleanMime(item.mime).takeIf { it != BINARY }
        ?: MimeTypeMap.getSingleton().getMimeTypeFromExtension(item.name.substringAfterLast('.', "").lowercase())
        ?: BINARY

    private fun uri(item: Item): Uri =
        if (item.target.startsWith("content:")) Uri.parse(item.target)
        else FileProvider.getUriForFile(context, "${context.packageName}.provider", File(item.target))

    // ---- work ----

    private fun find(id: Long) = _items.value.firstOrNull { it.id == id }

    private fun set(id: Long, change: (Item) -> Item) {
        _items.update { list -> list.map { if (it.id == id) change(it) else it } }
        if (id > 0) scope.launch(writes) { find(id)?.let { db.put("downloads", id, values(it)) } } // the newest, whatever order these run in
    }

    private fun run(id: Long) {
        val before = jobs[id]
        before?.cancel()
        val jar = cookies.getOrPut(id) { { url -> CookieManager.getInstance().getCookie(url) } }
        set(id) { it.copy(state = State.WAITING, error = null) }
        jobs[id] = scope.launch {
            before?.join() // two writers would corrupt the file
            slots.withPermit {
                set(id) { it.copy(state = State.RUNNING) }
                val error = withContext(Dispatchers.IO) { fetchAll(id, jar) }
                set(id) {
                    if (error == null) it.copy(state = State.DONE, total = it.done)
                    else it.copy(state = State.FAILED, error = error)
                }
                find(id)?.let(::report)
            }
        }
        // Refused when Arch is not on screen; the download then runs for as long as the process does.
        runCatching { ContextCompat.startForegroundService(context, Intent(context, DownloadService::class.java)) }
    }

    private fun report(item: Item) {
        _finished.tryEmit(item)
        DownloadService.report(context, item)
    }

    /** The server said no, or the disk did; trying again won't help. */
    private class Refused(message: String) : IOException(message)

    /** Fetch, going on after lost connections. Null when complete, otherwise why it failed. */
    private suspend fun fetchAll(id: Long, jar: (String) -> String?): String? {
        var best = find(id)?.done ?: 0L
        var failures = 0
        var wait: Long? = 0
        var error = ""
        while (wait != null) {
            delay(wait)
            try {
                fetch(id, jar)
                find(id)?.let(::publish)
                return null
            } catch (e: Exception) {
                coroutineContext.ensureActive()
                error = e.message ?: e.javaClass.simpleName
                if (e !is IOException || e is Refused) break
                val done = find(id)?.done ?: 0L
                failures = if (done > best) 1 else failures + 1
                best = maxOf(best, done)
                wait = retryDelay(failures)
            }
        }
        // Without a tag the next try starts from zero anyway; don't leave a useless hidden file behind.
        find(id)?.let { if (it.tag == null || it.done == 0L) deleteFile(it.target) }
        return error
    }

    private suspend fun fetch(id: Long, jar: (String) -> String?) {
        var item = find(id) ?: throw CancellationException()
        val size = size(item)
        if (size < item.done || size < 0) { // deleted by the user, expired (Android drops unfinished files after a week), or cut short
            // Let go of the old path first, or newTarget() would count this item's own as taken.
            val target = if (size < 0) { set(id) { it.copy(target = "") }; newTarget(item.name, item.mime) } else item.target
            set(id) { it.copy(target = target, done = 0, tag = null) }
            item = find(id) ?: throw CancellationException().also { if (size < 0) deleteFile(target) }
        }
        val headers = HashMap<String, String>()
        item.agent?.let { headers["User-Agent"] = it }
        headers["Accept-Encoding"] = "identity" // or byte positions would not match
        val tag = item.tag
        if (item.done > 0 && tag != null) {
            headers["Range"] = "bytes=${item.done}-"
            headers["If-Range"] = tag
        }
        val c = connect(item.url, headers, jar)
        coroutineScope {
            // A blocked socket read ignores cancellation; closing the connection ends it.
            val closer = launch(start = CoroutineStart.UNDISPATCHED) { try { awaitCancellation() } finally { c.disconnect() } }
            receive(c, item)
            closer.cancel()
        }
    }

    /** Connecting can't be interrupted, so pausing leaves it to finish by itself and be thrown away. */
    private suspend fun connect(url: String, headers: Map<String, String>, jar: (String) -> String?): HttpURLConnection {
        val opening = scope.async(Dispatchers.IO) {
            Http.open(url, headers = headers, cookies = jar) {
                mayLoad(Uri.parse(it.toString())) || throw Refused("Unencrypted address blocked")
            }
        }
        try {
            return opening.await()
        } catch (e: CancellationException) {
            scope.launch(Dispatchers.IO) { runCatching { opening.await().disconnect() } }
            throw e
        }
    }

    private suspend fun receive(c: HttpURLConnection, item: Item) {
        val id = item.id
        val code = c.responseCode
        if (code == 416 && item.done > 0 && item.done == item.total) return // already complete
        if (code == 408 || code == 429 || code in 500..599) throw IOException("HTTP $code")
        val start = when (code) {
            200, 203 -> 0L // the whole file, even if we asked for the rest
            206 -> rangeStart(c.getHeaderField("Content-Range")).takeIf { it == item.done }
            416 -> null
            else -> throw Refused("HTTP $code")
        }
        if (start == null) { // not the part we asked for: start over
            set(id) { it.copy(done = 0, tag = null) }
            throw IOException("HTTP $code")
        }
        val total = totalSize(c.getHeaderField("Content-Range").takeIf { code == 206 }, start, c.contentLengthLong)
        // Weak ETags don't promise identical bytes, so they can't be used with If-Range.
        val tag = c.getHeaderField("ETag")?.takeIf { !it.startsWith("W/") } ?: c.getHeaderField("Last-Modified")
            ?: item.tag.takeIf { start > 0 } // the server just confirmed it by sending the part
        ParcelFileDescriptor.AutoCloseOutputStream(open(item)).use { out ->
            disk {
                out.channel.truncate(start)
                out.channel.position(start)
            }
            var done: Long = start
            set(id) { it.copy(done = done, total = total, tag = tag) }
            val buffer = ByteArray(64 * 1024)
            var shown = 0L
            try {
                c.inputStream.use { input ->
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        coroutineContext.ensureActive()
                        disk { out.write(buffer, 0, n) }
                        done += n
                        val now = System.currentTimeMillis()
                        if (now - shown > 700) {
                            shown = now
                            set(id) { it.copy(done = done) }
                        }
                    }
                }
            } finally {
                set(id) { it.copy(done = done) }
            }
            // ponytail: a server that caps each part costs a 2 s wait per part; loop without waiting if that ever matters
            if (total >= 0 && done < total) throw IOException("Connection lost")
        }
    }

    /** A full disk won't be fixed by asking the server again. */
    private inline fun disk(write: () -> Unit) = try {
        write()
    } catch (e: IOException) {
        throw Refused("Can't write the file: ${e.message}")
    }

    // ---- files ----

    private fun newTarget(name: String, mime: String?): String {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val v = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, name)
                put(MediaStore.Downloads.MIME_TYPE, cleanMime(mime))
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            return context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v)?.toString() ?: throw Refused("Can't create the file")
        }
        // Android 8-9 need a storage permission for the public folder; the app's own needs none.
        val dir = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: throw Refused("No storage")
        val stem = name.substringBeforeLast('.')
        val end = name.substring(stem.length)
        // A listed download may still point to a file that is gone; sharing its path would let one delete the other's.
        // Case is ignored because the shared storage ignores it too.
        return generateSequence(0) { it + 1 }.map { File(dir, if (it == 0) name else "$stem ($it)$end") }
            .first { file -> _items.value.none { it.target.equals(file.path, ignoreCase = true) } && file.createNewFile() }.path
    }

    /** Blocking. Gives a new item its id; private ones stay out of the database. */
    private fun insert(item: Item, private: Boolean): Item {
        val id = if (private) nextPrivate.getAndDecrement() else db.put("downloads", 0, values(item))
        if (id == -1L && !private) throw IOException("Can't save the download")
        return item.copy(id = id)
    }

    private fun open(item: Item): ParcelFileDescriptor =
        if (item.target.startsWith("content:")) context.contentResolver.openFileDescriptor(Uri.parse(item.target), "rw") ?: throw Refused("File is gone")
        else ParcelFileDescriptor.open(File(item.target), ParcelFileDescriptor.MODE_READ_WRITE)

    /** Bytes on disk, or -1 if the file can't be opened. */
    private fun size(item: Item): Long = runCatching { open(item).use { it.statSize } }.getOrDefault(-1)

    private fun deleteFile(target: String) {
        runCatching {
            if (target.startsWith("content:")) context.contentResolver.delete(Uri.parse(target), null, null)
            else File(target).delete()
        }
    }

    /** Make a finished file visible to other apps. */
    private fun publish(item: Item) {
        if (item.target.startsWith("content:") && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val v = ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }
            context.contentResolver.update(Uri.parse(item.target), v, null, null)
        }
    }

    private fun values(i: Item) = ContentValues().apply {
        put("url", i.url); put("name", i.name); put("mime", i.mime); put("agent", i.agent); put("target", i.target)
        put("total", i.total); put("done", i.done); put("tag", i.tag); put("state", i.state.ordinal)
    }

    companion object {
        private const val MAX_RUNNING = 3
        private const val MAX_RETRIES = 5
        private const val BINARY = "application/octet-stream"

        /** Milliseconds before trying again after [failures] in a row without progress; null: give up. */
        fun retryDelay(failures: Int): Long? = if (failures > MAX_RETRIES) null else 1000L shl failures

        /** First byte of "bytes 100-199/200", or null. */
        fun rangeStart(header: String?): Long? =
            header?.let { Regex("^\\s*bytes\\s+(\\d+)-", RegexOption.IGNORE_CASE).find(it) }?.groupValues?.get(1)?.toLongOrNull()

        /** Size of the whole file, or -1. A 206 may stop before the end; only its Content-Range tells how much there is. */
        fun totalSize(contentRange: String?, start: Long, length: Long): Long =
            contentRange?.substringAfterLast('/')?.trim()?.toLongOrNull() ?: if (length >= 0) start + length else -1L

        /**
         * A page, script or server may suggest a name, not a path. Invisible characters go too: with
         * a right-to-left mark "gpj.exe" reads as "exe.jpg". Empty if nothing usable is left.
         */
        fun safeName(name: String): String {
            val clean = name.replace(Regex("\\p{Cf}"), "").replace(Regex("[\\\\/:*?\"<>|\\p{Cc}]"), "_").trim('.', ' ')
            val end = clean.substring(clean.lastIndexOf('.').takeIf { it > 0 && clean.length - it <= 12 } ?: clean.length)
            var stem = clean.removeSuffix(end)
            // File systems allow 255 bytes; Android adds a prefix while downloading and maybe " (1)".
            while ((stem + end).toByteArray().size > 200) stem = stem.dropLast(if (stem.last().isLowSurrogate()) 2 else 1)
            return stem.trimEnd() + end
        }

        /** The name the server gave (RFC 6266), or one made from the address. Never empty. */
        fun fileName(url: String, disposition: String?, mime: String?): String {
            val header = disposition.orEmpty()
            // Android's own guess ignores filename*= and gives up when anything follows the name.
            val extended = Regex("filename\\*\\s*=\\s*([\\w-]+)'[^']*'([^;\\s]+)", RegexOption.IGNORE_CASE).find(header)?.let { m ->
                runCatching { String(percentDecode(m.groupValues[2]), Charset.forName(m.groupValues[1])) }.getOrNull()
            }
            val plain = Regex("filename\\s*=\\s*(?:\"((?:[^\"\\\\]|\\\\.)*)\"|([^;\\s]+))", RegexOption.IGNORE_CASE).find(header)
                ?.let { m -> m.groupValues[1].replace(Regex("\\\\(.)"), "$1").ifEmpty { m.groupValues[2] } }
            return sequenceOf(extended, plain).map { safeName(it.orEmpty()) }.firstOrNull { it.isNotEmpty() }
                ?: safeName(URLUtil.guessFileName(url, null, mime?.let(::cleanMime))).ifEmpty { nameFor(mime) }
        }

        private fun nameFor(mime: String?) = "download." + (MimeTypeMap.getSingleton().getExtensionFromMimeType(cleanMime(mime)) ?: "bin")

        /** "Text/HTML; charset=utf-8" as "text/html"; anything odd as plain bytes. */
        fun cleanMime(mime: String?): String =
            mime.orEmpty().substringBefore(';').trim().lowercase().takeIf { Regex("[\\w.+-]+/[\\w.+-]+").matches(it) } ?: BINARY

        /** Bytes of percent-encoded text from [from] on. */
        fun percentDecode(text: String, from: Int = 0): ByteArray {
            val out = ByteArrayOutputStream(text.length - from)
            var i = from
            while (i < text.length) {
                val c = text[i]
                val hex = if (c == '%' && i + 2 < text.length) text.substring(i + 1, i + 3).toIntOrNull(16) else null
                when {
                    hex != null && hex >= 0 -> { out.write(hex); i += 2 }
                    c.code < 128 -> out.write(c.code)
                    else -> {
                        val end = if (c.isHighSurrogate() && i + 1 < text.length) i + 2 else i + 1
                        out.write(text.substring(i, end).toByteArray())
                        i = end - 1
                    }
                }
                i++
            }
            return out.toByteArray()
        }
    }
}
