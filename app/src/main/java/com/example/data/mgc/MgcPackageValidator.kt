package com.example.data.mgc

import com.example.data.config.ConfigIssue
import com.example.data.config.DosBoxConfig
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID
import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream

/**
 * Validates and stages `.mgc` profile packages fail-closed:
 * - Verifies ZIP magic bytes and Central Directory consistency
 * - Rejects duplicate ZIP entries, traversal paths, absolute/drive paths, unexpected entries, and directory entries
 * - Enforces metadata size caps, per-asset size caps, total expanded size caps, and declared vs actual byte counts
 * - Verifies strict UTF-8, strict JSON (no duplicate keys), schema/version compatibility, and SHA-256 digests
 * - Stages optional assets only into a unique isolated staging directory under safe generated filenames
 */
class ProfileImportValidator(
    private val stagingParentDir: File,
    private val availableBytesProvider: () -> Long
) {

    fun validateStream(
        inputStream: InputStream,
        limits: MgcLimits = MgcLimits(),
        stageAssets: Boolean = true,
        cancellationFlag: AtomicBoolean? = null
    ): MgcValidationReport {
        val stagingDir = File(stagingParentDir, "mgc_stage_${UUID.randomUUID()}")
        stagingDir.mkdirs()
        val tempArchive = File(stagingDir, "package.mgc.tmp")
        try {
            copyStreamWithLimit(inputStream, tempArchive, limits.maxCompressedBytes, cancellationFlag)
            val report = validateArchiveFileInternal(
                archiveFile = tempArchive,
                stagingDir = stagingDir,
                limits = limits,
                stageAssets = stageAssets,
                cancellationFlag = cancellationFlag
            )
            tempArchive.delete()
            if (!report.isValid || !stageAssets) {
                stagingDir.deleteRecursively()
                return report.copy(stagingDir = null)
            }
            return report
        } catch (ce: CancellationException) {
            stagingDir.deleteRecursively()
            return MgcValidationReport(
                isValid = false,
                errorMessage = ce.message ?: "Import validation cancelled."
            )
        } catch (e: Exception) {
            stagingDir.deleteRecursively()
            return MgcValidationReport(
                isValid = false,
                errorMessage = e.message ?: "Invalid .mgc package."
            )
        }
    }

    fun validateFile(
        archiveFile: File,
        limits: MgcLimits = MgcLimits(),
        stageAssets: Boolean = true,
        cancellationFlag: AtomicBoolean? = null
    ): MgcValidationReport {
        if (!archiveFile.exists() || !archiveFile.isFile) {
            return MgcValidationReport(isValid = false, errorMessage = "Package file does not exist.")
        }
        if (archiveFile.length() > limits.maxCompressedBytes) {
            return MgcValidationReport(
                isValid = false,
                errorMessage = "Compressed package exceeds configured limit (${limits.maxCompressedBytes} bytes)."
            )
        }
        val stagingDir = File(stagingParentDir, "mgc_stage_${UUID.randomUUID()}")
        stagingDir.mkdirs()
        return try {
            val report = validateArchiveFileInternal(
                archiveFile = archiveFile,
                stagingDir = stagingDir,
                limits = limits,
                stageAssets = stageAssets,
                cancellationFlag = cancellationFlag
            )
            if (!report.isValid || !stageAssets) {
                stagingDir.deleteRecursively()
                report.copy(stagingDir = null)
            } else {
                report
            }
        } catch (ce: CancellationException) {
            stagingDir.deleteRecursively()
            MgcValidationReport(isValid = false, errorMessage = ce.message ?: "Validation cancelled.")
        } catch (e: Exception) {
            stagingDir.deleteRecursively()
            MgcValidationReport(isValid = false, errorMessage = e.message ?: "Invalid .mgc package.")
        }
    }

    private fun copyStreamWithLimit(
        input: InputStream,
        dest: File,
        maxCompressedBytes: Long,
        cancellationFlag: AtomicBoolean?
    ) {
        val buf = ByteArray(32 * 1024)
        var total = 0L
        FileOutputStream(dest).use { out ->
            while (true) {
                if (cancellationFlag?.get() == true) {
                    throw CancellationException("Operation cancelled by user.")
                }
                val read = input.read(buf)
                if (read < 0) break
                total += read
                if (total > maxCompressedBytes) {
                    throw IllegalArgumentException(
                        "Package exceeds maximum compressed size limit ($maxCompressedBytes bytes)."
                    )
                }
                out.write(buf, 0, read)
            }
            out.flush()
        }
    }

    private fun validateArchiveFileInternal(
        archiveFile: File,
        stagingDir: File,
        limits: MgcLimits,
        stageAssets: Boolean,
        cancellationFlag: AtomicBoolean?
    ): MgcValidationReport {
        verifyZipMagicHeader(archiveFile)

        val centralDirectoryNames = HashSet<String>()
        var centralDirEntryCount = 0
        ZipFile(archiveFile).use { zipFile ->
            val enum = zipFile.entries()
            while (enum.hasMoreElements()) {
                val e = enum.nextElement()
                centralDirEntryCount++
                if (!centralDirectoryNames.add(e.name)) {
                    throw IllegalArgumentException("Duplicate ZIP central directory entry '${e.name}'.")
                }
            }
        }

        val stagedAssetDir = File(stagingDir, "staged_assets").apply { mkdirs() }
        val seenEntries = HashSet<String>()
        val actualHashes = linkedMapOf<String, Pair<Long, String>>()
        val stagedAssetMap = linkedMapOf<String, File>()
        var manifestBytes: ByteArray? = null
        var profileBytes: ByteArray? = null
        var configBytes: ByteArray? = null

        var totalExpandedBytes = 0L
        var assetIndex = 0
        val buffer = ByteArray(32 * 1024)

        FileInputStream(archiveFile).use { fis ->
            ZipInputStream(fis).use { zis ->
                while (true) {
                    if (cancellationFlag?.get() == true) {
                        throw CancellationException("Validation cancelled by user.")
                    }
                    val entry: ZipEntry = zis.nextEntry ?: break
                    if (seenEntries.size >= limits.maxEntries) {
                        throw IllegalArgumentException("Archive exceeds max entry count (${limits.maxEntries}).")
                    }
                    val safePath = MgcFilenameUtil.validateArchiveEntryPath(entry.name).getOrThrow()
                    if (!seenEntries.add(safePath)) {
                        throw IllegalArgumentException("Duplicate ZIP entry '$safePath'.")
                    }

                    val isMetadata = safePath == MgcConstants.ENTRY_MANIFEST ||
                        safePath == MgcConstants.ENTRY_PROFILE ||
                        safePath == MgcConstants.ENTRY_CONFIG
                    val entryLimit = if (isMetadata) limits.maxMetadataBytes.toLong() else limits.maxAssetBytes

                    val digest = MessageDigest.getInstance("SHA-256")
                    var entryRead = 0L
                    val metaOut = if (isMetadata) ByteArrayOutputStream() else null
                    val stagedFile = if (!isMetadata && stageAssets) {
                        val safeName = MgcFilenameUtil.generateSafeStagedAssetFilename(assetIndex++, safePath)
                        File(stagedAssetDir, safeName)
                    } else null
                    val assetOut = stagedFile?.let { FileOutputStream(it) }

                    try {
                        while (true) {
                            if (cancellationFlag?.get() == true) {
                                throw CancellationException("Validation cancelled by user.")
                            }
                            val n = zis.read(buffer)
                            if (n < 0) break
                            entryRead += n
                            totalExpandedBytes += n
                            if (entryRead > entryLimit) {
                                throw IllegalArgumentException(
                                    "Entry '$safePath' exceeds max allowed size ($entryLimit bytes)."
                                )
                            }
                            if (totalExpandedBytes > limits.maxExpandedBytes) {
                                throw IllegalArgumentException(
                                    "Expanded archive exceeds max allowed total size (${limits.maxExpandedBytes} bytes)."
                                )
                            }
                            if (entry.size >= 0L && entryRead > entry.size) {
                                throw IllegalArgumentException(
                                    "Entry '$safePath' actual size exceeds declared size (${entry.size} bytes)."
                                )
                            }
                            digest.update(buffer, 0, n)
                            metaOut?.write(buffer, 0, n)
                            assetOut?.write(buffer, 0, n)
                        }
                        assetOut?.flush()
                    } finally {
                        assetOut?.close()
                        metaOut?.close()
                    }

                    zis.closeEntry()
                    if (entry.size >= 0L && entryRead != entry.size) {
                        throw IllegalArgumentException(
                            "Entry '$safePath' declared size (${entry.size}) mismatches actual bytes ($entryRead)."
                        )
                    }

                    val shaHex = digest.digest().joinToString("") { "%02x".format(it) }
                    actualHashes[safePath] = entryRead to shaHex
                    when (safePath) {
                        MgcConstants.ENTRY_MANIFEST -> manifestBytes = metaOut!!.toByteArray()
                        MgcConstants.ENTRY_PROFILE -> profileBytes = metaOut!!.toByteArray()
                        MgcConstants.ENTRY_CONFIG -> configBytes = metaOut!!.toByteArray()
                        else -> if (stagedFile != null) {
                            stagedAssetMap[safePath] = stagedFile
                        }
                    }
                }
            }
        }

        if (centralDirEntryCount != seenEntries.size) {
            throw IllegalArgumentException(
                "ZIP central directory count ($centralDirEntryCount) does not match stream entry count (${seenEntries.size})."
            )
        }

        val rawManifestBytes = manifestBytes
            ?: throw IllegalArgumentException("Missing required archive entry 'manifest.json'.")
        val rawProfileBytes = profileBytes
            ?: throw IllegalArgumentException("Missing required archive entry 'profile.json'.")
        val rawConfigBytes = configBytes
            ?: throw IllegalArgumentException("Missing required archive entry 'dosbox-x.conf'.")

        val manifestText = decodeStrictUtf8(MgcConstants.ENTRY_MANIFEST, rawManifestBytes)
        val profileText = decodeStrictUtf8(MgcConstants.ENTRY_PROFILE, rawProfileBytes)
        val confText = decodeStrictUtf8(MgcConstants.ENTRY_CONFIG, rawConfigBytes)

        val manifest = MgcJsonCodec.parseManifest(manifestText).getOrThrow()
        ProfileMigrationManager.checkCompatibility(manifest).getOrThrow()

        val manifestEntryMap = manifest.entries.associateBy { it.path }
        val nonManifestActualPaths = actualHashes.keys.filter { it != MgcConstants.ENTRY_MANIFEST }.toSet()
        if (manifestEntryMap.keys != nonManifestActualPaths) {
            val missingInZip = manifestEntryMap.keys - nonManifestActualPaths
            val unlistedInManifest = nonManifestActualPaths - manifestEntryMap.keys
            throw IllegalArgumentException(
                "Manifest entry mismatch. Missing from archive: $missingInZip; unlisted in manifest: $unlistedInManifest."
            )
        }

        for ((path, expected) in manifestEntryMap) {
            val (actualSize, actualSha) = actualHashes[path]!!
            if (expected.sizeBytes != actualSize) {
                throw IllegalArgumentException(
                    "Size mismatch for '$path': manifest declares ${expected.sizeBytes}, actual is $actualSize."
                )
            }
            if (!expected.sha256.equals(actualSha, ignoreCase = true)) {
                throw IllegalArgumentException(
                    "SHA-256 checksum mismatch for '$path'."
                )
            }
        }

        val parsedPayload = MgcJsonCodec.parseProfilePayload(profileText).getOrThrow()
        val migratedPayload = ProfileMigrationManager.migrateProfileIfNeeded(
            manifest.formatVersion,
            parsedPayload
        ).getOrThrow()

        val warnings = mutableListOf<String>()
        val relinkDrives = mutableListOf<MgcDriveRef>()
        for (drive in migratedPayload.drives) {
            if (drive.status == MgcConstants.DRIVE_STATUS_INCLUDED) {
                val assetPath = drive.assetPath
                    ?: throw IllegalArgumentException("Included drive ${drive.driveLetter}: missing asset_path.")
                if (assetPath !in manifestEntryMap) {
                    throw IllegalArgumentException(
                        "Drive ${drive.driveLetter}: references missing archive asset '$assetPath'."
                    )
                }
            } else {
                relinkDrives.add(drive)
            }
        }

        val assetTotalBytes = manifest.entries.filter { it.path.startsWith("assets/") }.sumOf { it.sizeBytes }
        if (stageAssets && assetTotalBytes > 0L) {
            val avail = availableBytesProvider()
            val requiredWithMargin = assetTotalBytes + (4L * 1024L * 1024L)
            if (avail in 1 until requiredWithMargin) {
                throw IllegalArgumentException(
                    "Insufficient storage for included assets (need ~$assetTotalBytes bytes, available $avail bytes)."
                )
            }
        }

        val parsedConf = DosBoxConfig.parse(confText)
        for (issue in parsedConf.validate()) {
            val prefix = if (issue.severity == ConfigIssue.Severity.ERROR) "Config compatibility error" else "Config warning"
            warnings.add("$prefix [${issue.section}.${issue.key}]: ${issue.message}")
        }
        val hostPathMounts = parsedConf.autoexecLines.count { line ->
            val l = line.trim().lowercase(Locale.US)
            (l.startsWith("mount ") || l.startsWith("imgmount ")) &&
                (l.contains("/data/") || l.contains("/storage/") || l.contains("c:\\") || l.contains("d:\\"))
        }
        if (hostPathMounts > 0) {
            warnings.add(
                "$hostPathMounts [autoexec] mount command(s) reference source-device paths and may require relinking."
            )
        }
        if (relinkDrives.isNotEmpty()) {
            warnings.add(
                "${relinkDrives.size} drive mapping(s) were omitted from this package and require relinking on this device."
            )
        }

        return MgcValidationReport(
            isValid = true,
            manifest = manifest,
            profilePayload = migratedPayload,
            rawConfText = confText,
            parsedConf = parsedConf,
            warnings = warnings,
            relinkRequiredDrives = relinkDrives,
            includedAssets = manifest.entries.filter { it.path.startsWith("assets/") },
            stagedAssets = stagedAssetMap,
            stagingDir = if (stageAssets) stagingDir else null
        )
    }

    private fun verifyZipMagicHeader(file: File) {
        if (file.length() < 4L) {
            throw IllegalArgumentException("File is too small to be a valid .mgc ZIP archive.")
        }
        FileInputStream(file).use { fis ->
            val header = ByteArray(4)
            val read = fis.read(header)
            if (read < 4) throw IllegalArgumentException("Unable to read archive header.")
            val isLocalFileSig = header[0] == 0x50.toByte() && header[1] == 0x4B.toByte() &&
                header[2] == 0x03.toByte() && header[3] == 0x04.toByte()
            val isEmptyZipSig = header[0] == 0x50.toByte() && header[1] == 0x4B.toByte() &&
                header[2] == 0x05.toByte() && header[3] == 0x06.toByte()
            if (!isLocalFileSig && !isEmptyZipSig) {
                throw IllegalArgumentException("Invalid archive signature: file is not a valid .mgc ZIP bundle.")
            }
        }
    }

    private fun decodeStrictUtf8(entryName: String, bytes: ByteArray): String {
        val decoder = Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        return try {
            decoder.decode(ByteBuffer.wrap(bytes)).toString()
        } catch (e: Exception) {
            throw IllegalArgumentException("Invalid UTF-8 encoding in '$entryName': ${e.message}")
        }
    }
}
