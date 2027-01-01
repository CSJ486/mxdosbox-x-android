package com.example.data.prefs

import android.content.Context
import android.content.SharedPreferences
import androidx.appcompat.app.AppCompatDelegate

class AppPreferences(context: Context) {
    private val prefs: SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    // General
    var firstRunCompleted: Boolean
        get() = prefs.getBoolean(KEY_FIRST_RUN_DONE, false)
        set(value) = prefs.edit().putBoolean(KEY_FIRST_RUN_DONE, value).apply()

    var themeMode: String
        get() = prefs.getString(KEY_THEME, "dark") ?: "dark"
        set(value) = prefs.edit().putString(KEY_THEME, value).apply()

    var confirmBeforeExit: Boolean
        get() = prefs.getBoolean(KEY_CONFIRM_EXIT, true)
        set(value) = prefs.edit().putBoolean(KEY_CONFIRM_EXIT, value).apply()

    var restoreLastProfile: Boolean
        get() = prefs.getBoolean(KEY_RESTORE_LAST, false)
        set(value) = prefs.edit().putBoolean(KEY_RESTORE_LAST, value).apply()

    var lastProfileId: Long
        get() = prefs.getLong(KEY_LAST_PROFILE_ID, -1L)
        set(value) = prefs.edit().putLong(KEY_LAST_PROFILE_ID, value).apply()

    // DOS Manager
    var sortOrder: String
        get() = prefs.getString(KEY_SORT_ORDER, "name") ?: "name"
        set(value) = prefs.edit().putString(KEY_SORT_ORDER, value).apply()

    var recentListLimit: Int
        get() = prefs.getInt(KEY_RECENT_LIMIT, 20)
        set(value) = prefs.edit().putInt(KEY_RECENT_LIMIT, value).apply()

    var defaultDosFolderUri: String
        get() = prefs.getString(KEY_DEFAULT_DOS_URI, "") ?: ""
        set(value) = prefs.edit().putString(KEY_DEFAULT_DOS_URI, value).apply()

    // Virtual Keyboard
    var keyboardStyle: String
        get() = prefs.getString(KEY_VKBD_STYLE, "full") ?: "full"
        set(value) = prefs.edit().putString(KEY_VKBD_STYLE, value).apply()

    var keyboardOpacity: Int
        get() = prefs.getInt(KEY_VKBD_OPACITY, 90)
        set(value) = prefs.edit().putInt(KEY_VKBD_OPACITY, value).apply()

    var keyboardHeightPercent: Int
        get() = prefs.getInt(KEY_VKBD_HEIGHT, 36)
        set(value) = prefs.edit().putInt(KEY_VKBD_HEIGHT, value).apply()

    var keyboardAutoShow: Boolean
        get() = prefs.getBoolean(KEY_VKBD_AUTO_SHOW, true)
        set(value) = prefs.edit().putBoolean(KEY_VKBD_AUTO_SHOW, value).apply()

    var keyboardRepeatEnabled: Boolean
        get() = prefs.getBoolean(KEY_VKBD_REPEAT, true)
        set(value) = prefs.edit().putBoolean(KEY_VKBD_REPEAT, value).apply()

    var modifierBehavior: String
        get() = prefs.getString(KEY_MODIFIER_BEHAVIOR, "latch") ?: "latch"
        set(value) = prefs.edit().putString(KEY_MODIFIER_BEHAVIOR, value).apply()

    // Virtual Gamepad Overlay & Haptics
    var gamepadOverlayEnabled: Boolean
        get() = prefs.getBoolean(KEY_GAMEPAD_OVERLAY_ENABLED, true)
        set(value) = prefs.edit().putBoolean(KEY_GAMEPAD_OVERLAY_ENABLED, value).apply()

    var gamepadOverlayOpacity: Int
        get() = prefs.getInt(KEY_GAMEPAD_OVERLAY_OPACITY, 80).coerceIn(25, 100)
        set(value) = prefs.edit().putInt(KEY_GAMEPAD_OVERLAY_OPACITY, value.coerceIn(25, 100)).apply()

    var hapticFeedbackEnabled: Boolean
        get() = prefs.getBoolean(KEY_HAPTIC_ENABLED, true)
        set(value) = prefs.edit().putBoolean(KEY_HAPTIC_ENABLED, value).apply()

    var hapticFeedbackStrength: String
        get() = prefs.getString(KEY_HAPTIC_STRENGTH, "medium") ?: "medium"
        set(value) = prefs.edit().putString(KEY_HAPTIC_STRENGTH, value).apply()

    // Touch and Mouse
    var mouseMode: String
        get() = prefs.getString(KEY_MOUSE_MODE, "absolute") ?: "absolute"
        set(value) = prefs.edit().putString(KEY_MOUSE_MODE, value).apply()

