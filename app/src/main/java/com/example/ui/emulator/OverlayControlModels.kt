package com.example.ui.emulator

import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.View
import org.json.JSONArray
import org.json.JSONObject

enum class OverlayPreset(val displayName: String) {
    ARCADE_PLATFORMER("Arcade / Platformer"),
    FPS_CLASSIC("FPS (WASD + Mouse Fire)"),
    ACTION_RPG("Action / Adventure"),
    MINIMAL_DPAD("Minimal 4-Way"),
    CUSTOM("Custom Layout")
}

enum class ButtonShape(val label: String) {
    CIRCLE("Circle"),
    PILL("Pill"),
    SQUARE("Rounded Square")
}

data class DosKeyBindingOption(
    val displayLabel: String,
    val defaultButtonLabel: String,
    val keyCode: Int,
    val unicodeChar: Int,
    val mouseButton: Int = 0,
    val shift: Boolean = false,
    val ctrl: Boolean = false,
    val alt: Boolean = false
)

data class OverlayJoystickConfig(
    val enabled: Boolean = true,
    val xFraction: Float = 0.16f,
    val yFraction: Float = 0.60f,
    val radiusDp: Float = 62f,
    val deadZone: Float = 0.22f,
    val is8Way: Boolean = true,
    val upKeyCode: Int = KeyEvent.KEYCODE_DPAD_UP,
    val downKeyCode: Int = KeyEvent.KEYCODE_DPAD_DOWN,
    val leftKeyCode: Int = KeyEvent.KEYCODE_DPAD_LEFT,
    val rightKeyCode: Int = KeyEvent.KEYCODE_DPAD_RIGHT
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("enabled", enabled)
        put("xFraction", xFraction.toDouble())
        put("yFraction", yFraction.toDouble())
        put("radiusDp", radiusDp.toDouble())
        put("deadZone", deadZone.toDouble())
        put("is8Way", is8Way)
        put("upKeyCode", upKeyCode)
        put("downKeyCode", downKeyCode)
        put("leftKeyCode", leftKeyCode)
        put("rightKeyCode", rightKeyCode)
    }

    companion object {
        fun fromJson(obj: JSONObject?): OverlayJoystickConfig {
            if (obj == null) return OverlayJoystickConfig()
            return OverlayJoystickConfig(
                enabled = obj.optBoolean("enabled", true),
                xFraction = obj.optDouble("xFraction", 0.16).toFloat().coerceIn(0.06f, 0.94f),
                yFraction = obj.optDouble("yFraction", 0.60).toFloat().coerceIn(0.10f, 0.90f),
                radiusDp = obj.optDouble("radiusDp", 62.0).toFloat().coerceIn(40f, 110f),
                deadZone = obj.optDouble("deadZone", 0.22).toFloat().coerceIn(0.05f, 0.60f),
                is8Way = obj.optBoolean("is8Way", true),
                upKeyCode = obj.optInt("upKeyCode", KeyEvent.KEYCODE_DPAD_UP),
                downKeyCode = obj.optInt("downKeyCode", KeyEvent.KEYCODE_DPAD_DOWN),
                leftKeyCode = obj.optInt("leftKeyCode", KeyEvent.KEYCODE_DPAD_LEFT),
                rightKeyCode = obj.optInt("rightKeyCode", KeyEvent.KEYCODE_DPAD_RIGHT)
            )
        }
    }
}

