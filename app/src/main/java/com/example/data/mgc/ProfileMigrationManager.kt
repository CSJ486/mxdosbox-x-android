package com.example.data.mgc

/**
 * Handles version compatibility checks and schema normalization across `.mgc` format versions.
 */
object ProfileMigrationManager {

    fun checkCompatibility(manifest: MgcManifest): Result<Unit> {
        if (manifest.formatId != MgcConstants.FORMAT_ID) {
            return Result.failure(
                IllegalArgumentException(
                    "Invalid format_id '${manifest.formatId}'. Expected '${MgcConstants.FORMAT_ID}'."
                )
            )
        }
        if (manifest.formatVersion < 1) {
            return Result.failure(
                IllegalArgumentException("Unsupported format_version ${manifest.formatVersion} (must be >= 1).")
            )
        }
        if (manifest.minimumImporterVersion > MgcConstants.CURRENT_FORMAT_VERSION) {
            return Result.failure(
                IllegalArgumentException(
                    "This .mgc package requires importer version ${manifest.minimumImporterVersion}, " +
                        "but this app supports up to version ${MgcConstants.CURRENT_FORMAT_VERSION}."
                )
            )
        }
        if (manifest.formatVersion > MgcConstants.CURRENT_FORMAT_VERSION) {
            return Result.failure(
                IllegalArgumentException(
                    "Package format_version ${manifest.formatVersion} is newer than supported version " +
                        "${MgcConstants.CURRENT_FORMAT_VERSION}."
                )
            )
        }
        return Result.success(Unit)
    }

    fun migrateProfileIfNeeded(
        formatVersion: Int,
        payload: MgcProfilePayload
    ): Result<MgcProfilePayload> {
        return when (formatVersion) {
            1 -> Result.success(payload)
            else -> Result.failure(
                IllegalArgumentException("No migration path for format_version $formatVersion.")
            )
        }
    }
}
