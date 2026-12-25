package com.arch.browser.ui

import android.content.Context
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import android.view.ViewTreeObserver
import android.view.accessibility.AccessibilityManager
import android.widget.FrameLayout
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import kotlin.math.abs

/**
 * Holds the page and slides the [bars] lying over its bottom edge away while the user reads on.
 *
 * Follows the finger, not the scroll position, so it also works on pages that scroll an inner
 * element and on ones too short to scroll. Nothing changes size: that would lay out the page again.
 */
class AutoHide @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : FrameLayout(context, attrs) {

    /** Moved together, by the height of the first. */
    var bars: List<View> = emptyList()

    var active = false
        set(value) {
            field = value
            if (!value) show()
        }

    private val turn = 24 * resources.displayMetrics.density
    private var hidden = false
    private var tracking = false
    private var lastX = 0f
    private var lastY = 0f

    /** How far the finger has gone in its present direction. */
    private var moved = 0f
    private var pageY = 0

    // On the tree, not on the WebView: that one outlives the Activity.
    private val onScroll = ViewTreeObserver.OnScrollChangedListener {
        val y = getChildAt(0)?.scrollY ?: 0
        if (y == 0 && pageY > 0) show()
        pageY = y
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        viewTreeObserver.addOnScrollChangedListener(onScroll)
    }

    override fun onDetachedFromWindow() {
        viewTreeObserver.removeOnScrollChangedListener(onScroll)
        super.onDetachedFromWindow()
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                tracking = active
                moved = 0f
            }
            MotionEvent.ACTION_POINTER_DOWN -> tracking = false // zooming
            MotionEvent.ACTION_MOVE -> if (tracking) follow(ev.x - lastX, ev.y - lastY)
        }
        lastX = ev.x
        lastY = ev.y
        return super.dispatchTouchEvent(ev)
    }

    private fun follow(dx: Float, dy: Float) {
        if (abs(dy) <= abs(dx)) return
        if (moved * dy < 0) moved = 0f
        moved += dy
        if (moved > turn) show() else if (moved < -turn) hide()
    }

    fun show() {
        if (!hidden) return
        hidden = false
        slide(0f)
    }

    private fun hide() {
        if (hidden || !active || bars.any { it.hasFocus() }) return
        if (ViewCompat.getRootWindowInsets(this)?.isVisible(WindowInsetsCompat.Type.ime()) == true) return
        // TalkBack would still find buttons that are out of sight.
        val accessibility = context.getSystemService(Context.ACCESSIBILITY_SERVICE) as AccessibilityManager
        if (accessibility.isTouchExplorationEnabled) return
        hidden = true
        slide((bars.firstOrNull()?.height ?: 0).toFloat())
    }

    private fun slide(y: Float) = bars.forEach { it.animate().translationY(y).setDuration(160).start() }
}
