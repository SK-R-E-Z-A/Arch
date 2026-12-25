package com.arch.browser

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.text.format.DateFormat
import com.arch.browser.tab.PageLog
import com.arch.browser.ui.ListScreen
import com.arch.browser.util.ServiceLocator
import java.util.Date

/** Requests and console messages of the page in one tab, newest first. */
class LogActivity : ListScreen(R.string.page_log_network, R.string.page_log_empty, searchable = true, wrap = true) {

    private val log: PageLog? get() = ServiceLocator.tabManagerOrNull?.tab(intent.getLongExtra(TAB, 0))?.log
    private var console = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        console = savedInstanceState?.getBoolean(CONSOLE) == true
        button(R.drawable.ic_swap, R.string.page_log_switch) { console = !console; load() }
        button(R.drawable.ic_reload, R.string.page_log_refresh, ::load)
    }

    override fun onStart() {
        super.onStart()
        load()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(CONSOLE, console)
    }

    private fun load() {
        binding.title.setText(if (console) R.string.page_log_console else R.string.page_log_network)
        val time = DateFormat.getTimeFormat(this)
        fun line(vararg parts: String) = parts.filter { it.isNotEmpty() }.joinToString(" · ")
        show(
            if (console) log?.console?.toList().orEmpty().asReversed().map {
                Row(it.text, line(it.level, time.format(Date(it.time)), it.source)) { copyText(it.text) }
            } else log?.requests?.toList().orEmpty().asReversed().map {
                Row(it.url, line(if (it.blocked) getString(R.string.page_log_blocked) else "", it.method, time.format(Date(it.time)))) { copyText(it.url) }
            }
        )
    }

    companion object {
        private const val TAB = "tab"
        private const val CONSOLE = "console"

        fun open(context: Context, tabId: Long) =
            context.startActivity(Intent(context, LogActivity::class.java).putExtra(TAB, tabId))
    }
}
