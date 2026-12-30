package com.example.ui.mgc

import android.content.ClipData
import android.content.Intent
import android.net.Uri
import android.view.View
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.example.R
import com.example.data.db.DosProfileEntity
import com.example.data.mgc.MgcConflictResolution
import com.example.data.mgc.MgcConstants
import com.example.data.mgc.MgcExportAssetSelection
import com.example.data.mgc.MgcExportResult
import com.example.data.mgc.MgcFilenameUtil
import com.example.data.mgc.MgcValidationReport
import com.example.data.mgc.ProfileImportExportRepository
import com.example.data.prefs.AppPreferences
import com.example.data.repository.DosRepository
import com.example.data.saf.SafStorageManager
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

object MgcUiHelper {

    fun showExportDialog(
        activity: AppCompatActivity,
        profile: DosProfileEntity,
        repo: DosRepository,
        mgcRepo: ProfileImportExportRepository,
        prefs: AppPreferences,
        onProceedCreateDocument: (defaultFilename: String, selectedAssets: List<MgcExportAssetSelection>) -> Unit
    ) {
        activity.lifecycleScope.launch {
            val drives = repo.getDrives(profile.id)
            val candidates = mgcRepo.prepareExportCandidates(profile.id)
            val proposedFilename = MgcFilenameUtil.defaultExportFilename(profile.name)

            val pad = (16 * activity.resources.displayMetrics.density).toInt()
            val container = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(pad, pad / 2, pad, pad / 2)
            }

            val summaryView = TextView(activity).apply {
                textSize = 13f
                setTextColor(ContextCompat.getColor(activity, R.color.mx_text_primary))
            }
            val assetContainer = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                visibility = View.GONE
            }
            val selectedIds = linkedSetOf<String>()

            fun refreshSummary() {
                val selectedList = candidates.filter { it.id in selectedIds }
                val includedLetters = selectedList.mapNotNull { it.driveLetter?.uppercase() }.toSet()
                val relinkCount = drives.count { it.driveLetter.uppercase() !in includedLetters }
                val assetTotalBytes = selectedList.sumOf { it.sizeBytes }
                summaryView.text = buildString {
                    appendLine("Profile: ${profile.name}")
                    appendLine("Filename: $proposedFilename")
                    appendLine("Format: ${MgcConstants.FORMAT_ID} (v${MgcConstants.CURRENT_FORMAT_VERSION})")
                    appendLine("Includes: profile.json + dosbox-x.conf")
                    appendLine("Drives: ${drives.size} total ($relinkCount marked relink_required)")
                    if (selectedList.isNotEmpty()) {
                        append("Selected assets: ${selectedList.size} (${SafStorageManager.formatBytes(assetTotalBytes)})")
                        if (assetTotalBytes > SafStorageManager.LARGE_FILE_WARNING_BYTES) {
                            append("\n[WARN] Large archive: >100 MB selected.")
                        }
                    } else {
                        append("External disk/ISO assets: omitted by default")
                    }
                }
            }

            val includeAssetsCheck = CheckBox(activity).apply {
                text = activity.getString(R.string.mgc_include_assets_label)
                minHeight = (48 * activity.resources.displayMetrics.density).toInt()
                isChecked = prefs.mgcIncludeAssetsDefault && candidates.isNotEmpty()
                isEnabled = candidates.isNotEmpty()
            }

            if (candidates.isEmpty()) {
                val noAssetsTv = TextView(activity).apply {
                    text = "No staged disk images or app-storage assets found for this profile."
                    textSize = 12f
                    setTextColor(ContextCompat.getColor(activity, R.color.mx_text_secondary))
                }
                assetContainer.addView(noAssetsTv)
            } else {
                for (cand in candidates) {
                    val cb = CheckBox(activity).apply {
                        minHeight = (48 * activity.resources.displayMetrics.density).toInt()
                        val largeNote = if (cand.sizeBytes > SafStorageManager.LARGE_FILE_WARNING_BYTES) " [LARGE]" else ""
                        text = "${cand.label} (${SafStorageManager.formatBytes(cand.sizeBytes)})$largeNote"
                        setOnCheckedChangeListener { _, checked ->
                            if (checked) selectedIds.add(cand.id) else selectedIds.remove(cand.id)
                            refreshSummary()
                        }
                    }
                    assetContainer.addView(cb)
                }
            }

