package com.arch.browser.ui

import android.annotation.SuppressLint
import android.content.Context
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.widget.EditText
import android.widget.LinearLayout
import kotlin.math.abs

/** The toolbar: swipe sideways for the next or previous tab, up for all tabs. Taps go to the buttons as usual. */
class ToolbarGestures @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : LinearLayout(context, attrs) {

    /** +1: the finger went left, to the next tab; -1: right, to the previous one. */
    var onSideways: (step: Int) -> Unit = {}
    var onUp: () -> Unit = {}

    private enum class State { WAITING, TAKEN, IGNORED }

    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private val distance = 48 * resources.displayMetrics.density
    private var state = State.IGNORED
    private var startX = 0f
    private var startY = 0f

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        follow(ev)
        return state == State.TAKEN
    }

    @SuppressLint("ClickableViewAccessibility") // the buttons do the same
    override fun onTouchEvent(event: MotionEvent): Boolean {
        follow(event)
        return true
    }

    private fun follow(ev: MotionEvent) {
        val dx = ev.x - startX
        val dy = ev.y - startY
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                startX = ev.x
                startY = ev.y
                // While typing, a drag moves the cursor or the selection.
                state = if (findFocus() is EditText) State.IGNORED else State.WAITING
            }
            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_CANCEL -> state = State.IGNORED
            MotionEvent.ACTION_MOVE -> if (state == State.WAITING && (abs(dx) > slop || abs(dy) > slop)) {
                val late = ev.eventTime - ev.downTime >= ViewConfiguration.getLongPressTimeout()
                state = if (late || dy > abs(dx)) State.IGNORED else State.TAKEN
            }
            MotionEvent.ACTION_UP -> {
                if (state == State.TAKEN) {
                    if (abs(dx) > abs(dy)) {
                        if (abs(dx) >= distance) onSideways(if (dx < 0) 1 else -1)
                    } else if (-dy >= distance) {
                        onUp()
                    }
                }
                state = State.IGNORED
            }
        }
    }
}
