package com.example.data

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import android.os.StatFs
import androidx.preference.PreferenceManager
import com.example.domain.BuildHistoryItem
import com.example.domain.DvdProject
import com.example.domain.SavedConversionPreset
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

class ProjectRepository(private val context: Context) {

    private val prefs: SharedPreferences = PreferenceManager.getDefaultSharedPreferences(context)

    val projectsDir: File
        get() = File(context.filesDir, "projects").apply { mkdirs() }

    val tempDir: File
        get() = File(context.cacheDir, "dvd_author_temp").apply { mkdirs() }

    val outputDir: File
        get() = File(context.getExternalFilesDir(null) ?: context.filesDir, "DVD_Output").apply { mkdirs() }

    fun isDarkTheme(): Boolean = prefs.getBoolean("pref_dark_theme", false)

    fun setDarkTheme(enabled: Boolean) {
        prefs.edit().putBoolean("pref_dark_theme", enabled).apply()
    }

    fun preferRemuxDefault(): Boolean = prefs.getBoolean("pref_prefer_remux", true)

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
        file.writeText(ProjectJsonCodec.toJson(updated).toString(2), Charsets.UTF_8)
        prefs.edit().putString("last_project_path", file.absolutePath).apply()
        return file
    }

    fun duplicateProject(project: DvdProject, newName: String): DvdProject {
        val dup = project.copy(
            id = java.util.UUID.randomUUID().toString(),
            name = newName,
            createdAtMs = System.currentTimeMillis(),
            updatedAtMs = System.currentTimeMillis(),
            checkpoint = com.example.domain.BuildCheckpoint()
        )
        val saved = saveProjectLocal(dup, newName)
        return dup.copy(savedFilePath = saved.absolutePath)
    }

    fun deleteProjectFile(file: File): Boolean = file.exists() && file.delete()

    fun saveProjectToUri(project: DvdProject, uri: Uri): Boolean {
        return runCatching {
            val content = ProjectJsonCodec.toJson(project.copy(updatedAtMs = System.currentTimeMillis())).toString(2)
            val stream = runCatching { context.contentResolver.openOutputStream(uri, "wt") }.getOrNull()
                ?: context.contentResolver.openOutputStream(uri)
                ?: return@runCatching false
            stream.use { out ->
                out.write(content.toByteArray(Charsets.UTF_8))
                out.flush()
            }
            prefs.edit()
                .putString("last_project_saf_uri", uri.toString())
                .putString("last_project_saf_id", project.id)
                .apply()
            true
        }.getOrDefault(false)
    }

    /**
     * Saves a local recovery copy (keeping recent projects updated) and also writes directly
     * to the project's linked SAF content:// file or chosen SAF output folder if writable.
     * Returns (savedToSaf, userFacingStatusMessage).
     */
    fun saveProjectSmart(project: DvdProject, storage: StorageHelper): Pair<Boolean, String> {
        val base = project.name
            .trim()
            .replace(Regex("[^a-zA-Z0-9._-]"), "_")
            .removeSuffix(".dvdproject")
            .ifEmpty { "DVDProject" }
        val localFile = File(projectsDir, "$base.dvdproject")
        val updated = project.copy(name = base, updatedAtMs = System.currentTimeMillis())
        localFile.writeText(ProjectJsonCodec.toJson(updated).toString(2), Charsets.UTF_8)
        prefs.edit().putString("last_project_path", localFile.absolutePath).apply()

        if (project.savedFilePath.startsWith("content://") && storage.hasDocUriWritePermission(project.savedFilePath)) {
            val ok = saveProjectToUri(updated, Uri.parse(project.savedFilePath))
            if (ok) {
                return true to "Saved ${localFile.name} (+ SAF document)"
            }
        }
        if (project.outputFolderUri.startsWith("content://") && storage.hasTreeUriWritePermission(project.outputFolderUri)) {
            val safUri = storage.exportFileToTreeUri(
                localFile,
                Uri.parse(project.outputFolderUri),
                "$base.dvdproject",
                "application/json"
            )
            if (safUri != null) {
                return true to "Saved ${localFile.name} (+ SAF folder)"
            }
        }
        return false to "Saved ${localFile.name}"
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
            val loaded = ProjectJsonCodec.fromJson(json, uri.toString())
            prefs.edit()
                .putString("last_project_saf_uri", uri.toString())
                .putString("last_project_saf_id", loaded.id)
                .apply()
            loaded
        }.getOrNull()
    }

    fun getLastProject(): DvdProject? {
        val path = prefs.getString("last_project_path", null) ?: return null
        val f = File(path)
        if (!f.exists()) return null
        val loaded = loadProjectFromFile(f) ?: return null
        val safUri = prefs.getString("last_project_saf_uri", null)
        val safId = prefs.getString("last_project_saf_id", null)
        return if (!safUri.isNullOrBlank() && safId == loaded.id) {
            loaded.copy(savedFilePath = safUri)
        } else {
            loaded
        }
    }

    fun listRecentProjects(): List<Pair<File, DvdProject>> {
        val files = projectsDir.listFiles { f -> f.isFile && f.name.endsWith(".dvdproject") }
            ?.sortedByDescending { it.lastModified() }
            ?: emptyList()
        return files.mapNotNull { f -> loadProjectFromFile(f)?.let { p -> f to p } }
    }

    fun getSavedPresets(): List<SavedConversionPreset> {
        val raw = prefs.getString("saved_conversion_presets", "[]") ?: "[]"
        val arr = runCatching { JSONArray(raw) }.getOrElse { JSONArray() }
        val out = mutableListOf<SavedConversionPreset>()
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val s = ProjectJsonCodec.settingsFromJson(o.getJSONObject("settings"))
            out.add(SavedConversionPreset(id = o.optString("id"), name = o.optString("name"), settings = s))
        }
        return out
    }

    fun saveConversionPreset(preset: SavedConversionPreset) {
        val list = getSavedPresets().filterNot { it.name == preset.name }.toMutableList()
        list.add(0, preset)
        val arr = JSONArray()
        list.take(20).forEach { p ->
            arr.put(JSONObject().apply {
                put("id", p.id)
                put("name", p.name)
                put("settings", ProjectJsonCodec.settingsToJson(p.settings))
            })
        }
        prefs.edit().putString("saved_conversion_presets", arr.toString()).apply()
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
                    note = o.optString("note"),
                    logExcerpt = o.optString("logExcerpt")
                )
            )
        }
        return result
    }

    fun appendBuildHistory(item: BuildHistoryItem) {
        val current = getBuildHistory().toMutableList()
        current.add(0, item)
        val arr = JSONArray()
        current.take(25).forEach { h ->
            arr.put(JSONObject().apply {
                put("id", h.id)
                put("timestampMs", h.timestampMs)
                put("projectName", h.projectName)
                put("outputType", h.outputType)
                put("outputPath", h.outputPath)
                put("sizeBytes", h.sizeBytes)
                put("success", h.success)
                put("note", h.note)
                put("logExcerpt", h.logExcerpt)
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

    fun readTextFromUri(uri: Uri): String? {
        return runCatching {
            context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
        }.getOrNull()
    }
}
