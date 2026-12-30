package com.example

import android.app.Application
import android.content.Context
import com.example.data.ProjectRepository
import com.example.data.StorageHelper
import com.example.domain.*
import com.example.nativebridge.DvdCore
import com.example.nativebridge.ToolRunner
import com.example.service.AuthoringPipeline
import com.example.service.AuthoringService
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File

class AppContainer(private val appContext: Context) {
    val repository = ProjectRepository(appContext)
    val storage = StorageHelper(appContext)
    val toolRunner = ToolRunner(appContext)
    val pipeline = AuthoringPipeline(appContext, repository, storage, toolRunner)
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _session = MutableStateFlow(repository.getSessionState())
    val session: StateFlow<SessionState> = _session.asStateFlow()

    private val _project = MutableStateFlow(
        (repository.getLastProject() ?: DvdProject(
            name = "MyDVDProject",
            safWorkspaceDirUri = repository.getSafWorkspaceDirUri()
        )).let { initial ->
            initial.copy(trackedAssets = com.example.data.AssetTracker.syncTrackedAssets(initial))
        }
    )
    val project: StateFlow<DvdProject> = _project.asStateFlow()

    private val _queueState = MutableStateFlow(BuildQueueState())
    val queueState: StateFlow<BuildQueueState> = _queueState.asStateFlow()

    private val _selectedVideoTitleId = MutableStateFlow<String?>(
        _session.value.selectedVideoTitleId.takeIf { sel ->
            sel.isNotBlank() && _project.value.videoTitles.any { it.id == sel }
        } ?: _project.value.videoTitles.firstOrNull()?.id
    )
    val selectedVideoTitleId: StateFlow<String?> = _selectedVideoTitleId.asStateFlow()

    private var activeJob: Job? = null

    fun selectVideoTitle(titleId: String?) {
        _selectedVideoTitleId.value = titleId
        updateSession { it.copy(selectedVideoTitleId = titleId.orEmpty()) }
    }

    fun updateSession(transform: (SessionState) -> SessionState) {
        val next = transform(_session.value)
        _session.value = next
        repository.saveSessionState(next)
    }

    fun setSafWorkspaceDirectory(treeUriString: String, syncOutputFolderIfBlank: Boolean = true) {
        repository.setSafWorkspaceDirUri(treeUriString)
        updateProject { cur ->
            val nextOutput = when {
                treeUriString.isBlank() && cur.outputFolderUri == cur.safWorkspaceDirUri -> ""
                syncOutputFolderIfBlank && cur.outputFolderUri.isBlank() && treeUriString.isNotBlank() -> treeUriString
                else -> cur.outputFolderUri
            }
            cur.copy(safWorkspaceDirUri = treeUriString, outputFolderUri = nextOutput)
        }
        updateSession { it.copy(safWorkspaceDirUri = treeUriString) }
    }

    fun updateProject(autosave: Boolean = true, transform: (DvdProject) -> DvdProject) {
        val now = System.currentTimeMillis()
        val rawNext = transform(_project.value).copy(updatedAtMs = now)
        val synced = rawNext.copy(
            safWorkspaceDirUri = rawNext.safWorkspaceDirUri.ifBlank { _session.value.safWorkspaceDirUri },
            trackedAssets = com.example.data.AssetTracker.syncTrackedAssets(rawNext, now)
        )
        _project.value = synced
        if (_selectedVideoTitleId.value == null || synced.videoTitles.none { it.id == _selectedVideoTitleId.value }) {
            val fallbackId = synced.videoTitles.firstOrNull()?.id
            _selectedVideoTitleId.value = fallbackId
            updateSession { it.copy(selectedVideoTitleId = fallbackId.orEmpty(), activeProjectId = synced.id) }
        } else {
            updateSession { it.copy(activeProjectId = synced.id) }
        }
        if (autosave) {
            scope.launch { repository.saveProjectLocal(synced) }
        }
    }

