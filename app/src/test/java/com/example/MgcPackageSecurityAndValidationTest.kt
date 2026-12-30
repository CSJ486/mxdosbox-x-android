package com.example

import com.example.data.db.DosProfileEntity
import com.example.data.db.DriveMappingEntity
import com.example.data.db.DriveMediaType
import com.example.data.mgc.MgcConstants
import com.example.data.mgc.MgcExportAssetSelection
import com.example.data.mgc.MgcJsonCodec
import com.example.data.mgc.MgcLimits
import com.example.data.mgc.MgcManifest
import com.example.data.mgc.MgcManifestEntry
import com.example.data.mgc.MgcPackageWriter
import com.example.data.mgc.ProfileImportValidator
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class MgcPackageSecurityAndValidationTest {

    private lateinit var rootDir: File
    private lateinit var stagingDir: File
    private lateinit var tempDir: File
    private lateinit var validator: ProfileImportValidator
    private lateinit var writer: MgcPackageWriter

    @Before
    fun setUp() {
        rootDir = Files.createTempDirectory("mgc_sec_test_").toFile()
        stagingDir = File(rootDir, "staging").apply { mkdirs() }
        tempDir = File(rootDir, "temp").apply { mkdirs() }
        validator = ProfileImportValidator(stagingDir) { 1024L * 1024L * 1024L }
        writer = MgcPackageWriter(tempDir, validator)
    }

    @After
    fun tearDown() {
        rootDir.deleteRecursively()
    }

    private fun sampleProfile() = DosProfileEntity(
        id = 42L,
        name = "Windows 3.1 Test",
        badgeLabel = "WIN",
        badgeColorHex = "#38BDF8",
        groupName = "Windows 3.x / 9x",
        description = "Portable Win31 VM",
        machine = "svga_s3",
        cpuType = "486",
        cpuCore = "normal",
        cpuCycles = "fixed 15000",
        memoryMb = 32,
        soundDevice = "sb16",
        midiDevice = "none",
        keyboardLayout = "us",
        scaler = "normal2x",
        secureMode = true
    )

    private fun sampleRawConf() = """
        # Custom user header comment preserved
        [sdl]
        output=surface

        [dosbox]
        machine=svga_s3
        memsize=32
        unknown_future_key=preserved_value

        [autoexec]
        @echo off
        echo Ready
    """.trimIndent() + "\n"

    private fun buildRawZip(entries: List<Pair<String, ByteArray>>): File {
        val out = File(tempDir, "fixture_${System.nanoTime()}.mgc")
        ZipOutputStream(FileOutputStream(out)).use { zos ->
            for ((name, bytes) in entries) {
                zos.putNextEntry(ZipEntry(name))
                zos.write(bytes)
                zos.closeEntry()
            }
        }
        return out
    }

    private fun defaultPayloadBytes(
        profile: DosProfileEntity = sampleProfile(),
        drives: List<DriveMappingEntity> = emptyList(),
        includedByLetter: Map<String, Pair<String, Long>> = emptyMap()
    ): ByteArray {
        val payload = MgcJsonCodec.toPortableProfilePayload(
            profile = profile,
            drives = drives,
            includedAssetsByDriveLetter = includedByLetter,
            appVersion = "0.1.0-alpha",
            exportedAtUtc = "2026-12-29T12:00:00Z"
        )
        return MgcJsonCodec.serializeProfilePayload(payload).toByteArray(Charsets.UTF_8)
    }

    private fun manifestBytesFor(
        entriesMap: Map<String, ByteArray>,
        formatId: String = MgcConstants.FORMAT_ID,
        formatVersion: Int = 1,
        minImporterVersion: Int = 1
    ): ByteArray {
        val manifest = MgcManifest(
            formatId = formatId,
            formatVersion = formatVersion,
            minimumImporterVersion = minImporterVersion,
            exportedAtUtc = "2026-12-29T12:00:00Z",
            packageAppVersion = "0.1.0-alpha",
            profileName = "Windows 3.1 Test",
            dosboxXRevision = MgcConstants.DEFAULT_DOSBOX_X_REVISION,
            entries = entriesMap.map { (p, bytes) ->
                MgcManifestEntry(p, bytes.size.toLong(), MgcJsonCodec.sha256Hex(bytes))
            }
        )
        return MgcJsonCodec.serializeManifest(manifest).toByteArray(Charsets.UTF_8)
    }

    @Test
    fun `round trip export and import omits assets by default and marks drives relink_required`() {
        val profile = sampleProfile()
        val drives = listOf(
            DriveMappingEntity(
                id = 1L,
                profileId = 42L,
                driveLetter = "C",
                mediaType = DriveMediaType.FOLDER.name,
                sourceUri = "content://com.android.externalstorage/tree/primary%3ADOS",
                stagedPath = "/data/user/0/com.example/files/dos_storage/c_drive",
                displayName = "MyDOSFolder",
                isSafUri = true,
                fileSizeBytes = 0L
            ),
            DriveMappingEntity(
                id = 2L,
                profileId = 42L,
                driveLetter = "D",
                mediaType = DriveMediaType.CD_ISO.name,
                sourceUri = "content://docs/44",
                stagedPath = "/data/user/0/com.example/files/staged_media/game.iso",
                displayName = "game.iso",
                isSafUri = true,
                fileSizeBytes = 4096L
            )
        )

        val built = writer.buildAndValidateTempArchive(
            profile = profile,
            drives = drives,
            rawConfText = sampleRawConf(),
            selectedAssets = emptyList(),
            appVersion = "0.1.0-alpha"
        )
        assertTrue(built.isSuccess)
        val archiveFile = built.getOrThrow()

        val report = validator.validateFile(archiveFile, stageAssets = true)
        try {
            assertTrue(report.errorMessage ?: "", report.isValid)
            val payload = report.profilePayload!!
            val rawConf = report.rawConfText!!
            assertEquals("Windows 3.1 Test", payload.name)
            assertEquals(42L, payload.provenance.originalProfileId)
            assertTrue(rawConf.contains("unknown_future_key=preserved_value"))
            assertTrue(rawConf.contains("# Custom user header comment preserved"))
            assertEquals(0, report.includedAssets.size)
            assertEquals(2, report.relinkRequiredDrives.size)
            assertFalse(rawConf.contains("content://com.android.externalstorage"))
            val serializedProfile = MgcJsonCodec.serializeProfilePayload(payload)
            assertFalse(serializedProfile.contains("content://"))
            assertFalse(serializedProfile.contains("/data/user/"))
        } finally {
            report.cleanupStaging()
            archiveFile.delete()
        }
    }

    @Test
    fun `explicit asset inclusion checksums stages under safe filename and preserves display name metadata`() {
        val rawAsset = File(rootDir, "My Secret Disk?.img").apply {
            writeBytes(ByteArray(2048) { (it % 251).toByte() })
        }
        val drive = DriveMappingEntity(
            id = 5L,
            profileId = 42L,
            driveLetter = "A",
            mediaType = DriveMediaType.FLOPPY_IMG.name,
            sourceUri = "",
            stagedPath = rawAsset.absolutePath,
            displayName = "BootDisk.img",
            fileSizeBytes = rawAsset.length()
        )
        val selection = MgcExportAssetSelection(
            id = "drive_5",
            label = "A: BootDisk.img",
            sourceFile = rawAsset,
            driveLetter = "A",
            mediaType = DriveMediaType.FLOPPY_IMG.name,
            volumeLabel = "BOOT",
            readOnly = true,
            sizeBytes = rawAsset.length()
        )
        val built = writer.buildAndValidateTempArchive(
            profile = sampleProfile(),
            drives = listOf(drive),
            rawConfText = sampleRawConf(),
            selectedAssets = listOf(selection),
            appVersion = "0.1.0-alpha"
        ).getOrThrow()

        val report = validator.validateFile(built, stageAssets = true)
        try {
            assertTrue(report.isValid)
            assertEquals(1, report.includedAssets.size)
            assertEquals("assets/disk_0001.img", report.includedAssets[0].path)
            val staged = report.stagedAssets["assets/disk_0001.img"]
            assertNotNull(staged)
            assertTrue(staged!!.exists())
            assertEquals("asset_0001.img", staged.name)
            assertEquals(2048L, staged.length())
            assertEquals(0, report.relinkRequiredDrives.size)
            assertEquals("BootDisk.img", report.profilePayload!!.drives[0].displayName)
        } finally {
            report.cleanupStaging()
            built.delete()
        }
    }

    @Test
    fun `rejects sha256 mismatch and declared vs actual uncompressed size mismatch`() {
        val profBytes = defaultPayloadBytes()
        val confBytes = sampleRawConf().toByteArray(Charsets.UTF_8)
        val badShaManifest = MgcJsonCodec.serializeManifest(
            MgcManifest(
                formatId = MgcConstants.FORMAT_ID,
                formatVersion = 1,
                minimumImporterVersion = 1,
                exportedAtUtc = "2026-12-29T12:00:00Z",
                packageAppVersion = "0.1.0-alpha",
                profileName = "Tampered",
                dosboxXRevision = MgcConstants.DEFAULT_DOSBOX_X_REVISION,
                entries = listOf(
                    MgcManifestEntry("profile.json", profBytes.size.toLong(), "0".repeat(64)),
                    MgcManifestEntry("dosbox-x.conf", confBytes.size.toLong(), MgcJsonCodec.sha256Hex(confBytes))
                )
            )
        ).toByteArray(Charsets.UTF_8)

        val shaZip = buildRawZip(
            listOf("manifest.json" to badShaManifest, "profile.json" to profBytes, "dosbox-x.conf" to confBytes)
        )
        val shaRes = validator.validateFile(shaZip, stageAssets = false)
        assertFalse(shaRes.isValid)
        assertTrue(shaRes.errorMessage!!.contains("SHA-256", ignoreCase = true))

        val badSizeManifest = MgcJsonCodec.serializeManifest(
            MgcManifest(
                formatId = MgcConstants.FORMAT_ID,
                formatVersion = 1,
                minimumImporterVersion = 1,
                exportedAtUtc = "2026-12-29T12:00:00Z",
                packageAppVersion = "0.1.0-alpha",
                profileName = "TamperedSize",
                dosboxXRevision = MgcConstants.DEFAULT_DOSBOX_X_REVISION,
                entries = listOf(
                    MgcManifestEntry("profile.json", profBytes.size.toLong() + 10L, MgcJsonCodec.sha256Hex(profBytes)),
                    MgcManifestEntry("dosbox-x.conf", confBytes.size.toLong(), MgcJsonCodec.sha256Hex(confBytes))
                )
            )
        ).toByteArray(Charsets.UTF_8)

        val sizeZip = buildRawZip(
            listOf("manifest.json" to badSizeManifest, "profile.json" to profBytes, "dosbox-x.conf" to confBytes)
        )
        val sizeRes = validator.validateFile(sizeZip, stageAssets = false)
        assertFalse(sizeRes.isValid)
        assertTrue(sizeRes.errorMessage!!.contains("Size mismatch", ignoreCase = true))
    }

    @Test
    fun `rejects duplicate zip entries traversal paths unexpected files and decompression bombs`() {
        val profBytes = defaultPayloadBytes()
        val confBytes = sampleRawConf().toByteArray(Charsets.UTF_8)
        val manBytes = manifestBytesFor(mapOf("profile.json" to profBytes, "dosbox-x.conf" to confBytes))

        // Duplicate ZIP entry crafted by writing same-length placeholder 'profilX.json' then patching bytes to 'profile.json'
        val dupZip = buildRawZip(
            listOf(
                "manifest.json" to manBytes,
                "profile.json" to profBytes,
                "profilX.json" to profBytes,
                "dosbox-x.conf" to confBytes
            )
        )
        val rawBytes = dupZip.readBytes()
        val marker = "profilX.json".toByteArray(Charsets.US_ASCII)
        val replacement = "profile.json".toByteArray(Charsets.US_ASCII)
        var i = 0
        while (i <= rawBytes.size - marker.size) {
            if ((0 until marker.size).all { j -> rawBytes[i + j] == marker[j] }) {
                System.arraycopy(replacement, 0, rawBytes, i, replacement.size)
            }
            i++
        }
        dupZip.writeBytes(rawBytes)
        assertFalse(validator.validateFile(dupZip, stageAssets = false).isValid)

        // Zip-slip path traversal
        val travZip = buildRawZip(
            listOf(
                "manifest.json" to manBytes,
                "profile.json" to profBytes,
                "dosbox-x.conf" to confBytes,
                "../../evil.txt" to "oops".toByteArray()
            )
        )
        assertFalse(validator.validateFile(travZip, stageAssets = false).isValid)

        // Unexpected top-level entry
        val extraZip = buildRawZip(
            listOf(
                "manifest.json" to manBytes,
                "profile.json" to profBytes,
                "dosbox-x.conf" to confBytes,
                "surprise.bin" to "abc".toByteArray()
            )
        )
        assertFalse(validator.validateFile(extraZip, stageAssets = false).isValid)

        // Oversized asset / decompression bomb stopped early under tight MgcLimits
        val bigAsset = ByteArray(128 * 1024) { 0x41 }
        val bigMan = manifestBytesFor(
            mapOf(
                "profile.json" to profBytes,
                "dosbox-x.conf" to confBytes,
                "assets/disk_0001.img" to bigAsset
            )
        )
        val bombZip = buildRawZip(
            listOf(
                "manifest.json" to bigMan,
                "profile.json" to profBytes,
                "dosbox-x.conf" to confBytes,
                "assets/disk_0001.img" to bigAsset
            )
        )
        val tightLimits = MgcLimits(maxExpandedBytes = 64 * 1024L, maxAssetBytes = 32 * 1024L)
        val bombRes = validator.validateFile(bombZip, limits = tightLimits, stageAssets = true)
        assertFalse(bombRes.isValid)
        assertNull(bombRes.stagingDir)
        assertEquals(0, stagingDir.listFiles()?.size ?: 0)
    }

    @Test
    fun `rejects non-zip truncated bad-utf8 duplicate-json wrong-format-id future-version and missing-entries`() {
        // Non-ZIP / invalid magic
        val notZip = validator.validateStream(ByteArrayInputStream("NOT_A_ZIP".toByteArray()), stageAssets = false)
        assertFalse(notZip.isValid)

        val profBytes = defaultPayloadBytes()
        val confBytes = sampleRawConf().toByteArray(Charsets.UTF_8)
        val manBytes = manifestBytesFor(mapOf("profile.json" to profBytes, "dosbox-x.conf" to confBytes))

        // Truncated ZIP
        val validZip = buildRawZip(
            listOf("manifest.json" to manBytes, "profile.json" to profBytes, "dosbox-x.conf" to confBytes)
        )
        val validBytes = validZip.readBytes()
        val truncated = validBytes.copyOf(validBytes.size / 2)
        assertFalse(validator.validateStream(ByteArrayInputStream(truncated), stageAssets = false).isValid)

        // Invalid UTF-8 in dosbox-x.conf
        val badUtf8 = byteArrayOf(0xFF.toByte(), 0xFE.toByte(), 0x80.toByte())
        val badUtf8Man = manifestBytesFor(mapOf("profile.json" to profBytes, "dosbox-x.conf" to badUtf8))
        val badUtf8Zip = buildRawZip(
            listOf("manifest.json" to badUtf8Man, "profile.json" to profBytes, "dosbox-x.conf" to badUtf8)
        )
        assertFalse(validator.validateFile(badUtf8Zip, stageAssets = false).isValid)

        // Duplicate JSON keys in profile.json
        val dupJsonProf = """{"name":"Dup","name":"Dup2","machine":"svga_s3","memory_mb":16,"drives":[]}""".toByteArray()
        val dupJsonMan = manifestBytesFor(mapOf("profile.json" to dupJsonProf, "dosbox-x.conf" to confBytes))
        val dupJsonZip = buildRawZip(
            listOf("manifest.json" to dupJsonMan, "profile.json" to dupJsonProf, "dosbox-x.conf" to confBytes)
        )
        val dupJsonRes = validator.validateFile(dupJsonZip, stageAssets = false)
        assertFalse(dupJsonRes.isValid)
        assertTrue(dupJsonRes.errorMessage!!.contains("Duplicate JSON key", ignoreCase = true))

        // Wrong format_id
        val wrongFmtMan = manifestBytesFor(
            mapOf("profile.json" to profBytes, "dosbox-x.conf" to confBytes),
            formatId = "com.other.archive"
        )
        val wrongFmtZip = buildRawZip(
            listOf("manifest.json" to wrongFmtMan, "profile.json" to profBytes, "dosbox-x.conf" to confBytes)
        )
        assertFalse(validator.validateFile(wrongFmtZip, stageAssets = false).isValid)

        // Newer unsupported format_version
        val futureVerMan = manifestBytesFor(
            mapOf("profile.json" to profBytes, "dosbox-x.conf" to confBytes),
            formatVersion = 99,
            minImporterVersion = 99
        )
        val futureZip = buildRawZip(
            listOf("manifest.json" to futureVerMan, "profile.json" to profBytes, "dosbox-x.conf" to confBytes)
        )
        assertFalse(validator.validateFile(futureZip, stageAssets = false).isValid)

        // Missing dosbox-x.conf
        val missingConfMan = manifestBytesFor(mapOf("profile.json" to profBytes))
        val missingConfZip = buildRawZip(
            listOf("manifest.json" to missingConfMan, "profile.json" to profBytes)
        )
        assertFalse(validator.validateFile(missingConfZip, stageAssets = false).isValid)
    }

    @Test
    fun `surfaces android compatibility warnings on direct3d ne2000 and fluidsynth config`() {
        val warnConf = """
            [sdl]
            output=direct3d
            [dosbox]
            machine=svga_s3
            memsize=256
            [midi]
            mididevice=fluidsynth
            [ne2000]
            ne2000=true
            [autoexec]
            mount C /storage/emulated/0/dos
        """.trimIndent() + "\n"
        val profBytes = defaultPayloadBytes()
        val confBytes = warnConf.toByteArray(Charsets.UTF_8)
        val manBytes = manifestBytesFor(mapOf("profile.json" to profBytes, "dosbox-x.conf" to confBytes))
        val zip = buildRawZip(
            listOf("manifest.json" to manBytes, "profile.json" to profBytes, "dosbox-x.conf" to confBytes)
        )
        val res = validator.validateFile(zip, stageAssets = false)
        assertTrue(res.isValid)
        assertTrue(res.warnings.any { it.contains("direct3d") })
        assertTrue(res.warnings.any { it.contains("fluidsynth") })
        assertTrue(res.warnings.any { it.contains("Guest networking") })
        assertTrue(res.warnings.any { it.contains("source-device paths") })
    }
}
