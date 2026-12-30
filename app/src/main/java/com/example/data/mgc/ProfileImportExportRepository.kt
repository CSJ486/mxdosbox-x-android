package com.example.data.mgc

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import androidx.room.withTransaction
import com.example.BuildConfig
import com.example.data.config.DosBoxConfig
import com.example.data.db.AppDatabase
import com.example.data.db.DosProfileEntity
import com.example.data.db.DriveMappingEntity
import com.example.data.db.MgcHistoryEntity
import com.example.data.prefs.AppPreferences
import com.example.data.repository.DosRepository
import com.example.data.saf.SafStorageManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.Locale
import java.util.UUID
import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicBoolean

class ProfileImportExportRepository(
    private val context: Context,
    private val database: AppDatabase,
    private val repository: DosRepository,
    private val storage: SafStorageManager,
    private val prefs: AppPreferences
) {
    private val dao = database.dosDao()

    val mgcTempRoot: File by lazy {
        File(context.cacheDir, "mgc_workspace").apply { mkdirs() }
    }

    val validator: ProfileImportValidator by lazy {
        ProfileImportValidator(
            stagingParentDir = mgcTempRoot,
            availableBytesProvider = { storage.getAvailableBytes() }
        )
    }

    val writer: MgcPackageWriter by lazy {
        MgcPackageWriter(
            tempDir = mgcTempRoot,
            validator = validator
        )
    }

    fun observeHistory(limit: Int = 50): Flow<List<MgcHistoryEntity>> = dao.observeMgcHistory(limit)

    suspend fun getHistoryOnce(limit: Int = 50): List<MgcHistoryEntity> = withContext(Dispatchers.IO) {
        dao.getMgcHistoryOnce(limit)
    }

    suspend fun clearHistory() = withContext(Dispatchers.IO) {
        dao.clearMgcHistory()
    }

    suspend fun prepareExportCandidates(profileId: Long): List<MgcExportAssetSelection> =
        withContext(Dispatchers.IO) {
            val drives = repository.getDrives(profileId)
            val seenCanonical = HashSet<String>()
            val results = mutableListOf<MgcExportAssetSelection>()

            for (drive in drives) {
                if (drive.stagedPath.isNotBlank()) {
                    val file = File(drive.stagedPath)
                    if (file.exists() && file.isFile) {
                        val canon = runCatching { file.canonicalPath }.getOrDefault(file.absolutePath)
                        if (seenCanonical.add(canon)) {
                            results.add(
                                MgcExportAssetSelection(
                                    id = "drive_${drive.id}",
                                    label = "${drive.driveLetter.uppercase(Locale.US)}: ${drive.displayName.ifBlank { file.name }}",
                                    sourceFile = file,
                                    driveLetter = drive.driveLetter.uppercase(Locale.US),
                                    mediaType = drive.mediaType,
                                    volumeLabel = drive.volumeLabel,
                                    readOnly = drive.readOnly,
                                    sizeBytes = file.length()
                                )
                            )
                        }
                    }
                }
            }

            for (item in storage.listAppDosFiles()) {
                if (!item.isDirectory && item.file.exists() && item.file.isFile) {
                    val canon = runCatching { item.file.canonicalPath }.getOrDefault(item.file.absolutePath)
                    if (seenCanonical.add(canon)) {
                        results.add(
                            MgcExportAssetSelection(
                                id = "app_${item.relativePath}",
                                label = "App Storage: ${item.name}",
                                sourceFile = item.file,
                                driveLetter = null,
                                mediaType = null,
                                volumeLabel = "",
                                readOnly = false,
                                sizeBytes = item.sizeBytes
                            )
                        )
                    }
                }
            }
            results
        }

    suspend fun exportProfileToUri(
        profile: DosProfileEntity,
        destUri: Uri,
        selectedAssets: List<MgcExportAssetSelection>,
        cancellationFlag: AtomicBoolean? = null,
        onProgress: ((String) -> Unit)? = null
    ): Result<MgcExportResult> = withContext(Dispatchers.IO) {
        val defaultName = MgcFilenameUtil.defaultExportFilename(profile.name)
        val displayFilename = runCatching {
            storage.queryFileInfo(destUri).displayName.ifBlank { defaultName }
        }.getOrDefault(defaultName)

        var builtTempFile: File? = null
        try {
            val drives = repository.getDrives(profile.id)
            val rawConf = repository.loadRawConfig(profile)
            val limits = prefs.mgcLimits()

            val buildRes = writer.buildAndValidateTempArchive(
                profile = profile,
                drives = drives,
                rawConfText = rawConf,
                selectedAssets = selectedAssets,
                appVersion = BuildConfig.VERSION_NAME,
                limits = limits,
                cancellationFlag = cancellationFlag,
                onProgress = onProgress
            )
            if (buildRes.isFailure) {
                throw buildRes.exceptionOrNull() ?: IOException("Failed to build .mgc bundle.")
            }
            builtTempFile = buildRes.getOrThrow()

            onProgress?.invoke("Writing .mgc package to destination…")
            val outStream = context.contentResolver.openOutputStream(destUri, "wt")
                ?: throw IOException("Cannot open SAF destination URI for writing.")
            val writtenBytes = outStream.use { out ->
                writer.copyArchiveToOutputStream(builtTempFile, out, cancellationFlag)
            }

            onProgress?.invoke("Verifying exported file…")
            verifyWrittenUriIfReadable(destUri, limits, cancellationFlag)

            val includedLetters = selectedAssets.mapNotNull { it.driveLetter?.uppercase(Locale.US) }.toSet()
            val relinkCount = drives.count { it.driveLetter.uppercase(Locale.US) !in includedLetters }

            val result = MgcExportResult(
                defaultFilename = defaultName,
                profileName = profile.name,
                packageBytes = writtenBytes,
                includedAssetCount = selectedAssets.size,
                relinkDriveCount = relinkCount
            )
            recordHistory(
                operation = "export",
                displayFilename = displayFilename,
                profileName = profile.name,
                success = true,
                detail = "Exported (${SafStorageManager.formatBytes(writtenBytes)}, ${selectedAssets.size} asset(s))"
            )
            Result.success(result)
        } catch (e: Exception) {
            recordHistory(
                operation = "export",
                displayFilename = displayFilename,
                profileName = profile.name,
                success = false,
                detail = sanitizeHistoryError(e.message)
            )
            Result.failure(e)
        } finally {
            builtTempFile?.delete()
        }
    }

    suspend fun exportAllProfilesToTreeUri(
        treeUri: Uri,
        cancellationFlag: AtomicBoolean? = null,
        onProgress: ((String) -> Unit)? = null
    ): List<Pair<String, Result<MgcExportResult>>> = withContext(Dispatchers.IO) {
        val profiles = dao.getAllProfilesOnce()
        val results = mutableListOf<Pair<String, Result<MgcExportResult>>>()
        val treeDocId = DocumentsContract.getTreeDocumentId(treeUri)
        val parentDocUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, treeDocId)

        for ((index, profile) in profiles.withIndex()) {
            if (cancellationFlag?.get() == true) {
                results.add(profile.name to Result.failure(CancellationException("Batch export cancelled.")))
                break
            }
            val filename = MgcFilenameUtil.defaultExportFilename(profile.name)
            onProgress?.invoke("Exporting ${index + 1}/${profiles.size}: ${profile.name}…")
            val singleRes = runCatching {
                val createdUri = DocumentsContract.createDocument(
                    context.contentResolver,
                    parentDocUri,
                    MgcFilenameUtil.MGC_MIME_TYPE,
                    filename
                ) ?: throw IOException("SAF provider refused document creation for '$filename'.")
                exportProfileToUri(
                    profile = profile,
                    destUri = createdUri,
                    selectedAssets = emptyList(),
                    cancellationFlag = cancellationFlag,
                    onProgress = null
                ).getOrThrow()
            }
            results.add(profile.name to singleRes)
        }

        val okCount = results.count { it.second.isSuccess }
        recordHistory(
            operation = "export_all",
            displayFilename = "${results.size} file(s)",
            profileName = "All Profiles",
            success = okCount == results.size && results.isNotEmpty(),
            detail = "Exported $okCount of ${results.size} profile(s)"
        )
        results
    }

    suspend fun inspectPackageFromUri(
        uri: Uri,
        stageAssets: Boolean,
        recordValidateHistory: Boolean = false,
        cancellationFlag: AtomicBoolean? = null
    ): MgcValidationReport = withContext(Dispatchers.IO) {
        val safeFilename = runCatching { storage.queryFileInfo(uri).displayName }.getOrDefault("package.mgc")
        val report = try {
            val stream = context.contentResolver.openInputStream(uri)
                ?: return@withContext MgcValidationReport(
                    isValid = false,
                    errorMessage = "Cannot open selected .mgc document stream."
                ).also {
                    if (recordValidateHistory) {
                        recordHistory("validate", safeFilename, "", false, "Cannot open document stream")
                    }
                }
            stream.use { inp ->
                validator.validateStream(
                    inputStream = inp,
                    limits = prefs.mgcLimits(),
                    stageAssets = stageAssets,
                    cancellationFlag = cancellationFlag
                )
            }
        } catch (e: Exception) {
            MgcValidationReport(isValid = false, errorMessage = e.message ?: "Validation failed.")
        }

        if (recordValidateHistory) {
            recordHistory(
                operation = "validate",
                displayFilename = safeFilename,
                profileName = report.profilePayload?.name ?: report.manifest?.profileName.orEmpty(),
                success = report.isValid,
                detail = if (report.isValid) {
                    "Valid v${report.manifest?.formatVersion ?: 1} package (${report.warnings.size} warning(s))"
                } else {
                    sanitizeHistoryError(report.errorMessage)
                }
            )
        }
        report
    }

    suspend fun findConflictingProfile(name: String): DosProfileEntity? = withContext(Dispatchers.IO) {
        dao.findProfileByNameIgnoreCase(name.trim())
    }

    suspend fun resolveCopyName(baseName: String): String = withContext(Dispatchers.IO) {
        val cleanBase = baseName.trim().ifBlank { "Imported Profile" }
        val existingNames = dao.getAllProfilesOnce().map { it.name.lowercase(Locale.US) }.toSet()
        val firstCandidate = "$cleanBase (Imported)"
        if (firstCandidate.lowercase(Locale.US) !in existingNames) return@withContext firstCandidate
        for (idx in 2..10_000) {
            val candidate = "$cleanBase (Imported $idx)"
            if (candidate.lowercase(Locale.US) !in existingNames) return@withContext candidate
        }
        "$cleanBase (Imported ${System.currentTimeMillis()})"
    }

    suspend fun commitImportedProfile(
        report: MgcValidationReport,
        displayFilename: String,
        resolution: MgcConflictResolution,
        existingConflict: DosProfileEntity?
    ): Result<MgcCommitResult> = withContext(Dispatchers.IO) {
        if (!report.isValid || report.profilePayload == null || report.rawConfText == null || report.manifest == null) {
            report.cleanupStaging()
            return@withContext Result.failure(
                IllegalStateException(report.errorMessage ?: "Invalid validation report.")
            )
        }
        if (resolution == MgcConflictResolution.CANCEL) {
            report.cleanupStaging()
            recordHistory(
                operation = "import",
                displayFilename = displayFilename,
                profileName = report.profilePayload.name,
                success = false,
                detail = "Cancelled by user"
            )
            return@withContext Result.failure(CancellationException("Import cancelled by user."))
        }

        val copiedAssetFiles = mutableListOf<File>()
        var replacedBackupFile: File? = null
        var previousConfTextBackup: String? = null
        var targetConfFile: File? = null
        val payload = report.profilePayload

        try {
            val isReplace = resolution == MgcConflictResolution.REPLACE_EXISTING && existingConflict != null
            if (isReplace) {
                val backupRes = createVerifiedReplaceBackup(existingConflict!!)
                if (backupRes.isFailure) {
                    throw IOException(
                        "Aborting replace: failed to create verified backup (${backupRes.exceptionOrNull()?.message})."
                    )
                }
                replacedBackupFile = backupRes.getOrThrow()
                previousConfTextBackup = repository.loadRawConfig(existingConflict)
            }

            // Copy staged assets to permanent private storage under safe generated names
            val finalAssetPaths = linkedMapOf<String, File>()
            for ((idx, entry) in report.stagedAssets.entries.withIndex()) {
                val safeFinalName = "mgc_${UUID.randomUUID().toString().take(8)}_${
                    MgcFilenameUtil.generateSafeStagedAssetFilename(idx, entry.key)
                }"
                val destFile = File(storage.stagedMediaDir, safeFinalName)
                entry.value.copyTo(destFile, overwrite = false)
                copiedAssetFiles.add(destFile)
                finalAssetPaths[entry.key] = destFile
            }

            // Prepare conf text (preserving comments/keys; updating autoexec only for newly staged included assets)
            val confTextToWrite = if (finalAssetPaths.isNotEmpty()) {
                val parsed = DosBoxConfig.parse(report.rawConfText)
                val updatedAutoexec = parsed.autoexecLines.toMutableList()
                payload.drives.filter { it.status == MgcConstants.DRIVE_STATUS_INCLUDED }.forEach { d ->
                    val staged = d.assetPath?.let { finalAssetPaths[it] } ?: return@forEach
                    val letter = d.driveLetter.uppercase(Locale.US)
                    updatedAutoexec.removeAll { line ->
                        val t = line.trim().lowercase(Locale.US)
                        (t.startsWith("mount ${letter.lowercase(Locale.US)} ") ||
                            t.startsWith("imgmount ${letter.lowercase(Locale.US)} "))
                    }
                    updatedAutoexec.add(0, "imgmount $letter \"${staged.absolutePath}\"")
                }
                parsed.autoexecLines = updatedAutoexec
                parsed.serialize()
            } else {
                report.rawConfText
            }

            val finalName = if (isReplace) {
                existingConflict!!.name
            } else if (existingConflict != null) {
                resolveCopyName(payload.name)
            } else {
                payload.name
            }

            var committedProfileId = -1L
            database.withTransaction {
                val entity = if (isReplace) {
                    existingConflict!!.copy(
                        badgeLabel = payload.badgeLabel,
                        badgeColorHex = payload.badgeColorHex,
                        groupName = payload.groupName,
                        description = payload.description,
                        machine = payload.machine,
                        cpuType = payload.cpuType,
                        cpuCore = payload.cpuCore,
                        cpuCycles = payload.cpuCycles,
                        memoryMb = payload.memoryMb,
                        videoAdapter = payload.videoAdapter,
                        soundDevice = payload.soundDevice,
                        midiDevice = payload.midiDevice,
                        keyboardLayout = payload.keyboardLayout,
                        scaler = payload.scaler,
                        secureMode = payload.secureMode,
                        keyboardVisible = payload.keyboardVisible,
                        keyboardStyle = payload.keyboardStyle,
                        keyboardOpacity = payload.keyboardOpacity,
                        keyboardHeightPercent = payload.keyboardHeightPercent,
                        mouseMode = payload.mouseMode,
                        mouseSensitivity = payload.mouseSensitivity,
                        controllerMapJson = payload.controllerMapJson,
                        importedFromProfileId = payload.provenance.originalProfileId,
                        importedSourceVersion = payload.provenance.sourceAppVersion,
                        lastRunAt = 0L,
                        lastSessionDurationMs = 0L
                    )
                } else {
                    DosProfileEntity(
                        id = 0L, // Always regenerate local internal ID on copy/new import
                        name = finalName,
                        badgeLabel = payload.badgeLabel,
                        badgeColorHex = payload.badgeColorHex,
                        groupName = payload.groupName,
                        description = payload.description,
                        isFavourite = false,
                        createdAt = System.currentTimeMillis(),
                        lastRunAt = 0L,
                        lastSessionDurationMs = 0L,
                        machine = payload.machine,
                        cpuType = payload.cpuType,
                        cpuCore = payload.cpuCore,
                        cpuCycles = payload.cpuCycles,
                        memoryMb = payload.memoryMb,
                        videoAdapter = payload.videoAdapter,
                        soundDevice = payload.soundDevice,
                        midiDevice = payload.midiDevice,
                        keyboardLayout = payload.keyboardLayout,
                        scaler = payload.scaler,
                        secureMode = payload.secureMode,
                        configFileName = "",
                        keyboardVisible = payload.keyboardVisible,
                        keyboardStyle = payload.keyboardStyle,
                        keyboardOpacity = payload.keyboardOpacity,
                        keyboardHeightPercent = payload.keyboardHeightPercent,
                        mouseMode = payload.mouseMode,
                        mouseSensitivity = payload.mouseSensitivity,
                        controllerMapJson = payload.controllerMapJson,
                        importedFromProfileId = payload.provenance.originalProfileId,
                        importedSourceVersion = payload.provenance.sourceAppVersion
                    )
                }

                committedProfileId = if (isReplace) {
                    dao.updateProfile(entity)
                    dao.deleteDrivesForProfile(entity.id)
                    entity.id
                } else {
                    val inserted = dao.insertProfile(entity)
                    val confName = "profile_${inserted}.conf"
                    dao.updateProfile(entity.copy(id = inserted, configFileName = confName))
                    inserted
                }

                val confFileName = if (isReplace) {
                    existingConflict!!.configFileName.ifBlank { "profile_${committedProfileId}.conf" }
                } else {
                    "profile_${committedProfileId}.conf"
                }
                targetConfFile = repository.configFileFor(confFileName)
                val writeRes = storage.writeTextAtomically(targetConfFile!!, confTextToWrite)
                if (writeRes.isFailure) {
                    throw writeRes.exceptionOrNull() ?: IOException("Failed to write profile configuration.")
                }

                for (d in payload.drives) {
                    val staged = d.assetPath?.let { finalAssetPaths[it] }
                    val relink = d.status != MgcConstants.DRIVE_STATUS_INCLUDED || staged == null
                    dao.insertDrive(
                        DriveMappingEntity(
                            profileId = committedProfileId,
                            driveLetter = d.driveLetter,
                            mediaType = d.mediaType,
                            sourceUri = "",
                            stagedPath = staged?.absolutePath.orEmpty(),
                            displayName = d.displayName,
                            volumeLabel = d.volumeLabel,
                            readOnly = d.readOnly,
                            isMounted = if (relink) false else d.isMounted,
                            isSafUri = false,
                            fileSizeBytes = staged?.length() ?: d.expectedSizeBytes,
                            relinkRequired = relink
                        )
                    )
                }
            }

            repository.recordRecent(
                type = "profile",
                title = finalName,
                subtitle = "Imported .mgc (${payload.machine})",
                targetId = committedProfileId.toString()
            )
            recordHistory(
                operation = "import",
                displayFilename = displayFilename,
                profileName = finalName,
                success = true,
                detail = if (isReplace) "Replaced existing profile (backup saved)" else "Imported in STOPPED state"
            )

            Result.success(
                MgcCommitResult(
                    profileId = committedProfileId,
                    profileName = finalName,
                    replacedExisting = isReplace,
                    stagedAssetCount = finalAssetPaths.size,
                    relinkDriveCount = report.relinkRequiredDrives.size,
                    warnings = report.warnings
                )
            )
        } catch (e: Exception) {
            copiedAssetFiles.forEach { it.delete() }
            if (resolution != MgcConflictResolution.REPLACE_EXISTING) {
                targetConfFile?.delete()
            } else if (previousConfTextBackup != null && targetConfFile != null) {
                storage.writeTextAtomically(targetConfFile!!, previousConfTextBackup)
            }
            recordHistory(
                operation = "import",
                displayFilename = displayFilename,
                profileName = payload.name,
                success = false,
                detail = sanitizeHistoryError(e.message)
            )
            Result.failure(e)
        } finally {
            report.cleanupStaging()
            replacedBackupFile?.delete()
        }
    }

    /**
     * Creates a complete restorable `.mgc` backup of an existing profile before replacement
     * and validates the backup file before returning it.
     */
    suspend fun createVerifiedReplaceBackup(existing: DosProfileEntity): Result<File> =
        withContext(Dispatchers.IO) {
            val drives = repository.getDrives(existing.id)
            val rawConf = repository.loadRawConfig(existing)
            val res = writer.buildAndValidateTempArchive(
                profile = existing,
                drives = drives,
                rawConfText = rawConf,
                selectedAssets = emptyList(),
                appVersion = BuildConfig.VERSION_NAME,
                limits = prefs.mgcLimits()
            )
            if (res.isFailure) return@withContext res
            val tempBackup = res.getOrThrow()
            val persistentBackup = File(storage.backupsDir, "profile_${existing.id}_pre_replace.mgc")
            tempBackup.copyTo(persistentBackup, overwrite = true)
            tempBackup.delete()
            val verified = validator.validateFile(persistentBackup, prefs.mgcLimits(), stageAssets = false)
            if (!verified.isValid) {
                persistentBackup.delete()
                return@withContext Result.failure(
                    IOException("Backup verification failed: ${verified.errorMessage}")
                )
            }
            Result.success(persistentBackup)
        }

    private fun verifyWrittenUriIfReadable(
        destUri: Uri,
        limits: MgcLimits,
        cancellationFlag: AtomicBoolean?
    ) {
        val inp = runCatching { context.contentResolver.openInputStream(destUri) }.getOrNull() ?: return
        inp.use { stream ->
            val report = validator.validateStream(
                inputStream = stream,
                limits = limits,
                stageAssets = false,
                cancellationFlag = cancellationFlag
            )
            if (!report.isValid) {
                throw IOException("Destination read-back verification failed: ${report.errorMessage}")
            }
        }
    }

    private suspend fun recordHistory(
        operation: String,
        displayFilename: String,
        profileName: String,
        success: Boolean,
        detail: String
    ) {
        if (!prefs.mgcHistoryEnabled) return
        val safeFilename = displayFilename.substringAfterLast('/').substringAfterLast('\\').take(120)
        dao.insertMgcHistory(
            MgcHistoryEntity(
                operation = operation,
                displayFilename = safeFilename,
                profileName = profileName.take(120),
                timestamp = System.currentTimeMillis(),
                success = success,
                detail = sanitizeHistoryError(detail)
            )
        )
    }

    private fun sanitizeHistoryError(raw: String?): String {
        val msg = raw?.trim().orEmpty().ifBlank { "Failed" }
        return msg
            .replace(Regex("content://\\S+"), "[saf-uri]")
            .replace(Regex("file://\\S+"), "[file-uri]")
            .replace(Regex("/data/\\S+"), "[app-storage]")
            .replace(Regex("/storage/\\S+"), "[device-storage]")
            .take(160)
    }
}
