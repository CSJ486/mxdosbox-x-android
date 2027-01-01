package com.example.ui.profile

import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.ArrayAdapter
import android.widget.Spinner
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.example.MXDosBoxApplication
import com.example.R
import com.example.data.db.DosProfileEntity
import com.example.data.mgc.MgcExportAssetSelection
import com.example.data.mgc.MgcFilenameUtil
import com.example.databinding.ActivityProfileEditorBinding
import com.example.ui.common.SystemBarInsetsHelper
import com.example.ui.mgc.MgcUiHelper
import kotlinx.coroutines.launch

class ProfileEditorActivity : AppCompatActivity() {

    private lateinit var binding: ActivityProfileEditorBinding
    private val app by lazy { application as MXDosBoxApplication }
    private val repo by lazy { app.container.repository }
    private var editingProfile: DosProfileEntity? = null
    private var pendingExportAssets: List<MgcExportAssetSelection> = emptyList()

    private val exportMgcLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument(MgcFilenameUtil.MGC_MIME_TYPE)
    ) { uri: Uri? ->
        val profile = editingProfile ?: return@registerForActivityResult
        val assets = pendingExportAssets
        pendingExportAssets = emptyList()
        if (uri != null) {
            MgcUiHelper.executeExportToUri(
                activity = this,
                profile = profile,
                destUri = uri,
                selectedAssets = assets,
                mgcRepo = app.container.mgcRepository
            )
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityProfileEditorBinding.inflate(layoutInflater)
        setContentView(binding.root)
        SystemBarInsetsHelper.applyBlackSystemBarInsets(this, binding.root)

        binding.toolbar.setNavigationOnClickListener { finish() }
        bindSpinner(binding.spinnerGroup, R.array.profile_groups)
        bindSpinner(binding.spinnerMachine, R.array.dosbox_machines)
        bindSpinner(binding.spinnerCpuType, R.array.dosbox_cpu_types)
        bindSpinner(binding.spinnerCpuCore, R.array.dosbox_cpu_cores)
        bindSpinner(binding.spinnerCycles, R.array.dosbox_cycle_presets)
        bindSpinner(binding.spinnerSound, R.array.dosbox_sbtypes)
        bindSpinner(binding.spinnerScaler, R.array.dosbox_scalers)

        val profileId = intent.getLongExtra(EXTRA_PROFILE_ID, -1L)
        if (profileId > 0L) {
            lifecycleScope.launch {
                val p = repo.getProfile(profileId) ?: return@launch
                editingProfile = p
                populate(p)
                binding.btnExportMgc.visibility = View.VISIBLE
            }
        } else {
            selectValue(binding.spinnerCycles, app.container.preferences.defaultCyclesPreset)
            binding.swSecureMode.isChecked = app.container.preferences.defaultSecureMode
        }

        binding.btnSaveProfile.setOnClickListener { save() }
        binding.btnExportMgc.setOnClickListener {
            val profile = editingProfile ?: return@setOnClickListener
            MgcUiHelper.showExportDialog(
                activity = this,
                profile = profile,
                repo = repo,
                mgcRepo = app.container.mgcRepository,
                prefs = app.container.preferences
            ) { defaultFilename, selectedAssets ->
                pendingExportAssets = selectedAssets
                exportMgcLauncher.launch(defaultFilename)
            }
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

    private fun populate(p: DosProfileEntity) {
        binding.etName.setText(p.name)
        binding.etBadge.setText(p.badgeLabel)
        binding.etDesc.setText(p.description)
        binding.etMemory.setText(p.memoryMb.toString())
        binding.swSecureMode.isChecked = p.secureMode
        selectValue(binding.spinnerGroup, p.groupName)
        selectValue(binding.spinnerMachine, p.machine)
        selectValue(binding.spinnerCpuType, p.cpuType)
        selectValue(binding.spinnerCpuCore, p.cpuCore)
        selectValue(binding.spinnerCycles, p.cpuCycles)
        selectValue(binding.spinnerSound, p.soundDevice)
        selectValue(binding.spinnerScaler, p.scaler)
        when (p.badgeColorHex.uppercase()) {
            "#4ADE80" -> binding.rbGreen.isChecked = true
            "#38BDF8" -> binding.rbCyan.isChecked = true
            "#F87171" -> binding.rbRed.isChecked = true
            else -> binding.rbAmber.isChecked = true
        }
    }

    private fun save() {
        val name = binding.etName.text?.toString()?.trim().orEmpty()
        if (name.isEmpty()) {
            binding.etName.error = getString(R.string.msg_name_required)
            return
        }
        val memMb = binding.etMemory.text?.toString()?.toIntOrNull()?.coerceIn(1, 512) ?: 16
        val badge = binding.etBadge.text?.toString()?.trim()?.uppercase()?.take(4).orEmpty().ifBlank { "DOS" }
        val colorHex = when {
            binding.rbGreen.isChecked -> "#4ADE80"
            binding.rbCyan.isChecked -> "#38BDF8"
            binding.rbRed.isChecked -> "#F87171"
            else -> "#FFB300"
        }
        val machine = binding.spinnerMachine.selectedItem?.toString() ?: "svga_s3"
        val base = editingProfile ?: DosProfileEntity(name = name)
        val updated = base.copy(
            name = name,
            badgeLabel = badge,
            badgeColorHex = colorHex,
            groupName = binding.spinnerGroup.selectedItem?.toString() ?: "General",
            description = binding.etDesc.text?.toString()?.trim().orEmpty(),
            machine = machine,
            videoAdapter = machine,
            cpuType = binding.spinnerCpuType.selectedItem?.toString() ?: "auto",
            cpuCore = binding.spinnerCpuCore.selectedItem?.toString() ?: "auto",
            cpuCycles = binding.spinnerCycles.selectedItem?.toString() ?: "auto",
            memoryMb = memMb,
            soundDevice = binding.spinnerSound.selectedItem?.toString() ?: "sb16",
            scaler = binding.spinnerScaler.selectedItem?.toString() ?: "normal2x",
            secureMode = binding.swSecureMode.isChecked
        )

        lifecycleScope.launch {
            if (editingProfile == null) {
                repo.createProfile(updated)
            } else {
                repo.updateProfile(updated)
            }
            Toast.makeText(this@ProfileEditorActivity, R.string.msg_profile_saved, Toast.LENGTH_SHORT).show()
            finish()
        }
    }

    companion object {
        const val EXTRA_PROFILE_ID = "extra_profile_id"
    }
}