    fun replaceProject(newProject: DvdProject) {
        val now = System.currentTimeMillis()
        val workspaceUri = newProject.safWorkspaceDirUri.ifBlank { _session.value.safWorkspaceDirUri }
        val synced = newProject.copy(
            safWorkspaceDirUri = workspaceUri,
            trackedAssets = com.example.data.AssetTracker.syncTrackedAssets(newProject, now)
        )
        _project.value = synced
        val nextSelected = synced.videoTitles.firstOrNull()?.id
        _selectedVideoTitleId.value = nextSelected
        updateSession {
            it.copy(
                activeProjectId = synced.id,
                selectedVideoTitleId = nextSelected.orEmpty(),
                lastProjectSafUri = if (synced.savedFilePath.startsWith("content://")) synced.savedFilePath else it.lastProjectSafUri
            )
        }
        _queueState.value = BuildQueueState(
            canResume = synced.checkpoint.completedSteps.isNotEmpty() &&
                synced.checkpoint.workDirPath.isNotBlank() &&
                File(synced.checkpoint.workDirPath).exists()
        )
        scope.launch {
            verifyProjectAssets()
        }
    }

    fun resetActiveProject(clearSafFolders: Boolean = false) {
        cancelActiveBuild()
        val reset = repository.createResetProject(_project.value, clearSafFolders)
        _project.value = reset
        _selectedVideoTitleId.value = null
        _queueState.value = BuildQueueState()
        updateSession {
            it.copy(
                activeProjectId = reset.id,
                selectedVideoTitleId = "",
                lastVideoTabIndex = 0,
                safWorkspaceDirUri = if (clearSafFolders) "" else it.safWorkspaceDirUri,
                lastSavedTimestampMs = reset.updatedAtMs
            )
        }
    }

    suspend fun verifyProjectAssets(): com.example.data.AssetVerificationSummary = withContext(Dispatchers.IO) {
        val cur = _project.value
        val summary = com.example.data.AssetTracker.verifyAssets(
            project = cur,
            uriReadableCheck = { uri -> storage.isUriReadable(uri) },
            fileSizeCheck = { path ->
                val f = File(path)
                if (f.exists() && f.isFile && f.canRead()) f.length() else 0L
            }
        )
        if (summary.assets != cur.trackedAssets) {
            val updated = cur.copy(trackedAssets = summary.assets)
            _project.value = updated
            repository.saveProjectLocal(updated)
        }
        summary
    }

    suspend fun relinkTrackedAsset(target: TrackedAssetRecord, newUri: android.net.Uri): DvdProject =
        withContext(Dispatchers.IO) {
            val displayName = storage.getDisplayName(newUri, target.displayName.ifBlank { "asset" })
            val cacheSubdir = File(repository.tempDir, "relinked_assets").apply { mkdirs() }
            val staged = runCatching {
                storage.resolveOrCopyToWorkFile(newUri.toString(), cacheSubdir, displayName)
            }.getOrNull()
            val next = com.example.data.AssetTracker.relinkAsset(
                project = _project.value,
                targetAsset = target,
                newUri = newUri.toString(),
                newDisplayName = displayName,
                newCachedPath = staged?.absolutePath.orEmpty(),
                newSizeBytes = staged?.length() ?: 0L
            )
            _project.value = next
            repository.saveProjectLocal(next)
            next
        }

    fun startBuildJob(resumeFromCheckpoint: Boolean = false) {
        val snapshot = _project.value
        activeJob?.cancel()
        toolRunner.resetCancel()
        AuthoringService.beginSession()
        activeJob = scope.launch {
            try {
                val finalState = pipeline.runBuild(
                    initialProject = snapshot,
                    resumeFromCheckpoint = resumeFromCheckpoint,
                    onProgress = { state ->
                        if (!toolRunner.isCancelled()) {
                            _queueState.value = state
                        }
                    },
                    onCheckpointSave = { cp ->
                        if (_project.value.id == snapshot.id) {
                            val updated = _project.value.copy(checkpoint = cp)
                            _project.value = updated
                            repository.saveProjectLocal(updated)
                        }
                    }
                )
                if (!toolRunner.isCancelled()) {
                    _queueState.value = finalState
                }
            } catch (_: CancellationException) {
                val cp = _project.value.checkpoint
                val hasResume = cp.completedSteps.isNotEmpty() &&
                    cp.workDirPath.isNotBlank() &&
                    File(cp.workDirPath).exists()
                _queueState.value = _queueState.value.copy(
                    status = JobStatus.CANCELLED,
                    stageLabel = if (hasResume) "Build cancelled. Completed steps saved for Resume." else "Build cancelled.",
                    canResume = hasResume
                )
            } catch (t: Throwable) {
                val cp = _project.value.checkpoint
                val hasResume = cp.completedSteps.isNotEmpty() &&
                    cp.workDirPath.isNotBlank() &&
                    File(cp.workDirPath).exists()
                val msg = com.example.service.BuildDiagnostics.formatThrowable("Build", t)
                val headline = msg.lineSequence().firstOrNull()?.take(90) ?: "Unknown authoring failure"
                val prevState = _queueState.value
                _queueState.value = prevState.copy(
                    status = JobStatus.FAILED,
                    stageLabel = "Build failed: $headline",
                    errors = listOf(msg),
                    logLines = (prevState.logLines + "ERROR: $msg").takeLast(400),
                    canResume = hasResume
                )
                runCatching {
                    repository.appendBuildHistory(
                        BuildHistoryItem(
                            projectName = snapshot.name,
                            outputType = snapshot.outputMode.label,
                            outputPath = "",
                            sizeBytes = 0L,
                            success = false,
                            note = headline,
                            logExcerpt = (listOf("ERROR: $msg") + prevState.logLines.takeLast(30)).joinToString("\n")
                        )
                    )
                }
            } finally {
                AuthoringService.stop(appContext)
            }
        }
    }

