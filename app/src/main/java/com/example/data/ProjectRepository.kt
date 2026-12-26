package com.example.data

import android.content.Context
import android.content.SharedPreferences
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.StatFs
import android.provider.OpenableColumns
import com.example.domain.BuildHistoryItem
import com.example.domain.DvdProject
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class ProbedMediaInfo(
    val displayName: String,
    val sizeBytes: Long,
    val durationMs: Long,
    val width: Int,
    val height: Int,
    val mimeType: String,
    val sampleRateHz: Int,
    val bitrateKbps: Int
)

class ProjectRepository(private val context: Context) {

    private val prefs: SharedPreferences =
        context.getSharedPreferences("dvd_author_prefs", Context.MODE_PRIVATE)

    val projectsDir: File
        get() = File(context.filesDir, "projects").apply { mkdirs() }

    val tempDir: File
        get() = File(context.cacheDir, "dvd_author_temp").apply { mkdirs() }

    val outputDir: File
        get() = File(context.getExternalFilesDir(null) ?: context.filesDir, "DVD_Output").apply { mkdirs() }

    fun isDarkTheme(): Boolean = prefs.getBoolean("dark_theme", false)

    fun setDarkTheme(enabled: Boolean) {
        prefs.edit().putBoolean("dark_theme", enabled).apply()
    }

    fun getOutputDirPref(): String = prefs.getString("output_dir", outputDir.absolutePath) ?: outputDir.absolutePath

    fun saveProjectLocal(project: DvdProject, customFileName: String? = null): File {
        val base = (customFileName ?: project.name)
            .trim()
            .replace(Regex("[^a-zA-Z0-9._-]"), "_")
            .removeSuffix(".dvdproject")
            .ifEmpty { "DVDProject" }
        val file = File(projectsDir, "$base.dvdproject")
        val updated = project.copy(
            name = base,
            updatedAtMs = System.currentTimeMillis(),
            savedFilePath = file.absolutePath
        )
        file.writeText(ProjectJsonCodec.toJson(updated).toString(2))
        addRecentProjectPath(file.absolutePath)
        prefs.edit().putString("last_project_path", file.absolutePath).apply()
        return file
    }

    fun saveProjectToUri(project: DvdProject, uri: Uri): Boolean {
        return runCatching {
            val content = ProjectJsonCodec.toJson(project.copy(updatedAtMs = System.currentTimeMillis())).toString(2)
            context.contentResolver.openOutputStream(uri)?.use { out ->
                out.write(content.toByteArray(Charsets.UTF_8))
                out.flush()
            } != null
        }.getOrDefault(false)
    }

    fun loadProjectFromFile(file: File): DvdProject? {
        return runCatching {
            val json = JSONObject(file.readText(Charsets.UTF_8))
            ProjectJsonCodec.fromJson(json, file.absolutePath)
        }.getOrNull()
    }

    fun loadProjectFromUri(uri: Uri): DvdProject? {
        return runCatching {
            val text = context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() } ?: return null
            val json = JSONObject(text)
            ProjectJsonCodec.fromJson(json, uri.toString())
        }.getOrNull()
    }

    fun getLastProject(): DvdProject? {
        val path = prefs.getString("last_project_path", null) ?: return null
        val f = File(path)
        return if (f.exists()) loadProjectFromFile(f) else null
    }

    fun listRecentProjects(): List<Pair<File, DvdProject>> {
        val files = projectsDir.listFiles { f -> f.isFile && f.name.endsWith(".dvdproject") }
            ?.sortedByDescending { it.lastModified() }
            ?: emptyList()
        return files.mapNotNull { f ->
            loadProjectFromFile(f)?.let { p -> f to p }
        }
    }

    private fun addRecentProjectPath(path: String) {
        val arr = JSONArray(prefs.getString("recent_paths", "[]") ?: "[]")
        val list = mutableListOf(path)
        for (i in 0 until arr.length()) {
            val p = arr.getString(i)
            if (p != path && list.size < 12) list.add(p)
        }
        val out = JSONArray()
        list.forEach { out.put(it) }
        prefs.edit().putString("recent_paths", out.toString()).apply()
    }

    fun getBuildHistory(): List<BuildHistoryItem> {
        val raw = prefs.getString("build_history", "[]") ?: "[]"
        val arr = runCatching { JSONArray(raw) }.getOrElse { JSONArray() }
        val result = mutableListOf<BuildHistoryItem>()
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            result.add(
                BuildHistoryItem(
                    id = o.optString("id"),
                    timestampMs = o.optLong("timestampMs"),
                    projectName = o.optString("projectName"),
                    outputType = o.optString("outputType"),
                    outputPath = o.optString("outputPath"),
                    sizeBytes = o.optLong("sizeBytes"),
                    success = o.optBoolean("success"),
                    note = o.optString("note")
                )
            )
        }
        return result
    }

    fun appendBuildHistory(item: BuildHistoryItem) {
        val current = getBuildHistory().toMutableList()
        current.add(0, item)
        val trimmed = current.take(25)
        val arr = JSONArray()
        trimmed.forEach { h ->
            arr.put(JSONObject().apply {
                put("id", h.id)
                put("timestampMs", h.timestampMs)
                put("projectName", h.projectName)
                put("outputType", h.outputType)
                put("outputPath", h.outputPath)
                put("sizeBytes", h.sizeBytes)
                put("success", h.success)
                put("note", h.note)
            })
        }
        prefs.edit().putString("build_history", arr.toString()).apply()
    }

    fun getAvailableBytes(): Long {
        return runCatching {
            val stat = StatFs(outputDir.absolutePath)
            stat.availableBlocksLong * stat.blockSizeLong
        }.getOrDefault(0L)
    }

    fun getFolderSizeBytes(dir: File): Long {
        if (!dir.exists()) return 0L
        return dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
    }

    fun clearTempFiles(): Long {
        val before = getFolderSizeBytes(tempDir)
        tempDir.listFiles()?.forEach { it.deleteRecursively() }
        return before
    }

    fun probeMediaUri(uri: Uri): ProbedMediaInfo {
        var displayName = uri.lastPathSegment?.substringAfterLast('/') ?: "media_file"
        var size = 0L
        runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val nameIdx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val sizeIdx = c.getColumnIndex(OpenableColumns.SIZE)
                    if (nameIdx >= 0 && !c.isNull(nameIdx)) displayName = c.getString(nameIdx)
                    if (sizeIdx >= 0 && !c.isNull(sizeIdx)) size = c.getLong(sizeIdx)
                }
            }
        }
        val mime = runCatching { context.contentResolver.getType(uri) ?: "" }.getOrDefault("")
        var duration = 0L
        var width = 0
        var height = 0
        var sampleRate = 48000
        var bitrateKbps = 0

        val retriever = MediaMetadataRetriever()
        runCatching {
            retriever.setDataSource(context, uri)
            duration = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            width = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
            height = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
            bitrateKbps = ((retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITRATE)?.toLongOrNull() ?: 0L) / 1000L).toInt()
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_SAMPLERATE)?.toIntOrNull()?.let { sampleRate = it }
        }
        runCatching { retriever.release() }

        return ProbedMediaInfo(displayName, size, duration, width, height, mime, sampleRate, bitrateKbps)
    }

    fun readTextFromUri(uri: Uri): String? {
        return runCatching {
            context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
        }.getOrNull()
    }
}
