package com.arch.browser

import android.view.MotionEvent
import com.arch.browser.ui.AutoHide
import com.arch.browser.ui.PageView
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class PullTest {
    private val context = RuntimeEnvironment.getApplication()
    private val page = PageView(context)
    private var reloads = 0
    private val holder = AutoHide(context).apply {
        addView(page)
        onReload = { reloads++ }
    }

    private fun touch(action: Int, x: Float, y: Float) {
        val event = MotionEvent.obtain(0, 0, action, x, y, 0)
        holder.dispatchTouchEvent(event)
        event.recycle()
    }

    private fun drag(dx: Float, dy: Float, pastTop: Boolean) {
        touch(MotionEvent.ACTION_DOWN, 100f, 100f)
        page.pastTop = pastTop // the page reports this while the finger moves
        touch(MotionEvent.ACTION_MOVE, 100f + dx, 100f + dy)
        touch(MotionEvent.ACTION_UP, 100f + dx, 100f + dy)
    }

    @Test fun onlyALongDownwardDragPastTheTopReloads() {
        val far = 200 * context.resources.displayMetrics.density
        drag(0f, far, pastTop = false) // something inside the page took the scroll
        drag(0f, far / 4, pastTop = true) // too short
        drag(far, far, pastTop = true) // slanted
        drag(0f, -far, pastTop = true) // upwards
        assertEquals(0, reloads)
        drag(0f, far, pastTop = true)
        assertEquals(1, reloads)
    }
}