    var mouseSensitivity: Int
        get() = prefs.getInt(KEY_MOUSE_SENSITIVITY, 100)
        set(value) = prefs.edit().putInt(KEY_MOUSE_SENSITIVITY, value).apply()

    var mouseSensitivityX: Int
        get() = prefs.getInt(KEY_MOUSE_SENSITIVITY_X, mouseSensitivity).coerceIn(20, 300)
        set(value) = prefs.edit().putInt(KEY_MOUSE_SENSITIVITY_X, value.coerceIn(20, 300)).apply()

    var mouseSensitivityY: Int
        get() = prefs.getInt(KEY_MOUSE_SENSITIVITY_Y, mouseSensitivity).coerceIn(20, 300)
        set(value) = prefs.edit().putInt(KEY_MOUSE_SENSITIVITY_Y, value.coerceIn(20, 300)).apply()

    var defaultMouseButton: String
        get() = prefs.getString(KEY_DEFAULT_MOUSE_BUTTON, "left") ?: "left"
        set(value) = prefs.edit().putString(KEY_DEFAULT_MOUSE_BUTTON, value).apply()

    var virtualMouseBarVisible: Boolean
        get() = prefs.getBoolean(KEY_VIRTUAL_MOUSE_BAR_VISIBLE, true)
        set(value) = prefs.edit().putBoolean(KEY_VIRTUAL_MOUSE_BAR_VISIBLE, value).apply()

    var showVirtualMouseCursor: Boolean
        get() = prefs.getBoolean(KEY_SHOW_VIRTUAL_MOUSE_CURSOR, true)
        set(value) = prefs.edit().putBoolean(KEY_SHOW_VIRTUAL_MOUSE_CURSOR, value).apply()

    var doubleTapAsClick: Boolean
        get() = prefs.getBoolean(KEY_DOUBLE_TAP_CLICK, true)
        set(value) = prefs.edit().putBoolean(KEY_DOUBLE_TAP_CLICK, value).apply()

    var twoFingerRightClick: Boolean
        get() = prefs.getBoolean(KEY_TWO_FINGER_RCLICK, true)
        set(value) = prefs.edit().putBoolean(KEY_TWO_FINGER_RCLICK, value).apply()

    // Display
    var orientationMode: String
        get() = prefs.getString(KEY_ORIENTATION, "auto") ?: "auto"
        set(value) = prefs.edit().putString(KEY_ORIENTATION, value).apply()

    var scalingMode: String
        get() = prefs.getString(KEY_SCALING_MODE, "fit") ?: "fit"
        set(value) = prefs.edit().putString(KEY_SCALING_MODE, value).apply()

    var showToolbarInEmulator: Boolean
        get() = prefs.getBoolean(KEY_EMU_TOOLBAR, true)
        set(value) = prefs.edit().putBoolean(KEY_EMU_TOOLBAR, value).apply()

    var keepAspectRatio: Boolean
        get() = prefs.getBoolean(KEY_ASPECT_RATIO, true)
        set(value) = prefs.edit().putBoolean(KEY_ASPECT_RATIO, value).apply()

    // Audio
    var masterVolume: Int
        get() = prefs.getInt(KEY_MASTER_VOL, 100)
        set(value) = prefs.edit().putInt(KEY_MASTER_VOL, value).apply()

    var audioMuted: Boolean
        get() = prefs.getBoolean(KEY_AUDIO_MUTED, false)
        set(value) = prefs.edit().putBoolean(KEY_AUDIO_MUTED, value).apply()

    var pauseOnAudioFocusLoss: Boolean
        get() = prefs.getBoolean(KEY_AUDIO_FOCUS_PAUSE, true)
        set(value) = prefs.edit().putBoolean(KEY_AUDIO_FOCUS_PAUSE, value).apply()

    // Performance & Advanced
    var defaultCyclesPreset: String
        get() = prefs.getString(KEY_DEFAULT_CYCLES, "auto") ?: "auto"
        set(value) = prefs.edit().putString(KEY_DEFAULT_CYCLES, value).apply()

    var defaultSecureMode: Boolean
        get() = prefs.getBoolean(KEY_DEFAULT_SECURE, true)
        set(value) = prefs.edit().putBoolean(KEY_DEFAULT_SECURE, value).apply()

    // MGC Profile Bundles (.mgc)
    var mgcIncludeAssetsDefault: Boolean
        get() = prefs.getBoolean(KEY_MGC_INCLUDE_ASSETS_DEFAULT, false)
        set(value) = prefs.edit().putBoolean(KEY_MGC_INCLUDE_ASSETS_DEFAULT, value).apply()

