package com.example.ui.wizard

import android.os.Bundle
import android.view.View
import android.widget.ArrayAdapter
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.example.MXDosBoxApplication
import com.example.R
import com.example.data.db.DosProfileEntity
import com.example.databinding.ActivitySetupWizardBinding
import com.example.nativebridge.NativeBridge
import com.example.ui.common.SystemBarInsetsHelper
import kotlinx.coroutines.launch

class SetupWizardActivity : AppCompatActivity() {

    private lateinit var binding: ActivitySetupWizardBinding
    private val app by lazy { application as MXDosBoxApplication }
    private var step = 1

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySetupWizardBinding.inflate(layoutInflater)
        setContentView(binding.root)
        SystemBarInsetsHelper.applyBlackSystemBarInsets(this, binding.root)

        binding.spinnerWizardMachine.adapter = ArrayAdapter.createFromResource(
            this, R.array.dosbox_machines, android.R.layout.simple_spinner_dropdown_item
        )

        renderStep()

        binding.btnWizardSkip.setOnClickListener {
            app.container.preferences.firstRunCompleted = true
            finish()
        }

        binding.btnWizardNext.setOnClickListener {
            when (step) {
                1 -> {
                    step = 2
                    renderStep()
                }
                2 -> {
                    lifecycleScope.launch {
                        val name = binding.etWizardName.text?.toString()?.trim().orEmpty()
                            .ifBlank { "Default DOS Machine" }
                        val mem = binding.etWizardMem.text?.toString()?.toIntOrNull()?.coerceIn(1, 512) ?: 16
                        val machine = binding.spinnerWizardMachine.selectedItem?.toString() ?: "svga_s3"
                        val secure = binding.swWizardSecure.isChecked
                        val existing = app.container.repository.countProfiles()
                        if (existing == 0) {
                            app.container.repository.createProfile(
                                DosProfileEntity(
                                    name = name,
                                    badgeLabel = "DOS",
                                    badgeColorHex = "#FFB300",
                                    groupName = "General",
                                    description = "Safe default DOSBox-X profile created by Setup Wizard (no copyrighted OS/games bundled).",
                                    machine = machine,
                                    videoAdapter = machine,
                                    memoryMb = mem,
                                    secureMode = secure
                                )
                            )
                        }
                        step = 3
                        renderStep()
                    }
                }
                else -> {
                    app.container.preferences.firstRunCompleted = true
                    finish()
                }
            }
        }
    }

    private fun renderStep() {
        binding.wizardProgress.progress = step
        binding.step1Container.visibility = if (step == 1) View.VISIBLE else View.GONE
        binding.step2Container.visibility = if (step == 2) View.VISIBLE else View.GONE
        binding.step3Container.visibility = if (step == 3) View.VISIBLE else View.GONE
        binding.btnWizardNext.setText(if (step == 3) R.string.action_finish else R.string.action_continue)

        if (step == 3) {
            val caps = NativeBridge.getCapabilities()
            val sb = StringBuilder()
            sb.appendLine("Core Loaded: ${caps.coreLoaded}")
            sb.appendLine("Primary ABI: ${caps.primaryAbi}")
            sb.appendLine("Upstream Ref: ${caps.upstreamRevision}")
            sb.appendLine("SDL2 Ref: ${caps.sdlVersion}")
            sb.appendLine()
            sb.appendLine("Shared Libraries:")
            caps.libraryStatuses.forEach { st ->
                val state = if (st.loaded) "OK" else "MISSING (${st.errorMessage})"
                sb.appendLine(" • lib${st.libraryName}.so → $state")
            }
            binding.tvWizardNativeReport.text = sb.toString()
        }
    }
}
