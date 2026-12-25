package com.arch.browser

import android.app.Activity
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import com.arch.browser.ui.AutoHide
import com.arch.browser.ui.ToolbarGestures
import com.arch.browser.ui.VideoGestures
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
class GesturesTest {

    private val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    private val root = FrameLayout(activity).apply { isFocusableInTouchMode = true }

    @Before fun setUp() {
        activity.setContentView(root)
        root.requestFocus()
    }

    /** Add [view] and give it a size; Robolectric's own layout pass depends on its screen. */
    private fun <T : View> T.sized(width: Int, height: Int, parent: ViewGroup = root): T {
        parent.addView(this, width, height)
        shadowOf(Looper.getMainLooper()).idle()
        measure(exactly(width), exactly(height))
        layout(0, 0, width, height)
        return this
    }

    private fun exactly(size: Int) = View.MeasureSpec.makeMeasureSpec(size, View.MeasureSpec.EXACTLY)

    private fun View.touch(vararg points: Pair<Float, Float>) = points.forEachIndexed { i, (x, y) ->
        val action = when (i) {
            0 -> MotionEvent.ACTION_DOWN
            points.lastIndex -> MotionEvent.ACTION_UP
            else -> MotionEvent.ACTION_MOVE
        }
        dispatchTouchEvent(MotionEvent.obtain(1000, 1000 + i * 10L, action, x, y, 0))
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))

    @Test fun `toolbar swipes fire once and taps still reach the buttons`() {
        val seen = ArrayList<String>()
        val bar = ToolbarGestures(activity).sized(600, 100)
        bar.onSideways = { seen += "side $it" }
        bar.onUp = { seen += "up" }
        val button = Button(activity).apply { setOnClickListener { seen += "tap" } }.sized(600, 100, bar)

        bar.touch(400f to 50f, 300f to 50f, 200f to 50f, 200f to 50f)
        bar.touch(200f to 50f, 300f to 50f, 400f to 50f, 400f to 50f)
        bar.touch(200f to 90f, 200f to 20f, 200f to -100f, 200f to -100f)
        bar.touch(200f to 10f, 200f to 60f, 200f to 200f, 200f to 200f) // down: nothing
        idle()
        assertEquals(listOf("side 1", "side -1", "up"), seen)

        bar.touch(200f to 50f, 201f to 50f, 201f to 50f)
        idle()
        assertEquals("tap", seen.last())
        assertEquals(4, seen.size)

        bar.removeView(button)
        EditText(activity).sized(600, 100, bar).requestFocus()
        bar.touch(400f to 50f, 300f to 50f, 200f to 50f, 200f to 50f)
        assertEquals("typing", 4, seen.size)
    }

    @Test fun `bar hides on the way down, returns on the way up, and only when wanted`() {
        val frame = AutoHide(activity).sized(400, 800)
        View(activity).apply { isClickable = true }.sized(400, 800, frame)
        val bar = View(activity).sized(400, 60)
        frame.bars = listOf(bar)
        val readOn = arrayOf(200f to 700f, 200f to 600f, 200f to 400f, 200f to 400f)

        frame.touch(*readOn)
        idle()
        assertEquals("switched off", 0f, bar.translationY)

        frame.active = true
        frame.touch(200f to 400f, 100f to 390f, 20f to 380f, 20f to 380f)
        idle()
        assertEquals("sideways", 0f, bar.translationY)
        frame.touch(*readOn)
        idle()
        assertEquals(60f, bar.translationY)
        assertEquals("the page keeps its size", 800, frame.height)
        frame.touch(200f to 400f, 200f to 500f, 200f to 600f, 200f to 600f)
        idle()
        assertEquals(0f, bar.translationY)

        frame.touch(*readOn)
        frame.active = false
        idle()
        assertEquals(0f, bar.translationY)
    }

    @Test fun `video gestures leave taps to the player and put the brightness back`() {
        val frame = VideoGestures(activity).sized(1000, 800)
        var taps = 0
        View(activity).apply { setOnClickListener { taps++ } }.sized(1000, 800, frame)
        val before = activity.window.attributes.screenBrightness

        frame.touch(300f to 400f, 301f to 400f, 301f to 400f)
        idle()
        assertEquals(1, taps)

        frame.touch(300f to 400f, 300f to 300f, 300f to 200f, 300f to 200f)
        idle()
        assertNotEquals(before, activity.window.attributes.screenBrightness)
        assertEquals("a drag is not a tap", 1, taps)
        frame.removeAllViews()
        assertEquals(before, activity.window.attributes.screenBrightness)
    }

    @Test fun `a drag across the screen seeks a minute and a half`() {
        assertEquals(90, VideoGestures.seekSeconds(1000f, 1000))
        assertEquals(-9, VideoGestures.seekSeconds(-100f, 1000))
        assertTrue(VideoGestures.seekSeconds(5f, 0) > 0)
    }
}
