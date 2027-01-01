package com.example.ui.diagnostics

import android.app.ActivityManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.example.BuildConfig
import com.example.MXDosBoxApplication
import com.example.R
import com.example.data.mgc.MgcFilenameUtil
import com.example.data.saf.SafStorageManager
import com.example.databinding.ActivityDiagnosticsBinding
import com.example.nativebridge.NativeBridge
import com.example.ui.common.SystemBarInsetsHelper
import kotlinx.coroutines.launch

class DiagnosticsActivity : AppCompatActivity() {

    private lateinit var binding: ActivityDiagnosticsBinding
    private val app by lazy { application as MXDosBoxApplication }

    private val validateMgcLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            binding.tvDiagMgcReport.setTextColor(ContextCompat.getColor(this, R.color.mx_text_primary))
            binding.tvDiagMgcReport.text = "Validating selected .mgc package (read-only)…"
            lifecycleScope.launch {
                val report = app.container.mgcRepository.inspectPackageFromUri(
                    uri = uri,
                    stageAssets = false,
                    recordValidateHistory = true
                )
                if (report.isValid && report.manifest != null && report.profilePayload != null) {
                    binding.tvDiagMgcReport.setTextColor(ContextCompat.getColor(this@DiagnosticsActivity, R.color.dos_green))
                    binding.tvDiagMgcReport.text = buildString {
                        appendLine("PASS: Valid .mgc profile package")
                        appendLine("Format: ${report.manifest.formatId} v${report.manifest.formatVersion}")
                        appendLine("Profile: ${report.profilePayload.name}")
                        appendLine("Source App: ${report.manifest.packageAppVersion} | DOSBox-X: ${report.manifest.dosboxXRevision}")
                        appendLine("Verified Entries (SHA-256): ${report.manifest.entries.size}")
                        appendLine("Relink-required drives: ${report.relinkRequiredDrives.size}")
                        if (report.warnings.isNotEmpty()) {
                            appendLine("Warnings:")
                            report.warnings.forEach { appendLine("  • $it") }
                        }
                    }.trim()
                } else {
                    binding.tvDiagMgcReport.setTextColor(ContextCompat.getColor(this@DiagnosticsActivity, R.color.dos_red))
                    binding.tvDiagMgcReport.text = "FAIL: ${report.errorMessage ?: "Invalid .mgc package."}"
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityDiagnosticsBinding.inflate(layoutInflater)
        setContentView(binding.root)
        SystemBarInsetsHelper.applyBlackSystemBarInsets(this, binding.root)
        binding.toolbar.setNavigationOnClickListener { finish() }
        binding.btnDiagValidateMgc.setOnClickListener {
            validateMgcLauncher.launch(
                arrayOf(
                    MgcFilenameUtil.MGC_MIME_TYPE,
                    "application/zip",
                    "application/octet-stream",
                    "*/*"
                )
            )
        }
        populateReport()
    }

    override fun onResume() {
        super.onResume()
        populateReport()
    }

    private fun populateReport() {
        val caps = NativeBridge.getCapabilities()
        val am = getSystemService(ActivityManager::class.java)
        val memInfo = ActivityManager.MemoryInfo()
        am?.getMemoryInfo(memInfo)

        val storage = app.container.storageManager
        val capText = buildString {
            appendLine("App Version: ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
            appendLine("Package: ${BuildConfig.APPLICATION_ID}")
            appendLine("Android API: ${Build.VERSION.SDK_INT} (${Build.VERSION.RELEASE})")
            appendLine("Primary ABI: ${caps.primaryAbi}")
            appendLine("Supported ABIs: ${caps.abiList.joinToString(", ")}")
            appendLine("DOSBox-X Core Loaded: ${caps.coreLoaded}")
            appendLine("Upstream Ref: ${caps.upstreamRevision}")
            appendLine("SDL2 Ref: ${caps.sdlVersion}")
            appendLine("Compiled Flags: ${if (caps.supportedFeatures.isEmpty()) "none (core not loaded)" else caps.supportedFeatures.joinToString(", ")}")
            appendLine("System RAM Free: ${SafStorageManager.formatBytes(memInfo.availMem)}")
            appendLine("App Storage Free: ${SafStorageManager.formatBytes(storage.getAvailableBytes())}")
            appendLine("Staged Media Size: ${SafStorageManager.formatBytes(storage.getStagedBytes())}")
            appendLine("SAF Persisted Grants: ${contentResolver.persistedUriPermissions.size}")
        }
        binding.tvDiagCapabilities.text = capText.trim()

        binding.tvDiagLibraries.text = caps.libraryStatuses.joinToString("\n\n") { st ->
            if (st.loaded) {
                "[OK] lib${st.libraryName}.so loaded"
            } else {
                "[MISSING] lib${st.libraryName}.so\n  ${st.errorMessage}"
            }
        }

        binding.tvDiagUnavailable.text = caps.unavailableFeatures.joinToString("\n") { "• $it" }
        val logs = NativeBridge.getLastLogsText()
        binding.tvDiagLog.text = logs.ifBlank { "No runtime log entries yet." }
    }
}
