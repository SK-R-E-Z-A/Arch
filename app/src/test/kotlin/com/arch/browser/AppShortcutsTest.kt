package com.arch.browser

import androidx.core.content.pm.ShortcutManagerCompat
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class AppShortcutsTest {
    private val context = RuntimeEnvironment.getApplication()
    private fun published() = ShortcutManagerCompat.getDynamicShortcuts(context).map { it.intent.action }.toSet()

    @Test fun offersAPrivateTabOnlyWhereThePhoneHasThem() {
        AppShortcuts.publish(context, private = true)
        assertEquals(setOf(AppShortcuts.NEW_TAB, AppShortcuts.PRIVATE_TAB, AppShortcuts.SCAN), published())
        AppShortcuts.publish(context, private = false)
        assertEquals(setOf(AppShortcuts.NEW_TAB, AppShortcuts.SCAN), published())
    }
}
