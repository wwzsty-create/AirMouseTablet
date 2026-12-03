package com.airmouse.tablet

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.airmouse.tablet.databinding.ActivityMainBinding
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var prefs: TrackingPreferences

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        refreshPermissionStatus()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        prefs = TrackingPreferences(this)
        setupControls()
        observeDebugState()
    }

    override fun onResume() {
        super.onResume()
        HandTrackingService.showPreview = true
        refreshPermissionStatus()
        refreshServiceButton()
    }

    override fun onPause() {
        super.onPause()
        HandTrackingService.showPreview = false
    }

    private fun observeDebugState() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                HandTrackingService.debugState.collect { state ->
                    binding.tvTrackingStatus.text = "识别状态：${state.statusText}"
                    state.previewBitmap?.let { bmp ->
                        binding.ivCameraPreview.setImageBitmap(bmp)
                    }
                }
            }
        }
    }

    private fun setupControls() {
        binding.btnGrantCamera.setOnClickListener {
            val perms = mutableListOf(Manifest.permission.CAMERA)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                perms.add(Manifest.permission.POST_NOTIFICATIONS)
            }
            permissionLauncher.launch(perms.toTypedArray())
        }

        binding.btnGrantOverlay.setOnClickListener {
            val intent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:$packageName")
            )
            startActivity(intent)
        }

        binding.btnGrantAccessibility.setOnClickListener {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }

        binding.switchFrontCamera.isChecked = prefs.useFrontCamera
        binding.switchFrontCamera.setOnCheckedChangeListener { _, isChecked ->
            prefs.useFrontCamera = isChecked
        }

        binding.switchMirrorX.isChecked = prefs.mirrorX
        binding.switchMirrorX.setOnCheckedChangeListener { _, isChecked ->
            prefs.mirrorX = isChecked
        }

        binding.switchFlipY.isChecked = prefs.flipY
        binding.switchFlipY.setOnCheckedChangeListener { _, isChecked ->
            prefs.flipY = isChecked
        }

        binding.sliderSmoothing.value = prefs.smoothingAlpha
        updateSensitivityLabel(prefs.smoothingAlpha)
        binding.sliderSmoothing.addOnChangeListener { _, value, _ ->
            prefs.smoothingAlpha = value
            updateSensitivityLabel(value)
        }

        binding.btnToggleService.setOnClickListener {
            if (HandTrackingService.isRunning) {
                stopService(Intent(this, HandTrackingService::class.java))
                binding.btnToggleService.postDelayed({ refreshServiceButton() }, 200)
            } else {
                if (!hasAllPermissions()) {
                    Toast.makeText(this, "请先开启上方三项必要权限", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                val intent = Intent(this, HandTrackingService::class.java)
                ContextCompat.startForegroundService(this, intent)
                binding.btnToggleService.postDelayed({ refreshServiceButton() }, 200)
            }
        }
    }

    private fun updateSensitivityLabel(value: Float) {
        binding.tvSensitivityLabel.text =
            String.format("指针平滑度：%.2f（越小越稳，越大越跟手）", value)
    }

    private fun hasCameraAndNotificationPermission(): Boolean {
        val camOk = ContextCompat.checkSelfPermission(
            this, Manifest.permission.CAMERA
        ) == PackageManager.PERMISSION_GRANTED
        val notifOk = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                this, Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
        return camOk && notifOk
    }

    private fun hasOverlayPermission(): Boolean = Settings.canDrawOverlays(this)

    private fun hasAccessibilityPermission(): Boolean = AirMouseAccessibilityService.instance != null

    private fun hasAllPermissions(): Boolean {
        return hasCameraAndNotificationPermission() &&
            hasOverlayPermission() &&
            hasAccessibilityPermission()
    }

    private fun refreshPermissionStatus() {
        val camOk = hasCameraAndNotificationPermission()
        binding.tvCameraStatus.text = "摄像头与通知权限：${if (camOk) "已授权" else "未授权"}"
        binding.btnGrantCamera.isEnabled = !camOk

        val overlayOk = hasOverlayPermission()
        binding.tvOverlayStatus.text = "悬浮窗权限（显示光标）：${if (overlayOk) "已开启" else "未开启"}"
        binding.btnGrantOverlay.isEnabled = !overlayOk

        val accOk = hasAccessibilityPermission()
        binding.tvAccessibilityStatus.text = "无障碍服务（执行点击/拖动/返回）：${if (accOk) "已开启" else "未开启"}"
        binding.btnGrantAccessibility.isEnabled = !accOk
    }

    private fun refreshServiceButton() {
        binding.btnToggleService.text = if (HandTrackingService.isRunning) {
            "停止手追鼠标"
        } else {
            "启动手追鼠标"
        }
    }
}
