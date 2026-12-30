package com.example.data.saf

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.StatFs
import android.provider.OpenableColumns
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

data class SafFileInfo(
    val uri: Uri,
    val displayName: String,
    val sizeBytes: Long
)

data class StagedFileItem(
    val file: File,
    val name: String,
    val relativePath: String,
    val isDirectory: Boolean,
    val sizeBytes: Long,
    val lastModified: Long
)

/**
 * Manages app-private DOS storage and Android Storage Access Framework (SAF) bridging.
 * Never requests broad storage permissions; tracks persisted SAF permissions and handles revocations.
 */
class SafStorageManager(private val context: Context) {

    val profilesDir: File by lazy {
        File(context.filesDir, "profiles").apply { mkdirs() }
    }

    val backupsDir: File by lazy {
        File(context.filesDir, "config_backups").apply { mkdirs() }
    }

    val dosStorageDir: File by lazy {
        File(context.filesDir, "dos_storage").apply { mkdirs() }
    }

    val stagedMediaDir: File by lazy {
        File(context.filesDir, "staged_media").apply { mkdirs() }
    }

    fun getAvailableBytes(): Long {
        return try {
            val stat = StatFs(context.filesDir.absolutePath)
            stat.availableBlocksLong * stat.blockSizeLong
        } catch (_: Exception) {
            0L
        }
    }

    fun getStagedBytes(): Long = directorySize(stagedMediaDir) + directorySize(dosStorageDir)

    fun directorySize(dir: File): Long {
        if (!dir.exists()) return 0L
        var total = 0L
        dir.walkTopDown().forEach { f ->
            if (f.isFile) total += f.length()
        }
        return total
    }

    fun hasPersistedPermission(uriString: String): Boolean {
        if (uriString.isBlank()) return false
        val uri = runCatching { Uri.parse(uriString) }.getOrNull() ?: return false
        return context.contentResolver.persistedUriPermissions.any { perm ->
            perm.uri == uri && perm.isReadPermission
        }
    }

    fun takePersistablePermission(uri: Uri, writeAccess: Boolean = false) {
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or
            if (writeAccess) Intent.FLAG_GRANT_WRITE_URI_PERMISSION else 0
        runCatching {
            context.contentResolver.takePersistableUriPermission(uri, flags)
        }
    }

