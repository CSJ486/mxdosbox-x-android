package com.example.data.mgc

import com.example.data.db.DosProfileEntity
import com.example.data.db.DriveMappingEntity
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

object MgcJsonCodec {

    private val KNOWN_MANIFEST_KEYS = setOf(
        "format_id",
        "format_version",
        "minimum_importer_version",
        "exported_at_utc",
        "package_app_version",
        "profile_name",
        "dosbox_x_revision",
        "entries"
    )

    private val KNOWN_PROFILE_KEYS = setOf(
        "name",
        "badge_label",
        "badge_color_hex",
        "group_name",
        "description",
        "machine",
        "cpu_type",
        "cpu_core",
        "cpu_cycles",
        "memory_mb",
        "video_adapter",
        "sound_device",
        "midi_device",
        "keyboard_layout",
        "scaler",
        "secure_mode",
        "keyboard_visible",
        "keyboard_style",
        "keyboard_opacity",
        "keyboard_height_percent",
        "mouse_mode",
        "mouse_sensitivity",
        "controller_map_json",
        "provenance",
        "drives"
    )

    private val SHA256_HEX_REGEX = Regex("^[0-9a-fA-F]{64}$")
    private val FORBIDDEN_PORTABLE_PATH_PATTERNS = listOf(
        "content://",
        "file://",
        "/data/user/",
        "/data/data/",
        "/storage/emulated/",
        "\\users\\"
    )

