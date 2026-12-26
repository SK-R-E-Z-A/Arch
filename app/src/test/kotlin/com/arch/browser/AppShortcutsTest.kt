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

@RunWith(RobolectricTestRunner::class)
class SearchWidgetTest {
    @Test fun aTapAsksTheBrowserForASearch() {
        val context = RuntimeEnvironment.getApplication()
        val manager = android.appwidget.AppWidgetManager.getInstance(context)
        val id = org.robolectric.Shadows.shadowOf(manager).createWidget(SearchWidget::class.java, R.layout.widget_search)
        SearchWidget().onUpdate(context, manager, intArrayOf(id))
        org.robolectric.Shadows.shadowOf(manager).getViewFor(id).findViewById<android.view.View>(R.id.widget_search).performClick()
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        assertEquals(AppShortcuts.SEARCH, org.robolectric.Shadows.shadowOf(context).nextStartedActivity.action)
    }
}
