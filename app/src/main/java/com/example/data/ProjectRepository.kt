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
        get() = File(context.filesDir, "dvd_output").apply { mkdirs() }

    private val legacyExternalOutputDir: File?
        get() = runCatching { context.getExternalFilesDir(null)?.let { File(it, "DVD_Output") } }.getOrNull()

    fun isDarkTheme(): Boolean = prefs.getBoolean("pref_dark_theme", false)

    fun setDarkTheme(enabled: Boolean) {
        prefs.edit().putBoolean("pref_dark_theme", enabled).apply()
    }

    fun preferRemuxDefault(): Boolean = prefs.getBoolean("pref_prefer_remux", true)

    fun getSafWorkspaceDirUri(): String = prefs.getString("saf_workspace_dir_uri", "").orEmpty()

    fun setSafWorkspaceDirUri(uriStr: String) {
        prefs.edit().putString("saf_workspace_dir_uri", uriStr).apply()
        val cur = getSessionState()
        saveSessionState(cur.copy(safWorkspaceDirUri = uriStr))
    }

    fun getSessionState(): com.example.domain.SessionState {
        return com.example.domain.SessionState(
            activeProjectId = prefs.getString("session_active_project_id", "").orEmpty(),
            lastProjectPath = prefs.getString("last_project_path", "").orEmpty(),
            lastProjectSafUri = prefs.getString("last_project_saf_uri", "").orEmpty(),
            safWorkspaceDirUri = prefs.getString("saf_workspace_dir_uri", "").orEmpty(),
            lastScreenId = prefs.getString("session_last_screen_id", "manager").orEmpty().ifBlank { "manager" },
            lastVideoTabIndex = prefs.getInt("session_last_video_tab", 0).coerceIn(0, 3),
            selectedVideoTitleId = prefs.getString("session_selected_title_id", "").orEmpty(),
            lastSavedTimestampMs = prefs.getLong("session_last_saved_ms", 0L)
        )
    }

    fun saveSessionState(state: com.example.domain.SessionState) {
        prefs.edit()
            .putString("session_active_project_id", state.activeProjectId)
            .putString("last_project_path", state.lastProjectPath)
            .putString("last_project_saf_uri", state.lastProjectSafUri)
            .putString("saf_workspace_dir_uri", state.safWorkspaceDirUri)
            .putString("session_last_screen_id", state.lastScreenId)
            .putInt("session_last_video_tab", state.lastVideoTabIndex.coerceIn(0, 3))
            .putString("session_selected_title_id", state.selectedVideoTitleId)
            .putLong("session_last_saved_ms", state.lastSavedTimestampMs)
            .apply()
    }

    fun saveProjectLocal(project: DvdProject, customFileName: String? = null): File {
        val base = (customFileName ?: project.name)
            .trim()
            .replace(Regex("[^a-zA-Z0-9._-]"), "_")
            .removeSuffix(".dvdproject")
            .ifEmpty { "DVDProject" }
        val file = File(projectsDir, "$base.dvdproject")
        val now = System.currentTimeMillis()
        val workspaceUri = project.safWorkspaceDirUri.ifBlank { getSafWorkspaceDirUri() }
        val synced = project.copy(
            name = base,
            updatedAtMs = now,
            safWorkspaceDirUri = workspaceUri,
            trackedAssets = AssetTracker.syncTrackedAssets(project, now),
            savedFilePath = if (project.savedFilePath.startsWith("content://")) project.savedFilePath else file.absolutePath
        )
        file.writeText(ProjectJsonCodec.toJson(synced).toString(2), Charsets.UTF_8)
        prefs.edit()
            .putString("last_project_path", file.absolutePath)
            .putString("session_active_project_id", synced.id)
            .putLong("session_last_saved_ms", now)
            .apply()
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

    fun createResetProject(current: DvdProject, clearSafFolders: Boolean = false): DvdProject {
        if (current.checkpoint.workDirPath.isNotBlank()) {
            runCatching { File(current.checkpoint.workDirPath).deleteRecursively() }
        }
        val workspaceDir = if (clearSafFolders) "" else current.safWorkspaceDirUri.ifBlank { getSafWorkspaceDirUri() }
        val outputDirUri = if (clearSafFolders) "" else current.outputFolderUri
        val safeName = current.name.ifBlank { "MyDVDProject" }
        val cleanDiscLabel = safeName.uppercase(java.util.Locale.US)
            .replace(Regex("[^A-Z0-9_]"), "_")
            .take(32)
            .ifEmpty { "DVD_AUTHOR_STUDIO" }
        val now = System.currentTimeMillis()
        val reset = DvdProject(
            id = current.id.ifBlank { java.util.UUID.randomUUID().toString() },
            name = safeName,
            discLabel = cleanDiscLabel,
            mode = current.mode,
            hybridVideoTs = (current.mode == com.example.domain.ProjectMode.HYBRID),
            capacityPreset = current.capacityPreset,
            customCapacityBytes = current.customCapacityBytes,
            createdAtMs = now,
            updatedAtMs = now,
            safWorkspaceDirUri = workspaceDir,
            outputFolderUri = outputDirUri,
            savedFilePath = if (clearSafFolders && current.savedFilePath.startsWith("content://")) "" else current.savedFilePath
        )
        saveProjectLocal(reset, safeName)
        if (clearSafFolders) {
            setSafWorkspaceDirUri("")
        }
        return reset
    }

    fun deleteProjectFile(file: File): Boolean = file.exists() && file.delete()

    fun saveProjectToUri(project: DvdProject, uri: Uri): Boolean {
        return runCatching {
            val now = System.currentTimeMillis()
            val synced = project.copy(
                updatedAtMs = now,
                trackedAssets = AssetTracker.syncTrackedAssets(project, now)
            )
            val content = ProjectJsonCodec.toJson(synced).toString(2)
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
                .putLong("session_last_saved_ms", now)
                .apply()
            true
        }.getOrDefault(false)
    }

    /**
     * Saves a local recovery copy (keeping recent projects updated) and also writes directly
     * to the project's linked SAF content:// file, SAF workspace folder, or SAF output folder if writable.
     * Returns (savedToSaf, userFacingStatusMessage).
     */
    fun saveProjectSmart(project: DvdProject, storage: StorageHelper): Pair<Boolean, String> {
        val base = project.name
            .trim()
            .replace(Regex("[^a-zA-Z0-9._-]"), "_")
            .removeSuffix(".dvdproject")
            .ifEmpty { "DVDProject" }
        val localFile = saveProjectLocal(project, base)
        val now = System.currentTimeMillis()
        val workspaceUri = project.safWorkspaceDirUri.ifBlank { getSafWorkspaceDirUri() }
        val updated = project.copy(
            name = base,
            updatedAtMs = now,
            safWorkspaceDirUri = workspaceUri,
            trackedAssets = AssetTracker.syncTrackedAssets(project, now)
        )

        var savedSaf = false
        val targets = mutableListOf<String>()
        if (project.savedFilePath.startsWith("content://") && storage.hasDocUriWritePermission(project.savedFilePath)) {
            if (saveProjectToUri(updated, Uri.parse(project.savedFilePath))) {
                savedSaf = true
                targets.add("SAF document")
            }
        }
        if (workspaceUri.startsWith("content://") && storage.hasTreeUriWritePermission(workspaceUri)) {
            val content = ProjectJsonCodec.toJson(updated).toString(2)
            val docUri = storage.writeTextToTreeUri(Uri.parse(workspaceUri), "$base.dvdproject", content)
            if (docUri != null) {
                savedSaf = true
                targets.add("SAF workspace")
                prefs.edit()
                    .putString("last_project_saf_uri", docUri.toString())
                    .putString("last_project_saf_id", updated.id)
                    .apply()
            }
        } else if (project.outputFolderUri.startsWith("content://") && storage.hasTreeUriWritePermission(project.outputFolderUri)) {
            val safUri = storage.exportFileToTreeUri(
                localFile,
                Uri.parse(project.outputFolderUri),
                "$base.dvdproject",
                "application/json"
            )
            if (safUri != null) {
                savedSaf = true
                targets.add("SAF folder")
            }
        }
        return if (savedSaf) {
            true to "Saved ${localFile.name} (+ ${targets.joinToString(" & ")})"
        } else {
            false to "Saved ${localFile.name}"
        }
    }

    fun loadProjectFromFile(file: File): DvdProject? {
        return runCatching {
            val json = JSONObject(file.readText(Charsets.UTF_8))
            val parsed = ProjectJsonCodec.fromJson(json, file.absolutePath)
            parsed.copy(trackedAssets = AssetTracker.syncTrackedAssets(parsed))
        }.getOrNull()
    }

    fun loadProjectFromUri(uri: Uri, persistAsLastOpened: Boolean = true): DvdProject? {
        return runCatching {
            val text = context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() } ?: return null
            val json = JSONObject(text)
            val loaded = ProjectJsonCodec.fromJson(json, uri.toString())
            val synced = loaded.copy(trackedAssets = AssetTracker.syncTrackedAssets(loaded))
            if (persistAsLastOpened) {
                prefs.edit()
                    .putString("last_project_saf_uri", uri.toString())
                    .putString("last_project_saf_id", synced.id)
                    .putString("session_active_project_id", synced.id)
                    .apply()
            }
            synced
        }.getOrNull()
    }

    fun getLastProject(): DvdProject? {
        val path = prefs.getString("last_project_path", null)
        val localLoaded = path?.let { File(it) }?.takeIf { it.exists() }?.let { loadProjectFromFile(it) }
        val safUri = prefs.getString("last_project_saf_uri", null)
        val safId = prefs.getString("last_project_saf_id", null)
        val workspaceUri = getSafWorkspaceDirUri()

        val chosen = when {
            localLoaded != null && !safUri.isNullOrBlank() && safId == localLoaded.id ->
                localLoaded.copy(savedFilePath = safUri)
            localLoaded != null -> localLoaded
            !safUri.isNullOrBlank() -> loadProjectFromUri(Uri.parse(safUri))
            else -> null
        } ?: return null

        return if (chosen.safWorkspaceDirUri.isBlank() && workspaceUri.isNotBlank()) {
            chosen.copy(safWorkspaceDirUri = workspaceUri)
        } else {
            chosen
        }
    }

    fun listRecentProjects(): List<Pair<File, DvdProject>> {
        val files = projectsDir.listFiles { f -> f.isFile && f.name.endsWith(".dvdproject") }
            ?.sortedByDescending { it.lastModified() }
            ?: emptyList()
        return files.mapNotNull { f -> loadProjectFromFile(f)?.let { p -> f to p } }
    }

    fun listSafProjects(storage: StorageHelper): List<Pair<Uri, DvdProject>> {
        val workspaceUri = getSafWorkspaceDirUri()
        if (!workspaceUri.startsWith("content://")) return emptyList()
        return storage.listProjectFilesInTreeUri(Uri.parse(workspaceUri)).mapNotNull { entry ->
            loadProjectFromUri(entry.uri, persistAsLastOpened = false)?.let { proj -> entry.uri to proj }
        }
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
        val beforeTemp = getFolderSizeBytes(tempDir)
        tempDir.listFiles()?.forEach { it.deleteRecursively() }
        val legacyDir = legacyExternalOutputDir
        val beforeLegacy = if (legacyDir != null && legacyDir.exists()) getFolderSizeBytes(legacyDir) else 0L
        if (legacyDir != null && legacyDir.exists()) {
            legacyDir.deleteRecursively()
        }
        return beforeTemp + beforeLegacy
    }

    fun readTextFromUri(uri: Uri): String? {
        return runCatching {
            context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
        }.getOrNull()
    }

    sealed class SubtitleReadResult {
        data class Text(val content: String) : SubtitleReadResult()
        data class Error(val reason: String) : SubtitleReadResult()
    }

    /**
     * Reads a text-based subtitle URI with a size cap, binary VobSub detection, and smart
     * charset decoding (UTF-8 BOM, UTF-16LE/BE BOM, strict UTF-8, or Windows-1252 fallback).
     */
    fun readSubtitleTextFromUri(
        uri: Uri,
        fileName: String,
        maxBytes: Int = 8 * 1024 * 1024
    ): SubtitleReadResult {
        if (fileName.lowercase(java.util.Locale.US).endsWith(".idx")) {
            return SubtitleReadResult.Error(
                "Graphic VobSub (.idx / .sub) subtitle pairs are not supported. Choose a text-based subtitle format (${SrtAssParser.SUPPORTED_FORMATS_LABEL})."
            )
        }
        return try {
            val stream = context.contentResolver.openInputStream(uri)
                ?: return SubtitleReadResult.Error("Could not open the selected subtitle file.")
            val bytes = stream.use { input ->
                val buffer = java.io.ByteArrayOutputStream()
                val chunk = ByteArray(16 * 1024)
                var total = 0
                while (true) {
                    val read = input.read(chunk)
                    if (read <= 0) break
                    total += read
                    if (total > maxBytes) {
                        return SubtitleReadResult.Error(
                            "Subtitle file is too large (> ${maxBytes / (1024 * 1024)} MB). Graphic VobSub binary .sub files are not supported."
                        )
                    }
                    buffer.write(chunk, 0, read)
                }
                buffer.toByteArray()
            }
            if (bytes.isEmpty()) {
                return SubtitleReadResult.Error("The selected subtitle file is empty.")
            }
            if (SrtAssParser.isBinaryVobSub(bytes, fileName)) {
                return SubtitleReadResult.Error(
                    "Detected a binary/graphic file (such as VobSub .sub). Only text-based .sub formats (MicroDVD, SubViewer, MPL2) and ${SrtAssParser.SUPPORTED_FORMATS_LABEL} are supported."
                )
            }
            SubtitleReadResult.Text(SrtAssParser.decodeSubtitleBytes(bytes))
        } catch (t: Throwable) {
            SubtitleReadResult.Error(com.example.service.BuildDiagnostics.formatThrowable("Subtitle Import", t))
        }
    }
}
