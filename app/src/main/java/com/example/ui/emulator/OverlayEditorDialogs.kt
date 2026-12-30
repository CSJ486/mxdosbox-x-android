package com.example.ui.emulator

import android.app.Activity
import android.widget.ArrayAdapter
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import com.example.R

/**
 * Dialog builders for customizing the overlay joystick, buttons, presets, and haptic options.
 */
object OverlayEditorDialogs {

    fun showControlsMenuDialog(
        activity: Activity,
        overlayVisible: Boolean,
        editMode: Boolean,
        hapticEnabled: Boolean,
        currentLayout: OverlayLayoutConfig,
        onToggleOverlay: () -> Unit,
        onToggleEditMode: () -> Unit,
        onOpenPresetPicker: () -> Unit,
        onOpenJoystickEditor: () -> Unit,
        onAddButton: () -> Unit,
        onToggleHaptics: () -> Unit,
        onEditOpacity: () -> Unit
    ) {
        val options = arrayOf(
            if (overlayVisible) "Hide Joystick & Button Overlay" else "Show Joystick & Button Overlay",
            if (editMode) "Exit Drag & Edit Mode" else "Edit Layout (Drag & Tap Controls)",
            "Load Preset (${currentLayout.preset.displayName})",
            "Configure Virtual Joystick (4/8-way, Keys, Deadzone)",
            "Add Custom Overlay Button",
            "Overlay Opacity (${currentLayout.opacityPercent}%)",
            if (hapticEnabled) "Haptic Feedback: ON (Tap to Disable)" else "Haptic Feedback: OFF (Tap to Enable)"
        )
        AlertDialog.Builder(activity)
            .setTitle(R.string.action_customize_controls)
            .setItems(options) { _, which ->
                when (which) {
                    0 -> onToggleOverlay()
                    1 -> onToggleEditMode()
                    2 -> onOpenPresetPicker()
                    3 -> onOpenJoystickEditor()
                    4 -> onAddButton()
                    5 -> onEditOpacity()
                    6 -> onToggleHaptics()
                }
            }
            .setNegativeButton(R.string.action_close, null)
            .show()
    }

    fun showPresetPicker(
        activity: Activity,
        currentPreset: OverlayPreset,
        onPresetSelected: (OverlayLayoutConfig) -> Unit
    ) {
        val presets = OverlayPreset.entries.filter { it != OverlayPreset.CUSTOM }
        val names = presets.map { it.displayName }.toTypedArray()
        val checked = presets.indexOf(currentPreset).coerceAtLeast(0)
        AlertDialog.Builder(activity)
            .setTitle(R.string.action_reset_preset)
            .setSingleChoiceItems(names, checked) { dialog, idx ->
                onPresetSelected(OverlayLayoutConfig.presetLayout(presets[idx]))
                dialog.dismiss()
            }
            .setNegativeButton(R.string.action_cancel, null)
            .show()
    }

