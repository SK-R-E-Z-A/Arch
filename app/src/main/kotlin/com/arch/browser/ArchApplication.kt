package com.arch.browser

import android.app.Application
import android.content.ComponentCallbacks2
import com.arch.browser.util.ServiceLocator

/**
 * Zero-bloat entry point. onCreate() does nothing but register the service locator —
 * no analytics, no crash SDK, no eager graph, no I/O. Everything heavy is created lazily
 * on first use (ServiceLocator) or deferred past the first frame (MainActivity).
 */
class ArchApplication : Application() {

    override fun onCreate() {
        super.onCreate()
        ServiceLocator.init(this)
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        val tm = ServiceLocator.tabManagerOrNull ?: return
        when {
            level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN -> tm.onBackgrounded()
            level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW -> tm.trimToActive()
        }
    }
}
