package com.example.data.mgc

import com.example.data.db.DosProfileEntity
import com.example.data.db.DriveMappingEntity
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID
import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Builds `.mgc` ZIP bundles in app-private temporary storage, validates integrity via
 * [ProfileImportValidator] before writing to any destination stream, and supports cancellation
 * and automatic cleanup.
 */
class MgcPackageWriter(
    private val tempDir: File,
    private val validator: ProfileImportValidator
) {

    fun buildAndValidateTempArchive(
        profile: DosProfileEntity,
        drives: List<DriveMappingEntity>,
        rawConfText: String,
        selectedAssets: List<MgcExportAssetSelection>,
        appVersion: String,
        dosboxXRevision: String = MgcConstants.DEFAULT_DOSBOX_X_REVISION,
        limits: MgcLimits = MgcLimits(),
        cancellationFlag: AtomicBoolean? = null,
        onProgress: ((String) -> Unit)? = null
    ): Result<File> {
        tempDir.mkdirs()
        val tempFile = File(tempDir, "mgc_build_${UUID.randomUUID()}.mgc.tmp")
        return try {
            if (cancellationFlag?.get() == true) {
                throw CancellationException("Export cancelled by user.")
            }
            onProgress?.invoke("Preparing profile metadata and configuration…")

            val assetMappings = mutableListOf<Pair<String, MgcExportAssetSelection>>()
            val includedByDriveLetter = linkedMapOf<String, Pair<String, Long>>()
            selectedAssets.forEachIndexed { idx, sel ->
                if (!sel.sourceFile.exists() || !sel.sourceFile.isFile) {
                    throw IOException("Selected asset '${sel.label}' does not exist or is not a file.")
                }
                val archivePath = MgcFilenameUtil.generateSafeAssetArchivePath(idx, sel.sourceFile.name)
                val validPath = MgcFilenameUtil.validateArchiveEntryPath(archivePath).getOrThrow()
                assetMappings.add(validPath to sel)
                if (!sel.driveLetter.isNullOrBlank()) {
                    includedByDriveLetter[sel.driveLetter.uppercase(Locale.US)] =
                        validPath to sel.sourceFile.length()
                }
            }

            val exportedAtUtc = MgcJsonCodec.currentUtcIso8601()
            val payload = MgcJsonCodec.toPortableProfilePayload(
                profile = profile,
                drives = drives,
                includedAssetsByDriveLetter = includedByDriveLetter,
                appVersion = appVersion,
                exportedAtUtc = exportedAtUtc
            )

            val profileBytes = MgcJsonCodec.serializeProfilePayload(payload).toByteArray(Charsets.UTF_8)
            val confBytes = rawConfText.toByteArray(Charsets.UTF_8)

            val manifestEntries = mutableListOf(
                MgcManifestEntry(
                    path = MgcConstants.ENTRY_PROFILE,
                    sizeBytes = profileBytes.size.toLong(),
                    sha256 = MgcJsonCodec.sha256Hex(profileBytes)
                ),
                MgcManifestEntry(
                    path = MgcConstants.ENTRY_CONFIG,
                    sizeBytes = confBytes.size.toLong(),
                    sha256 = MgcJsonCodec.sha256Hex(confBytes)
                )
            )

            // Pre-hash selected assets while checking limits & cancellation
            for ((archivePath, sel) in assetMappings) {
                onProgress?.invoke("Checksumming asset ${sel.label}…")
                val (byteCount, shaHex) = hashFile(sel.sourceFile, limits.maxAssetBytes, cancellationFlag)
                manifestEntries.add(
                    MgcManifestEntry(
                        path = archivePath,
                        sizeBytes = byteCount,
                        sha256 = shaHex
                    )
                )
            }

            val manifest = MgcManifest(
                formatId = MgcConstants.FORMAT_ID,
                formatVersion = MgcConstants.CURRENT_FORMAT_VERSION,
                minimumImporterVersion = MgcConstants.MINIMUM_SUPPORTED_IMPORTER_VERSION,
                exportedAtUtc = exportedAtUtc,
                packageAppVersion = appVersion,
                profileName = profile.name,
                dosboxXRevision = dosboxXRevision.ifBlank { "unknown" },
                entries = manifestEntries
            )
            val manifestBytes = MgcJsonCodec.serializeManifest(manifest).toByteArray(Charsets.UTF_8)

            onProgress?.invoke("Writing .mgc archive…")
            FileOutputStream(tempFile).use { fos ->
                ZipOutputStream(fos).use { zos ->
                    writeBytesEntry(zos, MgcConstants.ENTRY_MANIFEST, manifestBytes)
                    writeBytesEntry(zos, MgcConstants.ENTRY_PROFILE, profileBytes)
                    writeBytesEntry(zos, MgcConstants.ENTRY_CONFIG, confBytes)

                    val buf = ByteArray(32 * 1024)
                    for ((archivePath, sel) in assetMappings) {
                        onProgress?.invoke("Packaging ${sel.label}…")
                        val entry = ZipEntry(archivePath)
                        zos.putNextEntry(entry)
                        FileInputStream(sel.sourceFile).use { fis ->
                            while (true) {
                                if (cancellationFlag?.get() == true) {
                                    throw CancellationException("Export cancelled by user.")
                                }
                                val read = fis.read(buf)
                                if (read < 0) break
                                zos.write(buf, 0, read)
                            }
                        }
                        zos.closeEntry()
                    }
                    zos.finish()
                }
                runCatching { fos.fd.sync() }
            }

            onProgress?.invoke("Verifying packaged .mgc archive…")
            val verifyReport = validator.validateFile(
                archiveFile = tempFile,
                limits = limits,
                stageAssets = false,
                cancellationFlag = cancellationFlag
            )
            if (!verifyReport.isValid) {
                throw IOException("Self-verification of exported .mgc failed: ${verifyReport.errorMessage}")
            }
            Result.success(tempFile)
        } catch (e: Exception) {
            tempFile.delete()
            Result.failure(e)
        }
    }

    fun copyArchiveToOutputStream(
        archiveFile: File,
        outputStream: OutputStream,
        cancellationFlag: AtomicBoolean? = null
    ): Long {
        val buf = ByteArray(32 * 1024)
        var total = 0L
        FileInputStream(archiveFile).use { inp ->
            while (true) {
                if (cancellationFlag?.get() == true) {
                    throw CancellationException("Export cancelled by user.")
                }
                val n = inp.read(buf)
                if (n < 0) break
                outputStream.write(buf, 0, n)
                total += n
            }
            outputStream.flush()
        }
        return total
    }

    private fun writeBytesEntry(zos: ZipOutputStream, name: String, data: ByteArray) {
        val entry = ZipEntry(name)
        zos.putNextEntry(entry)
        zos.write(data)
        zos.closeEntry()
    }

    private fun hashFile(
        file: File,
        maxAssetBytes: Long,
        cancellationFlag: AtomicBoolean?
    ): Pair<Long, String> {
        val digest = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(32 * 1024)
        var total = 0L
        FileInputStream(file).use { fis ->
            while (true) {
                if (cancellationFlag?.get() == true) {
                    throw CancellationException("Export cancelled by user.")
                }
                val n = fis.read(buf)
                if (n < 0) break
                total += n
                if (total > maxAssetBytes) {
                    throw IllegalArgumentException(
                        "Selected asset '${file.name}' exceeds max asset limit ($maxAssetBytes bytes)."
                    )
                }
                digest.update(buf, 0, n)
            }
        }
        val hex = digest.digest().joinToString("") { "%02x".format(it) }
        return total to hex
    }
}
