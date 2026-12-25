package com.arch.browser.ui

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Canvas
import android.graphics.Paint
import android.media.AudioManager
import android.provider.Settings
import android.util.AttributeSet
import android.util.TypedValue
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.webkit.WebView
import android.widget.FrameLayout
import com.arch.browser.R
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Full-screen video: drag sideways to seek, up and down for brightness (left) or volume (right),
 * hold for double speed. Taps, and drags along the edges or over the seek bar, go to the page's player.
 */
class VideoGestures @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : FrameLayout(context, attrs) {

    /** The page the video belongs to. */
    var page: () -> WebView? = { null }

    private enum class Mode { WAITING, SEEK, BRIGHTNESS, VOLUME, SPEED, IGNORED }

    private val density = resources.displayMetrics.density
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private var mode = Mode.IGNORED
    private var startX = 0f
    private var startY = 0f
    private var seconds = 0

    /** Brightness (0 to 1) or volume (in steps) when the drag began. */
    private var startLevel = 0f

    /** The window's own brightness before the first drag; null while untouched. */
    private var oldBrightness: Float? = null

    private val hold = Runnable {
        if (mode != Mode.WAITING) return@Runnable
        mode = Mode.SPEED
        page()?.evaluateJavascript(FASTER) { if (it == "true" && mode == Mode.SPEED) say("2×") }
    }

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        val mine = isMine()
        follow(ev)
        return mine || isMine()
    }

    @SuppressLint("ClickableViewAccessibility") // the player and the phone have their own controls
    override fun onTouchEvent(event: MotionEvent): Boolean {
        follow(event)
        return true
    }

    private fun isMine() = mode != Mode.WAITING && mode != Mode.IGNORED

    private fun follow(ev: MotionEvent) {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                startX = ev.x
                startY = ev.y
                mode = if (isFree(ev.x, ev.y)) Mode.WAITING else Mode.IGNORED
                removeCallbacks(hold)
                if (mode == Mode.WAITING) postDelayed(hold, ViewConfiguration.getLongPressTimeout().toLong())
            }
            MotionEvent.ACTION_MOVE -> drag(ev.x - startX, ev.y - startY)
            MotionEvent.ACTION_UP -> {
                if (mode == Mode.SEEK && seconds != 0) page()?.evaluateJavascript(seek(seconds), null)
                stop()
            }
            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_CANCEL -> stop()
        }
    }

    private fun isFree(x: Float, y: Float): Boolean {
        val edge = 24 * density // Android's own back and system bar gestures
        return x > edge && x < width - edge && y > edge && y < height - 96 * density
    }

    private fun drag(dx: Float, dy: Float) {
        if (mode == Mode.WAITING) {
            if (abs(dx) <= slop && abs(dy) <= slop) return
            removeCallbacks(hold)
            mode = when {
                abs(dx) > abs(dy) -> Mode.SEEK
                startX < width / 2 -> Mode.BRIGHTNESS
                else -> Mode.VOLUME
            }
            seconds = 0
            startLevel = if (mode == Mode.VOLUME) audio.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat() else brightness()
        }
        val up = -dy / height.coerceAtLeast(1) * 1.5f
        when (mode) {
            Mode.SEEK -> {
                seconds = seekSeconds(dx, width)
                say("%+d s".format(seconds))
            }
            Mode.BRIGHTNESS -> {
                val level = (startLevel + up).coerceIn(0.01f, 1f)
                setBrightness(level)
                say(context.getString(R.string.library_brightness, (level * 100).roundToInt()))
            }
            Mode.VOLUME -> {
                val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
                val level = (startLevel + up * max).roundToInt().coerceIn(0, max)
                // Do Not Disturb may forbid it.
                runCatching { audio.setStreamVolume(AudioManager.STREAM_MUSIC, level, 0) }
                say(context.getString(R.string.library_volume, level * 100 / max.coerceAtLeast(1)))
            }
            else -> Unit
        }
    }

    private fun stop() {
        removeCallbacks(hold)
        if (mode == Mode.SPEED) page()?.evaluateJavascript(NORMAL, null)
        mode = Mode.IGNORED
        say("")
    }

    /** The video is gone: leave nothing behind. */
    override fun onViewRemoved(child: View?) {
        super.onViewRemoved(child)
        stop()
        oldBrightness?.let(::windowBrightness)
        oldBrightness = null
    }

    override fun onDetachedFromWindow() {
        stop()
        super.onDetachedFromWindow()
    }

    // ---- brightness of this window only ----

    private fun activity(): Activity? = generateSequence(context) { (it as? ContextWrapper)?.baseContext }
        .filterIsInstance<Activity>().firstOrNull()

    private fun brightness(): Float {
        val own = activity()?.window?.attributes?.screenBrightness ?: -1f
        return if (own >= 0) own else Settings.System.getInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS, 128) / 255f
    }

    private fun setBrightness(level: Float) {
        if (oldBrightness == null) oldBrightness = activity()?.window?.attributes?.screenBrightness
        windowBrightness(level)
    }

    private fun windowBrightness(level: Float) {
        val window = activity()?.window ?: return
        window.attributes = window.attributes.apply { screenBrightness = level }
    }

    // ---- label ----

    // Drawn, not a view: MainActivity empties this container.
    private var label = ""
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFFFFF.toInt()
        textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 16f, resources.displayMetrics)
        textAlign = Paint.Align.CENTER
    }
    private val pill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xB3000000.toInt() }

    private fun say(value: String) {
        if (label == value) return
        label = value
        invalidate()
    }

    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        if (label.isEmpty()) return
        val x = width / 2f
        val y = 64 * density
        val halfWidth = text.measureText(label) / 2 + 18 * density
        val halfHeight = 20 * density
        canvas.drawRoundRect(x - halfWidth, y - halfHeight, x + halfWidth, y + halfHeight, halfHeight, halfHeight, pill)
        canvas.drawText(label, x, y - (text.ascent() + text.descent()) / 2, text)
    }

    companion object {
        /** A drag across the whole screen is a minute and a half. */
        fun seekSeconds(dx: Float, width: Int): Int = (dx / width.coerceAtLeast(1) * 90).roundToInt()

        /**
         * Finds the video on screen as v.
         * ponytail: a player in an iframe of another site can't be reached; seeking and 2x do nothing there.
         */
        private const val FIND =
            "let d=document,e;while((e=d.fullscreenElement)&&e.tagName==='IFRAME'&&e.contentDocument)d=e.contentDocument;" +
                "let l=e?(e.tagName==='VIDEO'?[e]:[...e.querySelectorAll('video')]):[];" +
                "if(!l.length)l=[...d.querySelectorAll('video')];" +
                "const v=l.sort((a,b)=>a.paused-b.paused||b.clientWidth*b.clientHeight-a.clientWidth*a.clientHeight)[0];"

        // The old speed is kept with its video: by the time we restore it, another one may be on screen.
        private const val FASTER = "(()=>{$FIND if(!v||v.paused)return false;" +
            "window[Symbol.for('arch-speed')]=[v,v.playbackRate];v.playbackRate=2;return true})()"
        private const val NORMAL = "(()=>{const k=Symbol.for('arch-speed'),s=window[k];if(s)s[0].playbackRate=s[1];delete window[k]})()"

        private fun seek(seconds: Int) =
            "(()=>{$FIND if(v)v.currentTime=Math.max(0,Math.min(v.duration||Infinity,v.currentTime+($seconds)))})()"
    }
}
