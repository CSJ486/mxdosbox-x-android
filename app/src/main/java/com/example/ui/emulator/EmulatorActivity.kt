package com.example.ui.emulator

import android.content.Intent
import android.content.pm.ActivityInfo
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.view.GestureDetector
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.example.MXDosBoxApplication
import com.example.R
import com.example.data.db.DosProfileEntity
import com.example.databinding.ActivityEmulatorBinding
import com.example.nativebridge.EngineState
import com.example.nativebridge.NativeBridge
import com.example.ui.common.SystemBarInsetsHelper
import com.example.ui.config.ConfigEditorActivity
import com.example.ui.diagnostics.DiagnosticsActivity
import com.example.ui.drives.DriveManagerActivity
import kotlinx.coroutines.launch
import kotlin.math.hypot

/**
 * Hosts the real SDL2/DOSBox-X surface and input controls (virtual keyboard, physical USB/BT keyboard,
 * touch-to-mouse absolute/relative trackpad, Android pointer devices, gamepad button mapping, audio focus).
 *
 * When native libraries (libSDL2.so, libdosbox-x.so, libmxdosbox_jni.so) are not compiled into the APK,
 * displays an honest diagnostic panel with the exact UnsatisfiedLinkError and prepared dosbox-x.conf.
 * NEVER displays a fake DOS shell or simulates emulator execution.
 */