    fun runStandaloneConvert(
        presetId: String,
        inputUriStr: String,
        outputFile: File,
        tvStandard: TvStandard,
        durationMs: Long,
        cachedInputPath: String = ""
    ) {
        toolRunner.resetCancel()
        activeJob?.cancel()
        AuthoringService.beginSession()
        val startMs = System.currentTimeMillis()
        activeJob = scope.launch(Dispatchers.IO) {
            val prevPriority = runCatching {
                android.os.Process.getThreadPriority(android.os.Process.myTid())
            }.getOrDefault(android.os.Process.THREAD_PRIORITY_DEFAULT)
            runCatching { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND) }
            var lastUiMs = 0L
            var lastNotifMs = 0L
            val workDir = File(repository.tempDir, "conv_${System.currentTimeMillis()}").apply { mkdirs() }
            try {
                _queueState.value = BuildQueueState(
                    status = JobStatus.RUNNING,
                    taskName = "Convert: ${outputFile.name}",
                    stageLabel = "Preparing input media...",
                    currentFile = outputFile.name,
                    progressPercent = 2
                )
                AuthoringService.updateProgress(appContext, "Converting ${outputFile.name}", "Starting FFmpeg...", 2)
                val cached = cachedInputPath.takeIf { it.isNotBlank() }?.let { File(it) }
                    ?.takeIf { it.exists() && it.isFile && it.length() > 0L }
                val srcFile = cached ?: storage.resolveOrCopyToWorkFile(inputUriStr, workDir, "input_media")
                val args = DvdCore.buildStandaloneConvertArgs(presetId, srcFile.absolutePath, outputFile.absolutePath, tvStandard.code)
                val logBuffer = ArrayDeque<String>()
                val res = toolRunner.runFfmpegWithProgress(args, durationMs.coerceAtLeast(1000L), tvStandard) { pct, line ->
                    if (toolRunner.isCancelled()) return@runFfmpegWithProgress
                    synchronized(logBuffer) {
                        logBuffer.addLast(line)
                        while (logBuffer.size > 200) logBuffer.removeFirst()
                    }
                    val now = android.os.SystemClock.elapsedRealtime()
                    val clampedPct = if (pct >= 0) pct.coerceIn(0, 99) else _queueState.value.progressPercent
                    if (now - lastUiMs >= 450L || pct == 100) {
                        lastUiMs = now
                        val snapLogs = synchronized(logBuffer) { logBuffer.toList() }
                        _queueState.value = _queueState.value.copy(
                            stageLabel = line,
                            progressPercent = clampedPct,
                            elapsedMs = System.currentTimeMillis() - startMs,
                            logLines = snapLogs
                        )
                    }
                    if (now - lastNotifMs >= 1500L) {
                        lastNotifMs = now
                        AuthoringService.updateProgress(appContext, "Converting ${outputFile.name}", line, clampedPct)
                    }
                }
                if (res.cancelled) throw CancellationException("Cancelled")
                if (res.exitCode != 0 || !outputFile.exists()) {
                    throw IllegalStateException(
                        com.example.service.BuildDiagnostics.formatToolFailure(
                            toolName = "FFmpeg",
                            contextLabel = "conversion to ${outputFile.name}",
                            exitCode = res.exitCode,
                            stderr = res.stderr,
                            stdout = res.stdout
                        )
                    )
                }
                val safFolderStr = _project.value.outputFolderUri
                var safSavedNote = ""
                if (safFolderStr.startsWith("content://") && storage.hasTreeUriWritePermission(safFolderStr)) {
                    val savedUri = storage.exportFileToTreeUri(outputFile, android.net.Uri.parse(safFolderStr), outputFile.name)
                    if (savedUri != null) {
                        safSavedNote = " · Saved to SAF (${outputFile.name})"
                    }
                }
                _queueState.value = BuildQueueState(
                    status = JobStatus.COMPLETED,
                    taskName = "Convert: ${outputFile.name}",
                    stageLabel = "Conversion complete (${Formatters.formatBytes(outputFile.length())})$safSavedNote",
                    currentFile = outputFile.name,
                    progressPercent = 100,
                    elapsedMs = System.currentTimeMillis() - startMs,
                    folderOutputPath = outputFile.absolutePath
                )
            } catch (_: CancellationException) {
                _queueState.value = _queueState.value.copy(status = JobStatus.CANCELLED, stageLabel = "Conversion cancelled")
            } catch (t: Throwable) {
                val msg = com.example.service.BuildDiagnostics.formatThrowable("Conversion", t)
                val headline = msg.lineSequence().firstOrNull()?.take(90) ?: "Conversion error"
                val prevState = _queueState.value
                _queueState.value = prevState.copy(
                    status = JobStatus.FAILED,
                    stageLabel = headline,
                    errors = listOf(msg),
                    logLines = (prevState.logLines + "ERROR: $msg").takeLast(400)
                )
            } finally {
                runCatching { workDir.deleteRecursively() }
                runCatching { android.os.Process.setThreadPriority(prevPriority) }
                AuthoringService.stop(appContext)
            }
        }
    }

    fun retryLastFailedBuild() {
        val cp = _project.value.checkpoint
        val canResume = cp.completedSteps.isNotEmpty() &&
            cp.workDirPath.isNotBlank() &&
            File(cp.workDirPath).exists()
        startBuildJob(resumeFromCheckpoint = canResume)
    }

    suspend fun validateCurrentProject(): ProjectValidationResult = withContext(Dispatchers.IO) {
        val proj = _project.value
        val inv = toolRunner.inventory()
        val hasVideo = (proj.mode != ProjectMode.DVD_AUDIO) ||
            (proj.hybridVideoTs && proj.videoTitles.isNotEmpty())
        val hasAudio = (proj.mode != ProjectMode.DVD_VIDEO) ||
            (proj.hybridVideoTs && proj.audioTracks.isNotEmpty())
        val missing = buildList {
            if (inv.ffmpeg == null) add("libffmpeg.so")
            if (inv.ffprobe == null) add("libffprobe.so")
            if (hasVideo && inv.dvdauthor == null) add("libdvdauthor.so")
            if (hasVideo && inv.spumux == null) add("libspumux.so")
            if (hasAudio && inv.dvdaAuthor == null) add("libdvda_author.so")
            if (proj.outputMode != BuildOutputMode.DISC_FOLDER && inv.mkisofs == null) add("libmkisofs.so")
        }
        val caps = toolRunner.detectCapabilities()
        ProjectValidator.validate(
            project = proj,
            availableEncoders = caps.encoders,
            uriReadableCheck = { uri -> storage.isUriReadable(uri) },
            fileExistsCheck = { path -> File(path).exists() },
            capabilities = caps,
            missingTools = missing
        )
    }

    fun cancelActiveBuild() {
        toolRunner.markCancelled()
        AuthoringService.stop(appContext)
        val cur = _queueState.value
        if (cur.status == JobStatus.RUNNING) {
            _queueState.value = cur.copy(stageLabel = "Cancelling...")
        }
        val jobToCancel = activeJob
        scope.launch(Dispatchers.IO) {
            toolRunner.cancelActiveProcess()
            jobToCancel?.cancel()
        }
    }
}

class DvdAuthorApplication : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        DvdCore.version()
    }
}
