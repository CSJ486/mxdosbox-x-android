package com.example.ui.config

import android.os.Bundle
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Spinner
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.example.MXDosBoxApplication
import com.example.R
import com.example.data.config.ConfigIssue
import com.example.data.config.DosBoxConfig
import com.example.data.db.DosProfileEntity
import com.example.databinding.ActivityConfigEditorBinding
import com.example.ui.common.SystemBarInsetsHelper
import com.google.android.material.tabs.TabLayout
import kotlinx.coroutines.launch

class ConfigEditorActivity : AppCompatActivity() {

    private lateinit var binding: ActivityConfigEditorBinding
    private val app by lazy { application as MXDosBoxApplication }
    private val repo by lazy { app.container.repository }

    private var profile: DosProfileEntity? = null
    private var config: DosBoxConfig = DosBoxConfig()
    private var currentTab = 0

    private val sectionViews by lazy {
        listOf(
            binding.secDosbox,
            binding.secCpu,
            binding.secVideo,
            binding.secAudio,
            binding.secInput,
            binding.secAutoexec,
            binding.secRaw
        )
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityConfigEditorBinding.inflate(layoutInflater)
        setContentView(binding.root)
        SystemBarInsetsHelper.applyBlackSystemBarInsets(this, binding.root)

        binding.toolbar.setNavigationOnClickListener { finish() }

        val tabTitles = listOf(
            R.string.cfg_tab_dosbox, R.string.cfg_tab_cpu, R.string.cfg_tab_video,
            R.string.cfg_tab_audio, R.string.cfg_tab_input, R.string.cfg_tab_autoexec,
            R.string.cfg_tab_raw
        )
        tabTitles.forEach { binding.configTabs.addTab(binding.configTabs.newTab().setText(it)) }

        bindSpinner(binding.spCfgMachine, R.array.dosbox_machines)
        bindSpinner(binding.spCfgCore, R.array.dosbox_cpu_cores)
        bindSpinner(binding.spCfgCputype, R.array.dosbox_cpu_types)
        bindSpinner(binding.spCfgCyclesPreset, R.array.dosbox_cycle_presets)
        bindSpinner(binding.spCfgScaler, R.array.dosbox_scalers)
        bindSpinner(binding.spCfgSbtype, R.array.dosbox_sbtypes)
        bindSpinner(binding.spCfgMidi, R.array.dosbox_mididevices)
        bindSpinner(binding.spCfgKbd, R.array.dosbox_keyboard_layouts)
        bindSpinner(binding.spCfgJoystick, R.array.dosbox_joystick_types)

        binding.spCfgCyclesPreset.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, pos: Int, id: Long) {
                binding.etCfgCyclesCustom.setText(binding.spCfgCyclesPreset.selectedItem?.toString().orEmpty())
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        binding.configTabs.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: TabLayout.Tab) {
                if (currentTab == 6) {
                    // Coming off Raw editor: re-parse
                    config = DosBoxConfig.parse(binding.etCfgRaw.text?.toString().orEmpty())
                    bindConfigToUi()
                } else {
                    collectUiToConfig()
                }
                currentTab = tab.position
                sectionViews.forEachIndexed { idx, v ->
                    v.visibility = if (idx == currentTab) View.VISIBLE else View.GONE
                }
                if (currentTab == 6) {
                    binding.etCfgRaw.setText(config.serialize())
                }
            }
            override fun onTabUnselected(tab: TabLayout.Tab) {}
            override fun onTabReselected(tab: TabLayout.Tab) {}
        })

        val profileId = intent.getLongExtra(EXTRA_PROFILE_ID, -1L)
        lifecycleScope.launch {
            val loaded = repo.getProfile(profileId) ?: return@launch
            profile = loaded
            binding.toolbar.subtitle = loaded.name
            config = repo.loadConfig(loaded)
            bindConfigToUi()
        }

        binding.btnCfgSave.setOnClickListener { saveConfig() }
        binding.btnCfgBackup.setOnClickListener {
            val p = profile ?: return@setOnClickListener
            lifecycleScope.launch {
                repo.backupConfig(p)
                    .onSuccess { Toast.makeText(this@ConfigEditorActivity, R.string.msg_conf_backup_ok, Toast.LENGTH_SHORT).show() }
                    .onFailure { Toast.makeText(this@ConfigEditorActivity, it.message, Toast.LENGTH_LONG).show() }
            }
        }
        binding.btnCfgRestore.setOnClickListener {
            val p = profile ?: return@setOnClickListener
            lifecycleScope.launch {
                repo.restoreBackup(p).onSuccess { restored ->
                    if (restored) {
                        config = repo.loadConfig(p)
                        bindConfigToUi()
                        Toast.makeText(this@ConfigEditorActivity, R.string.msg_conf_restore_ok, Toast.LENGTH_SHORT).show()
                    } else {
                        Toast.makeText(this@ConfigEditorActivity, R.string.msg_conf_no_backup, Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
        binding.btnCfgReset.setOnClickListener {
            val p = profile ?: return@setOnClickListener
            AlertDialog.Builder(this)
                .setTitle(R.string.dialog_reset_conf_title)
                .setMessage(R.string.dialog_reset_conf_msg)
                .setPositiveButton(R.string.action_reset_defaults) { _, _ ->
                    lifecycleScope.launch {
                        repo.backupConfig(p)
                        val drives = repo.getDrives(p.id)
                        config = DosBoxConfig.createDefault(p, drives)
                        bindConfigToUi()
                        Toast.makeText(this@ConfigEditorActivity, R.string.msg_conf_saved, Toast.LENGTH_SHORT).show()
                    }
                }
                .setNegativeButton(R.string.action_cancel, null)
                .show()
        }
    }

    private fun bindSpinner(spinner: Spinner, arrayRes: Int) {
        spinner.adapter = ArrayAdapter.createFromResource(
            this, arrayRes, android.R.layout.simple_spinner_dropdown_item
        )
    }

    private fun selectValue(spinner: Spinner, value: String) {
        val adapter = spinner.adapter
        for (i in 0 until adapter.count) {
            if (adapter.getItem(i)?.toString().equals(value, ignoreCase = true)) {
                spinner.setSelection(i)
                return
            }
        }
    }

    private fun bindConfigToUi() {
        selectValue(binding.spCfgMachine, config.get("dosbox", "machine", "svga_s3"))
        binding.etCfgMemsize.setText(config.get("dosbox", "memsize", "16"))
        binding.swCfgSecuremode.isChecked = config.get("dosbox", "securemode", "true").toBoolean()

        selectValue(binding.spCfgCore, config.get("cpu", "core", "auto"))
        selectValue(binding.spCfgCputype, config.get("cpu", "cputype", "auto"))
        val cycles = config.get("cpu", "cycles", "auto")
        selectValue(binding.spCfgCyclesPreset, cycles)
        binding.etCfgCyclesCustom.setText(cycles)
        binding.swCfgXms.isChecked = config.get("dos", "xms", "true").toBoolean()
        binding.swCfgEms.isChecked = config.get("dos", "ems", "true").toBoolean()
        binding.swCfgUmb.isChecked = config.get("dos", "umb", "true").toBoolean()

        selectValue(binding.spCfgScaler, config.get("render", "scaler", "normal2x"))
        binding.swCfgAspect.isChecked = config.get("render", "aspect", "true").toBoolean()
        binding.swCfgVsync.isChecked = config.get("sdl", "vsync", "false").toBoolean()
        binding.etCfgOutput.setText(config.get("sdl", "output", "surface"))
        binding.etCfgFrameskip.setText(config.get("render", "frameskip", "0"))

        selectValue(binding.spCfgSbtype, config.get("sblaster", "sbtype", "sb16"))
        binding.swCfgPcspeaker.isChecked = config.get("speaker", "pcspeaker", "true").toBoolean()
        binding.swCfgGus.isChecked = config.get("gus", "gus", "false").toBoolean()
        binding.swCfgNosound.isChecked = config.get("mixer", "nosound", "false").toBoolean()
        selectValue(binding.spCfgMidi, config.get("midi", "mididevice", "none"))

        selectValue(binding.spCfgKbd, config.get("dos", "keyboardlayout", "auto"))
        selectValue(binding.spCfgJoystick, config.get("joystick", "joysticktype", "auto"))
        binding.etCfgCountry.setText(config.get("dos", "country", ""))
        binding.etCfgSensitivity.setText(config.get("sdl", "sensitivity", "100"))

        binding.etCfgAutoexec.setText(config.autoexecLines.joinToString("\n"))
        binding.etCfgRaw.setText(config.serialize())
        binding.tvUnknownKeysBadge.text = getString(R.string.label_unknown_preserved, config.countUnknownKeys())
    }

    private fun collectUiToConfig() {
        config.set("dosbox", "machine", binding.spCfgMachine.selectedItem?.toString() ?: "svga_s3")
        config.set("dosbox", "memsize", binding.etCfgMemsize.text?.toString()?.trim().orEmpty().ifBlank { "16" })
        config.set("dosbox", "securemode", binding.swCfgSecuremode.isChecked.toString())

        config.set("cpu", "core", binding.spCfgCore.selectedItem?.toString() ?: "auto")
        config.set("cpu", "cputype", binding.spCfgCputype.selectedItem?.toString() ?: "auto")
        val customCycles = binding.etCfgCyclesCustom.text?.toString()?.trim().orEmpty()
        config.set("cpu", "cycles", customCycles.ifBlank { binding.spCfgCyclesPreset.selectedItem?.toString() ?: "auto" })
        config.set("dos", "xms", binding.swCfgXms.isChecked.toString())
        config.set("dos", "ems", binding.swCfgEms.isChecked.toString())
        config.set("dos", "umb", binding.swCfgUmb.isChecked.toString())

        config.set("render", "scaler", binding.spCfgScaler.selectedItem?.toString() ?: "normal2x")
        config.set("render", "aspect", binding.swCfgAspect.isChecked.toString())
        config.set("sdl", "vsync", binding.swCfgVsync.isChecked.toString())
        config.set("sdl", "output", binding.etCfgOutput.text?.toString()?.trim().orEmpty().ifBlank { "surface" })
        config.set("render", "frameskip", binding.etCfgFrameskip.text?.toString()?.trim().orEmpty().ifBlank { "0" })

        config.set("sblaster", "sbtype", binding.spCfgSbtype.selectedItem?.toString() ?: "sb16")
        config.set("speaker", "pcspeaker", binding.swCfgPcspeaker.isChecked.toString())
        config.set("gus", "gus", binding.swCfgGus.isChecked.toString())
        config.set("mixer", "nosound", binding.swCfgNosound.isChecked.toString())
        config.set("midi", "mididevice", binding.spCfgMidi.selectedItem?.toString() ?: "none")

        config.set("dos", "keyboardlayout", binding.spCfgKbd.selectedItem?.toString() ?: "auto")
        config.set("joystick", "joysticktype", binding.spCfgJoystick.selectedItem?.toString() ?: "auto")
        val country = binding.etCfgCountry.text?.toString()?.trim().orEmpty()
        if (country.isNotEmpty()) config.set("dos", "country", country)
        config.set("sdl", "sensitivity", binding.etCfgSensitivity.text?.toString()?.trim().orEmpty().ifBlank { "100" })

        config.autoexecLines = binding.etCfgAutoexec.text?.toString().orEmpty()
            .lines().toMutableList()
    }

    private fun saveConfig() {
        val p = profile ?: return
        if (currentTab == 6) {
            val raw = binding.etCfgRaw.text?.toString().orEmpty()
            val parsed = DosBoxConfig.parse(raw)
            val errors = parsed.validate().filter { it.severity == ConfigIssue.Severity.ERROR }
            if (errors.isNotEmpty()) {
                Toast.makeText(this, getString(R.string.msg_conf_invalid_syntax, errors.first().message), Toast.LENGTH_LONG).show()
                return
            }
            lifecycleScope.launch {
                repo.saveRawConfig(p, raw)
                    .onSuccess {
                        config = it
                        binding.tvUnknownKeysBadge.text = getString(R.string.label_unknown_preserved, it.countUnknownKeys())
                        Toast.makeText(this@ConfigEditorActivity, R.string.msg_conf_saved, Toast.LENGTH_SHORT).show()
                    }
                    .onFailure {
                        Toast.makeText(this@ConfigEditorActivity, it.message, Toast.LENGTH_LONG).show()
                    }
            }
        } else {
            collectUiToConfig()
            val errors = config.validate().filter { it.severity == ConfigIssue.Severity.ERROR }
            if (errors.isNotEmpty()) {
                Toast.makeText(this, getString(R.string.msg_conf_invalid_syntax, errors.first().message), Toast.LENGTH_LONG).show()
                return
            }
            lifecycleScope.launch {
                repo.saveConfig(p, config)
                    .onSuccess {
                        Toast.makeText(this@ConfigEditorActivity, R.string.msg_conf_saved, Toast.LENGTH_SHORT).show()
                        finish()
                    }
                    .onFailure {
                        Toast.makeText(this@ConfigEditorActivity, it.message, Toast.LENGTH_LONG).show()
                    }
            }
        }
    }

    companion object {
        const val EXTRA_PROFILE_ID = "extra_profile_id"
    }
}
