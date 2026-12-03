package com.airmouse.tablet

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.YuvImage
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
import java.io.ByteArrayOutputStream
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
    private var lastPreviewEmitMs = 0L

    @Volatile
    private var latestOrientedBitmap: Bitmap? = null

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
        try {
            val baseOptions = BaseOptions.builder()
                .setModelAssetPath("hand_landmarker.task")
                .setDelegate(Delegate.CPU)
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
                    Log.e(TAG, "MediaPipe error: ${error.message}")
                    _debugState.value = _debugState.value.copy(
                        statusText = "识别出错：${error.message}"
                    )
                }
                .build()

            handLandmarker = HandLandmarker.createFromOptions(this, options)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to init HandLandmarker", e)
            _debugState.value = TrackingDebugState("模型加载失败：${e.message}")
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

                val analysis = ImageAnalysis.Builder()
                    .setTargetResolution(Size(640, 480))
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
            val landmarker = handLandmarker ?: return
            val (rawBitmap, avgLuma) = yuv420ToBitmapAndLuma(imageProxy)
            lastAvgLuma = avgLuma

            val rotation = imageProxy.imageInfo.rotationDegrees
            val orientedBitmap = if (rotation != 0) {
                val matrix = Matrix().apply { postRotate(rotation.toFloat()) }
                Bitmap.createBitmap(
                    rawBitmap, 0, 0, rawBitmap.width, rawBitmap.height, matrix, true
                ).also { rawBitmap.recycle() }
            } else {
                rawBitmap
            }

            latestOrientedBitmap = orientedBitmap
            val mpImage = BitmapImageBuilder(orientedBitmap).build()
            landmarker.detectAsync(mpImage, SystemClock.uptimeMillis())
        } catch (e: Exception) {
            Log.e(TAG, "Frame processing failed", e)
            _debugState.value = _debugState.value.copy(
                statusText = "图像处理异常：${e.message}"
            )
        } finally {
            imageProxy.close()
        }
    }

    private fun yuv420ToBitmapAndLuma(image: ImageProxy): Pair<Bitmap, Int> {
        val yBuffer = image.planes[0].buffer
        val uBuffer = image.planes[1].buffer
        val vBuffer = image.planes[2].buffer
        yBuffer.rewind()
        uBuffer.rewind()
        vBuffer.rewind()

        val width = image.width
        val height = image.height
        val yRowStride = image.planes[0].rowStride
        val uvRowStride = image.planes[1].rowStride
        val uvPixelStride = image.planes[1].pixelStride

        val nv21 = ByteArray(width * height * 3 / 2)
        var lumaSum = 0L
        var lumaCount = 0

        var pos = 0
        for (row in 0 until height) {
            yBuffer.position(row * yRowStride)
            yBuffer.get(nv21, pos, width)
            if (row % 8 == 0) {
                for (col in 0 until width step 8) {
                    lumaSum += (nv21[pos + col].toInt() and 0xFF)
                    lumaCount++
                }
            }
            pos += width
        }

        val uvHeight = height / 2
        val uvWidth = width / 2
        for (row in 0 until uvHeight) {
            for (col in 0 until uvWidth) {
                val offset = row * uvRowStride + col * uvPixelStride
                nv21[pos++] = vBuffer.get(offset)
                nv21[pos++] = uBuffer.get(offset)
            }
        }

        val yuvImage = YuvImage(nv21, ImageFormat.NV21, width, height, null)
        val out = ByteArrayOutputStream()
        yuvImage.compressToJpeg(Rect(0, 0, width, height), 80, out)
        val bytes = out.toByteArray()
        val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        val avgLuma = if (lumaCount > 0) (lumaSum / lumaCount).toInt() else 0
        return bitmap to avgLuma
    }

    private fun onHandResult(result: HandLandmarkerResult, @Suppress("UNUSED_PARAMETER") input: Any) {
        val landmarks = result.landmarks().firstOrNull()
        val accessibility = AirMouseAccessibilityService.instance
        val now = SystemClock.uptimeMillis()

        if (landmarks == null) {
            gestureEngine.resetIfHandLost(accessibility)
            if (now - lastPreviewEmitMs > 120L) {
                lastPreviewEmitMs = now
                val lumaNote = if (lastAvgLuma == 0) " · 亮度:0(系统可能禁用了后台摄像头或镜头被遮挡)" else " · 亮度:$lastAvgLuma"
                _debugState.value = TrackingDebugState(
                    statusText = "运行中 · 未检测到手掌$lumaNote",
                    handDetected = false,
                    previewBitmap = makePreviewBitmap(latestOrientedBitmap, null)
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

        if (now - lastPreviewEmitMs > 80L) {
            lastPreviewEmitMs = now
            _debugState.value = TrackingDebugState(
                statusText = "运行中 · 已检测到手掌（${frameOutput.visualState.name} · 亮度:$lastAvgLuma）",
                handDetected = true,
                previewBitmap = makePreviewBitmap(latestOrientedBitmap, landmarks)
            )
        }
    }

    private fun makePreviewBitmap(
        src: Bitmap?,
        landmarks: List<com.google.mediapipe.tasks.components.containers.NormalizedLandmark>?
    ): Bitmap? {
        if (!showPreview || src == null || src.isRecycled) return null
        val scale = 0.4f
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

        @Volatile
        var isRunning: Boolean = false
            private set

        @Volatile
        var showPreview: Boolean = false

        private val _debugState = MutableStateFlow(TrackingDebugState())
        val debugState: StateFlow<TrackingDebugState> = _debugState
    }
}
