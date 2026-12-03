package com.airmouse.tablet

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityEvent

class AirMouseAccessibilityService : AccessibilityService() {

    private val mainHandler = Handler(Looper.getMainLooper())
    private var activeDragStroke: GestureDescription.StrokeDescription? = null
    private var lastDragX = 0f
    private var lastDragY = 0f
    private var isDispatchingDrag = false

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Not needed; gestures are dispatched on demand.
    }

    override fun onInterrupt() {
        activeDragStroke = null
        isDispatchingDrag = false
    }

    override fun onDestroy() {
        super.onDestroy()
        if (instance === this) {
            instance = null
        }
    }

    fun performLeftClick(x: Float, y: Float) {
        mainHandler.post {
            val path = Path().apply { moveTo(x, y) }
            val stroke = GestureDescription.StrokeDescription(path, 0L, 45L)
            val gesture = GestureDescription.Builder().addStroke(stroke).build()
            dispatchGesture(gesture, null, null)
        }
    }

    fun performRightClickLongPress(x: Float, y: Float) {
        mainHandler.post {
            val path = Path().apply { moveTo(x, y) }
            val stroke = GestureDescription.StrokeDescription(path, 0L, 650L)
            val gesture = GestureDescription.Builder().addStroke(stroke).build()
            dispatchGesture(gesture, null, null)
        }
    }

    fun performBackAction() {
        mainHandler.post {
            performGlobalAction(GLOBAL_ACTION_BACK)
        }
    }

    fun startDrag(x: Float, y: Float) {
        mainHandler.post {
            lastDragX = x
            lastDragY = y
            val path = Path().apply { moveTo(x, y) }
            val stroke = GestureDescription.StrokeDescription(path, 0L, 40L, true)
            activeDragStroke = stroke
            isDispatchingDrag = true
            val gesture = GestureDescription.Builder().addStroke(stroke).build()
            dispatchGesture(gesture, object : GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    isDispatchingDrag = false
                }

                override fun onCancelled(gestureDescription: GestureDescription?) {
                    activeDragStroke = null
                    isDispatchingDrag = false
                }
            }, mainHandler)
        }
    }

    fun moveDrag(x: Float, y: Float) {
        mainHandler.post {
            val prevStroke = activeDragStroke ?: return@post
            if (isDispatchingDrag) return@post

            val path = Path().apply {
                moveTo(lastDragX, lastDragY)
                lineTo(x, y)
            }
            lastDragX = x
            lastDragY = y

            val nextStroke = prevStroke.continueStroke(path, 0L, 35L, true)
            activeDragStroke = nextStroke
            isDispatchingDrag = true
            val gesture = GestureDescription.Builder().addStroke(nextStroke).build()
            dispatchGesture(gesture, object : GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    isDispatchingDrag = false
                }

                override fun onCancelled(gestureDescription: GestureDescription?) {
                    activeDragStroke = null
                    isDispatchingDrag = false
                }
            }, mainHandler)
        }
    }

    fun endDrag(x: Float, y: Float) {
        mainHandler.post {
            val prevStroke = activeDragStroke ?: return@post
            val path = Path().apply {
                moveTo(lastDragX, lastDragY)
                lineTo(x, y)
            }
            val finalStroke = prevStroke.continueStroke(path, 0L, 30L, false)
            activeDragStroke = null
            isDispatchingDrag = false
            val gesture = GestureDescription.Builder().addStroke(finalStroke).build()
            dispatchGesture(gesture, null, null)
        }
    }

    companion object {
        @Volatile
        var instance: AirMouseAccessibilityService? = null
            private set
    }
}
