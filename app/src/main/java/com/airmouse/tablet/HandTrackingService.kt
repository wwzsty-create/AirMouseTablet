package com.airmouse.tablet

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Build
import android.os.SystemClock
import android.util.Log
import android.util.Size
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.core.Delegate
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.handlandmarker.HandLandmarker
import com.google.mediapipe.tasks.vision.handlandmarker.HandLandmarkerResult
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

data class TrackingDebugState(
    val statusText: String = "未启动",
    val handDetected: Boolean = false,
    val previewBitmap: Bitmap? = null
)

class HandTrackingService : LifecycleService() {

    private lateinit var cameraExecutor: ExecutorService
    private lateinit var cursorOverlay: CursorOverlayManager
    private lateinit var gestureEngine: CursorGestureEngine
    private lateinit var prefs: TrackingPreferences
    private var handLandmarker: HandLandmarker? = null
    private var cameraProvider: ProcessCameraProvider? = null

    private var lastInferenceMs = 0L
    private var lastPreviewEmitMs = 0L

    // Reusable buffers to eliminate per-frame GC allocations and reduce heat
    private var reusablePixels: IntArray? = null
    private var reusableBitmap: Bitmap? = null

    @Volatile
    private var lastAvgLuma: Int = -1

    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.GREEN
        style = Paint.Style.FILL
    }

    override fun onCreate() {
        super.onCreate()
        isRunning = true
        prefs = TrackingPreferences(this)
        _debugState.value = TrackingDebugState("正在初始化模型与摄像头...")
        cameraExecutor = Executors.newSingleThreadExecutor()
        cursorOverlay = CursorOverlayManager(this)

        val metrics = resources.displayMetrics
        gestureEngine = CursorGestureEngine(
            screenWidth = metrics.widthPixels,
            screenHeight = metrics.heightPixels,
            prefs = prefs
        )

        startForegroundWithNotification()
        cursorOverlay.show()
        initHandLandmarker()
        startCamera()
    }

    override fun onDestroy() {
        super.onDestroy()
        isRunning = false
        _debugState.value = TrackingDebugState("已停止")
        cameraProvider?.unbindAll()
        handLandmarker?.close()
        cursorOverlay.hide()
        gestureEngine.resetIfHandLost(AirMouseAccessibilityService.instance)
        cameraExecutor.shutdown()
    }

    private fun startForegroundWithNotification() {
        val manager = getSystemService(NotificationManager::class.java)
        val channel = NotificationChannel(
            CHANNEL_ID,
            "后置手追鼠标运行状态",
            NotificationManager.IMPORTANCE_LOW
        )
        manager.createNotificationChannel(channel)

        val openAppIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE
        )

        val notification: Notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("手追鼠标正在运行")
            .setContentText("正在使用摄像头追踪手势控制屏幕光标")
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .setContentIntent(openAppIntent)
            .setOngoing(true)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun initHandLandmarker() {
        // Prefer Adreno GPU delegate on Snapdragon 6 Gen 1 to offload CPU & reduce heat,
        // with automatic fallback to CPU if unavailable.
        handLandmarker = createLandmarker(Delegate.GPU) ?: createLandmarker(Delegate.CPU)
        if (handLandmarker == null) {
            _debugState.value = TrackingDebugState("模型加载失败")
        }
    }

    private fun createLandmarker(delegate: Delegate): HandLandmarker? {
        return try {
            val baseOptions = BaseOptions.builder()
                .setModelAssetPath("hand_landmarker.task")
                .setDelegate(delegate)
                .build()

            val options = HandLandmarker.HandLandmarkerOptions.builder()
                .setBaseOptions(baseOptions)
                .setRunningMode(RunningMode.LIVE_STREAM)
                .setNumHands(1)
                .setMinHandDetectionConfidence(0.45f)
                .setMinHandPresenceConfidence(0.45f)
                .setMinTrackingConfidence(0.45f)
                .setResultListener(::onHandResult)
                .setErrorListener { error ->
                    Log.e(TAG, "MediaPipe ($delegate) error: ${error.message}")
                    if (delegate == Delegate.GPU) {
                        handLandmarker?.close()
                        handLandmarker = createLandmarker(Delegate.CPU)
                    }
                }
                .build()

            HandLandmarker.createFromOptions(this, options)
        } catch (e: Exception) {
            Log.w(TAG, "Failed to init HandLandmarker with $delegate", e)
            null
        }
    }

    private fun startCamera() {
        val providerFuture = ProcessCameraProvider.getInstance(this)
        providerFuture.addListener({
            try {
                val provider = providerFuture.get()
                cameraProvider = provider

                val selector = if (prefs.useFrontCamera) {
                    CameraSelector.DEFAULT_FRONT_CAMERA
                } else {
                    CameraSelector.DEFAULT_BACK_CAMERA
                }

                // 480x360 is optimal: MediaPipe resizes to 224x224 internally,
                // so lower capture resolution cuts CPU/heat dramatically.
                val analysis = ImageAnalysis.Builder()
                    .setTargetResolution(Size(480, 360))
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_YUV_420_888)
                    .build()

                analysis.setAnalyzer(cameraExecutor) { imageProxy ->
                    processFrame(imageProxy)
                }

                provider.unbindAll()
                provider.bindToLifecycle(this, selector, analysis)
                _debugState.value = _debugState.value.copy(
                    statusText = "摄像头已开启，等待首帧图像..."
                )
            } catch (e: Exception) {
                Log.e(TAG, "Camera start failed", e)
                _debugState.value = TrackingDebugState("摄像头启动失败：${e.message}")
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun processFrame(imageProxy: ImageProxy) {
        try {
            val now = SystemClock.uptimeMillis()
            // Cap inference at ~20 FPS (48ms interval) to prevent thermal throttling
            if (now - lastInferenceMs < MIN_FRAME_INTERVAL_MS) {
                return
            }
            val landmarker = handLandmarker ?: return
            lastInferenceMs = now

            val bitmap = yuv420ToRotatedBitmapDirect(imageProxy)
            val mpImage = BitmapImageBuilder(bitmap).build()
            landmarker.detectAsync(mpImage, now)
        } catch (e: Exception) {
            Log.e(TAG, "Frame processing failed", e)
        } finally {
            imageProxy.close()
        }
    }

    private fun yuv420ToRotatedBitmapDirect(image: ImageProxy): Bitmap {
        val srcW = image.width
        val srcH = image.height
        val rotation = image.imageInfo.rotationDegrees

        val dstW = if (rotation == 90 || rotation == 270) srcH else srcW
        val dstH = if (rotation == 90 || rotation == 270) srcW else srcH

        val totalPixels = dstW * dstH
        var pixels = reusablePixels
        if (pixels == null || pixels.size != totalPixels) {
            pixels = IntArray(totalPixels)
            reusablePixels = pixels
        }

        var bmp = reusableBitmap
        if (bmp == null || bmp.width != dstW || bmp.height != dstH) {
            bmp = Bitmap.createBitmap(dstW, dstH, Bitmap.Config.ARGB_8888)
            reusableBitmap = bmp
        }

        val yBuffer = image.planes[0].buffer
        val uBuffer = image.planes[1].buffer
        val vBuffer = image.planes[2].buffer
        val yRowStride = image.planes[0].rowStride
        val uvRowStride = image.planes[1].rowStride
        val uvPixelStride = image.planes[1].pixelStride

        var lumaSum = 0L
        var lumaCount = 0

        for (sy in 0 until srcH) {
            val yRowOffset = sy * yRowStride
            val uvRowOffset = (sy shr 1) * uvRowStride
            for (sx in 0 until srcW) {
                val yVal = yBuffer.get(yRowOffset + sx).toInt() and 0xFF
                if ((sy and 7) == 0 && (sx and 7) == 0) {
                    lumaSum += yVal
                    lumaCount++
                }
                val uvOffset = uvRowOffset + (sx shr 1) * uvPixelStride
                val uVal = (uBuffer.get(uvOffset).toInt() and 0xFF) - 128
                val vVal = (vBuffer.get(uvOffset).toInt() and 0xFF) - 128

                val y1192 = 1192 * (yVal - 16).coerceAtLeast(0)
                val r = ((y1192 + 1634 * vVal) shr 10).coerceIn(0, 255)
                val g = ((y1192 - 833 * vVal - 400 * uVal) shr 10).coerceIn(0, 255)
                val b = ((y1192 + 2066 * uVal) shr 10).coerceIn(0, 255)

                val dx: Int
                val dy: Int
                when (rotation) {
                    90 -> {
                        dx = srcH - 1 - sy
                        dy = sx
                    }
                    180 -> {
                        dx = srcW - 1 - sx
                        dy = srcH - 1 - sy
                    }
                    270 -> {
                        dx = sy
                        dy = srcW - 1 - sx
                    }
                    else -> {
                        dx = sx
                        dy = sy
                    }
                }
                pixels[dy * dstW + dx] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            }
        }

        lastAvgLuma = if (lumaCount > 0) (lumaSum / lumaCount).toInt() else 0
        bmp.setPixels(pixels, 0, dstW, 0, 0, dstW, dstH)
        return bmp
    }

    private fun onHandResult(result: HandLandmarkerResult, @Suppress("UNUSED_PARAMETER") input: Any) {
        val landmarks = result.landmarks().firstOrNull()
        val accessibility = AirMouseAccessibilityService.instance
        val now = SystemClock.uptimeMillis()

        if (landmarks == null) {
            gestureEngine.resetIfHandLost(accessibility)
            if (showPreview && now - lastPreviewEmitMs > 150L) {
                lastPreviewEmitMs = now
                _debugState.value = TrackingDebugState(
                    statusText = "运行中 · 未检测到手掌（亮度:$lastAvgLuma）",
                    handDetected = false,
                    previewBitmap = makePreviewBitmap(reusableBitmap, null)
                )
            }
            return
        }

        val frameOutput = gestureEngine.processLandmarks(
            landmarks = landmarks,
            nowMs = now,
            accessibility = accessibility
        )
        cursorOverlay.updatePosition(
            screenX = frameOutput.screenX,
            screenY = frameOutput.screenY,
            state = frameOutput.visualState
        )

        if (showPreview && now - lastPreviewEmitMs > 100L) {
            lastPreviewEmitMs = now
            _debugState.value = TrackingDebugState(
                statusText = "运行中 · 已检测到手掌（${frameOutput.visualState.name}）",
                handDetected = true,
                previewBitmap = makePreviewBitmap(reusableBitmap, landmarks)
            )
        }
    }

    private fun makePreviewBitmap(
        src: Bitmap?,
        landmarks: List<com.google.mediapipe.tasks.components.containers.NormalizedLandmark>?
    ): Bitmap? {
        if (!showPreview || src == null || src.isRecycled) return null
        val scale = 0.5f
        val w = (src.width * scale).toInt().coerceAtLeast(1)
        val h = (src.height * scale).toInt().coerceAtLeast(1)
        val preview = Bitmap.createScaledBitmap(src, w, h, false)
        if (landmarks != null) {
            val canvas = Canvas(preview)
            for (lm in landmarks) {
                canvas.drawCircle(lm.x() * w, lm.y() * h, 4f, dotPaint)
            }
        }
        return preview
    }

    companion object {
        private const val TAG = "HandTrackingService"
        private const val CHANNEL_ID = "air_mouse_tracking_channel"
        private const val NOTIFICATION_ID = 1001
        private const val MIN_FRAME_INTERVAL_MS = 48L

        @Volatile
        var isRunning: Boolean = false
            private set

        @Volatile
        var showPreview: Boolean = false

        private val _debugState = MutableStateFlow(TrackingDebugState())
        val debugState: StateFlow<TrackingDebugState> = _debugState
    }
}
