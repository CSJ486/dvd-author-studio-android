package com.example

import android.app.Application
import android.content.Context
import com.example.data.IsoBuilderAndValidator
import com.example.data.ProjectRepository
import com.example.domain.*
import com.example.nativebridge.NativeDvdEngine
import com.example.service.AuthoringService
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File

class AppContainer(private val appContext: Context) {
    val repository = ProjectRepository(appContext)
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val _project = MutableStateFlow(
        repository.getLastProject() ?: DvdProject(name = "MyDVDProject")
    )
    val project: StateFlow<DvdProject> = _project.asStateFlow()

    private val _queueState = MutableStateFlow(BuildQueueState())
    val queueState: StateFlow<BuildQueueState> = _queueState.asStateFlow()

    private var activeJob: Job? = null

    fun updateProject(transform: (DvdProject) -> DvdProject) {
        _project.value = transform(_project.value).copy(updatedAtMs = System.currentTimeMillis())
    }

    fun replaceProject(newProject: DvdProject) {
        _project.value = newProject
    }

    fun startBuildFoldersJob() {
        val current = _project.value
        val issues = ValidationEngine.validateProject(current)
        val warnings = issues.filter { it.severity == ValidationSeverity.WARNING }.map { "${it.section}: ${it.message}" }
        val errors = issues.filter { it.severity == ValidationSeverity.ERROR }.map { "${it.section}: ${it.message}" }

        activeJob?.cancel()
        val startMs = System.currentTimeMillis()
        activeJob = scope.launch {
            try {
                AuthoringService.updateProgress(appContext, "Authoring ${current.name}", "Validating project...", 10)
                _queueState.value = BuildQueueState(
                    status = JobStatus.RUNNING,
                    taskName = "Build Authoring Folders (${current.mode.label})",
                    stageLabel = "Validating DVD configuration",
                    currentFile = "${current.name}.dvdproject",
                    progressPercent = 10,
                    elapsedMs = System.currentTimeMillis() - startMs,
                    warnings = warnings,
                    errors = emptyList()
                )
                delay(250)
                ensureActive()

                val outFolder = File(repository.outputDir, current.name.replace(Regex("[^a-zA-Z0-9_-]"), "_"))
                _queueState.value = _queueState.value.copy(
                    stageLabel = "Generating VIDEO_TS / AUDIO_TS descriptors & XML specs",
                    currentFile = "dvdauthor.xml",
                    progressPercent = 45,
                    elapsedMs = System.currentTimeMillis() - startMs
                )
                AuthoringService.updateProgress(appContext, "Authoring ${current.name}", "Generating XML & scripts...", 45)
                delay(300)
                ensureActive()

                val (files, notes) = IsoBuilderAndValidator.writeAuthoringWorkspace(current, outFolder)
                val nativeFolderMsg = if (NativeDvdEngine.isNativeLoaded) {
                    val xml = com.example.data.DvdXmlGenerator.generateDvdAuthorXml(current)
                    NativeDvdEngine.generateFoldersNative(xml, outFolder.absolutePath)
                    NativeDvdEngine.validateDirectoryNative(outFolder.absolutePath)
                } else {
                    "Native C++ libraries not bundled in this build"
                }
                val allWarnings = warnings + notes + listOf(nativeFolderMsg) + if (errors.isNotEmpty()) errors else emptyList()
                val totalSize = files.sumOf { it.length() }
                delay(200)
                ensureActive()

                repository.appendBuildHistory(
                    BuildHistoryItem(
                        projectName = current.name,
                        outputType = "Authoring Folder",
                        outputPath = outFolder.absolutePath,
                        sizeBytes = totalSize,
                        success = true,
                        note = if (NativeDvdEngine.isNativeLoaded) nativeFolderMsg else "XML/scripts & structure exported (${files.size} files)"
                    )
                )

                _queueState.value = BuildQueueState(
                    status = JobStatus.COMPLETED,
                    taskName = "Build Authoring Folders (${current.name})",
                    stageLabel = "Completed (${files.size} authoring files written)",
                    currentFile = outFolder.name,
                    progressPercent = 100,
                    elapsedMs = System.currentTimeMillis() - startMs,
                    warnings = allWarnings,
                    errors = emptyList(),
                    outputPath = outFolder.absolutePath
                )
            } catch (e: CancellationException) {
                _queueState.value = _queueState.value.copy(
                    status = JobStatus.CANCELLED,
                    stageLabel = "Cancelled by user",
                    elapsedMs = System.currentTimeMillis() - startMs
                )
            } catch (t: Throwable) {
                _queueState.value = _queueState.value.copy(
                    status = JobStatus.FAILED,
                    stageLabel = "Build failed",
                    errors = listOf(t.message ?: "Unknown authoring error"),
                    elapsedMs = System.currentTimeMillis() - startMs
                )
            } finally {
                AuthoringService.stop(appContext)
            }
        }
    }

