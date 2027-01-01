package com.example.ui.emulator

import android.content.Intent
import android.content.pm.ActivityInfo
import android.graphics.Color
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.RelativeLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import com.example.MXDosBoxApplication
import com.example.R
import com.example.nativebridge.NativeBridge
import com.example.ui.drives.DriveManagerActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.libsdl.app.SDLActivity

/**
 * Real SDL2 Android host activity running upstream DOSBox-X (`dosbox_x_android_main`)
 * inside SDL2's official `SDLSurface` + `SDLThread` lifecycle.
 *
 * Adds a lightweight translucent control bar, customizable `VirtualJoystickOverlayView`,
 * and `VirtualKeyboardView` directly above `SDLActivity.mLayout`.
 */
class DosBoxSdlActivity : SDLActivity(),
    VirtualKeyboardView.OnDosKeyListener,
    VirtualJoystickOverlayView.Listener {

    private val app by lazy { application as MXDosBoxApplication }
    private val prefs by lazy { app.container.preferences }

    private var profileId: Long = -1L
    private var profileName: String = "DOSBox-X"
    private var configPath: String = ""
    private var workingDir: String = ""
    private var sessionStartMs: Long = 0L

    private var virtualKeyboard: VirtualKeyboardView? = null
    private var joystickOverlay: VirtualJoystickOverlayView? = null
    private var overlayToolbar: LinearLayout? = null
    private var exitFullscreenBtn: ImageButton? = null

    private var keyboardVisible = false
    private var gamepadVisible = false
    private var toolbarVisible = true
    private var overlayLayout = OverlayLayoutConfig.presetLayout(OverlayPreset.ARCADE_PLATFORMER)

    private var audioManager: AudioManager? = null
    private var focusRequest: AudioFocusRequest? = null
    private val audioFocusListener = AudioManager.OnAudioFocusChangeListener { change ->
        if (prefs.pauseOnAudioFocusLoss) {
            when (change) {
                AudioManager.AUDIOFOCUS_LOSS,
                AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> NativeBridge.setCorePaused(true)
                AudioManager.AUDIOFOCUS_GAIN -> NativeBridge.setCorePaused(false)
            }
        }
    }

    override fun getLibraries(): Array<String> = arrayOf("SDL2", "dosbox-x", "mxdosbox_jni")

    override fun getMainSharedObject(): String =
        "${applicationInfo.nativeLibraryDir}/libdosbox-x.so"

    override fun getMainFunction(): String = "dosbox_x_android_main"

    override fun getArguments(): Array<String> {
        val cfg = intent?.getStringExtra(EXTRA_CONFIG_PATH).orEmpty()
        return if (cfg.isNotBlank()) {
            arrayOf("-conf", cfg, "-noconsole")
        } else {
            arrayOf("-noconsole")
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        profileId = intent?.getLongExtra(EXTRA_PROFILE_ID, -1L) ?: -1L
        profileName = intent?.getStringExtra(EXTRA_PROFILE_NAME).orEmpty().ifBlank { "DOSBox-X" }
        configPath = intent?.getStringExtra(EXTRA_CONFIG_PATH).orEmpty()
        workingDir = intent?.getStringExtra(EXTRA_WORKING_DIR).orEmpty()
            .ifBlank { app.container.storageManager.dosStorageDir.absolutePath }

        applyOrientationPreference()
        super.onCreate(savedInstanceState)

        if (mBrokenLibraries || mLayout == null) {
            NativeBridge.appendLog("ERROR", "DosBoxSdlActivity aborted: SDL libraries failed to load.")
            return
        }

        if (workingDir.isNotBlank()) {
            runCatching {
                nativeSetenv("HOME", workingDir)
                nativeSetenv("XDG_CONFIG_HOME", workingDir)
            }
        }

        audioManager = getSystemService(AudioManager::class.java)
        requestAudioFocus()

        NativeBridge.setMasterVolume(prefs.masterVolume, prefs.audioMuted)
        NativeBridge.notifyExternalSessionActive(true)
        sessionStartMs = System.currentTimeMillis()
        NativeBridge.appendLog("INFO", "Launching DOSBox-X via SDLActivity (conf=$configPath)")

        val json = intent?.getStringExtra(EXTRA_CONTROLLER_MAP_JSON).orEmpty()
        overlayLayout = OverlayLayoutConfig.fromJson(json).let { cfg ->
            if (json.isBlank() || json == "{}") cfg.copy(opacityPercent = prefs.gamepadOverlayOpacity) else cfg
        }
        keyboardVisible = intent?.getBooleanExtra(EXTRA_KEYBOARD_VISIBLE, prefs.keyboardAutoShow)
            ?: prefs.keyboardAutoShow
        gamepadVisible = prefs.gamepadOverlayEnabled
        toolbarVisible = prefs.showToolbarInEmulator

        attachOverlayControls(mLayout)
    }

    private fun applyOrientationPreference() {
        requestedOrientation = when (prefs.orientationMode) {
            "landscape" -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            "portrait" -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
            else -> ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
    }

    private fun dp(value: Int): Int = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP,
        value.toFloat(),
        resources.displayMetrics
    ).toInt()

    private fun attachOverlayControls(root: ViewGroup) {
        val joy = VirtualJoystickOverlayView(this).apply {
            listener = this@DosBoxSdlActivity
            hapticEnabled = prefs.hapticFeedbackEnabled
            hapticStrength = prefs.hapticFeedbackStrength
            layoutConfig = overlayLayout
            visibility = if (gamepadVisible) View.VISIBLE else View.GONE
        }
        joystickOverlay = joy
        root.addView(
            joy,
            RelativeLayout.LayoutParams(
                RelativeLayout.LayoutParams.MATCH_PARENT,
                RelativeLayout.LayoutParams.MATCH_PARENT
            )
        )

        val vkbd = VirtualKeyboardView(this).apply {
            keyListener = this@DosBoxSdlActivity
            onMouseClickListener = { button, isDown -> NativeBridge.sendMouseButton(button, isDown) }
            stickyModifiers = prefs.modifierBehavior == "sticky"
            repeatEnabled = prefs.keyboardRepeatEnabled
            hapticEnabled = prefs.hapticFeedbackEnabled
            hapticStrength = prefs.hapticFeedbackStrength
            layoutStyle = intent?.getStringExtra(EXTRA_KEYBOARD_STYLE).orEmpty().ifBlank { prefs.keyboardStyle }
            setOpacityPercent(
                intent?.getIntExtra(EXTRA_KEYBOARD_OPACITY, prefs.keyboardOpacity) ?: prefs.keyboardOpacity
            )
            customKeys = overlayLayout.buttons
            visibility = if (keyboardVisible) View.VISIBLE else View.GONE
        }
        virtualKeyboard = vkbd
        val kbdHeightPct = (intent?.getIntExtra(EXTRA_KEYBOARD_HEIGHT_PERCENT, prefs.keyboardHeightPercent)
            ?: prefs.keyboardHeightPercent).coerceIn(22, 55)
        val kbdHeightPx = ((resources.displayMetrics.heightPixels * kbdHeightPct) / 100).coerceAtLeast(180)
        vkbd.setBackgroundColor(Color.argb(220, 18, 23, 27))
        val kbdParams = RelativeLayout.LayoutParams(
            RelativeLayout.LayoutParams.MATCH_PARENT,
            kbdHeightPx
        ).apply {
            addRule(RelativeLayout.ALIGN_PARENT_BOTTOM)
        }
        root.addView(vkbd, kbdParams)

        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.argb(205, 26, 33, 40))
            setPadding(dp(4), dp(2), dp(8), dp(2))
            visibility = if (toolbarVisible) View.VISIBLE else View.GONE
        }

        val btnBack = makeBarButton(R.drawable.ic_arrow_back, R.string.cd_navigate_up, R.color.dos_text_primary_dark) {
            finish()
        }
        bar.addView(btnBack)

        val titleView = TextView(this).apply {
            text = profileName
            setTextColor(ContextCompat.getColor(this@DosBoxSdlActivity, R.color.dos_text_primary_dark))
            textSize = 14f
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        bar.addView(titleView)

        val btnGamepad = makeBarButton(
            R.drawable.ic_gamepad,
            R.string.action_toggle_gamepad,
            if (gamepadVisible) R.color.dos_amber else R.color.dos_text_primary_dark
        ) {
            gamepadVisible = !gamepadVisible
            prefs.gamepadOverlayEnabled = gamepadVisible
            joystickOverlay?.visibility = if (gamepadVisible) View.VISIBLE else View.GONE
            (it as ImageButton).setColorFilter(
                ContextCompat.getColor(
                    this,
                    if (gamepadVisible) R.color.dos_amber else R.color.dos_text_primary_dark
                )
            )
        }
        bar.addView(btnGamepad)

        val btnKeyboard = makeBarButton(
            R.drawable.ic_keyboard,
            R.string.action_toggle_keyboard,
            if (keyboardVisible) R.color.dos_amber else R.color.dos_text_primary_dark
        ) {
            keyboardVisible = !keyboardVisible
            virtualKeyboard?.visibility = if (keyboardVisible) View.VISIBLE else View.GONE
            (it as ImageButton).setColorFilter(
                ContextCompat.getColor(
                    this,
                    if (keyboardVisible) R.color.dos_amber else R.color.dos_text_primary_dark
                )
            )
        }
        bar.addView(btnKeyboard)

        val btnDrives = makeBarButton(R.drawable.ic_folder, R.string.action_drives, R.color.dos_text_primary_dark) {
            startActivity(
                Intent(this, DriveManagerActivity::class.java)
                    .putExtra(DriveManagerActivity.EXTRA_PROFILE_ID, profileId)
            )
        }
        bar.addView(btnDrives)

        val btnHide = makeBarButton(R.drawable.ic_fullscreen, R.string.action_toggle_fullscreen, R.color.dos_text_primary_dark) {
            setToolbarVisible(false)
        }
        bar.addView(btnHide)

        overlayToolbar = bar
        val barParams = RelativeLayout.LayoutParams(
            RelativeLayout.LayoutParams.MATCH_PARENT,
            dp(52)
        ).apply {
            addRule(RelativeLayout.ALIGN_PARENT_TOP)
        }
        root.addView(bar, barParams)

        val showBtn = makeBarButton(R.drawable.ic_tune, R.string.action_toggle_fullscreen, R.color.dos_amber) {
            setToolbarVisible(true)
        }.apply {
            setBackgroundColor(Color.argb(150, 18, 23, 27))
            visibility = if (toolbarVisible) View.GONE else View.VISIBLE
        }
        exitFullscreenBtn = showBtn
        val showParams = RelativeLayout.LayoutParams(dp(48), dp(48)).apply {
            addRule(RelativeLayout.ALIGN_PARENT_TOP)
            addRule(RelativeLayout.ALIGN_PARENT_END)
            setMargins(0, dp(8), dp(8), 0)
        }
        root.addView(showBtn, showParams)
    }

    private fun setToolbarVisible(visible: Boolean) {
        toolbarVisible = visible
        overlayToolbar?.visibility = if (visible) View.VISIBLE else View.GONE
        exitFullscreenBtn?.visibility = if (visible) View.GONE else View.VISIBLE
    }

    private fun makeBarButton(iconRes: Int, contentDescRes: Int, tintRes: Int, onClick: (View) -> Unit): ImageButton {
        val outValue = TypedValue()
        theme.resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, outValue, true)
        return ImageButton(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(48), dp(48))
            setBackgroundResource(outValue.resourceId)
            setImageResource(iconRes)
            setColorFilter(ContextCompat.getColor(this@DosBoxSdlActivity, tintRes))
            contentDescription = getString(contentDescRes)
            setOnClickListener(onClick)
        }
    }

    override fun onDosKeyEvent(
        label: String,
        androidKeyCode: Int,
        unicodeChar: Int,
        isDown: Boolean,
        shift: Boolean,
        ctrl: Boolean,
        alt: Boolean
    ) {
        NativeBridge.sendKeyEvent(androidKeyCode, unicodeChar, isDown, shift, ctrl, alt)
    }

    override fun onOverlayKeyEvent(
        label: String,
        androidKeyCode: Int,
        unicodeChar: Int,
        isDown: Boolean,
        shift: Boolean,
        ctrl: Boolean,
        alt: Boolean
    ) {
        NativeBridge.sendKeyEvent(androidKeyCode, unicodeChar, isDown, shift, ctrl, alt)
    }

    override fun onOverlayMouseButton(button: Int, isDown: Boolean) {
        NativeBridge.sendMouseButton(button, isDown)
    }

    override fun onLayoutChanged(layout: OverlayLayoutConfig) {
        overlayLayout = layout
    }

    override fun onEditElementTapped(isJoystick: Boolean, buttonId: String?) {
        Toast.makeText(this, "Edit controls from the profile toolbar before launching.", Toast.LENGTH_SHORT).show()
    }

    private fun requestAudioFocus() {
        val am = audioManager ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_GAME)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build()
                )
                .setOnAudioFocusChangeListener(audioFocusListener)
                .build()
            focusRequest = req
            am.requestAudioFocus(req)
        } else {
            @Suppress("DEPRECATION")
            am.requestAudioFocus(audioFocusListener, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN)
        }
    }

    private fun abandonAudioFocus() {
        val am = audioManager ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            focusRequest?.let { am.abandonAudioFocusRequest(it) }
        } else {
            @Suppress("DEPRECATION")
            am.abandonAudioFocus(audioFocusListener)
        }
    }

    override fun onPause() {
        NativeBridge.setCorePaused(true)
        super.onPause()
    }

    override fun onResume() {
        super.onResume()
        NativeBridge.setCorePaused(false)
    }

    override fun onDestroy() {
        abandonAudioFocus()
        if (!mBrokenLibraries) {
            // Wake DOSBox-X GFX_Events() before SDLActivity joins mSDLThread.
            NativeBridge.requestCoreShutdown()
            val elapsed = if (sessionStartMs > 0L) System.currentTimeMillis() - sessionStartMs else 0L
            val pid = profileId
            if (pid > 0L) {
                val repo = app.container.repository
                CoroutineScope(Dispatchers.IO).launch {
                    repo.recordRun(pid, elapsed)
                }
            }
        }
        super.onDestroy()
        NativeBridge.notifyExternalSessionActive(false)
    }

    companion object {
        const val EXTRA_PROFILE_ID = "extra_profile_id"
        const val EXTRA_PROFILE_NAME = "extra_profile_name"
        const val EXTRA_CONFIG_PATH = "extra_config_path"
        const val EXTRA_WORKING_DIR = "extra_working_dir"
        const val EXTRA_CONTROLLER_MAP_JSON = "extra_controller_map_json"
        const val EXTRA_KEYBOARD_VISIBLE = "extra_keyboard_visible"
        const val EXTRA_KEYBOARD_STYLE = "extra_keyboard_style"
        const val EXTRA_KEYBOARD_OPACITY = "extra_keyboard_opacity"
        const val EXTRA_KEYBOARD_HEIGHT_PERCENT = "extra_keyboard_height_percent"
    }
}