data class OverlayButtonConfig(
    val id: String,
    val label: String,
    val xFraction: Float,
    val yFraction: Float,
    val sizeDp: Float = 56f,
    val shape: ButtonShape = ButtonShape.CIRCLE,
    val keyCode: Int = KeyEvent.KEYCODE_SPACE,
    val unicodeChar: Int = ' '.code,
    val shift: Boolean = false,
    val ctrl: Boolean = false,
    val alt: Boolean = false,
    val mouseButton: Int = 0, // 0 = DOS keyboard key, 1 = Mouse Left, 2 = Mouse Right
    val isToggle: Boolean = false,
    val colorHex: String = "#FFB300"
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("label", label)
        put("xFraction", xFraction.toDouble())
        put("yFraction", yFraction.toDouble())
        put("sizeDp", sizeDp.toDouble())
        put("shape", shape.name)
        put("keyCode", keyCode)
        put("unicodeChar", unicodeChar)
        put("shift", shift)
        put("ctrl", ctrl)
        put("alt", alt)
        put("mouseButton", mouseButton)
        put("isToggle", isToggle)
        put("colorHex", colorHex)
    }

    companion object {
        fun fromJson(obj: JSONObject, fallbackIndex: Int): OverlayButtonConfig {
            val shapeStr = obj.optString("shape", ButtonShape.CIRCLE.name)
            val shape = runCatching { ButtonShape.valueOf(shapeStr) }.getOrDefault(ButtonShape.CIRCLE)
            return OverlayButtonConfig(
                id = obj.optString("id", "btn_$fallbackIndex").ifBlank { "btn_$fallbackIndex" },
                label = obj.optString("label", "BTN").ifBlank { "BTN" }.take(8),
                xFraction = obj.optDouble("xFraction", 0.80).toFloat().coerceIn(0.05f, 0.95f),
                yFraction = obj.optDouble("yFraction", 0.60).toFloat().coerceIn(0.08f, 0.92f),
                sizeDp = obj.optDouble("sizeDp", 56.0).toFloat().coerceIn(48f, 96f),
                shape = shape,
                keyCode = obj.optInt("keyCode", KeyEvent.KEYCODE_SPACE),
                unicodeChar = obj.optInt("unicodeChar", ' '.code),
                shift = obj.optBoolean("shift", false),
                ctrl = obj.optBoolean("ctrl", false),
                alt = obj.optBoolean("alt", false),
                mouseButton = obj.optInt("mouseButton", 0).coerceIn(0, 2),
                isToggle = obj.optBoolean("isToggle", false),
                colorHex = obj.optString("colorHex", "#FFB300").ifBlank { "#FFB300" }
            )
        }
    }
}

