package com.arch.browser

import android.app.Activity
import android.app.Application
import android.os.Bundle

/**
 * Locks private tabs when the user leaves Arch. "Leaving" is when none of its screens is showing:
 * moving between Settings, the library and the browser doesn't count, the phone's lock screen does.
 */
class PrivateLock(private val enabled: () -> Boolean) : Application.ActivityLifecycleCallbacks {

    var locked = false
    private var showing = 0

    override fun onActivityStarted(activity: Activity) {
        showing++
    }

    override fun onActivityStopped(activity: Activity) {
        // A screen being rebuilt for a new theme stops and starts again; the user went nowhere.
        if (--showing == 0 && !activity.isChangingConfigurations && enabled()) locked = true
    }

    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
    override fun onActivityResumed(activity: Activity) = Unit
    override fun onActivityPaused(activity: Activity) = Unit
    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
    override fun onActivityDestroyed(activity: Activity) = Unit
}
