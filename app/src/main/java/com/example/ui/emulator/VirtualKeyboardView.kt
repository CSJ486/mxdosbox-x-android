package com.example.ui.emulator

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.util.AttributeSet
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import androidx.core.content.ContextCompat
import com.example.R

/**
 * Full on-screen DOS virtual keyboard supporting:
 * - QWERTY layout, Function row (F1-F12), Navigation cluster (Ins/Del/Home/End/PgUp/PgDn/Arrows), Numpad
 * - Ctrl, Alt, Shift, Caps Lock with momentary-latch or sticky toggle + visible active indicator
 * - Compact and split layout modes
 * - Configurable press-and-hold repeat
 * - Real KeyEvent dispatch to the native bridge listener
 */
class VirtualKeyboardView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : LinearLayout(context, attrs, defStyleAttr) {

    enum class LayoutMode { QWERTY, FN_NAV, NUMPAD, CUSTOM }

    interface OnDosKeyListener {
        fun onDosKeyEvent(
            label: String,
            androidKeyCode: Int,
            unicodeChar: Int,
            isDown: Boolean,
            shift: Boolean,
            ctrl: Boolean,
            alt: Boolean
        )
    }

    var keyListener: OnDosKeyListener? = null
    var onMouseClickListener: ((button: Int, isDown: Boolean) -> Unit)? = null
    var onCustomizeLayoutRequested: (() -> Unit)? = null
    var stickyModifiers: Boolean = false
    var repeatEnabled: Boolean = true
    var hapticEnabled: Boolean = true
    var hapticStrength: String = "medium"
    var customKeys: List<OverlayButtonConfig> = emptyList()
        set(value) {
            field = value
            if (currentMode == LayoutMode.CUSTOM) rebuildKeys()
        }
    var layoutStyle: String = "full" // full, compact, split
        set(value) {
            field = value
            rebuildKeys()
        }

    private var currentMode: LayoutMode = LayoutMode.QWERTY
    private var shiftActive = false
    private var ctrlActive = false
    private var altActive = false
    private var capsActive = false

    private val modifierButtons = mutableMapOf<String, Button>()
    private val repeatHandler = Handler(Looper.getMainLooper())
    private var activeRepeatRunnable: Runnable? = null

    init {
        orientation = VERTICAL
        setPadding(4, 4, 4, 6)
        rebuildKeys()
    }

    fun setOpacityPercent(percent: Int) {
        alpha = (percent.coerceIn(25, 100)) / 100f
    }

