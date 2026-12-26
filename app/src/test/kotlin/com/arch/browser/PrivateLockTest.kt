package com.arch.browser

import android.app.Activity
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class PrivateLockTest {
    private var enabled = true
    private val lock = PrivateLock { enabled }
    private val screen = Robolectric.buildActivity(Activity::class.java).get()

    @Test fun locksOnlyWhenTheLastScreenIsGone() {
        lock.onActivityStarted(screen) // browser
        lock.onActivityStarted(screen) // settings over it
        lock.onActivityStopped(screen)
        assertFalse(lock.locked)
        lock.onActivityStopped(screen) // home button
        assertTrue(lock.locked)
    }

    @Test fun staysOpenWhenSwitchedOff() {
        enabled = false
        lock.onActivityStarted(screen)
        lock.onActivityStopped(screen)
        assertFalse(lock.locked)
    }
}
