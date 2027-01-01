package com.example.ui.settings

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.example.MXDosBoxApplication
import com.example.R
import com.example.data.saf.SafStorageManager
import com.example.databinding.ActivitySettingsBinding
import com.example.nativebridge.NativeBridge
import com.example.ui.about.AboutActivity
import com.example.ui.common.SystemBarInsetsHelper
import com.example.ui.diagnostics.DiagnosticsActivity
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class SettingsActivity : AppCompatActivity() {

    private lateinit var binding: ActivitySettingsBinding
    private val app by lazy { application as MXDosBoxApplication }
    private val prefs by lazy { app.container.preferences }
    private val storage by lazy { app.container.storageManager }

    private val pickDefaultFolderLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { uri: Uri? ->
        if (uri != null) {
            storage.takePersistablePermission(uri, writeAccess = true)
            prefs.defaultDosFolderUri = uri.toString()
            updateDefaultFolderLabel()
            updateStorageInfo()
            Toast.makeText(
                this,
                "Default SAF folder set: ${storage.getTreeDisplayName(uri)}",
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)
        SystemBarInsetsHelper.applyBlackSystemBarInsets(this, binding.root)

        binding.toolbar.setNavigationOnClickListener { finish() }

        setupSpinner(binding.spSetTheme, R.array.theme_entries, R.array.theme_values, prefs.themeMode) { v ->
            if (v != prefs.themeMode) {
                prefs.themeMode = v
                prefs.applyTheme()
            }
        }
        binding.swSetConfirmExit.isChecked = prefs.confirmBeforeExit
        binding.swSetConfirmExit.setOnCheckedChangeListener { _, c -> prefs.confirmBeforeExit = c }
        binding.swSetRestoreLast.isChecked = prefs.restoreLastProfile
        binding.swSetRestoreLast.setOnCheckedChangeListener { _, c -> prefs.restoreLastProfile = c }

        setupSpinner(binding.spSetSort, R.array.sort_entries, R.array.sort_values, prefs.sortOrder) { v ->
            prefs.sortOrder = v
        }
        binding.sbSetRecent.progress = prefs.recentListLimit
        binding.tvSetRecentLabel.text = "Recent list size: ${prefs.recentListLimit}"
        binding.sbSetRecent.setOnSeekBarChangeListener(simpleSeek { p ->
            val v = p.coerceAtLeast(5)
            prefs.recentListLimit = v
            binding.tvSetRecentLabel.text = "Recent list size: $v"
        })

        setupSpinner(binding.spSetVkbdStyle, R.array.vkbd_style_entries, R.array.vkbd_style_values, prefs.keyboardStyle) {
            prefs.keyboardStyle = it
        }
        setupSpinner(binding.spSetModBehavior, R.array.modifier_behavior_entries, R.array.modifier_behavior_values, prefs.modifierBehavior) {
            prefs.modifierBehavior = it
        }
        binding.sbSetVkbdOpacity.progress = prefs.keyboardOpacity
        binding.tvSetVkbdOpacity.text = "Opacity: ${prefs.keyboardOpacity}%"
        binding.sbSetVkbdOpacity.setOnSeekBarChangeListener(simpleSeek { p ->
            val v = p.coerceAtLeast(30)
            prefs.keyboardOpacity = v
            binding.tvSetVkbdOpacity.text = "Opacity: $v%"
        })
        binding.sbSetVkbdHeight.progress = prefs.keyboardHeightPercent
        binding.tvSetVkbdHeight.text = "Keyboard Height: ${prefs.keyboardHeightPercent}%"
        binding.sbSetVkbdHeight.setOnSeekBarChangeListener(simpleSeek { p ->
            val v = p.coerceAtLeast(22)
            prefs.keyboardHeightPercent = v
            binding.tvSetVkbdHeight.text = "Keyboard Height: $v%"
        })
        binding.swSetVkbdAutoshow.isChecked = prefs.keyboardAutoShow
        binding.swSetVkbdAutoshow.setOnCheckedChangeListener { _, c -> prefs.keyboardAutoShow = c }
        binding.swSetVkbdRepeat.isChecked = prefs.keyboardRepeatEnabled
        binding.swSetVkbdRepeat.setOnCheckedChangeListener { _, c -> prefs.keyboardRepeatEnabled = c }

        binding.swSetGamepadOverlay.isChecked = prefs.gamepadOverlayEnabled
        binding.swSetGamepadOverlay.setOnCheckedChangeListener { _, c -> prefs.gamepadOverlayEnabled = c }
        binding.sbSetGamepadOpacity.progress = prefs.gamepadOverlayOpacity
        binding.tvSetGamepadOpacity.text = "Overlay Opacity: ${prefs.gamepadOverlayOpacity}%"
        binding.sbSetGamepadOpacity.setOnSeekBarChangeListener(simpleSeek { p ->
            val v = p.coerceAtLeast(25)
            prefs.gamepadOverlayOpacity = v
            binding.tvSetGamepadOpacity.text = "Overlay Opacity: $v%"
        })
        binding.swSetHapticEnabled.isChecked = prefs.hapticFeedbackEnabled
        binding.swSetHapticEnabled.setOnCheckedChangeListener { _, c -> prefs.hapticFeedbackEnabled = c }
        setupSpinner(
            binding.spSetHapticStrength,
            R.array.haptic_strength_entries,
            R.array.haptic_strength_values,
            prefs.hapticFeedbackStrength
        ) { prefs.hapticFeedbackStrength = it }

        setupSpinner(binding.spSetMouseMode, R.array.mouse_mode_entries, R.array.mouse_mode_values, prefs.mouseMode) {
            prefs.mouseMode = it
        }
        setupSpinner(
            binding.spSetDefaultMouseBtn,
            R.array.mouse_button_entries,
            R.array.mouse_button_values,
            prefs.defaultMouseButton
        ) {
            prefs.defaultMouseButton = it
        }
        binding.sbSetMouseSensX.progress = prefs.mouseSensitivityX
        binding.tvSetMouseSensX.text = "Sensitivity Coordinate X: ${prefs.mouseSensitivityX}%"
        binding.sbSetMouseSensX.setOnSeekBarChangeListener(simpleSeek { p ->
            val v = p.coerceIn(20, 300)
            prefs.mouseSensitivityX = v
            prefs.mouseSensitivity = ((v + prefs.mouseSensitivityY) / 2).coerceIn(20, 250)
            binding.tvSetMouseSensX.text = "Sensitivity Coordinate X: $v%"
        })
        binding.sbSetMouseSensY.progress = prefs.mouseSensitivityY
        binding.tvSetMouseSensY.text = "Sensitivity Coordinate Y: ${prefs.mouseSensitivityY}%"
        binding.sbSetMouseSensY.setOnSeekBarChangeListener(simpleSeek { p ->
            val v = p.coerceIn(20, 300)
            prefs.mouseSensitivityY = v
            prefs.mouseSensitivity = ((prefs.mouseSensitivityX + v) / 2).coerceIn(20, 250)
            binding.tvSetMouseSensY.text = "Sensitivity Coordinate Y: $v%"
        })
        binding.swSetMouseBar.isChecked = prefs.virtualMouseBarVisible
        binding.swSetMouseBar.setOnCheckedChangeListener { _, c -> prefs.virtualMouseBarVisible = c }
        binding.swSetVirtualCursor.isChecked = prefs.showVirtualMouseCursor
        binding.swSetVirtualCursor.setOnCheckedChangeListener { _, c -> prefs.showVirtualMouseCursor = c }
        binding.swSetDoubleTap.isChecked = prefs.doubleTapAsClick
        binding.swSetDoubleTap.setOnCheckedChangeListener { _, c -> prefs.doubleTapAsClick = c }
        binding.swSetTwoFinger.isChecked = prefs.twoFingerRightClick
        binding.swSetTwoFinger.setOnCheckedChangeListener { _, c -> prefs.twoFingerRightClick = c }

        setupSpinner(binding.spSetOrientation, R.array.orientation_entries, R.array.orientation_values, prefs.orientationMode) {
            prefs.orientationMode = it
        }
        setupSpinner(binding.spSetScaling, R.array.scaling_entries, R.array.scaling_values, prefs.scalingMode) {
            prefs.scalingMode = it
        }
        binding.swSetAspect.isChecked = prefs.keepAspectRatio
        binding.swSetAspect.setOnCheckedChangeListener { _, c -> prefs.keepAspectRatio = c }
        binding.swSetEmuToolbar.isChecked = prefs.showToolbarInEmulator
        binding.swSetEmuToolbar.setOnCheckedChangeListener { _, c -> prefs.showToolbarInEmulator = c }

        binding.sbSetVolume.progress = prefs.masterVolume
        binding.tvSetVolume.text = "Master volume: ${prefs.masterVolume}%"
        binding.sbSetVolume.setOnSeekBarChangeListener(simpleSeek { p ->
            prefs.masterVolume = p
            binding.tvSetVolume.text = "Master volume: $p%"
            NativeBridge.setMasterVolume(p, prefs.audioMuted)
        })
        binding.swSetMute.isChecked = prefs.audioMuted
        binding.swSetMute.setOnCheckedChangeListener { _, c ->
            prefs.audioMuted = c
            NativeBridge.setMasterVolume(prefs.masterVolume, c)
        }
        binding.swSetAudioFocus.isChecked = prefs.pauseOnAudioFocusLoss
        binding.swSetAudioFocus.setOnCheckedChangeListener { _, c -> prefs.pauseOnAudioFocusLoss = c }

        setupSpinner(binding.spSetCycles, R.array.dosbox_cycle_presets, R.array.dosbox_cycle_presets, prefs.defaultCyclesPreset) {
            prefs.defaultCyclesPreset = it
        }

        updateDefaultFolderLabel()
        binding.btnSetDefaultFolder.setOnClickListener {
            val initial = prefs.defaultDosFolderUri.takeIf { it.isNotBlank() }?.let { Uri.parse(it) }
            pickDefaultFolderLauncher.launch(initial)
        }
        binding.btnSetClearDefaultFolder.setOnClickListener {
            prefs.defaultDosFolderUri = ""
            updateDefaultFolderLabel()
            Toast.makeText(this, "Default DOS folder cleared", Toast.LENGTH_SHORT).show()
        }

        updateStorageInfo()
        binding.btnSetClearCache.setOnClickListener {
            val freed = storage.clearStagedCache()
            Toast.makeText(
                this,
                getString(R.string.msg_cache_cleared, SafStorageManager.formatBytes(freed)),
                Toast.LENGTH_SHORT
            ).show()
            updateStorageInfo()
        }

        binding.swSetSecureDefault.isChecked = prefs.defaultSecureMode
        binding.swSetSecureDefault.setOnCheckedChangeListener { _, c -> prefs.defaultSecureMode = c }

        binding.swSetMgcAssets.isChecked = prefs.mgcIncludeAssetsDefault
        binding.swSetMgcAssets.setOnCheckedChangeListener { _, c -> prefs.mgcIncludeAssetsDefault = c }
        setupSpinner(binding.spSetMgcConflict, R.array.mgc_conflict_entries, R.array.mgc_conflict_values, prefs.mgcConflictPolicy) {
            prefs.mgcConflictPolicy = it
        }
        binding.sbSetMgcMaxSize.progress = prefs.mgcMaxPackageMb
        binding.tvSetMgcMaxSize.text = "Max .mgc package size: ${prefs.mgcMaxPackageMb} MB"
        binding.sbSetMgcMaxSize.setOnSeekBarChangeListener(simpleSeek { p ->
            val v = p.coerceIn(32, 2048)
            prefs.mgcMaxPackageMb = v
            binding.tvSetMgcMaxSize.text = "Max .mgc package size: $v MB"
        })
        binding.swSetMgcHistory.isChecked = prefs.mgcHistoryEnabled
        binding.swSetMgcHistory.setOnCheckedChangeListener { _, c -> prefs.mgcHistoryEnabled = c }

        binding.btnSetMgcViewHistory.setOnClickListener { showMgcHistoryDialog() }
        binding.btnSetMgcClearHistory.setOnClickListener {
            lifecycleScope.launch {
                app.container.mgcRepository.clearHistory()
                Toast.makeText(this@SettingsActivity, R.string.msg_mgc_history_cleared, Toast.LENGTH_SHORT).show()
            }
        }

        binding.btnSetDiagnostics.setOnClickListener {
            startActivity(Intent(this, DiagnosticsActivity::class.java))
        }
        binding.btnSetAbout.setOnClickListener {
            startActivity(Intent(this, AboutActivity::class.java))
        }
    }

    private fun showMgcHistoryDialog() {
        lifecycleScope.launch {
            val entries = app.container.mgcRepository.getHistoryOnce(50)
            val msg = if (entries.isEmpty()) {
                "No MGC import, export, or validation history recorded."
            } else {
                val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)
                entries.joinToString("\n\n") { e ->
                    val status = if (e.success) "OK" else "FAIL"
                    "[${e.operation.uppercase()} • $status] ${fmt.format(Date(e.timestamp))}\n" +
                        "Profile: ${e.profileName.ifBlank { "-" }} | File: ${e.displayFilename}\n" +
                        e.detail
                }
            }
            AlertDialog.Builder(this@SettingsActivity)
                .setTitle("MGC History (Privacy-Safe)")
                .setMessage(msg)
                .setPositiveButton(R.string.action_ok, null)
                .show()
        }
    }

    private fun updateDefaultFolderLabel() {
        val raw = prefs.defaultDosFolderUri
        if (raw.isBlank()) {
            binding.tvSetDefaultDosFolder.setText(R.string.saf_default_folder_none)
        } else {
            val uri = runCatching { Uri.parse(raw) }.getOrNull()
            val name = if (uri != null) storage.getTreeDisplayName(uri) else raw
            val ok = storage.hasPersistedPermission(raw)
            val suffix = if (ok) "" else " (permission revoked)"
            binding.tvSetDefaultDosFolder.text = getString(R.string.saf_default_folder_set, "$name$suffix")
        }
    }

    private fun updateStorageInfo() {
        val avail = SafStorageManager.formatBytes(storage.getAvailableBytes())
        val staged = SafStorageManager.formatBytes(storage.getStagedBytes())
        val persisted = contentResolver.persistedUriPermissions.size
        binding.tvSetStorageInfo.text =
            "Available: $avail\nStaged/DOS Storage: $staged\nPersisted SAF Grants: $persisted"
    }

    private fun setupSpinner(
        spinner: Spinner,
        entriesRes: Int,
        valuesRes: Int,
        currentValue: String,
        onSelected: (String) -> Unit
    ) {
        val entries = resources.getStringArray(entriesRes)
        val values = resources.getStringArray(valuesRes)
        spinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, entries)
        spinner.setSelection(values.indexOf(currentValue).coerceAtLeast(0))
        spinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, pos: Int, id: Long) {
                onSelected(values[pos])
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }
    }

    private fun simpleSeek(onChange: (Int) -> Unit) = object : SeekBar.OnSeekBarChangeListener {
        override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
            if (fromUser) onChange(progress)
        }
        override fun onStartTrackingTouch(seekBar: SeekBar?) {}
        override fun onStopTrackingTouch(seekBar: SeekBar?) {}
    }
}