    private fun dp(value: Int): Int = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP,
        value.toFloat(),
        resources.displayMetrics
    ).toInt()

    private fun makeKeyDrawable(active: Boolean, special: Boolean): GradientDrawable {
        val bg = when {
            active -> ContextCompat.getColor(context, R.color.mx_key_bg_active)
            special -> ContextCompat.getColor(context, R.color.mx_key_bg_special)
            else -> ContextCompat.getColor(context, R.color.mx_key_bg)
        }
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(3).toFloat()
            setColor(bg)
            setStroke(dp(1), ContextCompat.getColor(context, R.color.mx_key_stroke))
        }
    }

    private fun rebuildKeys() {
        removeAllViews()
        modifierButtons.clear()

        // Mode switcher + special row
        val topRow = makeRow(weight = 0.85f)
        topRow.addView(makeModeButton("ABC", currentMode == LayoutMode.QWERTY) {
            currentMode = LayoutMode.QWERTY; rebuildKeys()
        })
        topRow.addView(makeModeButton("F1–12", currentMode == LayoutMode.FN_NAV) {
            currentMode = LayoutMode.FN_NAV; rebuildKeys()
        })
        topRow.addView(makeModeButton("NUM", currentMode == LayoutMode.NUMPAD) {
            currentMode = LayoutMode.NUMPAD; rebuildKeys()
        })
        topRow.addView(makeModeButton("KEYS", currentMode == LayoutMode.CUSTOM) {
            currentMode = LayoutMode.CUSTOM; rebuildKeys()
        })
        topRow.addView(makeActionKey("ESC", KeyEvent.KEYCODE_ESCAPE, 0, special = true, weight = 0.9f))
        topRow.addView(makeActionKey("TAB", KeyEvent.KEYCODE_TAB, '\t'.code, special = true, weight = 0.9f))
        topRow.addView(makeActionKey("←", KeyEvent.KEYCODE_DPAD_LEFT, 0, special = true, weight = 0.85f))
        topRow.addView(makeActionKey("↑", KeyEvent.KEYCODE_DPAD_UP, 0, special = true, weight = 0.85f))
        topRow.addView(makeActionKey("↓", KeyEvent.KEYCODE_DPAD_DOWN, 0, special = true, weight = 0.85f))
        topRow.addView(makeActionKey("→", KeyEvent.KEYCODE_DPAD_RIGHT, 0, special = true, weight = 0.85f))
        addView(topRow)

        when (currentMode) {
            LayoutMode.QWERTY -> buildQwertyRows()
            LayoutMode.FN_NAV -> buildFnNavRows()
            LayoutMode.NUMPAD -> buildNumpadRows()
            LayoutMode.CUSTOM -> buildCustomRows()
        }

        // Bottom modifier/space bar row
        val bottomRow = makeRow(weight = 1f)
        bottomRow.addView(makeModifierButton("CTRL", "ctrl", weight = 1.2f))
        bottomRow.addView(makeModifierButton("ALT", "alt", weight = 1.1f))
        bottomRow.addView(makeModifierButton("SHIFT", "shift", weight = 1.3f))
        bottomRow.addView(makeActionKey("SPACE", KeyEvent.KEYCODE_SPACE, ' '.code, special = false, weight = 3.2f))
        bottomRow.addView(makeActionKey(":", KeyEvent.KEYCODE_SEMICOLON, ':'.code, special = true, weight = 0.8f))
        bottomRow.addView(makeActionKey("\\", KeyEvent.KEYCODE_BACKSLASH, '\\'.code, special = true, weight = 0.8f))
        bottomRow.addView(makeActionKey("BKSP", KeyEvent.KEYCODE_DEL, 0, special = true, weight = 1.2f))
        bottomRow.addView(makeActionKey("ENTER", KeyEvent.KEYCODE_ENTER, '\n'.code, special = true, weight = 1.5f))
        addView(bottomRow)

        updateModifierVisuals()
    }

    private fun buildQwertyRows() {
        val isSplit = layoutStyle == "split"
        if (layoutStyle != "compact") {
            val numRow = makeRow()
            listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "0").forEachIndexed { idx, ch ->
                if (isSplit && idx == 5) numRow.addView(makeSpacer(0.8f))
                numRow.addView(makeActionKey(ch, KeyEvent.KEYCODE_1 + idx, ch[0].code))
            }
            addView(numRow)
        }

        val r1 = makeRow()
        listOf("Q", "W", "E", "R", "T", "Y", "U", "I", "O", "P").forEachIndexed { idx, ch ->
            if (isSplit && idx == 5) r1.addView(makeSpacer(0.8f))
            val kc = KeyEvent.KEYCODE_A + (ch[0] - 'A')
            r1.addView(makeActionKey(ch, kc, ch.lowercase()[0].code))
        }
        addView(r1)

        val r2 = makeRow()
        r2.addView(makeModifierButton("CAPS", "caps", weight = 1.1f))
        listOf("A", "S", "D", "F", "G", "H", "J", "K", "L").forEachIndexed { idx, ch ->
            if (isSplit && idx == 5) r2.addView(makeSpacer(0.8f))
            val kc = KeyEvent.KEYCODE_A + (ch[0] - 'A')
            r2.addView(makeActionKey(ch, kc, ch.lowercase()[0].code))
        }
        addView(r2)

        val r3 = makeRow()
        listOf("Z", "X", "C", "V", "B", "N", "M", ".", "/", "-").forEachIndexed { idx, ch ->
            if (isSplit && idx == 4) r3.addView(makeSpacer(0.8f))
            val kc = when (ch) {
                "." -> KeyEvent.KEYCODE_PERIOD
                "/" -> KeyEvent.KEYCODE_SLASH
                "-" -> KeyEvent.KEYCODE_MINUS
                else -> KeyEvent.KEYCODE_A + (ch[0] - 'A')
            }
            r3.addView(makeActionKey(ch, kc, ch.lowercase()[0].code))
        }
        addView(r3)
    }

    private fun buildFnNavRows() {
        val r1 = makeRow()
        for (i in 1..6) r1.addView(makeActionKey("F$i", KeyEvent.KEYCODE_F1 + (i - 1), 0, special = true))
        addView(r1)

        val r2 = makeRow()
        for (i in 7..12) r2.addView(makeActionKey("F$i", KeyEvent.KEYCODE_F1 + (i - 1), 0, special = true))
        addView(r2)

        val r3 = makeRow()
        r3.addView(makeActionKey("INS", KeyEvent.KEYCODE_INSERT, 0, special = true))
        r3.addView(makeActionKey("DEL", KeyEvent.KEYCODE_FORWARD_DEL, 0, special = true))
        r3.addView(makeActionKey("HOME", KeyEvent.KEYCODE_MOVE_HOME, 0, special = true))
        r3.addView(makeActionKey("END", KeyEvent.KEYCODE_MOVE_END, 0, special = true))
        r3.addView(makeActionKey("PGUP", KeyEvent.KEYCODE_PAGE_UP, 0, special = true))
        r3.addView(makeActionKey("PGDN", KeyEvent.KEYCODE_PAGE_DOWN, 0, special = true))
        addView(r3)
    }

    private fun buildNumpadRows() {
        val rows = listOf(
            listOf("7" to KeyEvent.KEYCODE_NUMPAD_7, "8" to KeyEvent.KEYCODE_NUMPAD_8, "9" to KeyEvent.KEYCODE_NUMPAD_9, "/" to KeyEvent.KEYCODE_NUMPAD_DIVIDE),
            listOf("4" to KeyEvent.KEYCODE_NUMPAD_4, "5" to KeyEvent.KEYCODE_NUMPAD_5, "6" to KeyEvent.KEYCODE_NUMPAD_6, "*" to KeyEvent.KEYCODE_NUMPAD_MULTIPLY),
            listOf("1" to KeyEvent.KEYCODE_NUMPAD_1, "2" to KeyEvent.KEYCODE_NUMPAD_2, "3" to KeyEvent.KEYCODE_NUMPAD_3, "-" to KeyEvent.KEYCODE_NUMPAD_SUBTRACT),
            listOf("0" to KeyEvent.KEYCODE_NUMPAD_0, "." to KeyEvent.KEYCODE_NUMPAD_DOT, "=" to KeyEvent.KEYCODE_EQUALS, "+" to KeyEvent.KEYCODE_NUMPAD_ADD)
        )
        for (items in rows) {
            val row = makeRow()
            for ((label, code) in items) {
                row.addView(makeActionKey(label, code, label[0].code))
            }
            addView(row)
        }
    }

    private fun buildCustomRows() {
        val items = customKeys.ifEmpty {
            OverlayLayoutConfig.presetLayout(OverlayPreset.ARCADE_PLATFORMER).buttons
        }
        val chunked = items.chunked(4)
        for (group in chunked.take(3)) {
            val row = makeRow()
            for (cfg in group) {
                if (cfg.mouseButton > 0) {
                    row.addView(makeMouseActionKey(cfg.label, cfg.mouseButton))
                } else {
                    row.addView(makeActionKey(cfg.label, cfg.keyCode, cfg.unicodeChar, special = true))
                }
            }
            addView(row)
        }
        val actionRow = makeRow()
        actionRow.addView(makeModeButton("Edit Keys & Pad…", active = true) {
            onCustomizeLayoutRequested?.invoke()
        })
        addView(actionRow)
    }

    private fun makeMouseActionKey(label: String, mouseButton: Int): Button {
        return Button(context).apply {
            text = label
            isAllCaps = false
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setPadding(0, 0, 0, 0)
            minWidth = 0
            minimumWidth = 0
            minHeight = 0
            minimumHeight = 0
            background = makeKeyDrawable(active = false, special = true)
            setTextColor(ContextCompat.getColor(context, R.color.mx_primary))
            gravity = Gravity.CENTER
            layoutParams = LayoutParams(0, LayoutParams.MATCH_PARENT, 1f).apply {
                setMargins(dp(1), 0, dp(1), 0)
            }
            setOnTouchListener { v, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        v.background = makeKeyDrawable(active = true, special = true)
                        (v as Button).setTextColor(Color.BLACK)
                        OverlayHapticFeedback.perform(v, hapticEnabled, hapticStrength)
                        onMouseClickListener?.invoke(mouseButton, true)
                        true
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        v.background = makeKeyDrawable(active = false, special = true)
                        (v as Button).setTextColor(ContextCompat.getColor(context, R.color.mx_primary))
                        onMouseClickListener?.invoke(mouseButton, false)
                        true
                    }
                    else -> false
                }
            }
        }
    }

    private fun makeRow(weight: Float = 1f): LinearLayout {
        return LinearLayout(context).apply {
            orientation = HORIZONTAL
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, 0, weight).apply {
                setMargins(0, dp(1), 0, dp(1))
            }
        }
    }

    private fun makeSpacer(weight: Float): View {
        return View(context).apply {
            layoutParams = LayoutParams(0, LayoutParams.MATCH_PARENT, weight)
        }
    }

    private fun makeModeButton(label: String, active: Boolean, onClick: () -> Unit): Button {
        return Button(context).apply {
            text = label
            isAllCaps = false
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
            setPadding(0, 0, 0, 0)
            minWidth = 0
            minimumWidth = 0
            minHeight = 0
            minimumHeight = 0
            background = makeKeyDrawable(active, special = true)
            setTextColor(
                ContextCompat.getColor(
                    context,
                    if (active) R.color.mx_key_text_active else R.color.mx_primary
                )
            )
            layoutParams = LayoutParams(0, LayoutParams.MATCH_PARENT, 1f).apply {
                setMargins(dp(1), 0, dp(1), 0)
            }
            setOnClickListener {
                OverlayHapticFeedback.perform(this, hapticEnabled, hapticStrength)
                onClick()
            }
        }
    }

    private fun makeModifierButton(label: String, id: String, weight: Float): Button {
        val btn = Button(context).apply {
            text = label
            isAllCaps = false
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
            setPadding(0, 0, 0, 0)
            minWidth = 0
            minimumWidth = 0
            minHeight = 0
            minimumHeight = 0
            layoutParams = LayoutParams(0, LayoutParams.MATCH_PARENT, weight).apply {
                setMargins(dp(1), 0, dp(1), 0)
            }
            setOnClickListener {
                OverlayHapticFeedback.perform(this, hapticEnabled, hapticStrength)
                when (id) {
                    "shift" -> shiftActive = !shiftActive
                    "ctrl" -> ctrlActive = !ctrlActive
                    "alt" -> altActive = !altActive
                    "caps" -> capsActive = !capsActive
                }
                updateModifierVisuals()
            }
        }
        modifierButtons[id] = btn
        return btn
    }

    private fun updateModifierVisuals() {
        val states = mapOf(
            "shift" to shiftActive,
            "ctrl" to ctrlActive,
            "alt" to altActive,
            "caps" to capsActive
        )
        for ((k, btn) in modifierButtons) {
            val active = states[k] == true
            btn.background = makeKeyDrawable(active, special = true)
            btn.setTextColor(
                if (active) ContextCompat.getColor(context, R.color.mx_key_text_active)
                else ContextCompat.getColor(context, R.color.mx_key_text)
            )
        }
    }

    private fun makeActionKey(
        label: String,
        keyCode: Int,
        unicodeBase: Int,
        special: Boolean = false,
        weight: Float = 1f
    ): Button {
        return Button(context).apply {
            text = label
            isAllCaps = false
            setTextSize(TypedValue.COMPLEX_UNIT_SP, if (label.length > 2) 10f else 12f)
            setPadding(0, 0, 0, 0)
            minWidth = 0
            minimumWidth = 0
            minHeight = 0
            minimumHeight = 0
            background = makeKeyDrawable(active = false, special = special)
            setTextColor(ContextCompat.getColor(context, R.color.mx_key_text))
            gravity = Gravity.CENTER
            layoutParams = LayoutParams(0, LayoutParams.MATCH_PARENT, weight).apply {
                setMargins(dp(1), 0, dp(1), 0)
            }
            setOnTouchListener { v, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        v.background = makeKeyDrawable(active = true, special = special)
                        (v as Button).setTextColor(Color.BLACK)
                        OverlayHapticFeedback.perform(v, hapticEnabled, hapticStrength)
                        dispatchDosKey(label, keyCode, unicodeBase, true)
                        if (repeatEnabled) {
                            stopRepeat()
                            val r = object : Runnable {
                                override fun run() {
                                    dispatchDosKey(label, keyCode, unicodeBase, true)
                                    repeatHandler.postDelayed(this, 85L)
                                }
                            }
                            activeRepeatRunnable = r
                            repeatHandler.postDelayed(r, 420L)
                        }
                        true
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        stopRepeat()
                        v.background = makeKeyDrawable(active = false, special = special)
                        (v as Button).setTextColor(ContextCompat.getColor(context, R.color.mx_key_text))
                        dispatchDosKey(label, keyCode, unicodeBase, false)
                        if (!stickyModifiers) {
                            shiftActive = false
                            ctrlActive = false
                            altActive = false
                            updateModifierVisuals()
                        }
                        true
                    }
                    else -> false
                }
            }
        }
    }

    private fun dispatchDosKey(label: String, keyCode: Int, unicodeBase: Int, isDown: Boolean) {
        val effShift = shiftActive || capsActive
        val uni = if (unicodeBase in 'a'.code..'z'.code && effShift) {
            unicodeBase - 32
        } else {
            unicodeBase
        }
        keyListener?.onDosKeyEvent(label, keyCode, uni, isDown, effShift, ctrlActive, altActive)
    }

    private fun stopRepeat() {
        activeRepeatRunnable?.let { repeatHandler.removeCallbacks(it) }
        activeRepeatRunnable = null
    }

    override fun onDetachedFromWindow() {
        stopRepeat()
        super.onDetachedFromWindow()
    }
}