            includeAssetsCheck.setOnCheckedChangeListener { _, isChecked ->
                assetContainer.visibility = if (isChecked) View.VISIBLE else View.GONE
                if (!isChecked) {
                    selectedIds.clear()
                    for (i in 0 until assetContainer.childCount) {
                        (assetContainer.getChildAt(i) as? CheckBox)?.isChecked = false
                    }
                }
                refreshSummary()
            }
            if (includeAssetsCheck.isChecked) {
                assetContainer.visibility = View.VISIBLE
            }
            refreshSummary()

            container.addView(summaryView)
            container.addView(includeAssetsCheck)
            container.addView(assetContainer)

            val scroll = ScrollView(activity).apply { addView(container) }

            AlertDialog.Builder(activity)
                .setTitle(R.string.mgc_export_title)
                .setView(scroll)
                .setPositiveButton(R.string.action_choose_save_location) { _, _ ->
                    val chosen = if (includeAssetsCheck.isChecked) {
                        candidates.filter { it.id in selectedIds }
                    } else {
                        emptyList()
                    }
                    onProceedCreateDocument(proposedFilename, chosen)
                }
                .setNegativeButton(R.string.action_cancel, null)
                .show()
        }
    }

    fun executeExportToUri(
        activity: AppCompatActivity,
        profile: DosProfileEntity,
        destUri: Uri,
        selectedAssets: List<MgcExportAssetSelection>,
        mgcRepo: ProfileImportExportRepository
    ) {
        val cancelFlag = AtomicBoolean(false)
        val (progressDialog, statusTv) = buildProgressDialog(
            activity = activity,
            title = activity.getString(R.string.mgc_export_title),
            initialMessage = "Building ${MgcFilenameUtil.defaultExportFilename(profile.name)}…",
            cancelFlag = cancelFlag
        )
        progressDialog.show()

        activity.lifecycleScope.launch {
            val res = mgcRepo.exportProfileToUri(
                profile = profile,
                destUri = destUri,
                selectedAssets = selectedAssets,
                cancellationFlag = cancelFlag,
                onProgress = { msg ->
                    activity.runOnUiThread { statusTv.text = msg }
                }
            )
            progressDialog.dismiss()

            res.onSuccess { exportResult ->
                val summary = buildString {
                    appendLine("Profile: ${exportResult.profileName}")
                    appendLine("Default Name: ${exportResult.defaultFilename}")
                    appendLine("Package Size: ${SafStorageManager.formatBytes(exportResult.packageBytes)}")
                    appendLine("Included Assets: ${exportResult.includedAssetCount}")
                    append("Drives requiring relink: ${exportResult.relinkDriveCount}")
                }
                AlertDialog.Builder(activity)
                    .setTitle("Export Complete")
                    .setMessage(summary)
                    .setPositiveButton(R.string.action_ok, null)
                    .setNeutralButton(R.string.action_share_mgc) { _, _ ->
                        shareMgcUri(activity, destUri, exportResult.defaultFilename)
                    }
                    .show()
            }.onFailure { err ->
                AlertDialog.Builder(activity)
                    .setTitle("Export Failed")
                    .setMessage(err.message ?: "Unknown export error.")
                    .setPositiveButton(R.string.action_ok, null)
                    .show()
            }
        }
    }

    fun startImportFlow(
        activity: AppCompatActivity,
        uri: Uri,
        mgcRepo: ProfileImportExportRepository,
        prefs: AppPreferences,
        storage: SafStorageManager
    ) {
        val cancelFlag = AtomicBoolean(false)
        val (progressDialog, _) = buildProgressDialog(
            activity = activity,
            title = "Validating .mgc Package",
            initialMessage = "Inspecting archive signature, manifest, checksums, and configuration…",
            cancelFlag = cancelFlag
        )
        progressDialog.show()

        activity.lifecycleScope.launch {
            val displayFilename = runCatching { storage.queryFileInfo(uri).displayName }
                .getOrDefault("profile.mgc")
            val report = mgcRepo.inspectPackageFromUri(
                uri = uri,
                stageAssets = true,
                recordValidateHistory = false,
                cancellationFlag = cancelFlag
            )
            progressDialog.dismiss()

            if (!report.isValid || report.profilePayload == null || report.manifest == null) {
                AlertDialog.Builder(activity)
                    .setTitle("Invalid .mgc Package")
                    .setMessage(report.errorMessage ?: "Package verification failed.")
                    .setPositiveButton(R.string.action_ok, null)
                    .show()
                return@launch
            }

            val conflict = mgcRepo.findConflictingProfile(report.profilePayload.name)
            showImportPreviewDialog(
                activity = activity,
                report = report,
                displayFilename = displayFilename,
                conflict = conflict,
                mgcRepo = mgcRepo,
                prefs = prefs
            )
        }
    }

    private fun showImportPreviewDialog(
        activity: AppCompatActivity,
        report: MgcValidationReport,
        displayFilename: String,
        conflict: DosProfileEntity?,
        mgcRepo: ProfileImportExportRepository,
        prefs: AppPreferences
    ) {
        val manifest = report.manifest!!
        val payload = report.profilePayload!!
        val pad = (16 * activity.resources.displayMetrics.density).toInt()
        val container = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, pad / 2)
        }

        val infoTv = TextView(activity).apply {
            textSize = 13f
            setTextColor(ContextCompat.getColor(activity, R.color.mx_text_primary))
            text = buildString {
                appendLine("Profile Name: ${payload.name}")
                if (payload.description.isNotBlank()) {
                    appendLine("Description: ${payload.description}")
                }
                appendLine("Format: ${manifest.formatId} v${manifest.formatVersion}")
                appendLine("Source App: ${manifest.packageAppVersion} • Exported: ${manifest.exportedAtUtc}")
                appendLine("DOSBox-X Rev: ${manifest.dosboxXRevision}")
                appendLine("Hardware: ${payload.machine}, CPU ${payload.cpuCore}/${payload.cpuCycles}, ${payload.memoryMb} MB RAM, SB=${payload.soundDevice}")
                appendLine("Config Lines: ${report.rawConfText?.lines()?.size ?: 0} lines")
                val totalAssetBytes = report.includedAssets.sumOf { it.sizeBytes }
                appendLine("Included Assets: ${report.includedAssets.size} (${SafStorageManager.formatBytes(totalAssetBytes)})")
                if (report.relinkRequiredDrives.isNotEmpty()) {
                    appendLine("\nDrives Requiring Relink (${report.relinkRequiredDrives.size}):")
                    report.relinkRequiredDrives.forEach { d ->
                        appendLine("  • ${d.driveLetter}: ${d.displayName} (${d.mediaType})")
                    }
                }
                if (report.warnings.isNotEmpty()) {
                    appendLine("\nCompatibility Warnings:")
                    report.warnings.forEach { w -> appendLine("  • $w") }
                }
                append("\nNote: Imported profiles always start in STOPPED state.")
            }
        }
        container.addView(infoTv)

        var rbCopy: RadioButton? = null
        var rbReplace: RadioButton? = null
        if (conflict != null) {
            val conflictTitle = TextView(activity).apply {
                text = "\nName Conflict: Profile \"${conflict.name}\" already exists."
                textSize = 13f
                setTextColor(ContextCompat.getColor(activity, R.color.dos_yellow))
            }
            val rg = RadioGroup(activity)
            val minH = (48 * activity.resources.displayMetrics.density).toInt()
            rbCopy = RadioButton(activity).apply {
                id = View.generateViewId()
                minHeight = minH
                text = activity.getString(R.string.mgc_conflict_copy)
            }
            rbReplace = RadioButton(activity).apply {
                id = View.generateViewId()
                minHeight = minH
                text = activity.getString(R.string.mgc_conflict_replace)
            }
            rg.addView(rbCopy)
            rg.addView(rbReplace)
            if (prefs.mgcConflictPolicy == "replace") {
                rbReplace.isChecked = true
            } else {
                rbCopy.isChecked = true
            }
            container.addView(conflictTitle)
            container.addView(rg)
        }

        val scroll = ScrollView(activity).apply { addView(container) }
        val dialog = AlertDialog.Builder(activity)
            .setTitle(R.string.mgc_import_preview_title)
            .setView(scroll)
            .setCancelable(false)
            .setPositiveButton("Import Profile") { _, _ ->
                val resolution = when {
                    conflict == null -> MgcConflictResolution.IMPORT_AS_COPY
                    rbReplace?.isChecked == true -> MgcConflictResolution.REPLACE_EXISTING
                    else -> MgcConflictResolution.IMPORT_AS_COPY
                }
                if (resolution == MgcConflictResolution.REPLACE_EXISTING && conflict != null) {
                    AlertDialog.Builder(activity)
                        .setTitle("Confirm Profile Replacement")
                        .setMessage(
                            "Replace existing profile \"${conflict.name}\"? A verified restorable backup will be saved first."
                        )
                        .setPositiveButton("Replace") { _, _ ->
                            commitImport(activity, report, displayFilename, resolution, conflict, mgcRepo)
                        }
                        .setNegativeButton(R.string.action_cancel) { _, _ ->
                            report.cleanupStaging()
                        }
                        .show()
                } else {
                    commitImport(activity, report, displayFilename, resolution, conflict, mgcRepo)
                }
            }
            .setNegativeButton(R.string.action_cancel) { _, _ ->
                report.cleanupStaging()
            }
            .create()
        dialog.show()
    }

    private fun commitImport(
        activity: AppCompatActivity,
        report: MgcValidationReport,
        displayFilename: String,
        resolution: MgcConflictResolution,
        conflict: DosProfileEntity?,
        mgcRepo: ProfileImportExportRepository
    ) {
        activity.lifecycleScope.launch {
            val res = mgcRepo.commitImportedProfile(report, displayFilename, resolution, conflict)
            res.onSuccess { committed ->
                val msg = buildString {
                    appendLine(activity.getString(R.string.msg_mgc_import_ok, committed.profileName))
                    if (committed.relinkDriveCount > 0) {
                        append("${committed.relinkDriveCount} drive(s) marked RELINK REQUIRED in Drive Manager.")
                    }
                }
                AlertDialog.Builder(activity)
                    .setTitle("Import Complete")
                    .setMessage(msg)
                    .setPositiveButton(R.string.action_ok, null)
                    .show()
            }.onFailure { err ->
                AlertDialog.Builder(activity)
                    .setTitle("Import Failed")
                    .setMessage(err.message ?: "Import failed and staged files were cleaned up.")
                    .setPositiveButton(R.string.action_ok, null)
                    .show()
            }
        }
    }

    fun executeExportAll(
        activity: AppCompatActivity,
        treeUri: Uri,
        mgcRepo: ProfileImportExportRepository
    ) {
        val cancelFlag = AtomicBoolean(false)
        val (progressDialog, statusTv) = buildProgressDialog(
            activity = activity,
            title = activity.getString(R.string.action_export_all_mgc),
            initialMessage = "Exporting profiles to selected folder…",
            cancelFlag = cancelFlag
        )
        progressDialog.show()

        activity.lifecycleScope.launch {
            val results: List<Pair<String, Result<MgcExportResult>>> = mgcRepo.exportAllProfilesToTreeUri(
                treeUri = treeUri,
                cancellationFlag = cancelFlag,
                onProgress = { msg -> activity.runOnUiThread { statusTv.text = msg } }
            )
            progressDialog.dismiss()

            val ok = results.count { it.second.isSuccess }
            val detail = buildString {
                appendLine("Exported $ok of ${results.size} profile(s):")
                results.forEach { (name, res) ->
                    if (res.isSuccess) {
                        appendLine("[OK] $name -> ${res.getOrThrow().defaultFilename}")
                    } else {
                        appendLine("[FAIL] $name -> ${res.exceptionOrNull()?.message ?: "error"}")
                    }
                }
            }
            AlertDialog.Builder(activity)
                .setTitle("Batch Export Summary")
                .setMessage(detail.trim())
                .setPositiveButton(R.string.action_ok, null)
                .show()
        }
    }

    private fun shareMgcUri(activity: AppCompatActivity, uri: Uri, filename: String) {
        val sendIntent = Intent(Intent.ACTION_SEND).apply {
            type = MgcFilenameUtil.MGC_MIME_TYPE
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, filename)
            clipData = ClipData.newRawUri(filename, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        runCatching {
            activity.startActivity(Intent.createChooser(sendIntent, activity.getString(R.string.action_share_mgc)))
        }.onFailure { err ->
            Toast.makeText(
                activity,
                activity.getString(R.string.msg_operation_failed, err.message ?: "No share handler"),
                Toast.LENGTH_LONG
            ).show()
        }
    }

    private fun buildProgressDialog(
        activity: AppCompatActivity,
        title: String,
        initialMessage: String,
        cancelFlag: AtomicBoolean
    ): Pair<AlertDialog, TextView> {
        val pad = (16 * activity.resources.displayMetrics.density).toInt()
        val layout = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad / 2)
        }
        val bar = ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal).apply {
            isIndeterminate = true
        }
        val tv = TextView(activity).apply {
            text = initialMessage
            setPadding(0, pad / 2, 0, 0)
            textSize = 13f
            setTextColor(ContextCompat.getColor(activity, R.color.mx_text_primary))
        }
        layout.addView(bar)
        layout.addView(tv)

        val dialog = AlertDialog.Builder(activity)
            .setTitle(title)
            .setView(layout)
            .setCancelable(false)
            .setNegativeButton(R.string.action_cancel) { _, _ ->
                cancelFlag.set(true)
            }
            .create()
        return dialog to tv
    }
}