class EmulatorActivity : AppCompatActivity(), VirtualKeyboardView.OnDosKeyListener,
    VirtualJoystickOverlayView.Listener {

    private lateinit var binding: ActivityEmulatorBinding
    private val app by lazy { application as MXDosBoxApplication }
    private val repo by lazy { app.container.repository }
    private val prefs by lazy { app.container.preferences }

    private var profile: DosProfileEntity? = null
    private var profileId: Long = -1L
    private var sessionStartMs: Long = 0L
    private var sessionStarted = false
    private var isFullscreen = false
    private var mouseMode = "absolute"
    private var mouseCaptured = false
    private var currentlySetButton = VirtualMouseButton.LEFT
    private var lastTouchX = 0f
    private var lastTouchY = 0f
    private var touchDownX = 0f
    private var touchDownY = 0f
    private var movedPastSlop = false
    private var keyboardVisible = true
    private var gamepadOverlayVisible = true
    private var overlayEditMode = false
    private var overlayLayout = OverlayLayoutConfig.presetLayout(OverlayPreset.ARCADE_PLATFORMER)

    private lateinit var audioManager: AudioManager
    private var focusRequest: AudioFocusRequest? = null
    private val audioFocusListener = AudioManager.OnAudioFocusChangeListener { change ->
        if (prefs.pauseOnAudioFocusLoss && NativeBridge.isNativeAvailable) {
            when (change) {
                AudioManager.AUDIOFOCUS_LOSS, AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> NativeBridge.pauseSession()
                AudioManager.AUDIOFOCUS_GAIN -> NativeBridge.resumeSession()
            }
        }
    }

    private val gestureDetector by lazy {
        GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onSingleTapUp(e: MotionEvent): Boolean {
                sendMouseClick(currentlySetButton.bridgeButtonId, true)
                sendMouseClick(currentlySetButton.bridgeButtonId, false)
                return true
            }
            override fun onDoubleTap(e: MotionEvent): Boolean {
                if (prefs.doubleTapAsClick) {
                    sendMouseClick(currentlySetButton.bridgeButtonId, true)
                    sendMouseClick(currentlySetButton.bridgeButtonId, false)
                }
                return true
            }
            override fun onLongPress(e: MotionEvent) {
                sendMouseClick(2, true)
                sendMouseClick(2, false)
            }
        })
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityEmulatorBinding.inflate(layoutInflater)
        setContentView(binding.root)
        SystemBarInsetsHelper.applyBlackSystemBarInsets(
            activity = this,
            rootView = binding.root,
            includeImeBottom = true,
            paintRootBlack = true
        )

        audioManager = getSystemService(AudioManager::class.java)
        profileId = intent.getLongExtra(EXTRA_PROFILE_ID, -1L)
        applyOrientationPreference()

        mouseMode = prefs.mouseMode
        currentlySetButton = VirtualMouseButton.fromPref(prefs.defaultMouseButton)
        keyboardVisible = prefs.keyboardAutoShow
        gamepadOverlayVisible = prefs.gamepadOverlayEnabled
        binding.virtualKeyboardView.keyListener = this
        binding.virtualKeyboardView.onMouseClickListener = { button, isDown ->
            sendMouseClick(button, isDown)
        }
        binding.virtualKeyboardView.onCustomizeLayoutRequested = {
            openControlsCustomizerMenu()
        }
        binding.virtualKeyboardView.stickyModifiers = prefs.modifierBehavior == "sticky"
        binding.virtualKeyboardView.repeatEnabled = prefs.keyboardRepeatEnabled
        binding.virtualKeyboardView.hapticEnabled = prefs.hapticFeedbackEnabled
        binding.virtualKeyboardView.hapticStrength = prefs.hapticFeedbackStrength
        binding.virtualKeyboardView.layoutStyle = prefs.keyboardStyle
        binding.virtualKeyboardView.setOpacityPercent(prefs.keyboardOpacity)
        applyKeyboardHeight(prefs.keyboardHeightPercent)

        binding.virtualJoystickOverlay.listener = this
        binding.virtualJoystickOverlay.hapticEnabled = prefs.hapticFeedbackEnabled
        binding.virtualJoystickOverlay.hapticStrength = prefs.hapticFeedbackStrength
        applyOverlayState()

        binding.emuToolbar.visibility = if (prefs.showToolbarInEmulator) View.VISIBLE else View.GONE
        binding.btnExitFullscreen.visibility = if (prefs.showToolbarInEmulator) View.GONE else View.VISIBLE

        wireToolbarButtons()
        wireMouseSurface()
        observeNativeState()
        loadProfileAndStart()

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    overlayEditMode -> setOverlayEditMode(false)
                    isFullscreen -> setImmersiveFullscreen(false)
                    else -> finish()
                }
            }
        })
    }

    private fun applyOrientationPreference() {
        requestedOrientation = when (prefs.orientationMode) {
            "landscape" -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            "portrait" -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
            else -> ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
    }

    private fun applyKeyboardHeight(percent: Int) {
        val dm = resources.displayMetrics
        val h = (dm.heightPixels * percent.coerceIn(22, 55)) / 100
        binding.virtualKeyboardView.layoutParams = binding.virtualKeyboardView.layoutParams.apply {
            height = h.coerceAtLeast(180)
        }
    }

    private fun wireToolbarButtons() {
        binding.btnEmuBack.setOnClickListener { finish() }
        binding.btnEmuGamepad.setOnClickListener {
            gamepadOverlayVisible = !gamepadOverlayVisible
            prefs.gamepadOverlayEnabled = gamepadOverlayVisible
            if (!gamepadOverlayVisible && overlayEditMode) {
                setOverlayEditMode(false)
            } else {
                applyOverlayState()
            }
            Toast.makeText(
                this,
                if (gamepadOverlayVisible) R.string.msg_overlay_shown else R.string.msg_overlay_hidden,
                Toast.LENGTH_SHORT
            ).show()
        }
        binding.btnEmuGamepad.setOnLongClickListener {
            openControlsCustomizerMenu()
            true
        }
        binding.btnEmuCustomize.setOnClickListener {
            openControlsCustomizerMenu()
        }
        binding.btnLayoutAddButton.setOnClickListener { addCustomOverlayButton() }
        binding.btnLayoutPreset.setOnClickListener {
            OverlayEditorDialogs.showPresetPicker(this, overlayLayout.preset) { newLayout ->
                updateAndPersistLayout(newLayout.copy(opacityPercent = overlayLayout.opacityPercent))
            }
        }
        binding.btnLayoutDone.setOnClickListener {
            setOverlayEditMode(false)
            persistOverlayLayout()
            Toast.makeText(this, R.string.msg_layout_saved, Toast.LENGTH_SHORT).show()
        }

        binding.btnEmuKeyboard.setOnClickListener {
            keyboardVisible = !keyboardVisible
            binding.virtualKeyboardView.visibility = if (keyboardVisible) View.VISIBLE else View.GONE
            val p = profile
            if (p != null) {
                lifecycleScope.launch { repo.updateProfile(p.copy(keyboardVisible = keyboardVisible)) }
            }
        }
        binding.btnEmuMouse.setOnClickListener {
            val showingBar = binding.mouseButtonsBar.visibility == View.VISIBLE
            if (showingBar) {
                mouseMode = VirtualMouseMode.fromPref(mouseMode).next().prefValue
                prefs.mouseMode = mouseMode
            } else {
                binding.mouseButtonsBar.visibility = View.VISIBLE
            }
            updateMouseBarLabels()
        }
        binding.btnEmuMouse.setOnLongClickListener {
            VirtualMouseDialog.show(
                activity = this,
                initial = VirtualMouseSettingsState(
                    mode = VirtualMouseMode.fromPref(mouseMode),
                    defaultButtonOnStart = VirtualMouseButton.fromPref(prefs.defaultMouseButton),
                    currentlySetButton = currentlySetButton,
                    sensitivityXPercent = prefs.mouseSensitivityX,
                    sensitivityYPercent = prefs.mouseSensitivityY,
                    showCursor = prefs.showVirtualMouseCursor
                )
            ) { updated ->
                mouseMode = updated.mode.prefValue
                currentlySetButton = updated.currentlySetButton
                prefs.mouseMode = updated.mode.prefValue
                prefs.defaultMouseButton = updated.defaultButtonOnStart.prefValue
                prefs.mouseSensitivityX = updated.sensitivityXPercent
                prefs.mouseSensitivityY = updated.sensitivityYPercent
                prefs.mouseSensitivity = ((updated.sensitivityXPercent + updated.sensitivityYPercent) / 2).coerceIn(20, 250)
                prefs.showVirtualMouseCursor = updated.showCursor
                updateMouseBarLabels()
            }
            true
        }
        binding.btnMouseLeft.setOnClickListener {
            currentlySetButton = VirtualMouseButton.LEFT
            updateMouseBarLabels()
            sendMouseClick(1, true); sendMouseClick(1, false)
        }
        binding.btnMouseMiddle.setOnClickListener {
            currentlySetButton = VirtualMouseButton.MIDDLE
            updateMouseBarLabels()
            sendMouseClick(3, true); sendMouseClick(3, false)
        }
        binding.btnMouseRight.setOnClickListener {
            currentlySetButton = VirtualMouseButton.RIGHT
            updateMouseBarLabels()
            sendMouseClick(2, true); sendMouseClick(2, false)
        }
        binding.btnMouseCapture.setOnClickListener {
            mouseCaptured = !mouseCaptured
            binding.btnMouseCapture.setText(
                if (mouseCaptured) R.string.mouse_capture_on else R.string.mouse_capture_off
            )
        }
        updateMouseBarLabels()
        binding.btnEmuDrives.setOnClickListener {
            startActivity(
                Intent(this, DriveManagerActivity::class.java)
                    .putExtra(DriveManagerActivity.EXTRA_PROFILE_ID, profileId)
            )
        }
        binding.btnEmuScreenshot.setOnClickListener {
            Toast.makeText(this, R.string.msg_screenshot_unavailable, Toast.LENGTH_LONG).show()
        }
        binding.btnEmuFullscreen.setOnClickListener { setImmersiveFullscreen(!isFullscreen) }
        binding.btnExitFullscreen.setOnClickListener { setImmersiveFullscreen(false) }

        binding.btnEmuOpenDiagnostics.setOnClickListener {
            startActivity(Intent(this, DiagnosticsActivity::class.java))
        }
        binding.btnEmuOpenConfig.setOnClickListener {
            startActivity(
                Intent(this, ConfigEditorActivity::class.java)
                    .putExtra(ConfigEditorActivity.EXTRA_PROFILE_ID, profileId)
            )
        }
    }

    private fun wireMouseSurface() {
        binding.sdlSurfaceContainer.setOnTouchListener { _, event ->
            if (prefs.twoFingerRightClick && event.actionMasked == MotionEvent.ACTION_POINTER_DOWN && event.pointerCount == 2) {
                sendMouseClick(2, true)
                sendMouseClick(2, false)
                return@setOnTouchListener true
            }
            gestureDetector.onTouchEvent(event)
            val sensX = prefs.mouseSensitivityX.coerceIn(20, 300) / 100f
            val sensY = prefs.mouseSensitivityY.coerceIn(20, 300) / 100f
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    lastTouchX = event.x
                    lastTouchY = event.y
                    touchDownX = event.x
                    touchDownY = event.y
                    movedPastSlop = false
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!movedPastSlop && hypot(event.x - touchDownX, event.y - touchDownY) > 12f) {
                        movedPastSlop = true
                    }
                    if (mouseMode == "relative" || (mouseMode == "hybrid" && movedPastSlop)) {
                        val dx = (event.x - lastTouchX) * sensX
                        val dy = (event.y - lastTouchY) * sensY
                        lastTouchX = event.x
                        lastTouchY = event.y
                        NativeBridge.sendMouseMotion(dx, dy, true)
                        updateInputEcho("Mouse ${if (mouseMode == "hybrid") "HYB" else "REL"} Δ(${dx.toInt()}, ${dy.toInt()})")
                    } else {
                        NativeBridge.sendMouseMotion(event.x, event.y, false)
                        updateInputEcho("Mouse ABS (${event.x.toInt()}, ${event.y.toInt()})")
                    }
                }
            }
            true
        }

        // Physical USB/Bluetooth pointer support
        binding.sdlSurfaceContainer.setOnGenericMotionListener { _, event ->
            if (event.source and InputDevice.SOURCE_MOUSE != 0) {
                when (event.action) {
                    MotionEvent.ACTION_HOVER_MOVE, MotionEvent.ACTION_MOVE -> {
                        NativeBridge.sendMouseMotion(event.x, event.y, false)
                        updateInputEcho("Pointer (${event.x.toInt()}, ${event.y.toInt()})")
                        return@setOnGenericMotionListener true
                    }
                }
            }
            false
        }
    }

    private fun loadProfileAndStart() {
        lifecycleScope.launch {
            val loaded = repo.getProfile(profileId) ?: return@launch
            profile = loaded
            binding.tvEmuTitle.text = loaded.name
            mouseMode = loaded.mouseMode.ifBlank { prefs.mouseMode }
            keyboardVisible = loaded.keyboardVisible
            binding.virtualKeyboardView.visibility = if (keyboardVisible) View.VISIBLE else View.GONE
            binding.virtualKeyboardView.layoutStyle = loaded.keyboardStyle
            binding.virtualKeyboardView.setOpacityPercent(loaded.keyboardOpacity)
            applyKeyboardHeight(loaded.keyboardHeightPercent)

            overlayLayout = OverlayLayoutConfig.fromJson(loaded.controllerMapJson).let { cfg ->
                if (loaded.controllerMapJson.isBlank() || loaded.controllerMapJson == "{}") {
                    cfg.copy(opacityPercent = prefs.gamepadOverlayOpacity)
                } else cfg
            }
            applyOverlayState()

            val rawConf = repo.loadRawConfig(loaded)
            val confFile = repo.configFileFor(loaded.configFileName.ifBlank { "profile_${loaded.id}.conf" })
            binding.tvEmuConfPreview.text = rawConf.take(2200)

            val caps = NativeBridge.getCapabilities()
            if (!caps.coreLoaded || !caps.sdlHostReady) {
                showUnavailableOverlay(caps)
            } else {
                val workingDir = app.container.storageManager.dosStorageDir.absolutePath
                val sdlIntent = Intent(this@EmulatorActivity, DosBoxSdlActivity::class.java)
                    .putExtra(DosBoxSdlActivity.EXTRA_PROFILE_ID, loaded.id)
                    .putExtra(DosBoxSdlActivity.EXTRA_PROFILE_NAME, loaded.name)
                    .putExtra(DosBoxSdlActivity.EXTRA_CONFIG_PATH, confFile.absolutePath)
                    .putExtra(DosBoxSdlActivity.EXTRA_WORKING_DIR, workingDir)
                    .putExtra(DosBoxSdlActivity.EXTRA_CONTROLLER_MAP_JSON, loaded.controllerMapJson)
                    .putExtra(DosBoxSdlActivity.EXTRA_KEYBOARD_VISIBLE, loaded.keyboardVisible)
                    .putExtra(DosBoxSdlActivity.EXTRA_KEYBOARD_STYLE, loaded.keyboardStyle)
                    .putExtra(DosBoxSdlActivity.EXTRA_KEYBOARD_OPACITY, loaded.keyboardOpacity)
                    .putExtra(DosBoxSdlActivity.EXTRA_KEYBOARD_HEIGHT_PERCENT, loaded.keyboardHeightPercent)
                    .putExtra(DosBoxSdlActivity.EXTRA_MOUSE_MODE, loaded.mouseMode.ifBlank { prefs.mouseMode })
                    .putExtra(DosBoxSdlActivity.EXTRA_MOUSE_DEFAULT_BUTTON, prefs.defaultMouseButton)
                    .putExtra(DosBoxSdlActivity.EXTRA_MOUSE_SENS_X, prefs.mouseSensitivityX)
                    .putExtra(DosBoxSdlActivity.EXTRA_MOUSE_SENS_Y, prefs.mouseSensitivityY)
                startActivity(sdlIntent)
                finish()
            }
        }
    }

    private fun showUnavailableOverlay(caps: com.example.nativebridge.NativeCapabilities) {
        binding.nativeMissingOverlay.visibility = View.VISIBLE
        binding.sdlSurfaceView.visibility = View.GONE
        if (caps.coreLoaded && !caps.sdlHostReady) {
            binding.tvEmuOverlayTitle.text = "SDL2 Host Bridge Not Ready"
            binding.tvEmuOverlayBody.text =
                "The compiled native libraries are packaged and loaded, but the SDL2 Android host activity is not available in this build."
        } else {
            binding.tvEmuOverlayTitle.setText(R.string.native_missing_title)
            binding.tvEmuOverlayBody.setText(R.string.native_missing_body)
        }
        val errSb = StringBuilder()
        errSb.appendLine("ABI: ${caps.primaryAbi} | Upstream: ${caps.upstreamRevision}")
        caps.libraryStatuses.forEach { st ->
            val line = if (st.loaded) "OK" else "MISSING — ${st.errorMessage}"
            errSb.appendLine("lib${st.libraryName}.so: $line")
        }
        binding.tvEmuLibErrors.text = errSb.toString().trim()
        updateInputEcho("Input test ready — events are NOT sent to DOS until native host is ready.")
    }

    private fun observeNativeState() {
        lifecycleScope.launch {
            NativeBridge.engineState.collect { state ->
                binding.tvEmuStatus.text = state.label
                val colorRes = when (state) {
                    EngineState.RUNNING -> R.color.dos_green
                    EngineState.PAUSED, EngineState.STARTING -> R.color.dos_amber
                    EngineState.STOPPED, EngineState.STOPPING -> R.color.dos_text_secondary_dark
                    EngineState.ERROR_NATIVE_MISSING, EngineState.ERROR_RUNTIME -> R.color.dos_red
                }
                binding.tvEmuStatus.setTextColor(ContextCompat.getColor(this@EmulatorActivity, colorRes))
            }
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
        val sent = NativeBridge.sendKeyEvent(androidKeyCode, unicodeChar, isDown, shift, ctrl, alt)
        if (isDown) {
            val mods = buildString {
                if (ctrl) append("CTRL+")
                if (alt) append("ALT+")
                if (shift) append("SHIFT+")
            }
            val dest = if (sent) "sent to SDL2" else "queued locally (no native core)"
            updateInputEcho("Key: $mods$label ($dest)")
        }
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
        onDosKeyEvent(label, androidKeyCode, unicodeChar, isDown, shift, ctrl, alt)
    }

    override fun onOverlayMouseButton(button: Int, isDown: Boolean) {
        sendMouseClick(button, isDown)
    }

    override fun onLayoutChanged(layout: OverlayLayoutConfig) {
        updateAndPersistLayout(layout)
    }

    override fun onEditElementTapped(isJoystick: Boolean, buttonId: String?) {
        if (isJoystick) {
            OverlayEditorDialogs.showJoystickEditor(this, overlayLayout.joystick) { updatedJoy ->
                updateAndPersistLayout(
                    overlayLayout.copy(preset = OverlayPreset.CUSTOM, joystick = updatedJoy)
                )
            }
        } else if (buttonId != null) {
            val existing = overlayLayout.buttons.firstOrNull { it.id == buttonId } ?: return
            OverlayEditorDialogs.showButtonEditor(
                activity = this,
                existing = existing,
                onSave = { edited ->
                    val updatedList = overlayLayout.buttons.map { if (it.id == edited.id) edited else it }
                    updateAndPersistLayout(
                        overlayLayout.copy(preset = OverlayPreset.CUSTOM, buttons = updatedList)
                    )
                },
                onDelete = {
                    val remaining = overlayLayout.buttons.filterNot { it.id == existing.id }
                    updateAndPersistLayout(
                        overlayLayout.copy(preset = OverlayPreset.CUSTOM, buttons = remaining)
                    )
                }
            )
        }
    }

    private fun openControlsCustomizerMenu() {
        OverlayEditorDialogs.showControlsMenuDialog(
            activity = this,
            overlayVisible = gamepadOverlayVisible,
            editMode = overlayEditMode,
            hapticEnabled = prefs.hapticFeedbackEnabled,
            currentLayout = overlayLayout,
            onToggleOverlay = {
                gamepadOverlayVisible = !gamepadOverlayVisible
                prefs.gamepadOverlayEnabled = gamepadOverlayVisible
                if (!gamepadOverlayVisible) setOverlayEditMode(false) else applyOverlayState()
            },
            onToggleEditMode = {
                if (!gamepadOverlayVisible) {
                    gamepadOverlayVisible = true
                    prefs.gamepadOverlayEnabled = true
                }
                setOverlayEditMode(!overlayEditMode)
            },
            onOpenPresetPicker = {
                OverlayEditorDialogs.showPresetPicker(this, overlayLayout.preset) { presetCfg ->
                    updateAndPersistLayout(presetCfg.copy(opacityPercent = overlayLayout.opacityPercent))
                }
            },
            onOpenJoystickEditor = {
                OverlayEditorDialogs.showJoystickEditor(this, overlayLayout.joystick) { updatedJoy ->
                    updateAndPersistLayout(
                        overlayLayout.copy(preset = OverlayPreset.CUSTOM, joystick = updatedJoy)
                    )
                }
            },
            onAddButton = { addCustomOverlayButton() },
            onToggleHaptics = {
                val next = !prefs.hapticFeedbackEnabled
                prefs.hapticFeedbackEnabled = next
                binding.virtualJoystickOverlay.hapticEnabled = next
                binding.virtualKeyboardView.hapticEnabled = next
                Toast.makeText(
                    this,
                    if (next) "Haptic feedback enabled" else "Haptic feedback disabled",
                    Toast.LENGTH_SHORT
                ).show()
            },
            onEditOpacity = {
                OverlayEditorDialogs.showOpacityDialog(this, overlayLayout.opacityPercent) { pct ->
                    prefs.gamepadOverlayOpacity = pct
                    updateAndPersistLayout(overlayLayout.copy(opacityPercent = pct))
                }
            }
        )
    }

    private fun addCustomOverlayButton() {
        OverlayEditorDialogs.showButtonEditor(this, existing = null, onSave = { newBtn ->
            if (!gamepadOverlayVisible) {
                gamepadOverlayVisible = true
                prefs.gamepadOverlayEnabled = true
            }
            updateAndPersistLayout(
                overlayLayout.copy(
                    preset = OverlayPreset.CUSTOM,
                    buttons = overlayLayout.buttons + newBtn
                )
            )
        })
    }

    private fun setOverlayEditMode(enabled: Boolean) {
        overlayEditMode = enabled
        binding.virtualJoystickOverlay.editMode = enabled
        binding.editLayoutBar.visibility = if (enabled) View.VISIBLE else View.GONE
        applyOverlayState()
    }

    private fun applyOverlayState() {
        binding.virtualJoystickOverlay.visibility = if (gamepadOverlayVisible) View.VISIBLE else View.GONE
        binding.virtualJoystickOverlay.layoutConfig = overlayLayout
        binding.virtualKeyboardView.customKeys = overlayLayout.buttons
        val tintRes = if (gamepadOverlayVisible) R.color.dos_amber else R.color.dos_text_primary_dark
        binding.btnEmuGamepad.setColorFilter(ContextCompat.getColor(this, tintRes))
    }

    private fun updateAndPersistLayout(newLayout: OverlayLayoutConfig) {
        overlayLayout = newLayout
        applyOverlayState()
        persistOverlayLayout()
    }

    private fun persistOverlayLayout() {
        val current = profile ?: return
        val json = overlayLayout.toJson()
        val updated = current.copy(controllerMapJson = json)
        profile = updated
        lifecycleScope.launch {
            repo.updateProfile(updated)
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val source = event.source
        val isExternalOrGamepad = (source and InputDevice.SOURCE_KEYBOARD != 0) ||
            (source and InputDevice.SOURCE_GAMEPAD != 0) ||
            (source and InputDevice.SOURCE_DPAD != 0)
        if (isExternalOrGamepad && event.keyCode != KeyEvent.KEYCODE_BACK && event.keyCode != KeyEvent.KEYCODE_VOLUME_UP && event.keyCode != KeyEvent.KEYCODE_VOLUME_DOWN) {
            val isDown = event.action == KeyEvent.ACTION_DOWN
            val sent = NativeBridge.sendKeyEvent(
                event.keyCode, event.unicodeChar, isDown,
                event.isShiftPressed, event.isCtrlPressed, event.isAltPressed
            )
            if (isDown) {
                updateInputEcho("HW Key ${KeyEvent.keyCodeToString(event.keyCode)} (${if (sent) "SDL2" else "no native core"})")
            }
            if (sent) return true
        }
        return super.dispatchKeyEvent(event)
    }

    private fun sendMouseClick(button: Int, isDown: Boolean) {
        val sent = NativeBridge.sendMouseButton(button, isDown)
        if (isDown) {
            val name = when (button) {
                2 -> "RIGHT"
                3 -> "MIDDLE"
                else -> "LEFT"
            }
            updateInputEcho("Mouse $name click (${if (sent) "SDL2" else "no native core"})")
        }
    }

    private fun updateMouseBarLabels() {
        val mode = VirtualMouseMode.fromPref(mouseMode)
        binding.tvMouseModeLabel.text = "${mode.shortLabel} • Cur:${currentlySetButton.shortLabel}"
        val amber = ContextCompat.getColor(this, R.color.dos_amber)
        val primary = ContextCompat.getColor(this, R.color.dos_text_primary_dark)
        binding.btnMouseLeft.setTextColor(if (currentlySetButton == VirtualMouseButton.LEFT) amber else primary)
        binding.btnMouseMiddle.setTextColor(if (currentlySetButton == VirtualMouseButton.MIDDLE) amber else primary)
        binding.btnMouseRight.setTextColor(if (currentlySetButton == VirtualMouseButton.RIGHT) amber else primary)
    }

    private fun updateInputEcho(msg: String) {
        binding.tvEmuInputEcho.text = msg
    }

    private fun setImmersiveFullscreen(enable: Boolean) {
        isFullscreen = enable
        binding.emuToolbar.visibility = if (enable) View.GONE else View.VISIBLE
        binding.btnExitFullscreen.visibility = if (enable) View.VISIBLE else View.GONE
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.insetsController?.let { ctrl ->
                if (enable) {
                    ctrl.hide(WindowInsets.Type.statusBars() or WindowInsets.Type.navigationBars())
                    ctrl.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                } else {
                    ctrl.show(WindowInsets.Type.statusBars() or WindowInsets.Type.navigationBars())
                }
            }
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = if (enable) {
                View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
            } else {
                View.SYSTEM_UI_FLAG_VISIBLE
            }
        }
    }

    private fun requestAudioFocus() {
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
            audioManager.requestAudioFocus(req)
        } else {
            @Suppress("DEPRECATION")
            audioManager.requestAudioFocus(audioFocusListener, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN)
        }
    }

    private fun abandonAudioFocus() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            focusRequest?.let { audioManager.abandonAudioFocusRequest(it) }
        } else {
            @Suppress("DEPRECATION")
            audioManager.abandonAudioFocus(audioFocusListener)
        }
    }

    override fun onPause() {
        super.onPause()
        if (sessionStarted && NativeBridge.isNativeAvailable) {
            NativeBridge.pauseSession()
        }
    }

    override fun onResume() {
        super.onResume()
        if (sessionStarted && NativeBridge.isNativeAvailable && NativeBridge.engineState.value == EngineState.PAUSED) {
            NativeBridge.resumeSession()
        }
    }

    override fun onDestroy() {
        abandonAudioFocus()
        if (sessionStarted && NativeBridge.isNativeAvailable) {
            sessionStarted = false
            NativeBridge.stopSession()
            val elapsed = if (sessionStartMs > 0L) System.currentTimeMillis() - sessionStartMs else 0L
            val pid = profileId
            if (pid > 0L) {
                app.container.repository.let { r ->
                    kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
                        r.recordRun(pid, elapsed)
                    }
                }
            }
        }
        super.onDestroy()
    }

    companion object {
        const val EXTRA_PROFILE_ID = "extra_profile_id"
    }
}
