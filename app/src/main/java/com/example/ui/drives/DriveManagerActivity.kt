package com.example.ui.drives

import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.example.MXDosBoxApplication
import com.example.R
import com.example.data.db.DriveMappingEntity
import com.example.data.db.DriveMediaType
import com.example.data.saf.SafStorageManager
import com.example.data.saf.StagedFileItem
import com.example.databinding.ActivityDriveManagerBinding
import com.example.databinding.ItemDriveMappingBinding
import com.example.databinding.ItemStagedFileBinding
import com.example.ui.common.SystemBarInsetsHelper
import com.google.android.material.tabs.TabLayout
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class DriveManagerActivity : AppCompatActivity() {

    private lateinit var binding: ActivityDriveManagerBinding
    private val app by lazy { application as MXDosBoxApplication }
    private val repo by lazy { app.container.repository }
    private val storage by lazy { app.container.storageManager }
    private val prefs by lazy { app.container.preferences }

    private var profileId: Long = -1L
    private var currentTab = 0
    private var drivesCache: List<DriveMappingEntity> = emptyList()
    private var pendingExportFile: File? = null
    private var pendingRelinkDrive: DriveMappingEntity? = null

    private val pickFolderLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { uri: Uri? ->
        if (uri != null) {
            storage.takePersistablePermission(uri, writeAccess = true)
            showAddDriveDialog(uri, DriveMediaType.FOLDER, isFolder = true)
        }
    }

    private val relinkFolderLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { uri: Uri? ->
        val drive = pendingRelinkDrive
        pendingRelinkDrive = null
        if (uri != null && drive != null) {
            relinkSafDrive(drive, uri)
        }
    }

    private val pickImageLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            storage.takePersistablePermission(uri, writeAccess = false)
            val info = storage.queryFileInfo(uri)
            val guessedType = when {
                info.displayName.endsWith(".iso", true) -> DriveMediaType.CD_ISO
                info.displayName.endsWith(".cue", true) -> DriveMediaType.CD_CUE
                info.displayName.endsWith(".ima", true) -> DriveMediaType.FLOPPY_IMG
                info.displayName.endsWith(".vhd", true) -> DriveMediaType.HDD_IMG
                info.sizeBytes in 1..(2_000_000L) -> DriveMediaType.FLOPPY_IMG
                else -> DriveMediaType.HDD_IMG
            }
            if (info.sizeBytes > SafStorageManager.LARGE_FILE_WARNING_BYTES) {
                AlertDialog.Builder(this)
                    .setTitle(R.string.dialog_large_file_title)
                    .setMessage(
                        getString(
                            R.string.dialog_large_file_msg,
                            SafStorageManager.formatBytes(info.sizeBytes),
                            SafStorageManager.formatBytes(storage.getAvailableBytes())
                        )
                    )
                    .setPositiveButton(R.string.action_continue) { _, _ ->
                        showAddDriveDialog(uri, guessedType, isFolder = false)
                    }
                    .setNegativeButton(R.string.action_cancel, null)
                    .show()
            } else {
                showAddDriveDialog(uri, guessedType, isFolder = false)
            }
        }
    }

    private val importFileLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            lifecycleScope.launch {
                val info = storage.queryFileInfo(uri)
                val proceed = if (info.sizeBytes > SafStorageManager.LARGE_FILE_WARNING_BYTES) false else true
                if (!proceed) {
                    AlertDialog.Builder(this@DriveManagerActivity)
                        .setTitle(R.string.dialog_large_file_title)
                        .setMessage(
                            getString(
                                R.string.dialog_large_file_msg,
                                SafStorageManager.formatBytes(info.sizeBytes),
                                SafStorageManager.formatBytes(storage.getAvailableBytes())
                            )
                        )
                        .setPositiveButton(R.string.action_continue) { _, _ -> stageIntoDosStorage(uri) }
                        .setNegativeButton(R.string.action_cancel, null)
                        .show()
                } else {
                    stageIntoDosStorage(uri)
                }
            }
        }
    }

    private val exportFileLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/octet-stream")
    ) { uri: Uri? ->
        val src = pendingExportFile ?: return@registerForActivityResult
        pendingExportFile = null
        if (uri != null) {
            lifecycleScope.launch(Dispatchers.IO) {
                val res = storage.exportFileToUri(src, uri)
                withContext(Dispatchers.Main) {
                    res.onSuccess {
                        Toast.makeText(this@DriveManagerActivity, R.string.msg_file_exported, Toast.LENGTH_SHORT).show()
                    }.onFailure { err ->
                        Toast.makeText(
                            this@DriveManagerActivity,
                            getString(R.string.msg_operation_failed, err.message ?: "unknown"),
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityDriveManagerBinding.inflate(layoutInflater)
        setContentView(binding.root)
        SystemBarInsetsHelper.applyBlackSystemBarInsets(this, binding.root)

        binding.toolbar.setNavigationOnClickListener { finish() }
        profileId = intent.getLongExtra(EXTRA_PROFILE_ID, -1L)
        binding.rvDrivesFiles.layoutManager = LinearLayoutManager(this)

        binding.driveTabs.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: TabLayout.Tab) {
                currentTab = tab.position
                binding.driveActionsRow.visibility = if (currentTab == 0) View.VISIBLE else View.GONE
                binding.fileActionsRow.visibility = if (currentTab == 1) View.VISIBLE else View.GONE
                refreshUi()
            }
            override fun onTabUnselected(tab: TabLayout.Tab) {}
            override fun onTabReselected(tab: TabLayout.Tab) {}
        })

        binding.btnPickFolder.setOnClickListener {
            val initial = prefs.defaultDosFolderUri.takeIf { it.isNotBlank() }?.let { Uri.parse(it) }
            pickFolderLauncher.launch(initial)
        }
        binding.btnPickImage.setOnClickListener { pickImageLauncher.launch(arrayOf("*/*")) }
        binding.btnImportFile.setOnClickListener { importFileLauncher.launch(arrayOf("*/*")) }
        binding.btnClearCache.setOnClickListener {
            lifecycleScope.launch(Dispatchers.IO) {
                val freed = storage.clearStagedCache()
                withContext(Dispatchers.Main) {
                    Toast.makeText(
                        this@DriveManagerActivity,
                        getString(R.string.msg_cache_cleared, SafStorageManager.formatBytes(freed)),
                        Toast.LENGTH_SHORT
                    ).show()
                    refreshUi()
                }
            }
        }

        lifecycleScope.launch {
            val flow = if (profileId > 0L) repo.observeDrives(profileId) else repo.allDrives
            flow.collect { list ->
                drivesCache = list
                if (currentTab == 0) refreshUi()
            }
        }
        updateStorageSummary()
    }

    private fun stageIntoDosStorage(uri: Uri) {
        lifecycleScope.launch(Dispatchers.IO) {
            val res = storage.stageUriToPrivateStorage(uri, storage.dosStorageDir)
            withContext(Dispatchers.Main) {
                res.onSuccess {
                    Toast.makeText(this@DriveManagerActivity, R.string.msg_file_imported, Toast.LENGTH_SHORT).show()
                    refreshUi()
                }.onFailure { err ->
                    Toast.makeText(
                        this@DriveManagerActivity,
                        getString(R.string.msg_operation_failed, err.message ?: "unknown"),
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }
    }

    private fun showAddDriveDialog(uri: Uri, defaultType: DriveMediaType, isFolder: Boolean) {
        lifecycleScope.launch {
            val targetProfileId = if (profileId > 0L) profileId else {
                Toast.makeText(
                    this@DriveManagerActivity,
                    "Open Drive Manager from a profile to attach drives.",
                    Toast.LENGTH_LONG
                ).show()
                return@launch
            }

            val existingLetters = drivesCache.filter { it.profileId == targetProfileId }
                .map { it.driveLetter.uppercase() }
                .toSet()
            val lettersArray = resources.getStringArray(R.array.drive_letters)

            val pad = (16 * resources.displayMetrics.density).toInt()
            val container = LinearLayout(this@DriveManagerActivity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(pad, pad / 2, pad, 0)
            }
            val tvInfo = TextView(this@DriveManagerActivity).apply {
                textSize = 12f
                text = if (isFolder) "Inspecting SAF folder…" else "Checking media file…"
            }
            val letterSpinner = Spinner(this@DriveManagerActivity).apply {
                adapter = ArrayAdapter(
                    this@DriveManagerActivity,
                    android.R.layout.simple_spinner_dropdown_item,
                    lettersArray
                )
                val preferredIndex = when {
                    !isFolder && (defaultType == DriveMediaType.CD_ISO || defaultType == DriveMediaType.CD_CUE) ->
                        lettersArray.indexOf("D").coerceAtLeast(0)
                    !isFolder && defaultType == DriveMediaType.FLOPPY_IMG ->
                        lettersArray.indexOf("A").coerceAtLeast(0)
                    else -> {
                        val firstFree = lettersArray.indexOfFirst { it.uppercase() !in existingLetters }
                        if (firstFree >= 0) firstFree else 0
                    }
                }
                setSelection(preferredIndex)
            }
            val etVolumeLabel = EditText(this@DriveManagerActivity).apply {
                hint = "Volume label (optional, max 11 chars)"
            }
            val cbReadOnly = CheckBox(this@DriveManagerActivity).apply {
                text = getString(R.string.label_read_only)
            }

            container.addView(tvInfo)
            container.addView(TextView(this@DriveManagerActivity).apply {
                text = getString(R.string.label_drive_letter)
                setPadding(0, pad / 2, 0, 0)
            })
            container.addView(letterSpinner)
            container.addView(etVolumeLabel)
            container.addView(cbReadOnly)

            val treeSummary = if (isFolder) {
                withContext(Dispatchers.IO) { storage.inspectSafTree(uri).getOrNull() }
            } else null

            val fileInfo = storage.queryFileInfo(uri)
            val resolvedName = treeSummary?.displayName ?: fileInfo.displayName
            val resolvedSize = treeSummary?.totalBytes ?: fileInfo.sizeBytes
            val hasWriteGrant = storage.hasPersistedWritePermission(uri.toString())

            if (isFolder) {
                val countLabel = if (treeSummary != null) {
                    "${treeSummary.fileCount} files in ${treeSummary.dirCount} folder(s) • ${SafStorageManager.formatBytes(resolvedSize)}"
                } else {
                    "SAF directory ready to stage"
                }
                val permLabel = if (hasWriteGrant) "Read/Write SAF grant" else "Read-only SAF grant"
                tvInfo.text = "$countLabel\n$permLabel"
                if (!hasWriteGrant) {
                    cbReadOnly.isChecked = true
                    cbReadOnly.isEnabled = false
                }
                etVolumeLabel.setText(
                    resolvedName.uppercase().replace(Regex("[^A-Z0-9_]"), "").take(11)
                )
            } else {
                tvInfo.text = "${defaultType.label} • ${SafStorageManager.formatBytes(resolvedSize)}"
                if (defaultType == DriveMediaType.CD_ISO || defaultType == DriveMediaType.CD_CUE) {
                    cbReadOnly.isChecked = true
                }
            }

            AlertDialog.Builder(this@DriveManagerActivity)
                .setTitle("Map $resolvedName")
                .setView(ScrollView(this@DriveManagerActivity).apply { addView(container) })
                .setPositiveButton(R.string.action_mount) { _, _ ->
                    val letter = letterSpinner.selectedItem?.toString() ?: "C"
                    val volLabel = etVolumeLabel.text?.toString()?.trim()?.take(11).orEmpty()
                    val readOnly = cbReadOnly.isChecked || (isFolder && !hasWriteGrant)
                    mountSafSource(
                        targetProfileId = targetProfileId,
                        uri = uri,
                        letter = letter,
                        mediaType = defaultType,
                        isFolder = isFolder,
                        displayName = resolvedName,
                        volumeLabel = volLabel,
                        readOnly = readOnly,
                        initialBytes = resolvedSize
                    )
                }
                .setNegativeButton(R.string.action_cancel, null)
                .show()
        }
    }

    private fun mountSafSource(
        targetProfileId: Long,
        uri: Uri,
        letter: String,
        mediaType: DriveMediaType,
        isFolder: Boolean,
        displayName: String,
        volumeLabel: String,
        readOnly: Boolean,
        initialBytes: Long
    ) {
        val progressView = LinearLayout(this).apply {
            val pad = (20 * resources.displayMetrics.density).toInt()
            setPadding(pad, pad, pad, pad)
            orientation = LinearLayout.HORIZONTAL
            addView(ProgressBar(this@DriveManagerActivity))
            addView(TextView(this@DriveManagerActivity).apply {
                setPadding(pad, 0, 0, 0)
                text = getString(R.string.saf_staging_progress, letter.uppercase())
            })
        }
        val progressDialog = AlertDialog.Builder(this)
            .setCancelable(false)
            .setView(progressView)
            .show()

        lifecycleScope.launch {
            try {
                var staged = ""
                var finalBytes = initialBytes
                if (isFolder) {
                    val mountDir = storage.safMountDirFor(targetProfileId, letter)
                    val res = withContext(Dispatchers.IO) {
                        storage.stageSafTreeToDirectory(uri, mountDir, cleanFirst = true)
                    }
                    val summary = res.getOrNull()
                    if (res.isFailure || summary == null) {
                        Toast.makeText(
                            this@DriveManagerActivity,
                            getString(R.string.msg_operation_failed, res.exceptionOrNull()?.message ?: "SAF copy failed"),
                            Toast.LENGTH_LONG
                        ).show()
                        return@launch
                    }
                    staged = mountDir.absolutePath
                    finalBytes = summary.totalBytes
                } else {
                    val res = withContext(Dispatchers.IO) {
                        storage.stageUriToPrivateStorage(uri, storage.stagedMediaDir)
                    }
                    val file = res.getOrNull()
                    if (res.isFailure || file == null) {
                        Toast.makeText(
                            this@DriveManagerActivity,
                            getString(R.string.msg_operation_failed, res.exceptionOrNull()?.message ?: "copy failed"),
                            Toast.LENGTH_LONG
                        ).show()
                        return@launch
                    }
                    staged = file.absolutePath
                    finalBytes = file.length()
                }

                repo.addDrive(
                    DriveMappingEntity(
                        profileId = targetProfileId,
                        driveLetter = letter,
                        mediaType = mediaType.name,
                        sourceUri = uri.toString(),
                        stagedPath = staged,
                        displayName = displayName,
                        volumeLabel = volumeLabel,
                        readOnly = readOnly,
                        isSafUri = true,
                        fileSizeBytes = finalBytes,
                        relinkRequired = false,
                        isMounted = true
                    )
                )
                Toast.makeText(
                    this@DriveManagerActivity,
                    getString(R.string.msg_drive_mounted, letter),
                    Toast.LENGTH_SHORT
                ).show()
                updateStorageSummary()
            } finally {
                progressDialog.dismiss()
            }
        }
    }

    private fun refreshDriveFromSaf(drive: DriveMappingEntity) {
        val uri = runCatching { Uri.parse(drive.sourceUri) }.getOrNull() ?: return
        if (!storage.hasPersistedPermission(drive.sourceUri)) {
            pendingRelinkDrive = drive
            relinkFolderLauncher.launch(uri)
            return
        }
        val mountDir = if (drive.stagedPath.isNotBlank()) File(drive.stagedPath)
        else storage.safMountDirFor(drive.profileId, drive.driveLetter)

        lifecycleScope.launch {
            val res = withContext(Dispatchers.IO) {
                storage.stageSafTreeToDirectory(uri, mountDir, cleanFirst = true)
            }
            res.onSuccess { summary ->
                repo.updateDrive(
                    drive.copy(
                        stagedPath = mountDir.absolutePath,
                        fileSizeBytes = summary.totalBytes,
                        relinkRequired = false,
                        isMounted = true
                    )
                )
                Toast.makeText(
                    this@DriveManagerActivity,
                    getString(R.string.msg_saf_refreshed, drive.driveLetter.uppercase(), summary.fileCount),
                    Toast.LENGTH_SHORT
                ).show()
                updateStorageSummary()
            }.onFailure { err ->
                Toast.makeText(
                    this@DriveManagerActivity,
                    getString(R.string.msg_operation_failed, err.message ?: "refresh failed"),
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    private fun pushDriveBackToSaf(drive: DriveMappingEntity) {
        if (drive.readOnly) {
            Toast.makeText(this, R.string.msg_saf_readonly_note, Toast.LENGTH_LONG).show()
            return
        }
        val uri = runCatching { Uri.parse(drive.sourceUri) }.getOrNull() ?: return
        val localDir = File(drive.stagedPath)
        lifecycleScope.launch {
            val res = withContext(Dispatchers.IO) {
                storage.syncDirectoryBackToSaf(localDir, uri)
            }
            res.onSuccess { count ->
                Toast.makeText(
                    this@DriveManagerActivity,
                    getString(R.string.msg_saf_pushed, count),
                    Toast.LENGTH_SHORT
                ).show()
            }.onFailure { err ->
                Toast.makeText(
                    this@DriveManagerActivity,
                    getString(R.string.msg_operation_failed, err.message ?: "sync failed"),
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    private fun relinkSafDrive(drive: DriveMappingEntity, newUri: Uri) {
        val (_, writeOk) = storage.takePersistablePermission(newUri, writeAccess = true)
        val mountDir = storage.safMountDirFor(drive.profileId, drive.driveLetter)
        val displayName = storage.getTreeDisplayName(newUri)
        lifecycleScope.launch {
            val res = withContext(Dispatchers.IO) {
                storage.stageSafTreeToDirectory(newUri, mountDir, cleanFirst = true)
            }
            res.onSuccess { summary ->
                repo.updateDrive(
                    drive.copy(
                        sourceUri = newUri.toString(),
                        stagedPath = mountDir.absolutePath,
                        displayName = displayName,
                        readOnly = drive.readOnly || !writeOk,
                        isSafUri = true,
                        fileSizeBytes = summary.totalBytes,
                        relinkRequired = false,
                        isMounted = true
                    )
                )
                Toast.makeText(
                    this@DriveManagerActivity,
                    getString(R.string.msg_saf_relinked, drive.driveLetter.uppercase()),
                    Toast.LENGTH_SHORT
                ).show()
                updateStorageSummary()
            }.onFailure { err ->
                Toast.makeText(
                    this@DriveManagerActivity,
                    getString(R.string.msg_operation_failed, err.message ?: "relink failed"),
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    private fun updateStorageSummary() {
        val avail = SafStorageManager.formatBytes(storage.getAvailableBytes())
        val staged = SafStorageManager.formatBytes(storage.getStagedBytes())
        binding.tvStorageSummary.text = getString(R.string.storage_summary_fmt, avail, staged)
    }

    private fun refreshUi() {
        updateStorageSummary()
        if (currentTab == 0) {
            binding.rvDrivesFiles.adapter = DriveAdapter(
                items = drivesCache,
                onToggleMount = { drive, mounted ->
                    lifecycleScope.launch { repo.updateDrive(drive.copy(isMounted = mounted)) }
                },
                onSyncFromSaf = { drive -> refreshDriveFromSaf(drive) },
                onPushToSaf = { drive -> pushDriveBackToSaf(drive) },
                onRelink = { drive ->
                    pendingRelinkDrive = drive
                    val initial = runCatching { Uri.parse(drive.sourceUri) }.getOrNull()
                    relinkFolderLauncher.launch(initial)
                },
                onRemove = { drive ->
                    lifecycleScope.launch {
                        withContext(Dispatchers.IO) {
                            storage.cleanupSafMountDirectory(drive.stagedPath)
                        }
                        repo.deleteDrive(drive)
                        Toast.makeText(
                            this@DriveManagerActivity,
                            getString(R.string.msg_drive_unmounted, drive.driveLetter),
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }
            )
            binding.tvDrivesEmpty.setText(R.string.empty_drives_msg)
            binding.tvDrivesEmpty.visibility = if (drivesCache.isEmpty()) View.VISIBLE else View.GONE
        } else {
            val files = storage.listAppDosFiles()
            binding.rvDrivesFiles.adapter = StagedFileAdapter(files) { item ->
                showFileActionsDialog(item)
            }
            binding.tvDrivesEmpty.setText(R.string.empty_files_msg)
            binding.tvDrivesEmpty.visibility = if (files.isEmpty()) View.VISIBLE else View.GONE
        }
    }

    private fun showFileActionsDialog(item: StagedFileItem) {
        val actions = arrayOf("Export via SAF", "Copy to DOS Storage", "Rename", "Delete")
        AlertDialog.Builder(this)
            .setTitle(item.name)
            .setItems(actions) { _, which ->
                when (which) {
                    0 -> {
                        pendingExportFile = item.file
                        exportFileLauncher.launch(item.name)
                    }
                    1 -> {
                        storage.copyFileToDosStorage(item.file)
                            .onSuccess {
                                Toast.makeText(this, "Copied to DOS storage", Toast.LENGTH_SHORT).show()
                                refreshUi()
                            }
                            .onFailure { Toast.makeText(this, it.message, Toast.LENGTH_LONG).show() }
                    }
                    2 -> {
                        val et = EditText(this).apply { setText(item.name) }
                        AlertDialog.Builder(this)
                            .setTitle(R.string.action_rename)
                            .setView(et)
                            .setPositiveButton(R.string.action_save) { _, _ ->
                                storage.renameFile(item.file, et.text.toString())
                                    .onSuccess { refreshUi() }
                                    .onFailure { Toast.makeText(this, it.message, Toast.LENGTH_LONG).show() }
                            }
                            .setNegativeButton(R.string.action_cancel, null)
                            .show()
                    }
                    3 -> {
                        AlertDialog.Builder(this)
                            .setTitle(R.string.dialog_delete_file_title)
                            .setMessage(getString(R.string.dialog_delete_file_msg, item.name))
                            .setPositiveButton(R.string.action_delete) { _, _ ->
                                if (storage.deleteFileSafely(item.file)) {
                                    Toast.makeText(this, R.string.msg_file_deleted, Toast.LENGTH_SHORT).show()
                                    refreshUi()
                                }
                            }
                            .setNegativeButton(R.string.action_cancel, null)
                            .show()
                    }
                }
            }
            .show()
    }

    inner class DriveAdapter(
        private val items: List<DriveMappingEntity>,
        private val onToggleMount: (DriveMappingEntity, Boolean) -> Unit,
        private val onSyncFromSaf: (DriveMappingEntity) -> Unit,
        private val onPushToSaf: (DriveMappingEntity) -> Unit,
        private val onRelink: (DriveMappingEntity) -> Unit,
        private val onRemove: (DriveMappingEntity) -> Unit
    ) : RecyclerView.Adapter<DriveAdapter.VH>() {
        inner class VH(val b: ItemDriveMappingBinding) : RecyclerView.ViewHolder(b.root)
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = VH(
            ItemDriveMappingBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        )
        override fun getItemCount() = items.size
        override fun onBindViewHolder(holder: VH, position: Int) {
            val d = items[position]
            holder.b.tvDriveLetter.text = "${d.driveLetter.uppercase()}:"
            holder.b.tvDriveName.text = d.displayName.ifBlank { d.sourceUri }
            val media = runCatching { DriveMediaType.valueOf(d.mediaType).label }.getOrDefault(d.mediaType)
            val roTag = if (d.readOnly) " • RO" else ""
            holder.b.tvDriveType.text = "$media • ${SafStorageManager.formatBytes(d.fileSizeBytes)}$roTag"
            val permOk = if (d.isSafUri) storage.hasPersistedPermission(d.sourceUri) else true
            val writeOk = if (d.isSafUri) storage.hasPersistedWritePermission(d.sourceUri) else true
            val needsStaging = d.stagedPath.isBlank()
            val isFolder = d.mediaType == DriveMediaType.FOLDER.name
            holder.b.tvDrivePerm.setText(
                when {
                    d.relinkRequired -> R.string.saf_status_relink_required
                    !d.isSafUri -> R.string.saf_status_internal
                    permOk -> R.string.saf_status_ok
                    else -> R.string.saf_status_revoked
                }
            )
            holder.b.tvDrivePerm.setTextColor(
                ContextCompat.getColor(
                    this@DriveManagerActivity,
                    when {
                        d.relinkRequired -> R.color.dos_yellow
                        permOk -> R.color.dos_green
                        else -> R.color.dos_red
                    }
                )
            )
            holder.b.tvDriveMountPath.text = if (d.stagedPath.isNotBlank()) {
                "Mount: ${d.stagedPath}"
            } else {
                "Not staged yet — tap Refresh or Relink to stage"
            }
            holder.b.swDriveMounted.setOnCheckedChangeListener(null)
            holder.b.swDriveMounted.isChecked = d.isMounted && !d.relinkRequired && !needsStaging
            holder.b.swDriveMounted.isEnabled = !d.relinkRequired && !needsStaging
            holder.b.swDriveMounted.setOnCheckedChangeListener { _, isChecked -> onToggleMount(d, isChecked) }

            holder.b.btnDriveRelink.visibility =
                if (d.relinkRequired || (d.isSafUri && !permOk)) View.VISIBLE else View.GONE
            holder.b.btnDriveSync.visibility =
                if (isFolder && d.isSafUri && permOk && !d.relinkRequired) View.VISIBLE else View.GONE
            holder.b.btnDrivePush.visibility =
                if (isFolder && d.isSafUri && writeOk && !d.readOnly && !d.relinkRequired && d.stagedPath.isNotBlank()) {
                    View.VISIBLE
                } else {
                    View.GONE
                }

            holder.b.btnDriveRelink.setOnClickListener { onRelink(d) }
            holder.b.btnDriveSync.setOnClickListener { onSyncFromSaf(d) }
            holder.b.btnDrivePush.setOnClickListener { onPushToSaf(d) }
            holder.b.btnDriveRemove.setOnClickListener { onRemove(d) }
        }
    }

    inner class StagedFileAdapter(
        private val items: List<StagedFileItem>,
        private val onMore: (StagedFileItem) -> Unit
    ) : RecyclerView.Adapter<StagedFileAdapter.VH>() {
        inner class VH(val b: ItemStagedFileBinding) : RecyclerView.ViewHolder(b.root)
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = VH(
            ItemStagedFileBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        )
        override fun getItemCount() = items.size
        override fun onBindViewHolder(holder: VH, position: Int) {
            val f = items[position]
            holder.b.tvFileName.text = if (f.isDirectory) "[DIR] ${f.name}" else f.name
            holder.b.tvFileMeta.text = "${f.relativePath} • ${SafStorageManager.formatBytes(f.sizeBytes)}"
            holder.b.btnFileMore.setOnClickListener { onMore(f) }
            holder.b.root.setOnClickListener { onMore(f) }
        }
    }

    companion object {
        const val EXTRA_PROFILE_ID = "extra_profile_id"
    }
}
