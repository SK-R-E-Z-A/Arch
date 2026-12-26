package com.arch.browser.ui

import android.content.Context
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import android.view.ViewTreeObserver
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

    /** The bars lie over the top edge instead, and leave upwards. */
    var atTop = false

    var active = false
        set(value) {
            field = value
            if (!value) show()
        }

    /** The page is being dragged down past its top: 0 none, 1 far enough to reload. */
    var onPull: (Float) -> Unit = {}
    var onReload: () -> Unit = {}

    private val pullDistance = 110 * resources.displayMetrics.density
    private var pulling = false
    private var pull = 0f
    private var downX = 0f
    private var downY = 0f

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
        followPull(ev)
        return super.dispatchTouchEvent(ev)
    }

    private fun followPull(ev: MotionEvent) {
        val page = getChildAt(0) as? PageView ?: return
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                // Only a drag that starts at the top: not the end of a long way back up.
                pulling = page.scrollY == 0
                page.pastTop = false
                downX = ev.x
                downY = ev.y
                pull = 0f
            }
            MotionEvent.ACTION_POINTER_DOWN -> stopPull() // zooming
            MotionEvent.ACTION_MOVE -> if (pulling && page.pastTop) {
                val dy = ev.y - downY
                pull = if (dy > 2 * abs(ev.x - downX)) (dy / pullDistance).coerceAtMost(1f) else 0f
                onPull(pull)
            }
            MotionEvent.ACTION_UP -> {
                val reload = pulling && pull >= 1f
                stopPull()
                if (reload) onReload()
            }
            MotionEvent.ACTION_CANCEL -> stopPull()
        }
    }

    private fun stopPull() {
        pulling = false
        pull = 0f
        onPull(0f)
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
        hidden = true
        slide((bars.firstOrNull()?.height ?: 0).toFloat() * if (atTop) -1 else 1)
    }

    private fun slide(y: Float) = bars.forEach { it.animate().translationY(y).setDuration(160).start() }
}
