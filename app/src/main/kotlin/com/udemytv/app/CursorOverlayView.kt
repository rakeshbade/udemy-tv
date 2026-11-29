package com.udemytv.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View

/**
 * Lightweight D-pad virtual cursor overlay for standard TV / Fire Stick remotes.
 * Dispatches real touch events to the target WebView or fullscreen video view without
 * stealing focus from text inputs or the soft keyboard.
 */
class CursorOverlayView(context: Context) : View(context) {

    var cursorEnabled: Boolean = true
        set(value) {
            field = value
            if (!value) {
                stopMoving()
                cursorVisible = false
            } else {
                wakeCursor()
            }
            invalidate()
        }

    var onEdgeScroll: ((deltaY: Int, cursorX: Float, cursorY: Float) -> Unit)? = null
    var onCursorActivity: (() -> Unit)? = null
    var tapDispatchViewProvider: (() -> View?)? = null
    var focusTargetProvider: (() -> View?)? = null

    private val density = resources.displayMetrics.density
    private val handler = Handler(Looper.getMainLooper())

    private var cursorX = -1f
    private var cursorY = -1f
    private var cursorVisible = true
    private var pressed = false

    private var activeDirectionKey = 0
    private var moveTicks = 0

    private val outerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(210, 20, 20, 24)
        style = Paint.Style.FILL
    }
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.STROKE
        strokeWidth = 2.5f * density
    }
    private val accentPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#A435F0")
        style = Paint.Style.FILL
    }

    private val hideRunnable = Runnable {
        cursorVisible = false
        invalidate()
    }

    private val moveRunnable = object : Runnable {
        override fun run() {
            if (!cursorEnabled || activeDirectionKey == 0) return
            moveTicks++
            val baseStep = 7f * density
            val boost = (moveTicks.coerceAtMost(14) * 1.4f) * density
            stepCursor(activeDirectionKey, baseStep + boost)
            handler.postDelayed(this, 16L)
        }
    }

    init {
        isFocusable = false
        isFocusableInTouchMode = false
        isClickable = false
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (cursorX < 0f || cursorY < 0f) {
            cursorX = w * 0.5f
            cursorY = h * 0.5f
        } else {
            cursorX = cursorX.coerceIn(0f, w.toFloat())
            cursorY = cursorY.coerceIn(0f, h.toFloat())
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (!cursorEnabled || !cursorVisible || width <= 0 || height <= 0) return

        val radius = (if (pressed) 9f else 11f) * density
        canvas.drawCircle(cursorX, cursorY, radius + 2f * density, outerPaint)
        canvas.drawCircle(cursorX, cursorY, radius, ringPaint)
        canvas.drawCircle(cursorX, cursorY, 3.5f * density, accentPaint)
    }

    fun handleKeyEvent(event: KeyEvent): Boolean {
        if (!cursorEnabled) return false

        val code = event.keyCode
        if (isDirectionKey(code)) {
            when (event.action) {
                KeyEvent.ACTION_DOWN -> {
                    wakeCursor()
                    if (event.repeatCount == 0) {
                        activeDirectionKey = code
                        moveTicks = 0
                        stepCursor(code, 16f * density)
                        handler.removeCallbacks(moveRunnable)
                        handler.postDelayed(moveRunnable, 130L)
                    }
                }
                KeyEvent.ACTION_UP -> {
                    if (activeDirectionKey == code) stopMoving()
                }
            }
            return true
        }

        if (code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER) {
            when (event.action) {
                KeyEvent.ACTION_DOWN -> {
                    wakeCursor()
                    if (event.repeatCount == 0) {
                        pressed = true
                        invalidate()
                    }
                }
                KeyEvent.ACTION_UP -> {
                    pressed = false
                    invalidate()
                    dispatchTapAtCursor()
                }
            }
            return true
        }

        return false
    }

    fun wakeCursor() {
        cursorVisible = true
        onCursorActivity?.invoke()
        handler.removeCallbacks(hideRunnable)
        handler.postDelayed(hideRunnable, 6000L)
        invalidate()
    }

    fun stopMoving() {
        activeDirectionKey = 0
        moveTicks = 0
        handler.removeCallbacks(moveRunnable)
    }

    private fun isDirectionKey(keyCode: Int): Boolean {
        return keyCode == KeyEvent.KEYCODE_DPAD_UP ||
            keyCode == KeyEvent.KEYCODE_DPAD_DOWN ||
            keyCode == KeyEvent.KEYCODE_DPAD_LEFT ||
            keyCode == KeyEvent.KEYCODE_DPAD_RIGHT
    }

    private fun stepCursor(keyCode: Int, stepPx: Float) {
        if (width <= 0 || height <= 0) return
        val margin = 4f * density
        val edgeZone = 28f * density
        val scrollPx = (64f * density).toInt()

        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_UP -> {
                if (cursorY <= edgeZone) {
                    onEdgeScroll?.invoke(-scrollPx, cursorX, cursorY)
                }
                cursorY = (cursorY - stepPx).coerceAtLeast(margin)
            }
            KeyEvent.KEYCODE_DPAD_DOWN -> {
                if (cursorY >= height - edgeZone) {
                    onEdgeScroll?.invoke(scrollPx, cursorX, cursorY)
                }
                cursorY = (cursorY + stepPx).coerceAtMost(height - margin)
            }
            KeyEvent.KEYCODE_DPAD_LEFT -> {
                cursorX = (cursorX - stepPx).coerceAtLeast(margin)
            }
            KeyEvent.KEYCODE_DPAD_RIGHT -> {
                cursorX = (cursorX + stepPx).coerceAtMost(width - margin)
            }
        }
        invalidate()
        withTargetCoordinates { target, x, y ->
            dispatchHover(target, x, y)
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean = false

    override fun onHoverEvent(event: MotionEvent): Boolean = false

    override fun onGenericMotionEvent(event: MotionEvent): Boolean = false

    private fun dispatchTapAtCursor() {
        focusTargetProvider?.invoke()?.requestFocus()
        withTargetCoordinates { target, x, y ->
            dispatchTap(target, x, y)
        }
    }

    private fun withTargetCoordinates(block: (target: View, x: Float, y: Float) -> Unit) {
        val target = tapDispatchViewProvider?.invoke() ?: return
        if (target.width <= 0 || target.height <= 0) return
        val location = IntArray(2)
        val overlayLoc = IntArray(2)
        target.getLocationOnScreen(location)
        getLocationOnScreen(overlayLoc)

        val targetX = (cursorX + overlayLoc[0] - location[0]).coerceIn(0f, target.width.toFloat())
        val targetY = (cursorY + overlayLoc[1] - location[1]).coerceIn(0f, target.height.toFloat())
        block(target, targetX, targetY)
    }

    companion object {
        fun dispatchHover(target: View, x: Float, y: Float) {
            val now = SystemClock.uptimeMillis()
            val hoverEvent = MotionEvent.obtain(
                now,
                now,
                MotionEvent.ACTION_HOVER_MOVE,
                x,
                y,
                0
            ).apply {
                source = InputDevice.SOURCE_MOUSE
            }
            target.dispatchGenericMotionEvent(hoverEvent)
            hoverEvent.recycle()
        }

        fun dispatchTap(target: View, x: Float, y: Float) {
            val downTime = SystemClock.uptimeMillis()
            val downEvent = MotionEvent.obtain(
                downTime,
                downTime,
                MotionEvent.ACTION_DOWN,
                x,
                y,
                0
            ).apply {
                source = InputDevice.SOURCE_TOUCHSCREEN
            }

            val upEvent = MotionEvent.obtain(
                downTime,
                downTime + 35L,
                MotionEvent.ACTION_UP,
                x,
                y,
                0
            ).apply {
                source = InputDevice.SOURCE_TOUCHSCREEN
            }

            target.dispatchTouchEvent(downEvent)
            target.dispatchTouchEvent(upEvent)
            downEvent.recycle()
            upEvent.recycle()
        }
    }
}
