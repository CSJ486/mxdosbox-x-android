package com.example.ui.profile

import android.content.Intent
import android.os.Bundle
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.example.MXDosBoxApplication
import com.example.R
import com.example.data.config.ConfigIssue
import com.example.databinding.ActivityProfileValidationBinding
import com.example.nativebridge.NativeBridge
import com.example.ui.common.SystemBarInsetsHelper
import com.example.ui.config.ConfigEditorActivity
import com.example.ui.emulator.EmulatorActivity
import kotlinx.coroutines.launch
import java.io.File

class ProfileValidationActivity : AppCompatActivity() {

    private lateinit var binding: ActivityProfileValidationBinding
    private val app by lazy { application as MXDosBoxApplication }
    private var profileId = -1L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityProfileValidationBinding.inflate(layoutInflater)
        setContentView(binding.root)
        SystemBarInsetsHelper.applyBlackSystemBarInsets(this, binding.root)

        binding.toolbar.setNavigationOnClickListener { finish() }
        profileId = intent.getLongExtra(EXTRA_PROFILE_ID, -1L)

        binding.btnValConfigure.setOnClickListener {
            startActivity(
                Intent(this, ConfigEditorActivity::class.java)
                    .putExtra(ConfigEditorActivity.EXTRA_PROFILE_ID, profileId)
            )
        }
        binding.btnValLaunch.setOnClickListener {
            startActivity(
                Intent(this, EmulatorActivity::class.java)
                    .putExtra(EmulatorActivity.EXTRA_PROFILE_ID, profileId)
            )
        }
    }

    override fun onResume() {
        super.onResume()
        runValidation()
    }

    private fun runValidation() {
        lifecycleScope.launch {
            val profile = app.container.repository.getProfile(profileId) ?: run {
                finish()
                return@launch
            }
            binding.tvValidationProfile.text = profile.name
            binding.validationItemsContainer.removeAllViews()

            val cfg = app.container.repository.loadConfig(profile)
            val drives = app.container.repository.getDrives(profileId)
            val issues = cfg.validate().toMutableList()

            // Check drive paths & SAF permissions
            for (d in drives) {
                if (d.relinkRequired) {
                    issues.add(
                        ConfigIssue(
                            ConfigIssue.Severity.WARNING,
                            "drive ${d.driveLetter}:",
                            "relink_required",
                            "External media '${d.displayName}' was omitted during import and must be relinked."
                        )
                    )
                }
                if (d.isSafUri && !app.container.storageManager.hasPersistedPermission(d.sourceUri)) {
                    issues.add(
                        ConfigIssue(
                            ConfigIssue.Severity.WARNING,
                            "drive ${d.driveLetter}:",
                            "saf",
                            "SAF permission for '${d.displayName}' may be revoked."
                        )
                    )
                }
                if (d.stagedPath.isNotBlank() && !File(d.stagedPath).exists()) {
                    issues.add(
                        ConfigIssue(
                            ConfigIssue.Severity.ERROR,
                            "drive ${d.driveLetter}:",
                            "path",
                            "Staged path does not exist: ${d.stagedPath}"
                        )
                    )
                }
            }

            if (!NativeBridge.isNativeAvailable) {
                issues.add(
                    ConfigIssue(
                        ConfigIssue.Severity.ERROR,
                        "native",
                        "libdosbox-x.so",
                        "Native DOSBox-X core is not packaged in this APK."
                    )
                )
            }

            val errors = issues.count { it.severity == ConfigIssue.Severity.ERROR }
            val warnings = issues.count { it.severity == ConfigIssue.Severity.WARNING }
            binding.tvValidationSummary.text = if (issues.isEmpty()) {
                getString(R.string.validation_summary_pass)
            } else {
                getString(R.string.validation_summary_issues, errors, warnings)
            }

            val unknownCount = cfg.countUnknownKeys()
            addRow("INFO", "Lossless parser: $unknownCount unknown/advanced config keys preserved.", R.color.dos_green)
            addRow("INFO", "Drives mapped: ${drives.size} (${drives.count { it.isMounted }} mounted)", R.color.mx_text_primary)

            if (issues.isEmpty()) {
                addRow("PASS", "Configuration syntax and hardware values are valid.", R.color.dos_green)
            } else {
                for (issue in issues) {
                    val color = if (issue.severity == ConfigIssue.Severity.ERROR) R.color.dos_red else R.color.dos_yellow
                    val label = if (issue.severity == ConfigIssue.Severity.ERROR) "ERROR" else "WARN"
                    addRow(label, "[${issue.section}] ${issue.key}: ${issue.message}", color)
                }
            }
        }
    }

    private fun addRow(level: String, text: String, colorRes: Int) {
        val tv = TextView(this).apply {
            this.text = "[$level] $text"
            setTextColor(ContextCompat.getColor(context, colorRes))
            textSize = 12f
            typeface = android.graphics.Typeface.MONOSPACE
            setPadding(24, 18, 24, 18)
            setBackgroundColor(ContextCompat.getColor(context, R.color.mx_surface))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = 12 }
        }
        binding.validationItemsContainer.addView(tv)
    }

    companion object {
        const val EXTRA_PROFILE_ID = "extra_profile_id"
    }
}
