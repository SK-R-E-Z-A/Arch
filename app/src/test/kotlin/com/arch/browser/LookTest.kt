package com.arch.browser

import android.util.TypedValue
import com.arch.browser.ui.Look
import com.arch.browser.util.Prefs
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class LookTest {
    private val context = RuntimeEnvironment.getApplication()
    private val prefs = Prefs(context)

    private fun color(attr: Int): Int {
        val theme = context.resources.newTheme().apply { applyStyle(R.style.Theme_Arch, true) }
        Look.apply(theme, prefs)
        return TypedValue().also { theme.resolveAttribute(attr, it, true) }.data
    }

    @Test fun aChoiceChangesTheThemeAndResetBringsItBack() {
        prefs.accent = 1
        assertEquals(context.getColor(R.color.accent_blue), color(R.attr.archAccent))
        prefs.resetLook()
        assertEquals(context.getColor(R.color.crimson), color(R.attr.archAccent))
    }

    @Test fun theScreenBuildsWithEveryChoiceChanged() {
        prefs.accent = 5
        prefs.corners = 2
        prefs.blackBackground = true
        prefs.barTop = true
        Robolectric.buildActivity(CustomizeActivity::class.java).setup()
    }
}
