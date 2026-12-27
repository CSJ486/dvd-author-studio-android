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

    private val _project = MutableStateFlow(
        repository.getLastProject() ?: DvdProject(name = "MyDVDProject")
    )
    val project: StateFlow<DvdProject> = _project.asStateFlow()

    private val _queueState = MutableStateFlow(BuildQueueState())
    val queueState: StateFlow<BuildQueueState> = _queueState.asStateFlow()

    private val _selectedVideoTitleId = MutableStateFlow<String?>(
        _project.value.videoTitles.firstOrNull()?.id
    )
    val selectedVideoTitleId: StateFlow<String?> = _selectedVideoTitleId.asStateFlow()

    private var activeJob: Job? = null

    fun selectVideoTitle(titleId: String?) {
        _selectedVideoTitleId.value = titleId
    }

    fun updateProject(autosave: Boolean = true, transform: (DvdProject) -> DvdProject) {
        val next = transform(_project.value).copy(updatedAtMs = System.currentTimeMillis())
        _project.value = next
        if (_selectedVideoTitleId.value == null || next.videoTitles.none { it.id == _selectedVideoTitleId.value }) {
            _selectedVideoTitleId.value = next.videoTitles.firstOrNull()?.id
        }
        if (autosave) {
            scope.launch { repository.saveProjectLocal(next) }
        }
    }

    fun replaceProject(newProject: DvdProject) {
        _project.value = newProject
        _selectedVideoTitleId.value = newProject.videoTitles.firstOrNull()?.id
        _queueState.value = BuildQueueState(
            canResume = newProject.checkpoint.completedSteps.isNotEmpty() &&
                newProject.checkpoint.workDirPath.isNotBlank() &&
                File(newProject.checkpoint.workDirPath).exists()
        )
    }

    fun startBuildJob(resumeFromCheckpoint: Boolean = false) {
        val snapshot = _project.value
        activeJob?.cancel()
        activeJob = scope.launch {
            try {
                val finalState = pipeline.runBuild(
                    initialProject = snapshot,
                    resumeFromCheckpoint = resumeFromCheckpoint,
                    onProgress = { state -> _queueState.value = state },
                    onCheckpointSave = { cp ->
                        val updated = _project.value.copy(checkpoint = cp)
                        _project.value = updated
                        repository.saveProjectLocal(updated)
                    }
                )
                _queueState.value = finalState
            } catch (_: CancellationException) {
                val cp = _project.value.checkpoint
                _queueState.value = _queueState.value.copy(
                    status = JobStatus.CANCELLED,
                    stageLabel = "Build cancelled. Completed steps saved for Resume.",
                    canResume = cp.completedSteps.isNotEmpty() && File(cp.workDirPath).exists()
                )
            } catch (t: Throwable) {
                val cp = _project.value.checkpoint
                _queueState.value = _queueState.value.copy(
                    status = JobStatus.FAILED,
                    stageLabel = "Build failed",
                    errors = listOf(t.message ?: "Unknown authoring failure"),
                    canResume = cp.completedSteps.isNotEmpty() && File(cp.workDirPath).exists()
                )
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
        durationMs: Long
    ) {
        toolRunner.resetCancel()
        activeJob?.cancel()
        val startMs = System.currentTimeMillis()
        activeJob = scope.launch(Dispatchers.IO) {
            val prevPriority = runCatching {
                android.os.Process.getThreadPriority(android.os.Process.myTid())
            }.getOrDefault(android.os.Process.THREAD_PRIORITY_DEFAULT)
            runCatching { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND) }
            var lastUiMs = 0L
            var lastNotifMs = 0L
            try {
                _queueState.value = BuildQueueState(
                    status = JobStatus.RUNNING,
                    taskName = "Convert: ${outputFile.name}",
                    stageLabel = "Preparing input media...",
                    currentFile = outputFile.name,
                    progressPercent = 2
                )
                AuthoringService.updateProgress(appContext, "Converting ${outputFile.name}", "Starting FFmpeg...", 2)
                val workDir = File(repository.tempDir, "conv_${System.currentTimeMillis()}").apply { mkdirs() }
                val srcFile = storage.resolveOrCopyToWorkFile(inputUriStr, workDir, "input_media")
                val args = DvdCore.buildStandaloneConvertArgs(presetId, srcFile.absolutePath, outputFile.absolutePath, tvStandard.code)
                val logBuffer = ArrayDeque<String>()
                val res = toolRunner.runFfmpegWithProgress(args, durationMs.coerceAtLeast(1000L), tvStandard) { pct, line ->
                    synchronized(logBuffer) {
                        logBuffer.addLast(line)
                        while (logBuffer.size > 200) logBuffer.removeFirst()
                    }
                    val now = android.os.SystemClock.elapsedRealtime()
                    val clampedPct = if (pct >= 0) pct.coerceIn(0, 99) else _queueState.value.progressPercent
                    if (now - lastUiMs >= 250L || pct == 100) {
                        lastUiMs = now
                        val snapLogs = synchronized(logBuffer) { logBuffer.toList() }
                        _queueState.value = _queueState.value.copy(
                            stageLabel = line,
                            progressPercent = clampedPct,
                            elapsedMs = System.currentTimeMillis() - startMs,
                            logLines = snapLogs
                        )
                    }
                    if (now - lastNotifMs >= 1000L) {
                        lastNotifMs = now
                        AuthoringService.updateProgress(appContext, "Converting ${outputFile.name}", line, clampedPct)
                    }
                }
                if (res.cancelled) throw CancellationException("Cancelled")
                if (res.exitCode != 0 || !outputFile.exists()) {
                    throw IllegalStateException("FFmpeg conversion failed (exit ${res.exitCode}): ${res.stderr.takeLast(300)}")
                }
                _queueState.value = BuildQueueState(
                    status = JobStatus.COMPLETED,
                    taskName = "Convert: ${outputFile.name}",
                    stageLabel = "Conversion complete (${Formatters.formatBytes(outputFile.length())})",
                    currentFile = outputFile.name,
                    progressPercent = 100,
                    elapsedMs = System.currentTimeMillis() - startMs,
                    folderOutputPath = outputFile.absolutePath
                )
            } catch (_: CancellationException) {
                _queueState.value = _queueState.value.copy(status = JobStatus.CANCELLED, stageLabel = "Conversion cancelled")
            } catch (t: Throwable) {
                _queueState.value = _queueState.value.copy(
                    status = JobStatus.FAILED,
                    stageLabel = "Conversion error",
                    errors = listOf(t.message ?: "Unknown conversion error")
                )
            } finally {
                runCatching { android.os.Process.setThreadPriority(prevPriority) }
                AuthoringService.stop(appContext)
            }
        }
    }

    fun cancelActiveBuild() {
        toolRunner.cancelActiveProcess()
        activeJob?.cancel()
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
