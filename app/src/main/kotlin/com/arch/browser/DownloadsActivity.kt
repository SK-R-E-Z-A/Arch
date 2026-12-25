package com.arch.browser

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.os.Bundle
import android.text.format.Formatter
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.arch.browser.engine.Downloads
import com.arch.browser.engine.Downloads.State
import com.arch.browser.ui.ListScreen
import com.arch.browser.ui.choose
import com.arch.browser.ui.confirm
import com.arch.browser.ui.toast
import com.arch.browser.util.ServiceLocator
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class DownloadsActivity : ListScreen(R.string.downloads, R.string.downloads_empty) {

    private val downloads get() = ServiceLocator.downloads

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                downloads.items.collect { items ->
                    show(items.map(::row))
                    delay(500) // progress comes faster than anyone can read; the newest list is kept meanwhile
                }
            }
        }
    }

    private fun row(item: Downloads.Item): Row {
        val (icon, label) = when {
            item.state == State.DONE -> R.drawable.ic_share to R.string.action_share
            item.url.isEmpty() -> 0 to 0
            item.active -> R.drawable.ic_pause to R.string.downloads_pause
            else -> R.drawable.ic_play to if (item.state == State.FAILED) R.string.downloads_retry else R.string.downloads_resume
        }
        return Row(
            item.name, detail(item), R.drawable.ic_download, icon, label,
            onButton = { if (item.state == State.DONE) launch(downloads.send(item)) else toggle(item.id) },
            onLong = { menu(item.id) },
            onClick = { if (item.state == State.DONE) launch(downloads.view(item)) else toggle(item.id) },
        )
    }

    private fun detail(item: Downloads.Item): String {
        val done = Formatter.formatShortFileSize(this, item.done)
        val size = when {
            item.state == State.DONE -> done
            item.total > 0 -> getString(R.string.downloads_of, done, Formatter.formatShortFileSize(this, item.total), (item.done * 100 / item.total).toInt())
            item.done > 0 -> done
            else -> null
        }
        val state = when (item.state) {
            State.RUNNING, State.DONE -> null
            State.WAITING -> getString(R.string.downloads_waiting)
            State.PAUSED -> getString(R.string.downloads_paused)
            State.FAILED -> item.error?.let { getString(R.string.downloads_failed_because, it) } ?: getString(R.string.downloads_failed)
        }
        val private = if (item.private) getString(R.string.downloads_private) else null
        return listOfNotNull(state, size, private).joinToString(" · ")
    }

    /** The row may be half a second old, so look at the item as it is now. */
    private fun current(id: Long) = downloads.items.value.firstOrNull { it.id == id }

    private fun toggle(id: Long) {
        if (current(id)?.active == true) downloads.pause(id) else downloads.resume(id)
    }

    private fun menu(id: Long) {
        val item = current(id) ?: return
        choose(item.name, buildList {
            if (item.state == State.DONE) {
                add(getString(R.string.open) to { launch(downloads.view(item)) })
                add(getString(R.string.action_share) to { launch(downloads.send(item)) })
            }
            if (item.url.isNotEmpty()) add(getString(R.string.action_copy) to {
                getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("url", item.url))
                toast(R.string.copied)
            })
            if (item.state == State.DONE) {
                add(getString(R.string.downloads_forget) to { downloads.remove(id, file = false) })
                add(getString(R.string.downloads_delete) to { confirmDelete(item) })
            } else {
                add(getString(R.string.downloads_cancel) to { downloads.remove(id, file = true) })
            }
        })
    }

    private fun confirmDelete(item: Downloads.Item) =
        confirm(getString(R.string.downloads_delete), getString(R.string.downloads_delete_message, item.name), R.string.delete) {
            downloads.remove(item.id, file = true)
        }

    private fun launch(intent: Intent) {
        try {
            startActivity(intent)
        } catch (e: Exception) { // no app for this type, or not allowed to install packages
            toast(R.string.no_app)
        }
    }
}
