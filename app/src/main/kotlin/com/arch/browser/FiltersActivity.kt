package com.arch.browser

import android.os.Bundle
import android.text.format.DateFormat
import androidx.lifecycle.lifecycleScope
import com.arch.browser.engine.Filters
import com.arch.browser.ui.ListScreen
import com.arch.browser.ui.askText
import com.arch.browser.ui.confirm
import com.arch.browser.ui.toast
import com.arch.browser.util.ServiceLocator
import com.arch.browser.util.UrlUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import java.io.IOException
import java.util.Date

/** The user's own ad rules and the lists they subscribe to. */
class FiltersActivity : ListScreen(R.string.downloads_filters, R.string.downloads_filters_empty) {

    private val prefs get() = ServiceLocator.prefs
    private val filters get() = ServiceLocator.filters
    private var busy = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        button(R.drawable.ic_add, R.string.downloads_filters_add) {
            askText(getString(R.string.downloads_filters_add), "https://") { if (it.isNotEmpty()) subscribe(it) }
        }
        button(R.drawable.ic_reload, R.string.downloads_filters_refresh, ::refresh)
    }

    override fun onStart() {
        super.onStart()
        update()
    }

    private fun update(): Unit = show(buildList {
        add(Row(
            getString(R.string.block_ads),
            getString(if (prefs.blockAds) R.string.downloads_filters_on else R.string.downloads_filters_off),
            R.drawable.ic_shield,
        ) {
            prefs.blockAds = !prefs.blockAds
            ServiceLocator.tabManager.applyPrefs()
            update()
        })
        val own = prefs.adRules.lines().count { it.isNotBlank() && !it.startsWith("!") }
        add(Row(getString(R.string.downloads_filters_own), getString(R.string.downloads_filters_own_count, own), R.drawable.ic_text_size) { editOwn() })
        val lists = filters.lists
        lists.forEach { url ->
            add(Row(
                name(url), if (busy) getString(R.string.downloads_filters_busy) else status(url), R.drawable.ic_download,
                R.drawable.ic_close, R.string.downloads_filters_remove, onButton = { this@FiltersActivity.remove(url) },
            ))
        }
        Filters.SUGGESTED.filter { it.second !in lists }.forEach { (name, url) ->
            add(Row(name, getString(R.string.downloads_filters_suggested), R.drawable.ic_add) { subscribe(url) })
        }
    })

    private fun name(url: String) = Filters.SUGGESTED.firstOrNull { it.second == url }?.first ?: UrlUtils.displayLabel(url)

    private fun status(url: String): String {
        val at = filters.updated(url)
        return filters.error(url)?.let { getString(R.string.downloads_filters_error, it) }
            ?: if (at == 0L) getString(R.string.downloads_filters_missing)
            else getString(R.string.downloads_filters_updated, DateFormat.getMediumDateFormat(this).format(Date(at)))
    }

    private fun editOwn() = EditorActivity.open(this, R.string.downloads_filters_own, R.string.downloads_filters_help, prefs.adRules) {
        ServiceLocator.prefs.adRules = it
        ServiceLocator.scope.launch(Dispatchers.IO) { ServiceLocator.filters.reload() }
    }

    private fun subscribe(url: String): Unit = work { this.subscribe(url) }

    private fun refresh(): Unit = work { this.refresh() }

    private fun remove(url: String) = confirm(getString(R.string.downloads_filters_remove), name(url), R.string.delete) {
        work(quiet = true) { this.unsubscribe(url) }
    }

    /** One thing at a time. It is finished even if this screen is closed; then nobody is told. */
    private fun work(quiet: Boolean = false, block: Filters.() -> Unit) {
        if (busy) return toast(R.string.downloads_filters_busy)
        busy = true
        if (!quiet) toast(R.string.downloads_filters_busy)
        update()
        val job = ServiceLocator.scope.async(Dispatchers.IO) {
            try {
                filters.block()
                null
            } catch (e: IOException) {
                e.message ?: e.javaClass.simpleName
            }
        }
        lifecycleScope.launch {
            val error = job.await()
            busy = false
            update()
            when {
                error != null -> toast(getString(R.string.downloads_filters_failed, error))
                quiet -> Unit
                filters.lists.any { filters.error(it) != null } -> toast(R.string.downloads_filters_some_failed)
                else -> toast(R.string.downloads_filters_done)
            }
        }
    }
}
