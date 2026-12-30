package com.example.data.saf

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.StatFs
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

data class SafFileInfo(
    val uri: Uri,
    val displayName: String,
    val sizeBytes: Long
)

data class SafTreeSummary(
    val treeUri: Uri,
    val displayName: String,
    val fileCount: Int,
    val dirCount: Int,
    val totalBytes: Long,
    val hasReadPermission: Boolean,
    val hasWritePermission: Boolean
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

    val safMountsDir: File by lazy {
        File(dosStorageDir, "saf_mounts").apply { mkdirs() }
    }

    fun safMountDirFor(profileId: Long, driveLetter: String): File {
        val safeLetter = driveLetter.trim().uppercase().firstOrNull { it in 'A'..'Z' } ?: 'C'
        return File(safMountsDir, "profile_${profileId}_${safeLetter}").apply { mkdirs() }
    }

    fun cleanupSafMountDirectory(stagedPath: String): Boolean {
        if (stagedPath.isBlank()) return false
        val target = File(stagedPath)
        val canonical = runCatching { target.canonicalPath }.getOrNull() ?: return false
        val rootSaf = runCatching { safMountsDir.canonicalPath }.getOrNull() ?: return false
        if (!canonical.startsWith("$rootSaf${File.separator}")) return false
        return target.deleteRecursively()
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

    fun hasPersistedWritePermission(uriString: String): Boolean {
        if (uriString.isBlank()) return false
        val uri = runCatching { Uri.parse(uriString) }.getOrNull() ?: return false
        return context.contentResolver.persistedUriPermissions.any { perm ->
            perm.uri == uri && perm.isReadPermission && perm.isWritePermission
        }
    }

    fun takePersistablePermission(uri: Uri, writeAccess: Boolean = false): Pair<Boolean, Boolean> {
        var readOk = false
        var writeOk = false
        if (writeAccess) {
            val rwFlags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            val rwRes = runCatching {
                context.contentResolver.takePersistableUriPermission(uri, rwFlags)
            }
            if (rwRes.isSuccess) {
                readOk = true
                writeOk = true
                return readOk to writeOk
            }
        }
        val roRes = runCatching {
            context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        if (roRes.isSuccess) {
            readOk = true
        } else {
            readOk = hasPersistedPermission(uri.toString())
            writeOk = hasPersistedWritePermission(uri.toString())
        }
        return readOk to writeOk
    }

    fun getTreeDisplayName(treeUri: Uri): String {
        val docId = runCatching { DocumentsContract.getTreeDocumentId(treeUri) }.getOrNull()
        if (docId != null) {
            val rootDocUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
            val info = queryFileInfo(rootDocUri)
            if (info.displayName.isNotBlank() && info.displayName != "document") {
                return info.displayName
            }
            val colon = docId.lastIndexOf(':')
            if (colon >= 0 && colon + 1 < docId.length) {
                val tail = docId.substring(colon + 1).trim('/').substringAfterLast('/')
                if (tail.isNotBlank()) return sanitizeFileName(tail)
            }
        }
        return sanitizeFileName(treeUri.lastPathSegment ?: "DOS_Folder")
    }

    fun inspectSafTree(treeUri: Uri, maxEntries: Int = MAX_TREE_ENTRIES): Result<SafTreeSummary> {
        return runCatching {
            val rootDocId = DocumentsContract.getTreeDocumentId(treeUri)
            val displayName = getTreeDisplayName(treeUri)
            val readOk = hasPersistedPermission(treeUri.toString())
            val writeOk = hasPersistedWritePermission(treeUri.toString())

            var files = 0
            var dirs = 0
            var totalBytes = 0L
            val queue = ArrayDeque<String>()
            val visited = HashSet<String>()
            queue.add(rootDocId)
            visited.add(rootDocId)

            val projection = arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE,
                DocumentsContract.Document.COLUMN_SIZE
            )

            while (queue.isNotEmpty() && (files + dirs) < maxEntries) {
                val parentDocId = queue.removeFirst()
                val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)
                context.contentResolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
                    val idIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                    val mimeIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)
                    val sizeIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_SIZE)
                    while (cursor.moveToNext() && (files + dirs) < maxEntries) {
                        val childId = if (idIdx >= 0) cursor.getString(idIdx) else null
                        if (childId.isNullOrBlank() || !visited.add(childId)) continue
                        val mime = if (mimeIdx >= 0) cursor.getString(mimeIdx) else null
                        val size = if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) cursor.getLong(sizeIdx) else 0L
                        if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                            dirs++
                            queue.addLast(childId)
                        } else {
                            files++
                            if (size > 0L) totalBytes += size
                        }
                    }
                }
            }

            SafTreeSummary(
                treeUri = treeUri,
                displayName = displayName,
                fileCount = files,
                dirCount = dirs,
                totalBytes = totalBytes,
                hasReadPermission = readOk,
                hasWritePermission = writeOk
            )
        }
    }

    fun stageSafTreeToDirectory(
        treeUri: Uri,
        targetDir: File,
        cleanFirst: Boolean = true,
        maxEntries: Int = MAX_TREE_ENTRIES,
        onProgress: ((copiedFiles: Int, currentName: String) -> Unit)? = null
    ): Result<SafTreeSummary> {
        return runCatching {
            val targetCanonical = targetDir.canonicalPath
            val allowedDos = dosStorageDir.canonicalPath
            val allowedStaged = stagedMediaDir.canonicalPath
            if (!targetCanonical.startsWith(allowedDos) && !targetCanonical.startsWith(allowedStaged)) {
                throw SecurityException("Target mount directory is outside app-managed DOS storage.")
            }
            if (cleanFirst && targetDir.exists()) {
                targetDir.listFiles()?.forEach { it.deleteRecursively() }
            }
            targetDir.mkdirs()

            val rootDocId = DocumentsContract.getTreeDocumentId(treeUri)
            val displayName = getTreeDisplayName(treeUri)
            val readOk = hasPersistedPermission(treeUri.toString())
            val writeOk = hasPersistedWritePermission(treeUri.toString())

            var fileCount = 0
            var dirCount = 0
            var totalBytes = 0L

            data class TreeNode(val docId: String, val relativeSegments: List<String>)
            val queue = ArrayDeque<TreeNode>()
            val visited = HashSet<String>()
            queue.add(TreeNode(rootDocId, emptyList()))
            visited.add(rootDocId)

            val projection = arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE,
                DocumentsContract.Document.COLUMN_SIZE
            )

            while (queue.isNotEmpty() && (fileCount + dirCount) < maxEntries) {
                val node = queue.removeFirst()
                val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, node.docId)
                context.contentResolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
                    val idIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                    val nameIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                    val mimeIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)
                    val sizeIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_SIZE)

                    while (cursor.moveToNext() && (fileCount + dirCount) < maxEntries) {
                        val childId = if (idIdx >= 0) cursor.getString(idIdx) else null
                        if (childId.isNullOrBlank() || !visited.add(childId)) continue
                        val rawName = if (nameIdx >= 0) cursor.getString(nameIdx) else "item"
                        val safeSegment = sanitizeFileName(rawName ?: "item")
                        val nextSegments = node.relativeSegments + safeSegment
                        val dest = resolveSafeRelativeChild(targetDir, nextSegments)
                        val mime = if (mimeIdx >= 0) cursor.getString(mimeIdx) else null

                        if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                            dest.mkdirs()
                            dirCount++
                            queue.addLast(TreeNode(childId, nextSegments))
                        } else {
                            dest.parentFile?.mkdirs()
                            val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, childId)
                            val tmp = File(dest.parentFile, "${dest.name}.tmp")
                            val input = context.contentResolver.openInputStream(docUri)
                                ?: throw IOException("Cannot read SAF file '$safeSegment'.")
                            input.use { inStream ->
                                FileOutputStream(tmp).use { outStream ->
                                    inStream.copyTo(outStream, bufferSize = 32 * 1024)
                                    runCatching { outStream.fd.sync() }
                                }
                            }
                            if (!tmp.renameTo(dest)) {
                                tmp.copyTo(dest, overwrite = true)
                                tmp.delete()
                            }
                            val written = dest.length().takeIf { it > 0L }
                                ?: (if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) cursor.getLong(sizeIdx) else 0L)
                            totalBytes += written
                            fileCount++
                            onProgress?.invoke(fileCount, safeSegment)
                        }
                    }
                }
            }

            SafTreeSummary(
                treeUri = treeUri,
                displayName = displayName,
                fileCount = fileCount,
                dirCount = dirCount,
                totalBytes = totalBytes,
                hasReadPermission = readOk,
                hasWritePermission = writeOk
            )
        }
    }

    fun syncDirectoryBackToSaf(
        localDir: File,
        treeUri: Uri,
        onProgress: ((syncedFiles: Int, currentName: String) -> Unit)? = null
    ): Result<Int> {
        return runCatching {
            if (!localDir.exists() || !localDir.isDirectory) {
                throw IOException("Staged DOS directory does not exist.")
            }
            if (!hasPersistedPermission(treeUri.toString())) {
                throw SecurityException("SAF folder permission was revoked. Please relink the folder.")
            }
            val rootDocId = DocumentsContract.getTreeDocumentId(treeUri)
            var synced = 0
            synced = syncDirRecursive(localDir, treeUri, rootDocId, synced, onProgress)
            synced
        }
    }

    private fun syncDirRecursive(
        localDir: File,
        treeUri: Uri,
        parentDocId: String,
        initialCount: Int,
        onProgress: ((Int, String) -> Unit)?
    ): Int {
        var count = initialCount
        val existingChildren = queryChildDocMap(treeUri, parentDocId)
        val entries = localDir.listFiles()?.sortedBy { it.name.lowercase() }.orEmpty()

        for (entry in entries) {
            if (entry.name.endsWith(".tmp")) continue
            val safeName = sanitizeFileName(entry.name)
            val parentDocUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, parentDocId)
            val match = existingChildren[safeName]

            if (entry.isDirectory) {
                val targetDirUri = if (match != null && match.second == DocumentsContract.Document.MIME_TYPE_DIR) {
                    DocumentsContract.buildDocumentUriUsingTree(treeUri, match.first)
                } else {
                    DocumentsContract.createDocument(
                        context.contentResolver,
                        parentDocUri,
                        DocumentsContract.Document.MIME_TYPE_DIR,
                        safeName
                    ) ?: throw IOException("Unable to create SAF directory '$safeName'.")
                }
                val childDocId = DocumentsContract.getDocumentId(targetDirUri)
                count = syncDirRecursive(entry, treeUri, childDocId, count, onProgress)
            } else {
                val targetFileUri = if (match != null && match.second != DocumentsContract.Document.MIME_TYPE_DIR) {
                    DocumentsContract.buildDocumentUriUsingTree(treeUri, match.first)
                } else {
                    DocumentsContract.createDocument(
                        context.contentResolver,
                        parentDocUri,
                        "application/octet-stream",
                        safeName
                    ) ?: throw IOException("Unable to create SAF file '$safeName'.")
                }
                val out = context.contentResolver.openOutputStream(targetFileUri, "wt")
                    ?: throw IOException("Unable to write SAF file '$safeName' (folder may be read-only).")
                out.use { output ->
                    entry.inputStream().use { inp ->
                        inp.copyTo(output, bufferSize = 32 * 1024)
                    }
                }
                count++
                onProgress?.invoke(count, safeName)
            }
        }
        return count
    }

    private fun queryChildDocMap(treeUri: Uri, parentDocId: String): Map<String, Pair<String, String?>> {
        val result = mutableMapOf<String, Pair<String, String?>>()
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE
        )
        context.contentResolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
            val idIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
            val nameIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
            val mimeIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)
            while (cursor.moveToNext()) {
                val id = if (idIdx >= 0) cursor.getString(idIdx) else null
                val name = if (nameIdx >= 0) cursor.getString(nameIdx) else null
                val mime = if (mimeIdx >= 0) cursor.getString(mimeIdx) else null
                if (!id.isNullOrBlank() && !name.isNullOrBlank()) {
                    result[sanitizeFileName(name)] = id to mime
                }
            }
        }
        return result
    }

    fun resolveSafeRelativeChild(baseDir: File, relativeSegments: List<String>): File {
        var current = baseDir
        for (raw in relativeSegments) {
            val safe = sanitizeFileName(raw)
            current = File(current, safe)
        }
        val baseCanonical = baseDir.canonicalPath
        val targetCanonical = current.canonicalPath
        if (targetCanonical != baseCanonical && !targetCanonical.startsWith("$baseCanonical${File.separator}")) {
            throw SecurityException("Path traversal blocked for SAF relative path.")
        }
        return current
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
        const val MAX_TREE_ENTRIES = 5000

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
