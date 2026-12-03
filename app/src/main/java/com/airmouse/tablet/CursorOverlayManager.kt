package com.airmouse.tablet

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.WindowManager

enum class CursorVisualState {
    IDLE,
    LEFT_PENDING,
    DRAGGING,
    RIGHT_CLICK,
    BACK_ACTION
}

class CursorOverlayManager(private val context: Context) {

    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val mainHandler = Handler(Looper.getMainLooper())
    private var cursorView: CursorView? = null
    private var layoutParams: WindowManager.LayoutParams? = null
    private var isShowing = false

    fun show() {
        mainHandler.post {
            if (isShowing) return@post
            val sizePx = (48 * context.resources.displayMetrics.density).toInt()
            val view = CursorView(context)
            val params = WindowManager.LayoutParams(
                sizePx,
                sizePx,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                x = 200
                y = 200
            }

            windowManager.addView(view, params)
            cursorView = view
            layoutParams = params
            isShowing = true
        }
    }

    fun hide() {
        mainHandler.post {
            if (!isShowing) return@post
            cursorView?.let {
                runCatching { windowManager.removeView(it) }
            }
            cursorView = null
            layoutParams = null
            isShowing = false
        }
    }

    fun updatePosition(screenX: Float, screenY: Float, state: CursorVisualState) {
        mainHandler.post {
            val view = cursorView ?: return@post
            val params = layoutParams ?: return@post
            params.x = screenX.toInt()
            params.y = screenY.toInt()
            view.setState(state)
            runCatching {
                windowManager.updateViewLayout(view, params)
            }
        }
    }

    private class CursorView(context: Context) : View(context) {
        private var currentState = CursorVisualState.IDLE

        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.parseColor("#2196F3")
        }

        private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 4f
            color = Color.WHITE
        }

        private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 5f
            color = Color.TRANSPARENT
        }

        private val arrowPath = Path()

        fun setState(state: CursorVisualState) {
            if (currentState == state) return
            currentState = state
            when (state) {
                CursorVisualState.IDLE -> {
                    fillPaint.color = Color.parseColor("#2196F3")
                    ringPaint.color = Color.TRANSPARENT
                }
                CursorVisualState.LEFT_PENDING -> {
                    fillPaint.color = Color.parseColor("#03A9F4")
                    ringPaint.color = Color.parseColor("#8003A9F4")
                }
                CursorVisualState.DRAGGING -> {
                    fillPaint.color = Color.parseColor("#FF9800")
                    ringPaint.color = Color.parseColor("#AAFF9800")
                }
                CursorVisualState.RIGHT_CLICK -> {
                    fillPaint.color = Color.parseColor("#9C27B0")
                    ringPaint.color = Color.parseColor("#AA9C27B0")
                }
                CursorVisualState.BACK_ACTION -> {
                    fillPaint.color = Color.parseColor("#4CAF50")
                    ringPaint.color = Color.parseColor("#AA4CAF50")
                }
            }
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val d = resources.displayMetrics.density

            if (ringPaint.color != Color.TRANSPARENT) {
                canvas.drawCircle(4f * d, 4f * d, 12f * d, ringPaint)
            }

            arrowPath.reset()
            arrowPath.moveTo(2f * d, 2f * d)
            arrowPath.lineTo(2f * d, 26f * d)
            arrowPath.lineTo(9f * d, 20f * d)
            arrowPath.lineTo(15f * d, 30f * d)
            arrowPath.lineTo(19f * d, 28f * d)
            arrowPath.lineTo(13f * d, 18f * d)
            arrowPath.lineTo(22f * d, 18f * d)
            arrowPath.close()

            canvas.drawPath(arrowPath, fillPaint)
            canvas.drawPath(arrowPath, strokePaint)
        }
    }
}
