package com.arch.browser

import android.view.WindowManager.LayoutParams.FLAG_SECURE
import com.arch.browser.ui.askText
import com.arch.browser.ui.choose
import com.arch.browser.ui.confirm
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.shadows.ShadowDialog

@RunWith(RobolectricTestRunner::class)
class DialogsTest {

    // Any screen with the app theme, which AppCompat dialogs need.
    private val activity = Robolectric.buildActivity(SettingsActivity::class.java).setup().get()
    private val actions = listOf<Pair<String, () -> Unit>>("a" to {})

    private fun secure() = ShadowDialog.getLatestDialog().window!!.attributes.flags and FLAG_SECURE != 0

    @Test fun `a dialog is secure only when asked on a plain screen`() {
        activity.choose("t", actions)
        assertEquals(false, secure())
        activity.choose("t", actions, secure = true)
        assertEquals(true, secure())
    }

    @Test fun `dialogs of a secure screen are secure`() {
        activity.window.addFlags(FLAG_SECURE)
        activity.choose("t", actions)
        assertEquals(true, secure())
        activity.confirm("t", "m", android.R.string.ok) {}
        assertEquals(true, secure())
        activity.askText("t") {}
        assertEquals(true, secure())
    }
}