    fun startIsoBuildJob() {
        val current = _project.value
        val issues = ValidationEngine.validateProject(current)
        val warnings = issues.filter { it.severity == ValidationSeverity.WARNING }.map { "${it.section}: ${it.message}" }
        val startMs = System.currentTimeMillis()

        activeJob?.cancel()
        activeJob = scope.launch {
            try {
                AuthoringService.updateProgress(appContext, "Generating ISO: ${current.name}", "Preparing workspace...", 10)
                _queueState.value = BuildQueueState(
                    status = JobStatus.RUNNING,
                    taskName = "Generate ISO Image (${current.discLabel})",
                    stageLabel = "Preparing workspace",
                    currentFile = "dvdauthor.xml",
                    progressPercent = 10,
                    warnings = warnings
                )

                val workDir = File(repository.tempDir, "iso_work_${System.currentTimeMillis()}")
                val (files, notes) = IsoBuilderAndValidator.writeAuthoringWorkspace(current, workDir)
                ensureActive()

                val safeName = current.name.replace(Regex("[^a-zA-Z0-9_-]"), "_").ifEmpty { "DVD_Image" }
                val isoFile = File(repository.outputDir, "$safeName.iso")

                val size = IsoBuilderAndValidator.buildIso9660Archive(
                    volumeLabelRaw = current.discLabel,
                    sourceFiles = files,
                    outputIso = isoFile,
                    hasVideoTs = current.mode != ProjectMode.DVD_AUDIO,
                    hasAudioTs = current.mode != ProjectMode.DVD_VIDEO
                ) { pct, fileName ->
                    val scaled = 15 + (pct * 75) / 100
                    _queueState.value = _queueState.value.copy(
                        stageLabel = "Writing ISO-9660 sectors",
                        currentFile = fileName,
                        progressPercent = scaled,
                        elapsedMs = System.currentTimeMillis() - startMs
                    )
                }
                ensureActive()

                val validation = IsoBuilderAndValidator.validateIsoFile(isoFile)
                repository.appendBuildHistory(
                    BuildHistoryItem(
                        projectName = current.name,
                        outputType = "ISO-9660 Image",
                        outputPath = isoFile.absolutePath,
                        sizeBytes = size,
                        success = validation.isValidVolume,
                        note = if (validation.isValidVolume) "CD001 PVD verified (${validation.sectorCount} sectors)" else "ISO validation warning"
                    )
                )

                _queueState.value = BuildQueueState(
                    status = if (validation.isValidVolume) JobStatus.COMPLETED else JobStatus.FAILED,
                    taskName = "Generate ISO Image (${isoFile.name})",
                    stageLabel = if (validation.isValidVolume) "ISO-9660 PVD verified & ready" else "ISO validation failed",
                    currentFile = isoFile.name,
                    progressPercent = 100,
                    elapsedMs = System.currentTimeMillis() - startMs,
                    warnings = warnings + notes + validation.details,
                    errors = if (validation.isValidVolume) emptyList() else listOf("ISO structural validation failed."),
                    outputPath = isoFile.absolutePath
                )
            } catch (e: CancellationException) {
                _queueState.value = _queueState.value.copy(
                    status = JobStatus.CANCELLED,
                    stageLabel = "ISO generation cancelled",
                    elapsedMs = System.currentTimeMillis() - startMs
                )
            } catch (t: Throwable) {
                _queueState.value = _queueState.value.copy(
                    status = JobStatus.FAILED,
                    stageLabel = "ISO generation error",
                    errors = listOf(t.message ?: "Unknown ISO error"),
                    elapsedMs = System.currentTimeMillis() - startMs
                )
            } finally {
                AuthoringService.stop(appContext)
            }
        }
    }

    fun cancelActiveBuild() {
        NativeDvdEngine.cancelActiveOperation()
        activeJob?.cancel()
    }
}

class DvdAuthorApplication : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        NativeDvdEngine.initialize()
    }
}