    fun showOpacityDialog(
        activity: Activity,
        currentOpacity: Int,
        onApply: (Int) -> Unit
    ) {
        val pad = (16 * activity.resources.displayMetrics.density).toInt()
        val container = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad / 2)
        }
        val label = TextView(activity).apply {
            text = "Overlay Opacity: $currentOpacity%"
        }
        var selected = currentOpacity.coerceIn(25, 100)
        val seek = SeekBar(activity).apply {
            max = 100
            progress = selected
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) {
                    selected = p.coerceAtLeast(25)
                    label.text = "Overlay Opacity: $selected%"
                }
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) {}
            })
        }
        container.addView(label)
        container.addView(seek)
        AlertDialog.Builder(activity)
            .setTitle("Overlay Opacity")
            .setView(container)
            .setPositiveButton(R.string.action_save) { _, _ -> onApply(selected) }
            .setNegativeButton(R.string.action_cancel, null)
            .show()
    }

    fun showJoystickEditor(
        activity: Activity,
        current: OverlayJoystickConfig,
        onApply: (OverlayJoystickConfig) -> Unit
    ) {
        val pad = (16 * activity.resources.displayMetrics.density).toInt()
        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad / 2)
        }
        val cbEnabled = CheckBox(activity).apply {
            text = "Enable Virtual Joystick"
            isChecked = current.enabled
        }
        val cb8Way = CheckBox(activity).apply {
            text = "8-Way Diagonals (uncheck for strict 4-Way)"
            isChecked = current.is8Way
        }
        val keyModeSpinner = Spinner(activity).apply {
            adapter = ArrayAdapter(
                activity,
                android.R.layout.simple_spinner_dropdown_item,
                arrayOf("Arrow Keys (Up/Down/Left/Right)", "WASD Keys (W/S/A/D)")
            )
            setSelection(if (current.upKeyCode == android.view.KeyEvent.KEYCODE_W) 1 else 0)
        }

        var radiusDp = current.radiusDp.toInt().coerceIn(40, 110)
        val tvRadius = TextView(activity).apply { text = "Joystick Size: ${radiusDp}dp" }
        val sbRadius = SeekBar(activity).apply {
            max = 110
            progress = radiusDp
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) {
                    radiusDp = p.coerceAtLeast(40)
                    tvRadius.text = "Joystick Size: ${radiusDp}dp"
                }
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) {}
            })
        }

        var deadZonePct = (current.deadZone * 100f).toInt().coerceIn(5, 60)
        val tvDead = TextView(activity).apply { text = "Center Deadzone: $deadZonePct%" }
        val sbDead = SeekBar(activity).apply {
            max = 60
            progress = deadZonePct
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) {
                    deadZonePct = p.coerceAtLeast(5)
                    tvDead.text = "Center Deadzone: $deadZonePct%"
                }
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) {}
            })
        }

        root.addView(cbEnabled)
        root.addView(cb8Way)
        root.addView(TextView(activity).apply { text = "Direction Key Mapping" })
        root.addView(keyModeSpinner)
        root.addView(tvRadius)
        root.addView(sbRadius)
        root.addView(tvDead)
        root.addView(sbDead)

        val scroll = ScrollView(activity).apply { addView(root) }
        AlertDialog.Builder(activity)
            .setTitle("Configure Virtual Joystick")
            .setView(scroll)
            .setPositiveButton(R.string.action_save) { _, _ ->
                val isWasd = keyModeSpinner.selectedItemPosition == 1
                onApply(
                    current.copy(
                        enabled = cbEnabled.isChecked,
                        is8Way = cb8Way.isChecked,
                        radiusDp = radiusDp.toFloat(),
                        deadZone = deadZonePct / 100f,
                        upKeyCode = if (isWasd) android.view.KeyEvent.KEYCODE_W else android.view.KeyEvent.KEYCODE_DPAD_UP,
                        downKeyCode = if (isWasd) android.view.KeyEvent.KEYCODE_S else android.view.KeyEvent.KEYCODE_DPAD_DOWN,
                        leftKeyCode = if (isWasd) android.view.KeyEvent.KEYCODE_A else android.view.KeyEvent.KEYCODE_DPAD_LEFT,
                        rightKeyCode = if (isWasd) android.view.KeyEvent.KEYCODE_D else android.view.KeyEvent.KEYCODE_DPAD_RIGHT
                    )
                )
            }
            .setNegativeButton(R.string.action_cancel, null)
            .show()
    }

    fun showButtonEditor(
        activity: Activity,
        existing: OverlayButtonConfig?,
        onSave: (OverlayButtonConfig) -> Unit,
        onDelete: (() -> Unit)? = null
    ) {
        val pad = (16 * activity.resources.displayMetrics.density).toInt()
        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad / 2)
        }
        val catalog = OverlayLayoutConfig.KEY_CATALOG
        val currentIdx = existing?.let { btn ->
            catalog.indexOfFirst { opt ->
                (btn.mouseButton > 0 && opt.mouseButton == btn.mouseButton) ||
                    (btn.mouseButton == 0 && opt.mouseButton == 0 && opt.keyCode == btn.keyCode)
            }
        }?.takeIf { it >= 0 } ?: 0

        val etLabel = EditText(activity).apply {
            hint = "Button label (e.g. JUMP)"
            setText(existing?.label ?: catalog[currentIdx].defaultButtonLabel)
        }

        val spBinding = Spinner(activity).apply {
            adapter = ArrayAdapter(
                activity,
                android.R.layout.simple_spinner_dropdown_item,
                catalog.map { it.displayLabel }
            )
            setSelection(currentIdx)
        }

        val shapes = ButtonShape.entries
        val spShape = Spinner(activity).apply {
            adapter = ArrayAdapter(
                activity,
                android.R.layout.simple_spinner_dropdown_item,
                shapes.map { it.label }
            )
            setSelection(shapes.indexOf(existing?.shape ?: ButtonShape.CIRCLE).coerceAtLeast(0))
        }

        val palette = OverlayLayoutConfig.COLOR_PALETTE
        val spColor = Spinner(activity).apply {
            adapter = ArrayAdapter(
                activity,
                android.R.layout.simple_spinner_dropdown_item,
                palette.map { it.second }
            )
            val colorIdx = palette.indexOfFirst { it.first.equals(existing?.colorHex, ignoreCase = true) }
            setSelection(if (colorIdx >= 0) colorIdx else 0)
        }

        var sizeDp = (existing?.sizeDp ?: 56f).toInt().coerceIn(48, 96)
        val tvSize = TextView(activity).apply { text = "Button Size: ${sizeDp}dp (min 48dp)" }
        val sbSize = SeekBar(activity).apply {
            max = 96
            progress = sizeDp
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) {
                    sizeDp = p.coerceAtLeast(48)
                    tvSize.text = "Button Size: ${sizeDp}dp (min 48dp)"
                }
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) {}
            })
        }

        val cbToggle = CheckBox(activity).apply {
            text = "Toggle / Latch mode (tap to hold, tap again to release)"
            isChecked = existing?.isToggle ?: false
        }

        root.addView(TextView(activity).apply { text = "Label" })
        root.addView(etLabel)
        root.addView(TextView(activity).apply { text = "DOS Key / Mouse Action" })
        root.addView(spBinding)
        root.addView(TextView(activity).apply { text = "Shape" })
        root.addView(spShape)
        root.addView(TextView(activity).apply { text = "Accent Color" })
        root.addView(spColor)
        root.addView(tvSize)
        root.addView(sbSize)
        root.addView(cbToggle)

        val builder = AlertDialog.Builder(activity)
            .setTitle(if (existing == null) "Add Overlay Button" else "Edit Button: ${existing.label}")
            .setView(ScrollView(activity).apply { addView(root) })
            .setPositiveButton(R.string.action_save) { _, _ ->
                val chosen = catalog[spBinding.selectedItemPosition.coerceIn(0, catalog.lastIndex)]
                val chosenLabel = etLabel.text?.toString()?.trim()?.take(8).orEmpty()
                    .ifBlank { chosen.defaultButtonLabel }
                val updated = OverlayButtonConfig(
                    id = existing?.id ?: "custom_${System.currentTimeMillis()}",
                    label = chosenLabel,
                    xFraction = existing?.xFraction ?: 0.50f,
                    yFraction = existing?.yFraction ?: 0.45f,
                    sizeDp = sizeDp.toFloat(),
                    shape = shapes[spShape.selectedItemPosition.coerceIn(0, shapes.lastIndex)],
                    keyCode = chosen.keyCode,
                    unicodeChar = chosen.unicodeChar,
                    shift = chosen.shift,
                    ctrl = chosen.ctrl,
                    alt = chosen.alt,
                    mouseButton = chosen.mouseButton,
                    isToggle = cbToggle.isChecked,
                    colorHex = palette[spColor.selectedItemPosition.coerceIn(0, palette.lastIndex)].first
                )
                onSave(updated)
            }
            .setNegativeButton(R.string.action_cancel, null)

        if (existing != null && onDelete != null) {
            builder.setNeutralButton(R.string.action_delete) { _, _ -> onDelete() }
        }
        builder.show()
    }
}