    fun currentUtcIso8601(): String {
        val fmt = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US)
        fmt.timeZone = TimeZone.getTimeZone("UTC")
        return fmt.format(Date())
    }

    fun sha256Hex(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        return digest.joinToString("") { "%02x".format(it) }
    }

    fun serializeManifest(manifest: MgcManifest): String {
        val map = linkedMapOf<String, StrictJson.JsonVal>()
        map["format_id"] = StrictJson.str(manifest.formatId)
        map["format_version"] = StrictJson.num(manifest.formatVersion)
        map["minimum_importer_version"] = StrictJson.num(manifest.minimumImporterVersion)
        map["exported_at_utc"] = StrictJson.str(manifest.exportedAtUtc)
        map["package_app_version"] = StrictJson.str(manifest.packageAppVersion)
        map["profile_name"] = StrictJson.str(manifest.profileName)
        map["dosbox_x_revision"] = StrictJson.str(manifest.dosboxXRevision)
        map["entries"] = StrictJson.arr(
            manifest.entries.map { e ->
                StrictJson.obj(
                    "path" to StrictJson.str(e.path),
                    "size_bytes" to StrictJson.num(e.sizeBytes),
                    "sha256" to StrictJson.str(e.sha256.lowercase(Locale.US))
                )
            }
        )
        for ((k, v) in manifest.extraFields) {
            if (k !in KNOWN_MANIFEST_KEYS) map[k] = v
        }
        return StrictJson.stringify(StrictJson.JsonObj(map), pretty = true) + "\n"
    }

    fun parseManifest(rawJson: String): Result<MgcManifest> = runCatching {
        val obj = StrictJson.parseObject(rawJson)
        val formatId = obj.stringOrNull("format_id")?.takeIf { it.isNotBlank() }
            ?: throw IllegalArgumentException("manifest.json missing required 'format_id'.")
        val formatVersion = obj.intOrNull("format_version")
            ?: throw IllegalArgumentException("manifest.json missing or invalid integer 'format_version'.")
        val minImporterVersion = obj.intOrNull("minimum_importer_version")
            ?: throw IllegalArgumentException("manifest.json missing or invalid integer 'minimum_importer_version'.")
        val exportedAtUtc = obj.stringOrNull("exported_at_utc")?.takeIf { it.isNotBlank() }
            ?: throw IllegalArgumentException("manifest.json missing 'exported_at_utc'.")
        val appVersion = obj.stringOrNull("package_app_version")?.takeIf { it.isNotBlank() }
            ?: throw IllegalArgumentException("manifest.json missing 'package_app_version'.")
        val profileName = obj.stringOrNull("profile_name")?.takeIf { it.isNotBlank() }
            ?: throw IllegalArgumentException("manifest.json missing 'profile_name'.")
        val dosboxRev = obj.stringOrNull("dosbox_x_revision")?.takeIf { it.isNotBlank() }
            ?: "unknown"

        val entriesArr = obj.arrOrNull("entries")
            ?: throw IllegalArgumentException("manifest.json missing 'entries' array.")

        val entries = mutableListOf<MgcManifestEntry>()
        val seenPaths = HashSet<String>()
        for (item in entriesArr.items) {
            val eObj = item as? StrictJson.JsonObj
                ?: throw IllegalArgumentException("manifest.json entry must be an object.")
            val path = eObj.stringOrNull("path")
                ?: throw IllegalArgumentException("manifest.json entry missing 'path'.")
            val validPath = MgcFilenameUtil.validateArchiveEntryPath(path).getOrThrow()
            if (validPath == MgcConstants.ENTRY_MANIFEST) {
                throw IllegalArgumentException("manifest.json must not list itself in 'entries'.")
            }
            if (!seenPaths.add(validPath)) {
                throw IllegalArgumentException("manifest.json contains duplicate entry path '$validPath'.")
            }
            val sizeBytes = eObj.longOrNull("size_bytes")
                ?: throw IllegalArgumentException("manifest.json entry '$validPath' missing 'size_bytes'.")
            if (sizeBytes < 0L) {
                throw IllegalArgumentException("manifest.json entry '$validPath' has negative size.")
            }
            val sha = eObj.stringOrNull("sha256")
                ?: throw IllegalArgumentException("manifest.json entry '$validPath' missing 'sha256'.")
            if (!SHA256_HEX_REGEX.matches(sha)) {
                throw IllegalArgumentException("manifest.json entry '$validPath' has invalid SHA-256 digest format.")
            }
            entries.add(MgcManifestEntry(validPath, sizeBytes, sha.lowercase(Locale.US)))
        }

        val extras = obj.map.filterKeys { it !in KNOWN_MANIFEST_KEYS }
        MgcManifest(
            formatId = formatId,
            formatVersion = formatVersion,
            minimumImporterVersion = minImporterVersion,
            exportedAtUtc = exportedAtUtc,
            packageAppVersion = appVersion,
            profileName = profileName,
            dosboxXRevision = dosboxRev,
            entries = entries,
            extraFields = extras
        )
    }

    fun toPortableProfilePayload(
        profile: DosProfileEntity,
        drives: List<DriveMappingEntity>,
        includedAssetsByDriveLetter: Map<String, Pair<String, Long>>,
        appVersion: String,
        exportedAtUtc: String
    ): MgcProfilePayload {
        val driveRefs = drives.map { d ->
            val letter = d.driveLetter.uppercase(Locale.US)
            val assetInfo = includedAssetsByDriveLetter[letter]
            val portableName = sanitizePortableDisplayName(d.displayName, letter)
            if (assetInfo != null) {
                MgcDriveRef(
                    driveLetter = letter,
                    mediaType = d.mediaType,
                    displayName = portableName,
                    volumeLabel = d.volumeLabel,
                    readOnly = d.readOnly,
                    isMounted = d.isMounted,
                    status = MgcConstants.DRIVE_STATUS_INCLUDED,
                    assetPath = assetInfo.first,
                    expectedSizeBytes = assetInfo.second
                )
            } else {
                MgcDriveRef(
                    driveLetter = letter,
                    mediaType = d.mediaType,
                    displayName = portableName,
                    volumeLabel = d.volumeLabel,
                    readOnly = d.readOnly,
                    isMounted = d.isMounted,
                    status = MgcConstants.DRIVE_STATUS_RELINK_REQUIRED,
                    assetPath = null,
                    expectedSizeBytes = d.fileSizeBytes
                )
            }
        }
        return MgcProfilePayload(
            name = profile.name,
            badgeLabel = profile.badgeLabel,
            badgeColorHex = profile.badgeColorHex,
            groupName = profile.groupName,
            description = profile.description,
            machine = profile.machine,
            cpuType = profile.cpuType,
            cpuCore = profile.cpuCore,
            cpuCycles = profile.cpuCycles,
            memoryMb = profile.memoryMb,
            videoAdapter = profile.videoAdapter,
            soundDevice = profile.soundDevice,
            midiDevice = profile.midiDevice,
            keyboardLayout = profile.keyboardLayout,
            scaler = profile.scaler,
            secureMode = profile.secureMode,
            keyboardVisible = profile.keyboardVisible,
            keyboardStyle = profile.keyboardStyle,
            keyboardOpacity = profile.keyboardOpacity,
            keyboardHeightPercent = profile.keyboardHeightPercent,
            mouseMode = profile.mouseMode,
            mouseSensitivity = profile.mouseSensitivity,
            controllerMapJson = profile.controllerMapJson,
            provenance = MgcProvenance(
                originalProfileId = profile.id,
                sourceAppVersion = appVersion,
                exportedAtUtc = exportedAtUtc
            ),
            drives = driveRefs
        )
    }

    fun serializeProfilePayload(payload: MgcProfilePayload): String {
        val map = linkedMapOf<String, StrictJson.JsonVal>()
        map["name"] = StrictJson.str(payload.name)
        map["badge_label"] = StrictJson.str(payload.badgeLabel)
        map["badge_color_hex"] = StrictJson.str(payload.badgeColorHex)
        map["group_name"] = StrictJson.str(payload.groupName)
        map["description"] = StrictJson.str(payload.description)
        map["machine"] = StrictJson.str(payload.machine)
        map["cpu_type"] = StrictJson.str(payload.cpuType)
        map["cpu_core"] = StrictJson.str(payload.cpuCore)
        map["cpu_cycles"] = StrictJson.str(payload.cpuCycles)
        map["memory_mb"] = StrictJson.num(payload.memoryMb)
        map["video_adapter"] = StrictJson.str(payload.videoAdapter)
        map["sound_device"] = StrictJson.str(payload.soundDevice)
        map["midi_device"] = StrictJson.str(payload.midiDevice)
        map["keyboard_layout"] = StrictJson.str(payload.keyboardLayout)
        map["scaler"] = StrictJson.str(payload.scaler)
        map["secure_mode"] = StrictJson.bool(payload.secureMode)
        map["keyboard_visible"] = StrictJson.bool(payload.keyboardVisible)
        map["keyboard_style"] = StrictJson.str(payload.keyboardStyle)
        map["keyboard_opacity"] = StrictJson.num(payload.keyboardOpacity)
        map["keyboard_height_percent"] = StrictJson.num(payload.keyboardHeightPercent)
        map["mouse_mode"] = StrictJson.str(payload.mouseMode)
        map["mouse_sensitivity"] = StrictJson.num(payload.mouseSensitivity)
        map["controller_map_json"] = StrictJson.str(payload.controllerMapJson)

        val provMap = linkedMapOf<String, StrictJson.JsonVal>()
        if (payload.provenance.originalProfileId != null) {
            provMap["original_profile_id"] = StrictJson.num(payload.provenance.originalProfileId)
        }
        provMap["source_app_version"] = StrictJson.str(payload.provenance.sourceAppVersion)
        provMap["exported_at_utc"] = StrictJson.str(payload.provenance.exportedAtUtc)
        map["provenance"] = StrictJson.JsonObj(provMap)

        map["drives"] = StrictJson.arr(
            payload.drives.map { d ->
                val dMap = linkedMapOf<String, StrictJson.JsonVal>()
                dMap["drive_letter"] = StrictJson.str(d.driveLetter)
                dMap["media_type"] = StrictJson.str(d.mediaType)
                dMap["display_name"] = StrictJson.str(d.displayName)
                dMap["volume_label"] = StrictJson.str(d.volumeLabel)
                dMap["read_only"] = StrictJson.bool(d.readOnly)
                dMap["is_mounted"] = StrictJson.bool(d.isMounted)
                dMap["status"] = StrictJson.str(d.status)
                if (d.assetPath != null) {
                    dMap["asset_path"] = StrictJson.str(d.assetPath)
                }
                dMap["expected_size_bytes"] = StrictJson.num(d.expectedSizeBytes)
                StrictJson.JsonObj(dMap)
            }
        )

        for ((k, v) in payload.extraFields) {
            if (k !in KNOWN_PROFILE_KEYS) map[k] = v
        }
        return StrictJson.stringify(StrictJson.JsonObj(map), pretty = true) + "\n"
    }

    fun parseProfilePayload(rawJson: String): Result<MgcProfilePayload> = runCatching {
        val obj = StrictJson.parseObject(rawJson)
        val name = obj.stringOrNull("name")?.trim()?.takeIf { it.isNotEmpty() }
            ?: throw IllegalArgumentException("profile.json missing required non-empty 'name'.")
        val machine = obj.stringOrNull("machine")?.takeIf { it.isNotBlank() }
            ?: throw IllegalArgumentException("profile.json missing 'machine'.")
        val memoryMb = obj.intOrNull("memory_mb")
            ?: throw IllegalArgumentException("profile.json missing integer 'memory_mb'.")
        if (memoryMb !in 1..512) {
            throw IllegalArgumentException("profile.json 'memory_mb' ($memoryMb) must be between 1 and 512.")
        }

        val provObj = obj.objOrNull("provenance")
        val provenance = MgcProvenance(
            originalProfileId = provObj?.longOrNull("original_profile_id"),
            sourceAppVersion = provObj?.stringOrNull("source_app_version") ?: "unknown",
            exportedAtUtc = provObj?.stringOrNull("exported_at_utc") ?: ""
        )

        val drivesArr = obj.arrOrNull("drives")
            ?: throw IllegalArgumentException("profile.json missing 'drives' array.")
        val drives = drivesArr.items.map { item ->
            val dObj = item as? StrictJson.JsonObj
                ?: throw IllegalArgumentException("profile.json drive entry must be an object.")
            val letter = dObj.stringOrNull("drive_letter")?.trim()?.uppercase(Locale.US)
                ?: throw IllegalArgumentException("profile.json drive missing 'drive_letter'.")
            if (letter.length != 1 || letter[0] !in 'A'..'Z') {
                throw IllegalArgumentException("Invalid DOS drive letter '$letter'.")
            }
            val displayName = dObj.stringOrNull("display_name").orEmpty()
            assertPortableText("drive.display_name", displayName)
            val status = dObj.stringOrNull("status") ?: MgcConstants.DRIVE_STATUS_RELINK_REQUIRED
            if (status != MgcConstants.DRIVE_STATUS_INCLUDED && status != MgcConstants.DRIVE_STATUS_RELINK_REQUIRED) {
                throw IllegalArgumentException("Invalid drive status '$status'.")
            }
            val assetPath = dObj.stringOrNull("asset_path")?.let { rawPath ->
                val valid = MgcFilenameUtil.validateArchiveEntryPath(rawPath).getOrThrow()
                if (!valid.startsWith("assets/")) {
                    throw IllegalArgumentException("Drive asset_path must reside inside 'assets/'.")
                }
                valid
            }
            if (status == MgcConstants.DRIVE_STATUS_INCLUDED && assetPath == null) {
                throw IllegalArgumentException("Drive $letter marked 'included' without 'asset_path'.")
            }
            MgcDriveRef(
                driveLetter = letter,
                mediaType = dObj.stringOrNull("media_type") ?: "FOLDER",
                displayName = displayName,
                volumeLabel = dObj.stringOrNull("volume_label").orEmpty(),
                readOnly = dObj.boolOrNull("read_only") ?: false,
                isMounted = dObj.boolOrNull("is_mounted") ?: true,
                status = status,
                assetPath = assetPath,
                expectedSizeBytes = (dObj.longOrNull("expected_size_bytes") ?: 0L).coerceAtLeast(0L)
            )
        }

        val extras = obj.map.filterKeys { it !in KNOWN_PROFILE_KEYS }
        MgcProfilePayload(
            name = name,
            badgeLabel = obj.stringOrNull("badge_label")?.take(4)?.ifBlank { "DOS" } ?: "DOS",
            badgeColorHex = obj.stringOrNull("badge_color_hex")?.ifBlank { "#FFB300" } ?: "#FFB300",
            groupName = obj.stringOrNull("group_name")?.ifBlank { "General" } ?: "General",
            description = obj.stringOrNull("description").orEmpty(),
            machine = machine,
            cpuType = obj.stringOrNull("cpu_type") ?: "auto",
            cpuCore = obj.stringOrNull("cpu_core") ?: "auto",
            cpuCycles = obj.stringOrNull("cpu_cycles") ?: "auto",
            memoryMb = memoryMb,
            videoAdapter = obj.stringOrNull("video_adapter") ?: machine,
            soundDevice = obj.stringOrNull("sound_device") ?: "sb16",
            midiDevice = obj.stringOrNull("midi_device") ?: "none",
            keyboardLayout = obj.stringOrNull("keyboard_layout") ?: "auto",
            scaler = obj.stringOrNull("scaler") ?: "normal2x",
            secureMode = obj.boolOrNull("secure_mode") ?: true,
            keyboardVisible = obj.boolOrNull("keyboard_visible") ?: true,
            keyboardStyle = obj.stringOrNull("keyboard_style") ?: "full",
            keyboardOpacity = (obj.intOrNull("keyboard_opacity") ?: 90).coerceIn(30, 100),
            keyboardHeightPercent = (obj.intOrNull("keyboard_height_percent") ?: 36).coerceIn(20, 60),
            mouseMode = obj.stringOrNull("mouse_mode") ?: "absolute",
            mouseSensitivity = (obj.intOrNull("mouse_sensitivity") ?: 100).coerceIn(10, 300),
            controllerMapJson = obj.stringOrNull("controller_map_json") ?: "{}",
            provenance = provenance,
            drives = drives,
            extraFields = extras
        )
    }

    private fun sanitizePortableDisplayName(raw: String, letter: String): String {
        val trimmed = raw.substringAfterLast('/').substringAfterLast('\\').trim()
        val lower = trimmed.lowercase(Locale.US)
        if (trimmed.isEmpty() || FORBIDDEN_PORTABLE_PATH_PATTERNS.any { lower.contains(it) }) {
            return "Drive_${letter}_Media"
        }
        return trimmed
    }

    private fun assertPortableText(field: String, value: String) {
        val lower = value.lowercase(Locale.US)
        for (pattern in FORBIDDEN_PORTABLE_PATH_PATTERNS) {
            if (lower.contains(pattern)) {
                throw IllegalArgumentException("Non-portable URI or host path detected in '$field'.")
            }
        }
    }
}