    fun queryFileInfo(uri: Uri): SafFileInfo {
        var name = uri.lastPathSegment ?: "document"
        var size = 0L
        try {
            context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                if (cursor.moveToFirst()) {
                    if (nameIdx >= 0) name = cursor.getString(nameIdx) ?: name
                    if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) size = cursor.getLong(sizeIdx)
                }
            }
        } catch (_: Exception) {
            // Keep fallback info
        }
        return SafFileInfo(uri, sanitizeFileName(name), size)
    }

    fun stageUriToPrivateStorage(uri: Uri, targetDir: File = stagedMediaDir): Result<File> {
        return runCatching {
            targetDir.mkdirs()
            val info = queryFileInfo(uri)
            val safeName = info.displayName
            val destFile = resolveUniqueFile(targetDir, safeName)
            val tempFile = File(targetDir, "${destFile.name}.tmp")
            val input = context.contentResolver.openInputStream(uri)
                ?: throw IOException("Cannot open selected document URI.")
            input.use { inStream ->
                FileOutputStream(tempFile).use { outStream ->
                    inStream.copyTo(outStream, bufferSize = 32 * 1024)
                    runCatching { outStream.fd.sync() }
                }
            }
            if (!tempFile.renameTo(destFile)) {
                tempFile.delete()
                throw IOException("Failed to finalize staged file '${destFile.name}'.")
            }
            destFile
        }
    }

    fun exportFileToUri(sourceFile: File, destUri: Uri): Result<Unit> {
        return runCatching {
            if (!sourceFile.exists() || !sourceFile.isFile) {
                throw IOException("Source file does not exist.")
            }
            val output = context.contentResolver.openOutputStream(destUri, "wt")
                ?: throw IOException("Cannot open destination URI for writing.")
            output.use { out ->
                sourceFile.inputStream().use { inp ->
                    inp.copyTo(out, bufferSize = 32 * 1024)
                }
            }
        }
    }

    fun writeTextAtomically(file: File, text: String): Result<Unit> {
        return runCatching {
            file.parentFile?.mkdirs()
            val tmp = File(file.parentFile, "${file.name}.tmp")
            FileOutputStream(tmp).use { out ->
                out.write(text.toByteArray(Charsets.UTF_8))
                runCatching { out.fd.sync() }
            }
            if (!tmp.renameTo(file)) {
                tmp.copyTo(file, overwrite = true)
                tmp.delete()
            }
        }
    }

    fun readTextFromUri(uri: Uri): Result<String> {
        return runCatching {
            val input = context.contentResolver.openInputStream(uri)
                ?: throw IOException("Cannot read selected file.")
            input.bufferedReader(Charsets.UTF_8).use { it.readText() }
        }
    }

    fun writeTextToUri(uri: Uri, text: String): Result<Unit> {
        return runCatching {
            val output = context.contentResolver.openOutputStream(uri, "wt")
                ?: throw IOException("Cannot write to selected file.")
            output.bufferedWriter(Charsets.UTF_8).use { it.write(text) }
        }
    }

    fun listAppDosFiles(): List<StagedFileItem> {
        val list = mutableListOf<StagedFileItem>()
        if (dosStorageDir.exists()) {
            dosStorageDir.listFiles()?.sortedWith(compareBy({ !it.isDirectory }, { it.name.lowercase() }))
                ?.forEach { f ->
                    list.add(
                        StagedFileItem(
                            file = f,
                            name = f.name,
                            relativePath = f.name,
                            isDirectory = f.isDirectory,
                            sizeBytes = if (f.isDirectory) directorySize(f) else f.length(),
                            lastModified = f.lastModified()
                        )
                    )
                }
        }
        if (stagedMediaDir.exists()) {
            stagedMediaDir.listFiles()?.sortedBy { it.name.lowercase() }?.forEach { f ->
                if (f.isFile) {
                    list.add(
                        StagedFileItem(
                            file = f,
                            name = f.name,
                            relativePath = "staged_media/${f.name}",
                            isDirectory = false,
                            sizeBytes = f.length(),
                            lastModified = f.lastModified()
                        )
                    )
                }
            }
        }
        return list
    }

    fun renameFile(file: File, newName: String): Result<File> {
        return runCatching {
            val safe = sanitizeFileName(newName)
            val parent = file.parentFile ?: throw IOException("Missing parent directory.")
            val target = File(parent, safe)
            if (target.exists()) throw IOException("A file named '$safe' already exists.")
            if (!file.renameTo(target)) throw IOException("Rename failed.")
            target
        }
    }

    fun copyFileToDosStorage(source: File): Result<File> {
        return runCatching {
            val target = resolveUniqueFile(dosStorageDir, source.name)
            source.copyTo(target, overwrite = false)
            target
        }
    }

    fun deleteFileSafely(file: File): Boolean {
        val canonical = runCatching { file.canonicalPath }.getOrNull() ?: return false
        val rootDos = dosStorageDir.canonicalPath
        val rootStaged = stagedMediaDir.canonicalPath
        if (!canonical.startsWith(rootDos) && !canonical.startsWith(rootStaged)) {
            return false
        }
        return if (file.isDirectory) file.deleteRecursively() else file.delete()
    }

    fun clearStagedCache(): Long {
        val before = directorySize(stagedMediaDir)
        stagedMediaDir.listFiles()?.forEach { it.deleteRecursively() }
        return before
    }

    fun sanitizeFileName(raw: String): String {
        val cleaned = raw.replace(Regex("[/\\\\:*?\"<>|\\x00-\\x1F]"), "_").trim()
        return if (cleaned.isBlank() || cleaned == "." || cleaned == "..") "dos_file" else cleaned
    }

    private fun resolveUniqueFile(dir: File, name: String): File {
        var candidate = File(dir, name)
        if (!candidate.exists()) return candidate
        val dot = name.lastIndexOf('.')
        val base = if (dot > 0) name.substring(0, dot) else name
        val ext = if (dot > 0) name.substring(dot) else ""
        var counter = 1
        while (candidate.exists()) {
            candidate = File(dir, "${base}_${counter}$ext")
            counter++
        }
        return candidate
    }

    companion object {
        const val LARGE_FILE_WARNING_BYTES = 100L * 1024L * 1024L // 100 MB

        fun formatBytes(bytes: Long): String {
            if (bytes < 1024) return "$bytes B"
            val kb = bytes / 1024.0
            if (kb < 1024) return String.format("%.1f KB", kb)
            val mb = kb / 1024.0
            if (mb < 1024) return String.format("%.1f MB", mb)
            return String.format("%.2f GB", mb / 1024.0)
        }
    }
}
