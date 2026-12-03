package com.airmouse.tablet

import com.google.mediapipe.tasks.components.containers.NormalizedLandmark
import kotlin.math.hypot

data class CursorFrameOutput(
    val screenX: Float,
    val screenY: Float,
    val visualState: CursorVisualState
)

class CursorGestureEngine(
    private val screenWidth: Int,
    private val screenHeight: Int,
    private val prefs: TrackingPreferences
) {
    private enum class LeftState { IDLE, PENDING, DRAGGING }

    private var hasSmoothPos = false
    private var smoothX = screenWidth / 2f
    private var smoothY = screenHeight / 2f

    private var leftState = LeftState.IDLE
    private var pinchStartTimeMs = 0L
    private var pinchAnchorX = 0f
    private var pinchAnchorY = 0f

    private var isRightPinching = false
    private var lastRightTriggerMs = 0L

    private var isBackPinching = false
    private var lastBackTriggerMs = 0L

    fun processLandmarks(
        landmarks: List<NormalizedLandmark>,
        nowMs: Long,
        accessibility: AirMouseAccessibilityService?
    ): CursorFrameOutput {
        val wrist = landmarks[0]
        val thumbTip = landmarks[4]
        val indexTip = landmarks[8]
        val middleMcp = landmarks[9]
        val middleTip = landmarks[12]
        val ringTip = landmarks[16]

        // Map active camera region [0.12, 0.88] -> [0, 1] so tablet edges are easy to reach.
        val rawX = normalizeRegion(indexTip.x(), 0.12f, 0.88f)
        val rawY = normalizeRegion(indexTip.y(), 0.12f, 0.88f)

        val mappedX = (if (prefs.mirrorX) 1f - rawX else rawX) * screenWidth
        val mappedY = (if (prefs.flipY) 1f - rawY else rawY) * screenHeight

        if (!hasSmoothPos) {
            smoothX = mappedX
            smoothY = mappedY
            hasSmoothPos = true
        } else {
            val dist = hypot(mappedX - smoothX, mappedY - smoothY)
            if (dist > 2.5f) {
                val alpha = prefs.smoothingAlpha
                smoothX += alpha * (mappedX - smoothX)
                smoothY += alpha * (mappedY - smoothY)
            }
        }

        val clampedX = smoothX.coerceIn(0f, (screenWidth - 1).toFloat())
        val clampedY = smoothY.coerceIn(0f, (screenHeight - 1).toFloat())

        val palmScale = hypot(wrist.x() - middleMcp.x(), wrist.y() - middleMcp.y()).coerceAtLeast(0.05f)
        val leftPinchRatio = hypot(thumbTip.x() - indexTip.x(), thumbTip.y() - indexTip.y()) / palmScale
        val rightPinchRatio = hypot(thumbTip.x() - middleTip.x(), thumbTip.y() - middleTip.y()) / palmScale
        val backPinchRatio = hypot(thumbTip.x() - ringTip.x(), thumbTip.y() - ringTip.y()) / palmScale

        var visualState = CursorVisualState.IDLE

        // 1. Left Click & Hold-to-Drag (Thumb + Index)
        when (leftState) {
            LeftState.IDLE -> {
                if (leftPinchRatio < PINCH_DOWN_THRESHOLD) {
                    leftState = LeftState.PENDING
                    pinchStartTimeMs = nowMs
                    pinchAnchorX = clampedX
                    pinchAnchorY = clampedY
                    visualState = CursorVisualState.LEFT_PENDING
                }
            }
            LeftState.PENDING -> {
                if (leftPinchRatio > PINCH_UP_THRESHOLD) {
                    // Quick pinch & release -> Left Click at anchor position
                    accessibility?.performLeftClick(pinchAnchorX, pinchAnchorY)
                    leftState = LeftState.IDLE
                } else {
                    val heldMs = nowMs - pinchStartTimeMs
                    val movedPx = hypot(clampedX - pinchAnchorX, clampedY - pinchAnchorY)
                    if (heldMs >= DRAG_HOLD_MS || movedPx >= DRAG_MOVE_THRESHOLD_PX) {
                        leftState = LeftState.DRAGGING
                        accessibility?.startDrag(pinchAnchorX, pinchAnchorY)
                        visualState = CursorVisualState.DRAGGING
                    } else {
                        visualState = CursorVisualState.LEFT_PENDING
                    }
                }
            }
            LeftState.DRAGGING -> {
                if (leftPinchRatio > PINCH_UP_THRESHOLD) {
                    accessibility?.endDrag(clampedX, clampedY)
                    leftState = LeftState.IDLE
                } else {
                    accessibility?.moveDrag(clampedX, clampedY)
                    visualState = CursorVisualState.DRAGGING
                }
            }
        }

        // 2. Right Click / Long Press (Thumb + Middle), only when not dragging
        if (leftState == LeftState.IDLE) {
            if (!isRightPinching && rightPinchRatio < PINCH_DOWN_THRESHOLD && nowMs - lastRightTriggerMs > ACTION_COOLDOWN_MS) {
                isRightPinching = true
                lastRightTriggerMs = nowMs
                accessibility?.performRightClickLongPress(clampedX, clampedY)
                visualState = CursorVisualState.RIGHT_CLICK
            } else if (isRightPinching) {
                if (rightPinchRatio > PINCH_UP_THRESHOLD) {
                    isRightPinching = false
                } else {
                    visualState = CursorVisualState.RIGHT_CLICK
                }
            }
        }

        // 3. Back Action (Thumb + Ring), only when not dragging
        if (leftState == LeftState.IDLE && !isRightPinching) {
            if (!isBackPinching && backPinchRatio < PINCH_DOWN_THRESHOLD && nowMs - lastBackTriggerMs > ACTION_COOLDOWN_MS) {
                isBackPinching = true
                lastBackTriggerMs = nowMs
                accessibility?.performBackAction()
                visualState = CursorVisualState.BACK_ACTION
            } else if (isBackPinching) {
                if (backPinchRatio > PINCH_UP_THRESHOLD) {
                    isBackPinching = false
                } else {
                    visualState = CursorVisualState.BACK_ACTION
                }
            }
        }

        return CursorFrameOutput(clampedX, clampedY, visualState)
    }

    fun resetIfHandLost(accessibility: AirMouseAccessibilityService?) {
        if (leftState == LeftState.DRAGGING) {
            accessibility?.endDrag(smoothX, smoothY)
        }
        leftState = LeftState.IDLE
        isRightPinching = false
        isBackPinching = false
    }

    private fun normalizeRegion(value: Float, minBound: Float, maxBound: Float): Float {
        return ((value - minBound) / (maxBound - minBound)).coerceIn(0f, 1f)
    }

    companion object {
        private const val PINCH_DOWN_THRESHOLD = 0.34f
        private const val PINCH_UP_THRESHOLD = 0.44f
        private const val DRAG_HOLD_MS = 230L
        private const val DRAG_MOVE_THRESHOLD_PX = 20f
        private const val ACTION_COOLDOWN_MS = 700L
    }
}
