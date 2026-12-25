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
import android.webkit.MimeTypeMap
import android.webkit.URLUtil
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.arch.browser.data.ArchDatabase
import com.arch.browser.util.Http
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.URL
import kotlin.coroutines.coroutineContext

/**
 * Downloads that can be paused and survive a dropped connection: the file is written in place and
 * continued with a Range request, guarded by If-Range so a changed file starts over.
 * [DownloadService] keeps the process alive while any of them runs.
 */
class Downloads(
    private val context: Context,
    private val db: ArchDatabase,
    private val scope: CoroutineScope,
    /** Plain http only for hosts the user approved. */
    private val mayLoad: (Uri) -> Boolean,
) {
    enum class State { RUNNING, PAUSED, FAILED, DONE }

    data class Item(
        val id: Long,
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
        val state: State = State.RUNNING,
    ) {
        /** From a private tab: not in the database, so gone from the list when Arch closes. */
        val private get() = id < 0
    }

    private val _items = MutableStateFlow<List<Item>>(emptyList())
    val items: StateFlow<List<Item>> = _items
    val finished = MutableSharedFlow<Item>(extraBufferCapacity = 8)

    private val jobs = HashMap<Long, Job>()
    private val cookies = HashMap<Long, (String) -> String?>()
    private var nextPrivate = -1L

    private val loading = scope.launch {
        val saved = withContext(Dispatchers.IO) {
            db.all("downloads", "_id DESC") { c ->
                val state = State.entries[c.getInt(9)]
                Item(
                    c.getLong(0), c.getString(1), c.getString(2), c.getString(3), c.getString(4), c.getString(5), c.getLong(6),
                    c.getLong(7), c.getString(8), if (state == State.RUNNING) State.PAUSED else state,
                )
            }
        }
        _items.update { it + saved }
    }

    /** False if [url] is not something we can fetch. */
    fun start(url: String, agent: String?, disposition: String?, mime: String?, private: Boolean, name: String = "", cookies: (String) -> String?): String? {
        if (!URLUtil.isNetworkUrl(url)) return null
        val file = safeName(name).ifEmpty { URLUtil.guessFileName(url, disposition, mime) }
        scope.launch {
            loading.join()
            val item = withContext(Dispatchers.IO) { create(url, file, mime, agent, private) } ?: return@launch
            this@Downloads.cookies[item.id] = cookies
            _items.update { listOf(item) + it }
            run(item.id)
        }
        return file
    }

    /** A page-made file (data: address). Null if it is broken. */
    suspend fun saveData(data: String, private: Boolean): Item? = withContext(Dispatchers.IO) {
        val head = data.substringBefore(',')
        val bytes = runCatching {
            val body = data.substringAfter(',')
            if (head.endsWith(";base64")) Base64.decode(body, Base64.DEFAULT) else Uri.decode(body).toByteArray()
        }.getOrNull() ?: return@withContext null
        val mime = head.removePrefix("data:").substringBefore(';').ifEmpty { "text/plain" }
        val name = "download." + (MimeTypeMap.getSingleton().getExtensionFromMimeType(mime) ?: "bin")
        val item = create("", name, mime, null, private) ?: return@withContext null
        open(item).use { fd -> FileOutputStream(fd.fileDescriptor).use { it.write(bytes) } }
        val done = item.copy(total = bytes.size.toLong(), done = bytes.size.toLong(), state = State.DONE)
        _items.update { listOf(done) + it }
        publish(done)
        save(done)
        done
    }

    fun pause(id: Long) {
        jobs[id]?.cancel()
        set(id) { if (it.state == State.RUNNING) it.copy(state = State.PAUSED) else it }
    }

    fun pauseAll() = _items.value.filter { it.state == State.RUNNING }.forEach { pause(it.id) }

    fun resume(id: Long, fallback: (String) -> String?) {
        if (id > 0) cookies.getOrPut(id) { fallback }
        run(id)
    }

    /** Forget the download; an unfinished file goes too, a finished one only if [file]. */
    fun remove(id: Long, file: Boolean) {
        val item = item(id) ?: return
        val job = jobs.remove(id)
        cookies.remove(id)
        _items.update { list -> list.filter { it.id != id } }
        scope.launch(Dispatchers.IO) {
            job?.cancelAndJoin()
            if (file || item.state != State.DONE) runCatching {
                if (item.target.startsWith("content:")) context.contentResolver.delete(Uri.parse(item.target), null, null)
                else File(item.target).delete()
            }
            if (!item.private) db.delete("downloads", id)
        }
    }

    fun view(item: Item): Intent = Intent(Intent.ACTION_VIEW).setDataAndType(uri(item), type(item)).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)

    fun send(item: Item): Intent = Intent.createChooser(
        Intent(Intent.ACTION_SEND).setType(type(item)).putExtra(Intent.EXTRA_STREAM, uri(item)).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), null,
    )

    private fun type(item: Item) = item.mime?.takeIf { '/' in it } ?: "application/octet-stream"

    private fun uri(item: Item): Uri =
        if (item.target.startsWith("content:")) Uri.parse(item.target)
        else FileProvider.getUriForFile(context, "${context.packageName}.provider", File(item.target))

    // ---- work ----

    private fun item(id: Long) = _items.value.firstOrNull { it.id == id }

    private fun set(id: Long, change: (Item) -> Item) {
        _items.update { list -> list.map { if (it.id == id) change(it) else it } }
        item(id)?.let { scope.launch(writes) { save(it) } }
    }

    private val writes = Dispatchers.IO.limitedParallelism(1)

    private fun run(id: Long) {
        val before = jobs[id]
        set(id) { it.copy(state = State.RUNNING) }
        jobs[id] = scope.launch(Dispatchers.IO) {
            before?.cancelAndJoin() // two writers would corrupt the file
            var failures = 0
            while (true) {
                val from = item(id)?.done ?: return@launch
                try {
                    fetch(id)
                    val item = item(id) ?: return@launch
                    publish(item)
                    set(id) { it.copy(state = State.DONE, total = it.done) }
                    finished.tryEmit(item)
                    return@launch
                } catch (e: Refused) {
                    break
                } catch (e: IOException) {
                    coroutineContext.ensureActive()
                    failures = if ((item(id)?.done ?: 0) > from) 1 else failures + 1
                    if (failures > MAX_FAILURES) break
                    delay(2000L * failures)
                }
            }
            set(id) { it.copy(state = State.FAILED) }
        }
        runCatching { ContextCompat.startForegroundService(context, Intent(context, DownloadService::class.java)) }
    }

    /** The server said no; trying again won't help. */
    private class Refused(message: String) : IOException(message)

    private suspend fun fetch(id: Long) {
        val item = item(id) ?: return
        val headers = buildMap {
            item.agent?.let { put("User-Agent", it) }
            put("Accept-Encoding", "identity") // or byte positions would not match
            if (item.done > 0 && item.tag != null) {
                put("Range", "bytes=${item.done}-")
                put("If-Range", item.tag)
            }
        }
        val c = Http.open(item.url, headers = headers, cookies = cookies[id] ?: { null }) { mayLoad(Uri.parse(it.toString())) }
        try {
            val code = c.responseCode
            if (code == 416 && item.total == item.done) return // already complete
            if (code in 500..599 || code == 429) throw IOException("HTTP $code")
            if (code !in 200..299) throw Refused("HTTP $code")
            val start = if (code == 206) item.done else 0
            val length = c.contentLengthLong
            // Weak ETags don't promise identical bytes, so they can't be used with If-Range.
            val tag = c.getHeaderField("ETag")?.takeIf { !it.startsWith("W/") } ?: c.getHeaderField("Last-Modified")
            val total = if (length >= 0) start + length else -1
            set(id) { it.copy(done = start, total = total, tag = tag) }
            open(item).use { fd ->
                FileOutputStream(fd.fileDescriptor).use { out ->
                    out.channel.truncate(start)
                    out.channel.position(start)
                    val buffer = ByteArray(64 * 1024)
                    var done = start
                    var shown = 0L
                    c.inputStream.use { input ->
                        while (true) {
                            val n = input.read(buffer)
                            if (n < 0) break
                            coroutineContext.ensureActive()
                            out.write(buffer, 0, n)
                            done += n
                            val now = System.currentTimeMillis()
                            if (now - shown > 700) {
                                shown = now
                                set(id) { it.copy(done = done) }
                            }
                        }
                    }
                    set(id) { it.copy(done = done) }
                    if (total >= 0 && done < total) throw IOException("Connection lost")
                }
            }
        } finally {
            c.disconnect()
        }
    }

    private fun create(url: String, name: String, mime: String?, agent: String?, private: Boolean): Item? {
        val target = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val v = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, name)
                put(MediaStore.Downloads.MIME_TYPE, mime?.takeIf { '/' in it } ?: "application/octet-stream")
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            runCatching { context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v) }.getOrNull()?.toString() ?: return null
        } else {
            // Android 8-9 need a storage permission for the public folder; the app's own needs none.
            val dir = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: return null
            generateSequence(0) { it + 1 }
                .map { File(dir, if (it == 0) name else "${name.substringBeforeLast('.')} ($it).${name.substringAfterLast('.', "bin")}") }
                .first { it.createNewFile() }.path
        }
        val item = Item(0, url, name, mime, agent, target)
        return item.copy(id = if (private) nextPrivate-- else db.put("downloads", 0, values(item)))
    }

    private fun open(item: Item): ParcelFileDescriptor =
        if (item.target.startsWith("content:")) context.contentResolver.openFileDescriptor(Uri.parse(item.target), "rw") ?: throw Refused("File is gone")
        else ParcelFileDescriptor.open(File(item.target), ParcelFileDescriptor.MODE_READ_WRITE)

    /** Make a finished file visible to other apps. */
    private fun publish(item: Item) {
        if (item.target.startsWith("content:") && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val v = ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }
            context.contentResolver.update(Uri.parse(item.target), v, null, null)
        }
    }

    private fun save(item: Item) {
        if (!item.private) db.put("downloads", item.id, values(item))
    }

    private fun values(i: Item) = ContentValues().apply {
        put("url", i.url); put("name", i.name); put("mime", i.mime); put("agent", i.agent); put("target", i.target)
        put("total", i.total); put("done", i.done); put("tag", i.tag); put("state", i.state.ordinal)
    }

    companion object {
        private const val MAX_FAILURES = 5

        /** A page or script may suggest a name, not a path. */
        fun safeName(name: String) = name.replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "_").trim('.', ' ').take(120)
    }
}
