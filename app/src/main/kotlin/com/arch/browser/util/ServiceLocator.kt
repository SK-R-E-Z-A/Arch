package com.arch.browser.util

import android.content.Context
import com.arch.browser.data.ArchDatabase
import com.arch.browser.engine.ContentBlocker
import com.arch.browser.engine.Downloads
import com.arch.browser.engine.Filters
import com.arch.browser.engine.PageScripts
import com.arch.browser.tab.TabManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/**
 * Minimal manual DI: lazily-created singletons, no reflection, no object graph.
 * Nothing here does I/O until first access, so Application.onCreate() stays empty.
 */
object ServiceLocator {

    @Volatile private var appContext: Context? = null

    fun init(context: Context) {
        appContext = context.applicationContext
    }

    private fun ctx(): Context =
        requireNotNull(appContext) { "ServiceLocator.init() must be called from Application.onCreate()" }

    val database: ArchDatabase by lazy { ArchDatabase(ctx()) }

    val contentBlocker: ContentBlocker by lazy { ContentBlocker(ctx()) }

    val prefs: Prefs by lazy { Prefs(ctx()) }

    /** Lives as long as the process: downloads and script storage outlive any screen. */
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    val filters: Filters by lazy { Filters(ctx(), prefs) }

    val pageScripts: PageScripts by lazy { PageScripts(ctx(), database, prefs, scope) }

    // Without a TabManager no host has been approved for plain http.
    val downloads: Downloads by lazy {
        Downloads(ctx(), database, scope) { tabManagerOrNull?.mayLoad(it) ?: (it.scheme == "https") }
    }

    // TabManager is created on first UI use, not eagerly, so a background trim never spins it up.
    private var _tabManager: TabManager? = null
    val tabManager: TabManager
        get() = _tabManager ?: TabManager(ctx(), database, contentBlocker, prefs, filters, pageScripts).also { _tabManager = it }
    val tabManagerOrNull: TabManager? get() = _tabManager
}
