package com.example.data

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.StatFs
import android.provider.OpenableColumns
import androidx.core.content.ContextCompat
import androidx.documentfile.provider.DocumentFile
import java.io.File
import java.io.FileOutputStream

data class FreeSpaceCheck(
    val availableBytes: Long,
    val recommendedBytes: Long,
    val hasRecommendedSpace: Boolean,
    val hasMinimumSpace: Boolean,
    val message: String
) {
    val hasRec: Boolean get() = hasRecommendedSpace
    val hasMin: Boolean get() = hasMinimumSpace
}

class StorageHelper(private val context: Context) {

    fun hasReadPermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            true
        } else {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.READ_EXTERNAL_STORAGE
            ) == PackageManager.PERMISSION_GRANTED
        }
    }

    fun getDisplayName(uri: Uri, fallback: String = "media_file"): String {
        if (uri.scheme == "file") {
            return File(uri.path ?: fallback).name
        }
        var name = fallback
        runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0 && !c.isNull(idx)) name = c.getString(idx)
                }
            }
        }
        return name.ifBlank { uri.lastPathSegment?.substringAfterLast('/') ?: fallback }
    }

    fun resolveOrCopyToWorkFile(
        uriString: String,
        targetDir: File,
        fallbackName: String,
        onBytesCopied: (Long) -> Unit = {}
    ): File {
        if (uriString.isBlank()) {
            throw IllegalArgumentException(
                "Missing media source URI for '$fallbackName'\n" +
                    "Cause: No valid file path or content URI is stored for this item.\n" +
                    "Fix: Relink or re-import '$fallbackName' using the file picker."
            )
        }
        if (!uriString.contains("://")) {
            val f = File(uriString)
            if (f.exists() && f.canRead()) return f
        }
        val uri = Uri.parse(uriString)
        if (uri.scheme == "file") {
            val f = File(uri.path ?: "")
            if (f.exists() && f.canRead()) return f
        }

        targetDir.mkdirs()
        val safeName = getDisplayName(uri, fallbackName)
            .replace(Regex("[^a-zA-Z0-9._-]"), "_")
            .ifEmpty { fallbackName }
        val destFile = File(targetDir, safeName)
        if (destFile.exists() && destFile.length() > 0L) {
            return destFile
        }

        val input = context.contentResolver.openInputStream(uri)
            ?: throw IllegalStateException(
                "Cannot open media file '$fallbackName'\n" +
                    "Cause: Android could not open an input stream for '$uriString'. The file may have been moved, deleted, or had its SAF permission revoked.\n" +
                    "Fix: Relink or re-import '$fallbackName' using the file picker."
            )
        input.use { src ->
            FileOutputStream(destFile).use { dst ->
                val buf = ByteArray(262_144)
                var total = 0L
                while (true) {
                    val n = src.read(buf)
                    if (n <= 0) break
                    dst.write(buf, 0, n)
                    total += n
                    onBytesCopied(total)
                }
                dst.flush()
            }
        }
        return destFile
    }

    fun checkFreeSpaceForBuild(targetDir: File, discTargetBytes: Long): FreeSpaceCheck {
        targetDir.mkdirs()
        val stat = StatFs(targetDir.absolutePath)
        val avail = stat.availableBlocksLong * stat.blockSizeLong
        val recommended = discTargetBytes * 3L
        val minimum = (discTargetBytes.toDouble() * 1.15).toLong()
        val hasRec = avail >= recommended
        val hasMin = avail >= minimum
        val msg = when {
            !hasMin -> "Insufficient free storage: ${com.example.domain.Formatters.formatBytes(avail)} free, need at least ${com.example.domain.Formatters.formatBytes(minimum)}."
            !hasRec -> "Low headroom: ${com.example.domain.Formatters.formatBytes(avail)} free. Recommending 3× disc size (${com.example.domain.Formatters.formatBytes(recommended)}) for safe staging."
            else -> "Storage OK (${com.example.domain.Formatters.formatBytes(avail)} free)."
        }
        return FreeSpaceCheck(avail, recommended, hasRec, hasMin, msg)
    }

    fun isFat32Risk(estimatedOutputBytes: Long): Boolean = estimatedOutputBytes >= 4_294_967_296L

    fun exportFileToUri(sourceFile: File, destUri: Uri): Boolean {
        return runCatching {
            context.contentResolver.openOutputStream(destUri)?.use { out ->
                sourceFile.inputStream().buffered(262_144).use { src ->
                    src.copyTo(out, 262_144)
                }
                out.flush()
            } != null
        }.getOrDefault(false)
    }

    fun hasTreeUriWritePermission(uriString: String): Boolean {
        if (uriString.isBlank() || !uriString.startsWith("content://")) return false
        val target = Uri.parse(uriString)
        val persisted = runCatching {
            context.contentResolver.persistedUriPermissions.any { perm ->
                perm.uri == target && perm.isWritePermission
            }
        }.getOrDefault(false)
        if (persisted) return true
        return runCatching { DocumentFile.fromTreeUri(context, target)?.canWrite() == true }.getOrDefault(false)
    }

    fun hasDocUriWritePermission(uriString: String): Boolean {
        if (uriString.isBlank() || !uriString.startsWith("content://")) return false
        val target = Uri.parse(uriString)
        val persisted = runCatching {
            context.contentResolver.persistedUriPermissions.any { perm ->
                perm.uri == target && perm.isWritePermission
            }
        }.getOrDefault(false)
        if (persisted) return true
        return runCatching { DocumentFile.fromSingleUri(context, target)?.canWrite() == true }.getOrDefault(false)
    }

    fun saveTextToUri(uri: Uri, text: String): Boolean {
        return runCatching {
            val stream = runCatching { context.contentResolver.openOutputStream(uri, "wt") }.getOrNull()
                ?: context.contentResolver.openOutputStream(uri)
                ?: return@runCatching false
            stream.use { out ->
                out.write(text.toByteArray(Charsets.UTF_8))
                out.flush()
            }
            true
        }.getOrDefault(false)
    }

    fun describeTreeUri(uriString: String): String {
        if (uriString.isBlank()) return ""
        val uri = Uri.parse(uriString)
        val docName = runCatching { DocumentFile.fromTreeUri(context, uri)?.name }.getOrNull()
        val label = docName?.takeIf { it.isNotBlank() }
            ?: uri.lastPathSegment?.substringAfterLast(':')?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
            ?: "Selected Folder"
        return "$label\n$uriString"
    }

    fun exportFileToTreeUri(
        sourceFile: File,
        treeUri: Uri,
        targetName: String = sourceFile.name,
        mimeType: String = "application/octet-stream"
    ): Uri? {
        if (!sourceFile.exists() || !sourceFile.isFile) return null
        val safeName = targetName.replace(Regex("[^a-zA-Z0-9._-]"), "_").ifEmpty { sourceFile.name }
        return runCatching {
            val rootDoc = DocumentFile.fromTreeUri(context, treeUri) ?: return@runCatching null
            rootDoc.findFile(safeName)?.delete()
            val fileDoc = rootDoc.createFile(mimeType, safeName) ?: return@runCatching null
            val wrote = context.contentResolver.openOutputStream(fileDoc.uri)?.use { out ->
                sourceFile.inputStream().buffered(262_144).use { src ->
                    src.copyTo(out, 262_144)
                }
                out.flush()
                true
            } ?: false
            if (wrote) fileDoc.uri else null
        }.getOrNull()
    }

    fun exportFolderToSubfolderInTreeUri(
        sourceDir: File,
        treeUri: Uri,
        folderName: String
    ): Pair<Int, String?> {
        if (!sourceDir.exists() || !sourceDir.isDirectory) return 0 to null
        val safeFolder = folderName.replace(Regex("[^a-zA-Z0-9._-]"), "_").ifEmpty { sourceDir.name }
        return runCatching {
            val rootDoc = DocumentFile.fromTreeUri(context, treeUri) ?: return@runCatching 0 to null
            val targetDoc = rootDoc.findFile(safeFolder)?.takeIf { it.isDirectory }
                ?: rootDoc.createDirectory(safeFolder)
                ?: return@runCatching 0 to null
            val count = copyDirRecursive(sourceDir, targetDoc)
            count to targetDoc.uri.toString()
        }.getOrDefault(0 to null)
    }

    data class SafProjectDocFile(
        val name: String,
        val uri: Uri,
        val sizeBytes: Long,
        val lastModifiedMs: Long
    )

    fun isUriReadable(uriString: String): Boolean {
        if (uriString.isBlank()) return false
        if (!uriString.contains("://")) {
            val f = File(uriString)
            return f.exists() && f.isFile && f.canRead()
        }
        val uri = Uri.parse(uriString)
        if (uri.scheme == "file") {
            val f = File(uri.path ?: "")
            return f.exists() && f.isFile && f.canRead()
        }
        return runCatching {
            val docOk = DocumentFile.fromSingleUri(context, uri)?.canRead()
            if (docOk == true) return@runCatching true
            context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { true } ?: false
        }.getOrDefault(false)
    }

    fun fileExistsInTreeUri(uriString: String, fileName: String): Boolean {
        if (uriString.isBlank() || !uriString.startsWith("content://")) return false
        return runCatching {
            val rootDoc = DocumentFile.fromTreeUri(context, Uri.parse(uriString)) ?: return@runCatching false
            val safeName = fileName.replace(Regex("[^a-zA-Z0-9._-]"), "_")
            rootDoc.findFile(safeName)?.exists() == true || rootDoc.findFile(fileName)?.exists() == true
        }.getOrDefault(false)
    }

    fun deleteFileInTreeUri(uriString: String, fileName: String): Boolean {
        if (uriString.isBlank() || !uriString.startsWith("content://")) return false
        return runCatching {
            val rootDoc = DocumentFile.fromTreeUri(context, Uri.parse(uriString)) ?: return@runCatching false
            val safeName = fileName.replace(Regex("[^a-zA-Z0-9._-]"), "_")
            val target = rootDoc.findFile(safeName) ?: rootDoc.findFile(fileName)
            target?.delete() == true
        }.getOrDefault(false)
    }

    fun writeTextToTreeUri(treeUri: Uri, fileName: String, text: String, mimeType: String = "application/json"): Uri? {
        val safeName = fileName.replace(Regex("[^a-zA-Z0-9._-]"), "_").ifEmpty { "DVDProject.dvdproject" }
        return runCatching {
            val rootDoc = DocumentFile.fromTreeUri(context, treeUri) ?: return@runCatching null
            rootDoc.findFile(safeName)?.delete()
            val fileDoc = rootDoc.createFile(mimeType, safeName) ?: return@runCatching null
            val ok = saveTextToUri(fileDoc.uri, text)
            if (ok) fileDoc.uri else null
        }.getOrNull()
    }

    fun listProjectFilesInTreeUri(treeUri: Uri): List<SafProjectDocFile> {
        return runCatching {
            val rootDoc = DocumentFile.fromTreeUri(context, treeUri) ?: return@runCatching emptyList()
            rootDoc.listFiles()
                .filter { it.isFile && (it.name?.endsWith(".dvdproject", ignoreCase = true) == true) }
                .sortedByDescending { it.lastModified() }
                .map { doc ->
                    SafProjectDocFile(
                        name = doc.name ?: "project.dvdproject",
                        uri = doc.uri,
                        sizeBytes = doc.length(),
                        lastModifiedMs = doc.lastModified()
                    )
                }
        }.getOrDefault(emptyList())
    }

    fun deleteDocumentUri(uri: Uri): Boolean {
        return runCatching {
            DocumentFile.fromSingleUri(context, uri)?.delete() == true
        }.getOrDefault(false)
    }

    fun exportFolderToTreeUri(sourceDir: File, treeUri: Uri): Int {
        val rootDoc = DocumentFile.fromTreeUri(context, treeUri) ?: return 0
        return copyDirRecursive(sourceDir, rootDoc)
    }

    private fun copyDirRecursive(srcDir: File, destDoc: DocumentFile): Int {
        var count = 0
        val children = srcDir.listFiles() ?: return 0
        for (child in children) {
            if (child.isDirectory) {
                val subDoc = destDoc.findFile(child.name) ?: destDoc.createDirectory(child.name) ?: continue
                count += copyDirRecursive(child, subDoc)
            } else if (child.isFile) {
                val existing = destDoc.findFile(child.name)
                existing?.delete()
                val fileDoc = destDoc.createFile("application/octet-stream", child.name) ?: continue
                context.contentResolver.openOutputStream(fileDoc.uri)?.use { out ->
                    child.inputStream().buffered(262_144).use { src ->
                        src.copyTo(out, 262_144)
                    }
                    out.flush()
                }
                count++
            }
        }
        return count
    }
}