    var mgcConflictPolicy: String
        get() = prefs.getString(KEY_MGC_CONFLICT_POLICY, "copy") ?: "copy"
        set(value) = prefs.edit().putString(KEY_MGC_CONFLICT_POLICY, value).apply()

    var mgcHistoryEnabled: Boolean
        get() = prefs.getBoolean(KEY_MGC_HISTORY_ENABLED, true)
        set(value) = prefs.edit().putBoolean(KEY_MGC_HISTORY_ENABLED, value).apply()

    var mgcMaxPackageMb: Int
        get() = prefs.getInt(KEY_MGC_MAX_PACKAGE_MB, 512).coerceIn(32, 2048)
        set(value) = prefs.edit().putInt(KEY_MGC_MAX_PACKAGE_MB, value.coerceIn(32, 2048)).apply()

    fun mgcLimits(): com.example.data.mgc.MgcLimits {
        val maxBytes = mgcMaxPackageMb.toLong() * 1024L * 1024L
        return com.example.data.mgc.MgcLimits(
            maxExpandedBytes = maxBytes,
            maxCompressedBytes = maxBytes,
            maxAssetBytes = (maxBytes / 2L).coerceAtLeast(32L * 1024L * 1024L)
        )
    }

    fun applyTheme() {
        val mode = when (themeMode) {
            "light" -> AppCompatDelegate.MODE_NIGHT_NO
            "system" -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
            else -> AppCompatDelegate.MODE_NIGHT_YES
        }
        AppCompatDelegate.setDefaultNightMode(mode)
    }

    companion object {
        private const val PREFS_NAME = "mxdosboxx_prefs"
        const val KEY_FIRST_RUN_DONE = "first_run_done"
        const val KEY_THEME = "theme_mode"
        const val KEY_CONFIRM_EXIT = "confirm_exit"
        const val KEY_RESTORE_LAST = "restore_last"
        const val KEY_LAST_PROFILE_ID = "last_profile_id"
        const val KEY_SORT_ORDER = "sort_order"
        const val KEY_RECENT_LIMIT = "recent_limit"
        const val KEY_DEFAULT_DOS_URI = "default_dos_uri"
        const val KEY_VKBD_STYLE = "vkbd_style"
        const val KEY_VKBD_OPACITY = "vkbd_opacity"
        const val KEY_VKBD_HEIGHT = "vkbd_height"
        const val KEY_VKBD_AUTO_SHOW = "vkbd_auto_show"
        const val KEY_VKBD_REPEAT = "vkbd_repeat"
        const val KEY_MODIFIER_BEHAVIOR = "modifier_behavior"
        const val KEY_GAMEPAD_OVERLAY_ENABLED = "gamepad_overlay_enabled"
        const val KEY_GAMEPAD_OVERLAY_OPACITY = "gamepad_overlay_opacity"
        const val KEY_HAPTIC_ENABLED = "haptic_feedback_enabled"
        const val KEY_HAPTIC_STRENGTH = "haptic_feedback_strength"
        const val KEY_MOUSE_MODE = "mouse_mode"
        const val KEY_MOUSE_SENSITIVITY = "mouse_sensitivity"
        const val KEY_MOUSE_SENSITIVITY_X = "mouse_sensitivity_x"
        const val KEY_MOUSE_SENSITIVITY_Y = "mouse_sensitivity_y"
        const val KEY_DEFAULT_MOUSE_BUTTON = "default_mouse_button"
        const val KEY_VIRTUAL_MOUSE_BAR_VISIBLE = "virtual_mouse_bar_visible"
        const val KEY_SHOW_VIRTUAL_MOUSE_CURSOR = "show_virtual_mouse_cursor"
        const val KEY_DOUBLE_TAP_CLICK = "double_tap_click"
        const val KEY_TWO_FINGER_RCLICK = "two_finger_rclick"
        const val KEY_ORIENTATION = "orientation_mode"
        const val KEY_SCALING_MODE = "scaling_mode"
        const val KEY_EMU_TOOLBAR = "emu_toolbar"
        const val KEY_ASPECT_RATIO = "aspect_ratio"
        const val KEY_MASTER_VOL = "master_vol"
        const val KEY_AUDIO_MUTED = "audio_muted"
        const val KEY_AUDIO_FOCUS_PAUSE = "audio_focus_pause"
        const val KEY_DEFAULT_CYCLES = "default_cycles"
        const val KEY_DEFAULT_SECURE = "default_secure"
        const val KEY_MGC_INCLUDE_ASSETS_DEFAULT = "mgc_include_assets_default"
        const val KEY_MGC_CONFLICT_POLICY = "mgc_conflict_policy"
        const val KEY_MGC_HISTORY_ENABLED = "mgc_history_enabled"
        const val KEY_MGC_MAX_PACKAGE_MB = "mgc_max_package_mb"
    }
}
