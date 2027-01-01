package com.example.ui.emulator

import android.app.Activity
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import com.example.R

data class VirtualMouseSettingsState(
    val mode: VirtualMouseMode,
    val defaultButtonOnStart: VirtualMouseButton,
    val currentlySetButton: VirtualMouseButton,
    val sensitivityXPercent: Int,
    val sensitivityYPercent: Int,
    val showCursor: Boolean
)

/**
 * In-emulator Virtual Mouse configuration dialog covering:
 * - Mode: Absolute, Relative, Hybrid Mouse (all 1-finger movable)
 * - Default Button: On Start (Left / Middle / Right)
 * - Currently Set Button (Left / Middle / Right)
 * - Sensitivity on Coordinate X & Y (20% - 300%)
 * - Cursor visibility toggle
 */
object VirtualMouseDialog {

    fun show(
        activity: Activity,
        initial: VirtualMouseSettingsState,
        onApply: (VirtualMouseSettingsState) -> Unit
    ) {
        val density = activity.resources.displayMetrics.density
        val pad = (16 * density).toInt()
        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad / 2)
        }

        val modes = VirtualMouseMode.entries
        var selectedMode = initial.mode
        val spMode = Spinner(activity).apply {
            adapter = ArrayAdapter(
                activity,
                android.R.layout.simple_spinner_dropdown_item,
                modes.map { it.displayName }
            )
            setSelection(modes.indexOf(initial.mode).coerceAtLeast(0))
            onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(parent: AdapterView<*>?, view: View?, pos: Int, id: Long) {
                    selectedMode = modes[pos.coerceIn(0, modes.lastIndex)]
                }
                override fun onNothingSelected(parent: AdapterView<*>?) {}
            }
        }

        val buttons = VirtualMouseButton.entries
        var selectedStartBtn = initial.defaultButtonOnStart
        val spStartBtn = Spinner(activity).apply {
            adapter = ArrayAdapter(
                activity,
                android.R.layout.simple_spinner_dropdown_item,
                buttons.map { it.displayName }
            )
            setSelection(buttons.indexOf(initial.defaultButtonOnStart).coerceAtLeast(0))
            onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(parent: AdapterView<*>?, view: View?, pos: Int, id: Long) {
                    selectedStartBtn = buttons[pos.coerceIn(0, buttons.lastIndex)]
                }
                override fun onNothingSelected(parent: AdapterView<*>?) {}
            }
        }

        var selectedCurrentBtn = initial.currentlySetButton
        val spCurrentBtn = Spinner(activity).apply {
            adapter = ArrayAdapter(
                activity,
                android.R.layout.simple_spinner_dropdown_item,
                buttons.map { it.displayName }
            )
            setSelection(buttons.indexOf(initial.currentlySetButton).coerceAtLeast(0))
            onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(parent: AdapterView<*>?, view: View?, pos: Int, id: Long) {
                    selectedCurrentBtn = buttons[pos.coerceIn(0, buttons.lastIndex)]
                }
                override fun onNothingSelected(parent: AdapterView<*>?) {}
            }
        }

        var sensX = initial.sensitivityXPercent.coerceIn(20, 300)
        val tvSensX = TextView(activity).apply { text = "Sensitivity Coordinate X: $sensX%" }
        val sbSensX = SeekBar(activity).apply {
            max = 300
            progress = sensX
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) {
                    sensX = p.coerceAtLeast(20)
                    tvSensX.text = "Sensitivity Coordinate X: $sensX%"
                }
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) {}
            })
        }

        var sensY = initial.sensitivityYPercent.coerceIn(20, 300)
        val tvSensY = TextView(activity).apply { text = "Sensitivity Coordinate Y: $sensY%" }
        val sbSensY = SeekBar(activity).apply {
            max = 300
            progress = sensY
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) {
                    sensY = p.coerceAtLeast(20)
                    tvSensY.text = "Sensitivity Coordinate Y: $sensY%"
                }
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) {}
            })
        }

        val btnResetXY = Button(activity).apply {
            text = "Reset X & Y Sensitivity to 100%"
            setOnClickListener {
                sensX = 100
                sensY = 100
                sbSensX.progress = 100
                sbSensY.progress = 100
                tvSensX.text = "Sensitivity Coordinate X: 100%"
                tvSensY.text = "Sensitivity Coordinate Y: 100%"
            }
        }

        val cbShowCursor = CheckBox(activity).apply {
            text = "Show Virtual Mouse Cursor (Relative & Hybrid)"
            isChecked = initial.showCursor
        }

        val hintText = TextView(activity).apply {
            textSize = 12f
            setPadding(0, (8 * density).toInt(), 0, 0)
            text = "Tip: Hybrid Mouse lets 1 finger tap anywhere to click directly, or drag smoothly with X/Y sensitivity. Double-tap and hold to drag-and-drop."
        }

        root.addView(TextView(activity).apply { text = "Virtual Mouse Mode (1-Finger)" })
        root.addView(spMode)
        root.addView(TextView(activity).apply {
            text = "Default Button (On Start)"
            setPadding(0, (8 * density).toInt(), 0, 0)
        })
        root.addView(spStartBtn)
        root.addView(TextView(activity).apply {
            text = "Currently Set Button (Tap Action)"
            setPadding(0, (8 * density).toInt(), 0, 0)
        })
        root.addView(spCurrentBtn)
        root.addView(tvSensX.apply { setPadding(0, (10 * density).toInt(), 0, 0) })
        root.addView(sbSensX)
        root.addView(tvSensY.apply { setPadding(0, (6 * density).toInt(), 0, 0) })
        root.addView(sbSensY)
        root.addView(btnResetXY)
        root.addView(cbShowCursor)
        root.addView(hintText)

        AlertDialog.Builder(activity)
            .setTitle(R.string.title_virtual_mouse)
            .setView(ScrollView(activity).apply { addView(root) })
            .setPositiveButton(R.string.action_save) { _, _ ->
                onApply(
                    VirtualMouseSettingsState(
                        mode = selectedMode,
                        defaultButtonOnStart = selectedStartBtn,
                        currentlySetButton = selectedCurrentBtn,
                        sensitivityXPercent = sensX,
                        sensitivityYPercent = sensY,
                        showCursor = cbShowCursor.isChecked
                    )
                )
            }
            .setNegativeButton(R.string.action_cancel, null)
            .show()
    }
}
