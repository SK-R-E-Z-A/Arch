package com.arch.browser

import android.app.Application
import android.content.ComponentCallbacks2
import com.arch.browser.ui.Themes
import com.arch.browser.util.ServiceLocator

/**
 * Zero-bloat entry point. onCreate() registers the service locator and reads the settings file,
 * because the first screen needs its theme — no analytics, no crash SDK, no eager graph.
 * Everything heavy is created lazily
 * on first use (ServiceLocator) or deferred past the first frame (MainActivity).
 */
class ArchApplication : Application() {

    val privateLock = PrivateLock { ServiceLocator.prefs.lockPrivate }
    override fun onCreate() {
        super.onCreate()
        ServiceLocator.init(this)
        Themes.apply(ServiceLocator.prefs.theme)
        registerActivityLifecycleCallbacks(privateLock)
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        val tm = ServiceLocator.tabManagerOrNull ?: return
        when {
            level == ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN -> tm.onBackgrounded()
            level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW -> tm.trimToActive()
        }
    }
}
