package com.airmouse.tablet

import android.content.Context

class TrackingPreferences(context: Context) {
    private val prefs = context.getSharedPreferences("air_mouse_prefs", Context.MODE_PRIVATE)

    var mirrorX: Boolean
        get() = prefs.getBoolean(KEY_MIRROR_X, false)
        set(value) = prefs.edit().putBoolean(KEY_MIRROR_X, value).apply()

    var flipY: Boolean
        get() = prefs.getBoolean(KEY_FLIP_Y, false)
        set(value) = prefs.edit().putBoolean(KEY_FLIP_Y, value).apply()

    var useFrontCamera: Boolean
        get() = prefs.getBoolean(KEY_USE_FRONT_CAMERA, false)
        set(value) = prefs.edit().putBoolean(KEY_USE_FRONT_CAMERA, value).apply()

    var smoothingAlpha: Float
        get() = prefs.getFloat(KEY_SMOOTHING, 0.35f)
        set(value) = prefs.edit().putFloat(KEY_SMOOTHING, value.coerceIn(0.10f, 0.80f)).apply()

    companion object {
        private const val KEY_MIRROR_X = "mirror_x"
        private const val KEY_FLIP_Y = "flip_y"
        private const val KEY_USE_FRONT_CAMERA = "use_front_camera"
        private const val KEY_SMOOTHING = "smoothing_alpha"
    }
}
