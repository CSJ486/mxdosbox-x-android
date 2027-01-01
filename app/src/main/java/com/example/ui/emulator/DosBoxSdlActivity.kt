package com.example.ui.emulator

import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.Color
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.RelativeLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import com.example.MXDosBoxApplication
import com.example.R
import com.example.nativebridge.NativeBridge
import com.example.ui.common.SystemBarInsetsHelper
import com.example.ui.drives.DriveManagerActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.libsdl.app.SDLActivity

/**
 * Hosts upstream DOSBox-X (`dosbox_x_android_main`) inside SDL2's `SDLSurface`.
 *
 * Uses solid black safe-area inset bars around Android status bar, cutouts, and 3-button /
 * gesture navigation bars, lays out the top toolbar above `SDLSurface` so DOSBox-X menus are
 * unobstructed, and provides a 1-finger Virtual Mouse (Absolute, Relative, Hybrid Mouse) with
 * Default Button on Start, Currently Set Button (Left / Middle / Right), and X/Y Sensitivity.
 */
class DosBoxSdlActivity : SDLActivity(),
    VirtualKeyboardView.OnDosKeyListener,
    VirtualJoystickOverlayView.Listener,
    VirtualMouseOverlayView.Listener {

    private val app by lazy { application as MXDosBoxApplication }
    private val prefs by lazy { app.container.preferences }

    private var profileId: Long = -1L
    private var profileName: String = "DOSBox-X"
    private var configPath: String = ""
    private var workingDir: String = ""
    private var sessionStartMs: Long = 0L

    private var safeRoot: FrameLayout? = null
    private var overlayToolbar: LinearLayout? = null
    private var exitFullscreenBtn: ImageButton? = null
    private var virtualMouseOverlay: VirtualMouseOverlayView? = null
    private var joystickOverlay: VirtualJoystickOverlayView? = null
    private var mouseQuickBar: LinearLayout? = null
    private var virtualKeyboard: VirtualKeyboardView? = null

    private var btnMouseToggle: ImageButton? = null
    private var btnMouseMode: Button? = null
    private var btnStartBadge: Button? = null
    private var btnMouseLeft: Button? = null
    private var btnMouseMiddle: Button? = null
    private var btnMouseRight: Button? = null
    private var btnMouseHold: Button? = null

    private var keyboardVisible = false
    private var gamepadVisible = false
    private var toolbarVisible = true
    private var mouseBarVisible = true
    private var holdLocked = false
    private var showMouseCursor = true
    private var currentMouseMode = VirtualMouseMode.ABSOLUTE
    private var defaultMouseButtonOnStart = VirtualMouseButton.LEFT
    private var currentlySetMouseButton = VirtualMouseButton.LEFT
    private var mouseSensX = 100
    private var mouseSensY = 100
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
        return if (cfg.isNotBlank()) arrayOf("-conf", cfg, "-noconsole") else arrayOf("-noconsole")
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
        mouseBarVisible = prefs.virtualMouseBarVisible
        showMouseCursor = prefs.showVirtualMouseCursor

        currentMouseMode = VirtualMouseMode.fromPref(
            intent?.getStringExtra(EXTRA_MOUSE_MODE).orEmpty().ifBlank { prefs.mouseMode }
        )
        defaultMouseButtonOnStart = VirtualMouseButton.fromPref(
            intent?.getStringExtra(EXTRA_MOUSE_DEFAULT_BUTTON).orEmpty().ifBlank { prefs.defaultMouseButton }
        )
        currentlySetMouseButton = defaultMouseButtonOnStart
        mouseSensX = (intent?.getIntExtra(EXTRA_MOUSE_SENS_X, prefs.mouseSensitivityX)
            ?: prefs.mouseSensitivityX).coerceIn(20, 300)
        mouseSensY = (intent?.getIntExtra(EXTRA_MOUSE_SENS_Y, prefs.mouseSensitivityY)
            ?: prefs.mouseSensitivityY).coerceIn(20, 300)

        buildSafeAreaHostAndOverlays(mLayout)
    }

    override fun setOrientationBis(w: Int, h: Int, resizable: Boolean, hint: String) {
        when (prefs.orientationMode) {
            "landscape", "portrait" -> applyOrientationPreference()
            else -> super.setOrientationBis(w, h, resizable, hint)
        }
    }

    private fun applyOrientationPreference() {
        requestedOrientation = when (prefs.orientationMode) {
            "landscape" -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            "portrait" -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
            else -> ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
    }

    override fun onSystemUiVisibilityChange(visibility: Int) {
        super.onSystemUiVisibilityChange(visibility)
        reapplySafeAreaBars()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) reapplySafeAreaBars()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        reapplySafeAreaBars()
    }

    private fun reapplySafeAreaBars() {
        val root = safeRoot ?: return
        SystemBarInsetsHelper.applyBlackSystemBarInsets(
            activity = this,
            rootView = root,
            includeImeBottom = false,
            paintRootBlack = true
        )
        ViewCompat.requestApplyInsets(root)
    }

    private fun dp(value: Int): Int = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP,
        value.toFloat(),
        resources.displayMetrics
    ).toInt()

    private fun buildSafeAreaHostAndOverlays(sdlLayout: ViewGroup) {
        (sdlLayout.parent as? ViewGroup)?.removeView(sdlLayout)

        val rootFrame = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
        }
        safeRoot = rootFrame
        setContentView(rootFrame)
        SystemBarInsetsHelper.applyBlackSystemBarInsets(
            activity = this,
            rootView = rootFrame,
            includeImeBottom = false,
            paintRootBlack = true
        )

        val outerColumn = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.BLACK)
        }
        rootFrame.addView(
            outerColumn,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )

        // Toolbar sits above sdlStage so DOSBox-X's top menu bar is never covered
        val bar = buildToolbar()
        overlayToolbar = bar
        outerColumn.addView(
            bar,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(52))
        )

        val sdlStage = RelativeLayout(this).apply {
            setBackgroundColor(Color.BLACK)
        }
        outerColumn.addView(
            sdlStage,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f)
        )

        // 1. Real SDL2 DOSBox-X surface
        sdlStage.addView(
            sdlLayout,
            RelativeLayout.LayoutParams(
                RelativeLayout.LayoutParams.MATCH_PARENT,
                RelativeLayout.LayoutParams.MATCH_PARENT
            )
        )

        // 2. One-finger Virtual Mouse layer (Absolute / Relative / Hybrid + X/Y sensitivity)
        val mouseOverlay = VirtualMouseOverlayView(this).apply {
            listener = this@DosBoxSdlActivity
            mouseMode = currentMouseMode
            currentButton = currentlySetMouseButton
            sensitivityXPercent = mouseSensX
            sensitivityYPercent = mouseSensY
            showCursorIndicator = showMouseCursor
            doubleTapDragEnabled = prefs.doubleTapAsClick
            twoFingerRightClickEnabled = prefs.twoFingerRightClick
            hapticEnabled = prefs.hapticFeedbackEnabled
            hapticStrength = prefs.hapticFeedbackStrength
        }
        virtualMouseOverlay = mouseOverlay
        sdlStage.addView(
            mouseOverlay,
            RelativeLayout.LayoutParams(
                RelativeLayout.LayoutParams.MATCH_PARENT,
                RelativeLayout.LayoutParams.MATCH_PARENT
            )
        )

        // 3. Gamepad overlay above Virtual Mouse (empty space passes through to Virtual Mouse)
        val joy = VirtualJoystickOverlayView(this).apply {
            listener = this@DosBoxSdlActivity
            hapticEnabled = prefs.hapticFeedbackEnabled
            hapticStrength = prefs.hapticFeedbackStrength
            layoutConfig = overlayLayout
            visibility = if (gamepadVisible) View.VISIBLE else View.GONE
        }
        joystickOverlay = joy
        sdlStage.addView(
            joy,
            RelativeLayout.LayoutParams(
                RelativeLayout.LayoutParams.MATCH_PARENT,
                RelativeLayout.LayoutParams.MATCH_PARENT
            )
        )

        // 4. Bottom dock: Virtual Mouse quick bar + Virtual Keyboard
        val bottomDock = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        val quickBar = buildMouseQuickBar()
        mouseQuickBar = quickBar
        bottomDock.addView(
            quickBar,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        )

        val vkbd = VirtualKeyboardView(this).apply {
            keyListener = this@DosBoxSdlActivity
            onMouseClickListener = { button, isDown -> onOverlayMouseButton(button, isDown) }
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
            setBackgroundColor(Color.argb(225, 18, 23, 27))
        }
        virtualKeyboard = vkbd
        val kbdHeightPct = (intent?.getIntExtra(EXTRA_KEYBOARD_HEIGHT_PERCENT, prefs.keyboardHeightPercent)
            ?: prefs.keyboardHeightPercent).coerceIn(22, 55)
        val kbdHeightPx = ((resources.displayMetrics.heightPixels * kbdHeightPct) / 100).coerceAtLeast(180)
        bottomDock.addView(vkbd, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, kbdHeightPx))

        val dockParams = RelativeLayout.LayoutParams(
            RelativeLayout.LayoutParams.MATCH_PARENT,
            RelativeLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            addRule(RelativeLayout.ALIGN_PARENT_BOTTOM)
        }
        sdlStage.addView(bottomDock, dockParams)

        // 5. Accessible button to bring back toolbar when hidden
        val showBtn = makeBarButton(R.drawable.ic_tune, R.string.action_toggle_fullscreen, R.color.dos_amber) {
            setToolbarVisible(true)
        }.apply {
            setBackgroundColor(Color.argb(175, 18, 23, 27))
            visibility = if (toolbarVisible) View.GONE else View.VISIBLE
        }
        exitFullscreenBtn = showBtn
        val showParams = RelativeLayout.LayoutParams(dp(48), dp(48)).apply {
            addRule(RelativeLayout.ALIGN_PARENT_TOP)
            addRule(RelativeLayout.ALIGN_PARENT_END)
            setMargins(0, dp(8), dp(8), 0)
        }
        sdlStage.addView(showBtn, showParams)

        syncMouseUi()
    }

    private fun buildToolbar(): LinearLayout {
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.rgb(22, 29, 36))
            setPadding(dp(4), dp(2), dp(6), dp(2))
            visibility = if (toolbarVisible) View.VISIBLE else View.GONE
        }

        bar.addView(makeBarButton(R.drawable.ic_arrow_back, R.string.cd_navigate_up, R.color.dos_text_primary_dark) {
            finish()
        })

        bar.addView(TextView(this).apply {
            text = profileName
            setTextColor(ContextCompat.getColor(this@DosBoxSdlActivity, R.color.dos_text_primary_dark))
            textSize = 14f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })

        val mouseBtn = makeBarButton(
            R.drawable.ic_mouse,
            R.string.action_toggle_mouse,
            if (mouseBarVisible) R.color.dos_amber else R.color.dos_text_primary_dark
        ) {
            mouseBarVisible = !mouseBarVisible
            prefs.virtualMouseBarVisible = mouseBarVisible
            mouseQuickBar?.visibility = if (mouseBarVisible) View.VISIBLE else View.GONE
            syncMouseUi()
        }.apply {
            setOnLongClickListener {
                openVirtualMouseDialog()
                true
            }
        }
        btnMouseToggle = mouseBtn
        bar.addView(mouseBtn)

        bar.addView(makeBarButton(
            R.drawable.ic_gamepad,
            R.string.action_toggle_gamepad,
            if (gamepadVisible) R.color.dos_amber else R.color.dos_text_primary_dark
        ) { view ->
            gamepadVisible = !gamepadVisible
            prefs.gamepadOverlayEnabled = gamepadVisible
            joystickOverlay?.visibility = if (gamepadVisible) View.VISIBLE else View.GONE
            (view as ImageButton).setColorFilter(
                ContextCompat.getColor(
                    this,
                    if (gamepadVisible) R.color.dos_amber else R.color.dos_text_primary_dark
                )
            )
        })

        bar.addView(makeBarButton(
            R.drawable.ic_keyboard,
            R.string.action_toggle_keyboard,
            if (keyboardVisible) R.color.dos_amber else R.color.dos_text_primary_dark
        ) { view ->
            keyboardVisible = !keyboardVisible
            virtualKeyboard?.visibility = if (keyboardVisible) View.VISIBLE else View.GONE
            (view as ImageButton).setColorFilter(
                ContextCompat.getColor(
                    this,
                    if (keyboardVisible) R.color.dos_amber else R.color.dos_text_primary_dark
                )
            )
        })

        bar.addView(makeBarButton(R.drawable.ic_folder, R.string.action_drives, R.color.dos_text_primary_dark) {
            startActivity(
                Intent(this, DriveManagerActivity::class.java)
                    .putExtra(DriveManagerActivity.EXTRA_PROFILE_ID, profileId)
            )
        })

        bar.addView(makeBarButton(R.drawable.ic_fullscreen, R.string.action_toggle_fullscreen, R.color.dos_text_primary_dark) {
            setToolbarVisible(false)
        })
        return bar
    }

    private fun buildMouseQuickBar(): LinearLayout {
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.argb(232, 20, 27, 34))
            visibility = if (mouseBarVisible) View.VISIBLE else View.GONE
        }

        val scroller = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(6), 0, dp(4), 0)
        }

        btnMouseMode = makeQuickChipButton("ABS", "Virtual Mouse Mode") {
            currentMouseMode = currentMouseMode.next()
            prefs.mouseMode = currentMouseMode.prefValue
            virtualMouseOverlay?.mouseMode = currentMouseMode
            syncMouseUi()
        }.apply {
            setOnLongClickListener { openVirtualMouseDialog(); true }
        }
        row.addView(btnMouseMode)

        btnStartBadge = makeQuickChipButton("Start:L", "Default Button On Start") {
            openVirtualMouseDialog()
        }
        row.addView(btnStartBadge)

        btnMouseLeft = makeQuickChipButton("L", "Set Current Button: Left") {
            selectCurrentMouseButton(VirtualMouseButton.LEFT)
        }
        btnMouseMiddle = makeQuickChipButton("M", "Set Current Button: Middle") {
            selectCurrentMouseButton(VirtualMouseButton.MIDDLE)
        }
        btnMouseRight = makeQuickChipButton("R", "Set Current Button: Right") {
            selectCurrentMouseButton(VirtualMouseButton.RIGHT)
        }
        row.addView(btnMouseLeft)
        row.addView(btnMouseMiddle)
        row.addView(btnMouseRight)

        btnMouseHold = makeQuickChipButton("HOLD", getString(R.string.action_mouse_hold)) {
            holdLocked = !holdLocked
            virtualMouseOverlay?.setHoldButtonLocked(currentlySetMouseButton, holdLocked)
            syncMouseUi()
        }
        row.addView(btnMouseHold)

        scroller.addView(row)
        bar.addView(scroller)

        val btnSettings = makeBarButton(R.drawable.ic_tune, R.string.action_mouse_settings, R.color.dos_cyan) {
            openVirtualMouseDialog()
        }
        bar.addView(btnSettings)
        return bar
    }

    private fun selectCurrentMouseButton(button: VirtualMouseButton) {
        if (holdLocked && currentlySetMouseButton != button) {
            holdLocked = false
            virtualMouseOverlay?.releaseLockedHoldButton()
        }
        currentlySetMouseButton = button
        virtualMouseOverlay?.currentButton = button
        syncMouseUi()
    }

    private fun openVirtualMouseDialog() {
        VirtualMouseDialog.show(
            activity = this,
            initial = VirtualMouseSettingsState(
                mode = currentMouseMode,
                defaultButtonOnStart = defaultMouseButtonOnStart,
                currentlySetButton = currentlySetMouseButton,
                sensitivityXPercent = mouseSensX,
                sensitivityYPercent = mouseSensY,
                showCursor = showMouseCursor
            )
        ) { updated ->
            if (holdLocked && currentlySetMouseButton != updated.currentlySetButton) {
                holdLocked = false
                virtualMouseOverlay?.releaseLockedHoldButton()
            }
            currentMouseMode = updated.mode
            defaultMouseButtonOnStart = updated.defaultButtonOnStart
            currentlySetMouseButton = updated.currentlySetButton
            mouseSensX = updated.sensitivityXPercent
            mouseSensY = updated.sensitivityYPercent
            showMouseCursor = updated.showCursor

            prefs.mouseMode = currentMouseMode.prefValue
            prefs.defaultMouseButton = defaultMouseButtonOnStart.prefValue
            prefs.mouseSensitivityX = mouseSensX
            prefs.mouseSensitivityY = mouseSensY
            prefs.mouseSensitivity = ((mouseSensX + mouseSensY) / 2).coerceIn(20, 250)
            prefs.showVirtualMouseCursor = showMouseCursor

            virtualMouseOverlay?.apply {
                mouseMode = currentMouseMode
                currentButton = currentlySetMouseButton
                sensitivityXPercent = mouseSensX
                sensitivityYPercent = mouseSensY
                showCursorIndicator = showMouseCursor
            }
            syncMouseUi()
        }
    }

    private fun syncMouseUi() {
        val amber = ContextCompat.getColor(this, R.color.dos_amber)
        val cyan = ContextCompat.getColor(this, R.color.dos_cyan)
        val primaryText = ContextCompat.getColor(this, R.color.dos_text_primary_dark)
        val mutedText = ContextCompat.getColor(this, R.color.dos_text_secondary_dark)

        btnMouseToggle?.setColorFilter(if (mouseBarVisible) amber else primaryText)
        btnMouseMode?.apply {
            text = currentMouseMode.shortLabel
            setTextColor(amber)
        }
        btnStartBadge?.apply {
            text = "Start:${defaultMouseButtonOnStart.shortLabel}"
            setTextColor(mutedText)
        }
        mapOf(
            VirtualMouseButton.LEFT to btnMouseLeft,
            VirtualMouseButton.MIDDLE to btnMouseMiddle,
            VirtualMouseButton.RIGHT to btnMouseRight
        ).forEach { (btnEnum, view) ->
            val selected = btnEnum == currentlySetMouseButton
            view?.setTextColor(if (selected) amber else primaryText)
            view?.setBackgroundColor(if (selected) Color.argb(90, 255, 179, 0) else Color.TRANSPARENT)
        }
        btnMouseHold?.apply {
            setTextColor(if (holdLocked) cyan else primaryText)
            setBackgroundColor(if (holdLocked) Color.argb(90, 56, 189, 248) else Color.TRANSPARENT)
        }
    }

    private fun makeQuickChipButton(label: String, desc: String, onClick: () -> Unit): Button {
        val outValue = TypedValue()
        theme.resolveAttribute(android.R.attr.selectableItemBackground, outValue, true)
        return Button(this).apply {
            text = label
            contentDescription = desc
            textSize = 12f
            isAllCaps = false
            minimumWidth = dp(48)
            minWidth = dp(48)
            minimumHeight = dp(48)
            minHeight = dp(48)
            setPadding(dp(10), 0, dp(10), 0)
            setBackgroundResource(outValue.resourceId)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                dp(48)
            )
            setOnClickListener { onClick() }
        }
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

    override fun onVirtualMouseMotion(
        activeButtonMask: Int,
        action: Int,
        xOrDx: Float,
        yOrDy: Float,
        relative: Boolean
    ) {
        SDLActivity.onNativeMouse(activeButtonMask, action, xOrDx, yOrDy, relative)
    }

    override fun onVirtualMouseButton(
        button: VirtualMouseButton,
        isDown: Boolean,
        activeButtonMask: Int,
        cursorX: Float,
        cursorY: Float
    ) {
        val action = if (isDown) MotionEvent.ACTION_DOWN else MotionEvent.ACTION_UP
        val isRelative = currentMouseMode == VirtualMouseMode.RELATIVE
        SDLActivity.onNativeMouse(activeButtonMask, action, cursorX, cursorY, isRelative)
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
        val vbtn = when (button) {
            2 -> VirtualMouseButton.RIGHT
            3 -> VirtualMouseButton.MIDDLE
            else -> VirtualMouseButton.LEFT
        }
        virtualMouseOverlay?.dispatchExternalButton(vbtn, isDown)
            ?: NativeBridge.sendMouseButton(button, isDown)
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
        if (holdLocked) {
            holdLocked = false
            virtualMouseOverlay?.releaseLockedHoldButton()
            syncMouseUi()
        }
        NativeBridge.setCorePaused(true)
        super.onPause()
    }

    override fun onResume() {
        super.onResume()
        reapplySafeAreaBars()
        NativeBridge.setCorePaused(false)
    }

    override fun onDestroy() {
        abandonAudioFocus()
        if (!mBrokenLibraries) {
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
        const val EXTRA_MOUSE_MODE = "extra_mouse_mode"
        const val EXTRA_MOUSE_DEFAULT_BUTTON = "extra_mouse_default_button"
        const val EXTRA_MOUSE_SENS_X = "extra_mouse_sens_x"
        const val EXTRA_MOUSE_SENS_Y = "extra_mouse_sens_y"
    }
}
