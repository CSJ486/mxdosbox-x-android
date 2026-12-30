package com.example.data.mgc

import java.text.Normalizer

/**
 * Filename normalization and archive path security helpers for `.mgc` profile bundles.
 */
object MgcFilenameUtil {

    const val MGC_EXTENSION = ".mgc"
    const val MGC_FILENAME_SUFFIX = "_mxdosboxx.mgc"
    const val MGC_MIME_TYPE = "application/vnd.mxdosboxx.profile"
    const val FALLBACK_STEM = "Imported_Profile"
    const val DEFAULT_MAX_STEM_CHARS = 64

    private val CONTROL_AND_UNSAFE_REGEX = Regex("[/\\\\:*?\"<>|.\\x00-\\x1F\\x7F]")
    private val WHITESPACE_RUN_REGEX = Regex("\\s+")
    private val UNDERSCORE_RUN_REGEX = Regex("_+")
    private val DRIVE_PREFIX_REGEX = Regex("^[A-Za-z]:.*")
    private val SAFE_ASSET_NAME_REGEX = Regex("^[A-Za-z0-9][A-Za-z0-9._-]{0,120}$")

    /**
     * Produces the exact default export filename `<safe-profile-name>_mxdosboxx.mgc`.
     * Preserves Unicode letters/digits, collapses whitespace to `_`, strips unsafe chars,
     * prevents `_mxdosboxx` duplication, and falls back to `Imported_Profile_mxdosboxx.mgc`.
     */
    fun defaultExportFilename(displayName: String): String {
        val stem = normalizeStem(displayName)
        return "$stem$MGC_FILENAME_SUFFIX"
    }

    fun normalizeStem(displayName: String, maxChars: Int = DEFAULT_MAX_STEM_CHARS): String {
        val normalized = Normalizer.normalize(displayName.trim(), Normalizer.Form.NFC)
        if (normalized.isEmpty()) return FALLBACK_STEM

        var stem = normalized
            .replace(WHITESPACE_RUN_REGEX, "_")
            .replace(CONTROL_AND_UNSAFE_REGEX, "_")
            .replace(UNDERSCORE_RUN_REGEX, "_")
            .trim { it == '_' || it == '.' || it == ' ' }

        if (stem.equals("_mxdosboxx", ignoreCase = true)) {
            return FALLBACK_STEM
        }
        if (stem.lowercase().endsWith("_mxdosboxx")) {
            val stripped = stem.substring(0, stem.length - "_mxdosboxx".length)
                .trim { it == '_' || it == '.' || it == ' ' }
            if (stripped.isNotEmpty()) {
                stem = stripped
            }
        }
        if (stem.lowercase().endsWith(".mgc")) {
            val stripped = stem.substring(0, stem.length - ".mgc".length)
                .trim { it == '_' || it == '.' || it == ' ' }
            if (stripped.isNotEmpty()) {
                stem = stripped
            }
        }

        if (stem.isEmpty() || stem == "." || stem == ".." || stem.contains("..")) {
            return FALLBACK_STEM
        }

        stem = truncateCodePointSafe(stem, maxChars)
            .trim { it == '_' || it == '.' || it == ' ' }

        if (stem.isEmpty() || stem == "." || stem == ".." || stem.contains("..")) {
            return FALLBACK_STEM
        }
        return stem
    }

    fun truncateCodePointSafe(input: String, maxChars: Int): String {
        if (maxChars <= 0) return ""
        if (input.length <= maxChars) return input
        var end = maxChars
        if (end > 0 && Character.isHighSurrogate(input[end - 1])) {
            end--
        }
        return input.substring(0, end)
    }

    /**
     * Strict fail-closed validation for ZIP archive entry names inside `.mgc` bundles.
     * Allowed paths:
     * - `manifest.json`
     * - `profile.json`
     * - `dosbox-x.conf`
     * - `assets/<single_safe_filename>`
     */
    fun validateArchiveEntryPath(rawPath: String): Result<String> {
        if (rawPath.isEmpty()) {
            return Result.failure(IllegalArgumentException("Archive entry path is empty."))
        }
        if (rawPath.any { it.code < 0x20 || it.code == 0x7F }) {
            return Result.failure(IllegalArgumentException("Archive entry contains control characters."))
        }
        if (rawPath.startsWith("/") || rawPath.contains('\\') || DRIVE_PREFIX_REGEX.matches(rawPath)) {
            return Result.failure(IllegalArgumentException("Unsafe absolute or drive-prefixed archive path: '$rawPath'."))
        }
        if (rawPath.endsWith("/")) {
            return Result.failure(IllegalArgumentException("Directory entries are not permitted in .mgc archives: '$rawPath'."))
        }

        val segments = rawPath.split('/')
        if (segments.any { it.isEmpty() || it == "." || it == ".." }) {
            return Result.failure(IllegalArgumentException("Unsafe relative or traversal segment in archive path: '$rawPath'."))
        }

        return when (segments.size) {
            1 -> {
                val name = segments[0]
                if (name == "manifest.json" || name == "profile.json" || name == "dosbox-x.conf") {
                    Result.success(name)
                } else {
                    Result.failure(IllegalArgumentException("Unexpected top-level archive entry: '$name'."))
                }
            }
            2 -> {
                if (segments[0] != "assets") {
                    Result.failure(IllegalArgumentException("Unexpected subdirectory '${segments[0]}' in archive."))
                } else {
                    val fileName = segments[1]
                    if (!SAFE_ASSET_NAME_REGEX.matches(fileName) || fileName.contains("..")) {
                        Result.failure(IllegalArgumentException("Unsafe asset filename '$fileName'."))
                    } else {
                        Result.success("assets/$fileName")
                    }
                }
            }
            else -> Result.failure(IllegalArgumentException("Nested directories beyond 'assets/' are not permitted: '$rawPath'."))
        }
    }

    /**
     * Generates a collision-free safe relative archive path under `assets/` preserving a safe extension.
     */
    fun generateSafeAssetArchivePath(index: Int, originalDisplayName: String): String {
        val rawExt = originalDisplayName.substringAfterLast('.', "")
            .lowercase()
            .filter { it in 'a'..'z' || it in '0'..'9' }
            .take(8)
        val ext = if (rawExt.isNotEmpty()) ".$rawExt" else ".bin"
        return "assets/disk_%04d%s".format(index + 1, ext)
    }

    /**
     * Generates a safe unique local staging filename for an extracted asset, keeping original name as metadata only.
     */
    fun generateSafeStagedAssetFilename(index: Int, archiveAssetPath: String): String {
        val rawExt = archiveAssetPath.substringAfterLast('.', "")
            .lowercase()
            .filter { it in 'a'..'z' || it in '0'..'9' }
            .take(8)
        val ext = if (rawExt.isNotEmpty()) ".$rawExt" else ".bin"
        return "asset_%04d%s".format(index + 1, ext)
    }
}