data class OverlayLayoutConfig(
    val version: Int = 1,
    val preset: OverlayPreset = OverlayPreset.ARCADE_PLATFORMER,
    val opacityPercent: Int = 80,
    val snapToGrid: Boolean = true,
    val joystick: OverlayJoystickConfig = OverlayJoystickConfig(),
    val buttons: List<OverlayButtonConfig> = emptyList()
) {
    fun toJson(): String {
        val root = JSONObject()
        root.put("version", version)
        root.put("preset", preset.name)
        root.put("opacityPercent", opacityPercent.coerceIn(25, 100))
        root.put("snapToGrid", snapToGrid)
        root.put("joystick", joystick.toJson())
        val arr = JSONArray()
        buttons.forEach { arr.put(it.toJson()) }
        root.put("buttons", arr)
        return root.toString()
    }

    companion object {
        val COLOR_PALETTE = listOf(
            "#FFB300" to "DOS Amber",
            "#4ADE80" to "CRT Green",
            "#38BDF8" to "Cyber Cyan",
            "#F87171" to "Alert Red",
            "#E6EDF3" to "Neutral White"
        )

        val KEY_CATALOG: List<DosKeyBindingOption> = listOf(
            DosKeyBindingOption("Space (Use / Fire)", "SPACE", KeyEvent.KEYCODE_SPACE, ' '.code),
            DosKeyBindingOption("Ctrl (Primary Fire)", "CTRL", KeyEvent.KEYCODE_CTRL_LEFT, 0, ctrl = false),
            DosKeyBindingOption("Alt (Jump / Strafe)", "ALT", KeyEvent.KEYCODE_ALT_LEFT, 0),
            DosKeyBindingOption("Shift (Run)", "SHIFT", KeyEvent.KEYCODE_SHIFT_LEFT, 0),
            DosKeyBindingOption("Enter (Confirm / Action)", "ENTER", KeyEvent.KEYCODE_ENTER, '\n'.code),
            DosKeyBindingOption("Escape (Menu / Pause)", "ESC", KeyEvent.KEYCODE_ESCAPE, 0),
            DosKeyBindingOption("Tab (Map / Switch)", "TAB", KeyEvent.KEYCODE_TAB, '\t'.code),
            DosKeyBindingOption("Left Mouse Click", "L-CLK", 0, 0, mouseButton = 1),
            DosKeyBindingOption("Right Mouse Click", "R-CLK", 0, 0, mouseButton = 2),
            DosKeyBindingOption("Key W", "W", KeyEvent.KEYCODE_W, 'w'.code),
            DosKeyBindingOption("Key A", "A", KeyEvent.KEYCODE_A, 'a'.code),
            DosKeyBindingOption("Key S", "S", KeyEvent.KEYCODE_S, 's'.code),
            DosKeyBindingOption("Key D", "D", KeyEvent.KEYCODE_D, 'd'.code),
            DosKeyBindingOption("Key E (Open / Use)", "E", KeyEvent.KEYCODE_E, 'e'.code),
            DosKeyBindingOption("Key Q", "Q", KeyEvent.KEYCODE_Q, 'q'.code),
            DosKeyBindingOption("Key R", "R", KeyEvent.KEYCODE_R, 'r'.code),
            DosKeyBindingOption("Key F", "F", KeyEvent.KEYCODE_F, 'f'.code),
            DosKeyBindingOption("Key Y (Yes)", "Y", KeyEvent.KEYCODE_Y, 'y'.code),
            DosKeyBindingOption("Key N (No)", "N", KeyEvent.KEYCODE_N, 'n'.code),
            DosKeyBindingOption("Key 1", "1", KeyEvent.KEYCODE_1, '1'.code),
            DosKeyBindingOption("Key 2", "2", KeyEvent.KEYCODE_2, '2'.code),
            DosKeyBindingOption("Key 3", "3", KeyEvent.KEYCODE_3, '3'.code),
            DosKeyBindingOption("Key 4", "4", KeyEvent.KEYCODE_4, '4'.code),
            DosKeyBindingOption("F1", "F1", KeyEvent.KEYCODE_F1, 0),
            DosKeyBindingOption("F2", "F2", KeyEvent.KEYCODE_F2, 0),
            DosKeyBindingOption("F3", "F3", KeyEvent.KEYCODE_F3, 0),
            DosKeyBindingOption("F5", "F5", KeyEvent.KEYCODE_F5, 0),
            DosKeyBindingOption("F6", "F6", KeyEvent.KEYCODE_F6, 0),
            DosKeyBindingOption("F10", "F10", KeyEvent.KEYCODE_F10, 0),
            DosKeyBindingOption("Page Up", "PGUP", KeyEvent.KEYCODE_PAGE_UP, 0),
            DosKeyBindingOption("Page Down", "PGDN", KeyEvent.KEYCODE_PAGE_DOWN, 0),
            DosKeyBindingOption("Up Arrow", "UP", KeyEvent.KEYCODE_DPAD_UP, 0),
            DosKeyBindingOption("Down Arrow", "DOWN", KeyEvent.KEYCODE_DPAD_DOWN, 0),
            DosKeyBindingOption("Left Arrow", "LEFT", KeyEvent.KEYCODE_DPAD_LEFT, 0),
            DosKeyBindingOption("Right Arrow", "RIGHT", KeyEvent.KEYCODE_DPAD_RIGHT, 0)
        )

        fun unicodeForKeyCode(keyCode: Int): Int {
            return KEY_CATALOG.firstOrNull { it.keyCode == keyCode && it.mouseButton == 0 }?.unicodeChar ?: 0
        }

        fun keyLabelForKeyCode(keyCode: Int): String {
            return KEY_CATALOG.firstOrNull { it.keyCode == keyCode && it.mouseButton == 0 }?.defaultButtonLabel
                ?: KeyEvent.keyCodeToString(keyCode).removePrefix("KEYCODE_")
        }

        fun fromJson(raw: String?): OverlayLayoutConfig {
            val trimmed = raw?.trim().orEmpty()
            if (trimmed.isEmpty() || trimmed == "{}") {
                return presetLayout(OverlayPreset.ARCADE_PLATFORMER)
            }
            return try {
                val root = JSONObject(trimmed)
                if (!root.has("joystick") && !root.has("buttons")) {
                    return presetLayout(OverlayPreset.ARCADE_PLATFORMER)
                }
                val presetName = root.optString("preset", OverlayPreset.CUSTOM.name)
                val preset = runCatching { OverlayPreset.valueOf(presetName) }.getOrDefault(OverlayPreset.CUSTOM)
                val joy = OverlayJoystickConfig.fromJson(root.optJSONObject("joystick"))
                val arr = root.optJSONArray("buttons") ?: JSONArray()
                val buttons = buildList {
                    for (i in 0 until arr.length()) {
                        val obj = arr.optJSONObject(i) ?: continue
                        add(OverlayButtonConfig.fromJson(obj, i + 1))
                    }
                }
                OverlayLayoutConfig(
                    version = root.optInt("version", 1),
                    preset = preset,
                    opacityPercent = root.optInt("opacityPercent", 80).coerceIn(25, 100),
                    snapToGrid = root.optBoolean("snapToGrid", true),
                    joystick = joy,
                    buttons = buttons
                )
            } catch (_: Exception) {
                presetLayout(OverlayPreset.ARCADE_PLATFORMER)
            }
        }

        fun presetLayout(preset: OverlayPreset): OverlayLayoutConfig {
            return when (preset) {
                OverlayPreset.ARCADE_PLATFORMER -> OverlayLayoutConfig(
                    preset = OverlayPreset.ARCADE_PLATFORMER,
                    joystick = OverlayJoystickConfig(
                        enabled = true,
                        xFraction = 0.16f,
                        yFraction = 0.62f,
                        radiusDp = 62f,
                        deadZone = 0.22f,
                        is8Way = true,
                        upKeyCode = KeyEvent.KEYCODE_DPAD_UP,
                        downKeyCode = KeyEvent.KEYCODE_DPAD_DOWN,
                        leftKeyCode = KeyEvent.KEYCODE_DPAD_LEFT,
                        rightKeyCode = KeyEvent.KEYCODE_DPAD_RIGHT
                    ),
                    buttons = listOf(
                        OverlayButtonConfig("fire", "FIRE", 0.76f, 0.70f, 60f, ButtonShape.CIRCLE, KeyEvent.KEYCODE_CTRL_LEFT, 0, colorHex = "#F87171"),
                        OverlayButtonConfig("jump", "JUMP", 0.89f, 0.54f, 60f, ButtonShape.CIRCLE, KeyEvent.KEYCODE_ALT_LEFT, 0, colorHex = "#4ADE80"),
                        OverlayButtonConfig("use", "USE", 0.76f, 0.44f, 52f, ButtonShape.CIRCLE, KeyEvent.KEYCODE_SPACE, ' '.code, colorHex = "#FFB300"),
                        OverlayButtonConfig("run", "RUN", 0.89f, 0.78f, 52f, ButtonShape.PILL, KeyEvent.KEYCODE_SHIFT_LEFT, 0, isToggle = true, colorHex = "#38BDF8"),
                        OverlayButtonConfig("enter", "ENT", 0.62f, 0.78f, 50f, ButtonShape.PILL, KeyEvent.KEYCODE_ENTER, '\n'.code, colorHex = "#E6EDF3"),
                        OverlayButtonConfig("esc", "ESC", 0.89f, 0.20f, 48f, ButtonShape.PILL, KeyEvent.KEYCODE_ESCAPE, 0, colorHex = "#E6EDF3")
                    )
                )

                OverlayPreset.FPS_CLASSIC -> OverlayLayoutConfig(
                    preset = OverlayPreset.FPS_CLASSIC,
                    joystick = OverlayJoystickConfig(
                        enabled = true,
                        xFraction = 0.16f,
                        yFraction = 0.62f,
                        radiusDp = 64f,
                        deadZone = 0.20f,
                        is8Way = true,
                        upKeyCode = KeyEvent.KEYCODE_W,
                        downKeyCode = KeyEvent.KEYCODE_S,
                        leftKeyCode = KeyEvent.KEYCODE_A,
                        rightKeyCode = KeyEvent.KEYCODE_D
                    ),
                    buttons = listOf(
                        OverlayButtonConfig("fire", "FIRE", 0.86f, 0.62f, 66f, ButtonShape.CIRCLE, 0, 0, mouseButton = 1, colorHex = "#F87171"),
                        OverlayButtonConfig("use", "OPEN", 0.72f, 0.68f, 56f, ButtonShape.CIRCLE, KeyEvent.KEYCODE_SPACE, ' '.code, colorHex = "#4ADE80"),
                        OverlayButtonConfig("altfire", "CTRL", 0.74f, 0.44f, 52f, ButtonShape.CIRCLE, KeyEvent.KEYCODE_CTRL_LEFT, 0, colorHex = "#FFB300"),
                        OverlayButtonConfig("run", "RUN", 0.88f, 0.38f, 52f, ButtonShape.PILL, KeyEvent.KEYCODE_SHIFT_LEFT, 0, isToggle = true, colorHex = "#38BDF8"),
                        OverlayButtonConfig("map", "MAP", 0.60f, 0.78f, 48f, ButtonShape.PILL, KeyEvent.KEYCODE_TAB, '\t'.code, colorHex = "#E6EDF3"),
                        OverlayButtonConfig("esc", "ESC", 0.88f, 0.18f, 48f, ButtonShape.PILL, KeyEvent.KEYCODE_ESCAPE, 0, colorHex = "#E6EDF3")
                    )
                )

                OverlayPreset.ACTION_RPG -> OverlayLayoutConfig(
                    preset = OverlayPreset.ACTION_RPG,
                    joystick = OverlayJoystickConfig(
                        enabled = true,
                        xFraction = 0.16f,
                        yFraction = 0.62f,
                        radiusDp = 60f,
                        deadZone = 0.24f,
                        is8Way = true
                    ),
                    buttons = listOf(
                        OverlayButtonConfig("act", "ACT", 0.86f, 0.66f, 60f, ButtonShape.CIRCLE, KeyEvent.KEYCODE_ENTER, '\n'.code, colorHex = "#4ADE80"),
                        OverlayButtonConfig("use", "SPC", 0.73f, 0.72f, 54f, ButtonShape.CIRCLE, KeyEvent.KEYCODE_SPACE, ' '.code, colorHex = "#FFB300"),
                        OverlayButtonConfig("rclk", "R-CLK", 0.86f, 0.43f, 52f, ButtonShape.CIRCLE, 0, 0, mouseButton = 2, colorHex = "#38BDF8"),
                        OverlayButtonConfig("yes", "Y", 0.62f, 0.78f, 48f, ButtonShape.SQUARE, KeyEvent.KEYCODE_Y, 'y'.code, colorHex = "#E6EDF3"),
                        OverlayButtonConfig("no", "N", 0.73f, 0.48f, 48f, ButtonShape.SQUARE, KeyEvent.KEYCODE_N, 'n'.code, colorHex = "#F87171"),
                        OverlayButtonConfig("esc", "ESC", 0.88f, 0.18f, 48f, ButtonShape.PILL, KeyEvent.KEYCODE_ESCAPE, 0, colorHex = "#E6EDF3")
                    )
                )

                OverlayPreset.MINIMAL_DPAD, OverlayPreset.CUSTOM -> OverlayLayoutConfig(
                    preset = preset,
                    joystick = OverlayJoystickConfig(
                        enabled = true,
                        xFraction = 0.16f,
                        yFraction = 0.62f,
                        radiusDp = 58f,
                        deadZone = 0.25f,
                        is8Way = false
                    ),
                    buttons = listOf(
                        OverlayButtonConfig("a", "A", 0.86f, 0.64f, 60f, ButtonShape.CIRCLE, KeyEvent.KEYCODE_SPACE, ' '.code, colorHex = "#FFB300"),
                        OverlayButtonConfig("b", "B", 0.73f, 0.70f, 56f, ButtonShape.CIRCLE, KeyEvent.KEYCODE_ENTER, '\n'.code, colorHex = "#4ADE80"),
                        OverlayButtonConfig("esc", "ESC", 0.88f, 0.18f, 48f, ButtonShape.PILL, KeyEvent.KEYCODE_ESCAPE, 0, colorHex = "#E6EDF3")
                    )
                )
            }
        }
    }
}

object OverlayHapticFeedback {
    fun perform(view: View, enabled: Boolean, strength: String) {
        if (!enabled || strength == "off") return
        val constant = when (strength) {
            "light" -> HapticFeedbackConstants.CLOCK_TICK
            "strong" -> HapticFeedbackConstants.VIRTUAL_KEY
            else -> HapticFeedbackConstants.KEYBOARD_TAP
        }
        @Suppress("DEPRECATION")
        view.performHapticFeedback(constant, HapticFeedbackConstants.FLAG_IGNORE_VIEW_SETTING)
    }
}
