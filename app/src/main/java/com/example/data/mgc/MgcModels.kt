package com.example.data.mgc

import com.example.data.config.DosBoxConfig
import java.io.File

object MgcConstants {
    const val FORMAT_ID = "com.mxdosboxx.profile"
    const val CURRENT_FORMAT_VERSION = 1
    const val MINIMUM_SUPPORTED_IMPORTER_VERSION = 1
    const val DEFAULT_DOSBOX_X_REVISION = "dosbox-x-v2026.12.01"

    const val ENTRY_MANIFEST = "manifest.json"
    const val ENTRY_PROFILE = "profile.json"
    const val ENTRY_CONFIG = "dosbox-x.conf"

    const val DRIVE_STATUS_INCLUDED = "included"
    const val DRIVE_STATUS_RELINK_REQUIRED = "relink_required"
}

data class MgcManifestEntry(
    val path: String,
    val sizeBytes: Long,
    val sha256: String
)

data class MgcManifest(
    val formatId: String,
    val formatVersion: Int,
    val minimumImporterVersion: Int,
    val exportedAtUtc: String,
    val packageAppVersion: String,
    val profileName: String,
    val dosboxXRevision: String,
    val entries: List<MgcManifestEntry>,
    val extraFields: Map<String, StrictJson.JsonVal> = emptyMap()
)

data class MgcDriveRef(
    val driveLetter: String,
    val mediaType: String,
    val displayName: String,
    val volumeLabel: String,
    val readOnly: Boolean,
    val isMounted: Boolean,
    val status: String,
    val assetPath: String?,
    val expectedSizeBytes: Long
)

data class MgcProvenance(
    val originalProfileId: Long?,
    val sourceAppVersion: String,
    val exportedAtUtc: String
)

data class MgcProfilePayload(
    val name: String,
    val badgeLabel: String,
    val badgeColorHex: String,
    val groupName: String,
    val description: String,
    val machine: String,
    val cpuType: String,
    val cpuCore: String,
    val cpuCycles: String,
    val memoryMb: Int,
    val videoAdapter: String,
    val soundDevice: String,
    val midiDevice: String,
    val keyboardLayout: String,
    val scaler: String,
    val secureMode: Boolean,
    val keyboardVisible: Boolean,
    val keyboardStyle: String,
    val keyboardOpacity: Int,
    val keyboardHeightPercent: Int,
    val mouseMode: String,
    val mouseSensitivity: Int,
    val controllerMapJson: String,
    val provenance: MgcProvenance,
    val drives: List<MgcDriveRef>,
    val extraFields: Map<String, StrictJson.JsonVal> = emptyMap()
)

data class MgcLimits(
    val maxEntries: Int = 128,
    val maxMetadataBytes: Int = 2 * 1024 * 1024,
    val maxExpandedBytes: Long = 512L * 1024 * 1024,
    val maxAssetBytes: Long = 256L * 1024 * 1024,
    val maxCompressedBytes: Long = 512L * 1024 * 1024
)

data class MgcExportAssetSelection(
    val id: String,
    val label: String,
    val sourceFile: File,
    val driveLetter: String?,
    val mediaType: String?,
    val volumeLabel: String,
    val readOnly: Boolean,
    val sizeBytes: Long
)

data class MgcValidationReport(
    val isValid: Boolean,
    val errorMessage: String? = null,
    val manifest: MgcManifest? = null,
    val profilePayload: MgcProfilePayload? = null,
    val rawConfText: String? = null,
    val parsedConf: DosBoxConfig? = null,
    val warnings: List<String> = emptyList(),
    val relinkRequiredDrives: List<MgcDriveRef> = emptyList(),
    val includedAssets: List<MgcManifestEntry> = emptyList(),
    val stagedAssets: Map<String, File> = emptyMap(),
    val stagingDir: File? = null
) {
    fun cleanupStaging() {
        stagingDir?.deleteRecursively()
    }
}

enum class MgcConflictResolution {
    IMPORT_AS_COPY,
    REPLACE_EXISTING,
    CANCEL
}

data class MgcExportResult(
    val defaultFilename: String,
    val profileName: String,
    val packageBytes: Long,
    val includedAssetCount: Int,
    val relinkDriveCount: Int
)

data class MgcCommitResult(
    val profileId: Long,
    val profileName: String,
    val replacedExisting: Boolean,
    val stagedAssetCount: Int,
    val relinkDriveCount: Int,
    val warnings: List<String>
)
