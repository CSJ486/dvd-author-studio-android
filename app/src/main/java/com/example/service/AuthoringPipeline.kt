package com.example.service

import android.content.Context
import android.net.Uri
import android.os.Process
import android.os.SystemClock
import com.example.data.MenuAndSubtitleRenderer
import com.example.data.ProjectRepository
import com.example.data.SrtAssParser
import com.example.data.StorageHelper
import com.example.domain.*
import com.example.nativebridge.AudioStreamPresetInput
import com.example.nativebridge.DvdCore
import com.example.nativebridge.ToolRunner
import com.example.nativebridge.XmlMenuButtonInput
import com.example.nativebridge.XmlTitleInput
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

class AuthoringPipeline(
    private val context: Context,
    private val repository: ProjectRepository,
    private val storage: StorageHelper,
    private val toolRunner: ToolRunner
) {

    suspend fun runBuild(
        initialProject: DvdProject,
        resumeFromCheckpoint: Boolean,
        onProgress: (BuildQueueState) -> Unit,
        onCheckpointSave: (BuildCheckpoint) -> Unit
    ): BuildQueueState = withContext(Dispatchers.IO) {
        val prevPriority = runCatching { Process.getThreadPriority(Process.myTid()) }.getOrDefault(Process.THREAD_PRIORITY_DEFAULT)
        runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND) }
        try {
            executeBuild(initialProject, resumeFromCheckpoint, onProgress, onCheckpointSave)
        } finally {
            runCatching { Process.setThreadPriority(prevPriority) }
        }
    }

    private suspend fun executeBuild(
        initialProject: DvdProject,
        resumeFromCheckpoint: Boolean,
        onProgress: (BuildQueueState) -> Unit,
        onCheckpointSave: (BuildCheckpoint) -> Unit
    ): BuildQueueState {
        toolRunner.resetCancel()
        val startMs = System.currentTimeMillis()
        val logs = mutableListOf<String>()
        val warnings = mutableListOf<String>()
        val lock = Any()
        var logVersion = 0L
        var warnVersion = 0L
        var lastEmittedLogVersion = -1L
        var lastEmittedWarnVersion = -1L
        var cachedSnapLogs: List<String> = emptyList()
        var cachedSnapWarnings: List<String> = emptyList()
        var lastUiEmitAt = 0L
        var lastNotifEmitAt = 0L
        var lastNotifPct = -1

        fun appendLog(line: String) {
            if (line.isBlank()) return
            synchronized(lock) {
                logs.add(line)
                if (logs.size > 400) logs.removeAt(0)
                logVersion++
            }
        }

        fun appendWarning(msg: String) {
            if (msg.isBlank()) return
            synchronized(lock) {
                warnings.add(msg)
                warnVersion++
            }
        }

        fun emit(
            pct: Int,
            stage: String,
            file: String,
            folderOut: String = "",
            isoOut: String = "",
            logLine: String? = null,
            force: Boolean = false
        ) {
            if (!logLine.isNullOrBlank()) {
                appendLog(logLine)
            }
            if (toolRunner.isCancelled()) return

            val now = SystemClock.elapsedRealtime()
            val clampedPct = pct.coerceIn(0, 99)
            if (force || now - lastUiEmitAt >= 450L) {
                lastUiEmitAt = now
                val elapsed = System.currentTimeMillis() - startMs
                val eta = if (clampedPct in 5..99) {
                    ((elapsed.toDouble() * (100 - clampedPct)) / clampedPct.toDouble()).toLong()
                } else 0L
                val (snapWarnings, snapLogs) = synchronized(lock) {
                    if (warnVersion != lastEmittedWarnVersion) {
                        cachedSnapWarnings = warnings.toList()
                        lastEmittedWarnVersion = warnVersion
                    }
                    if (logVersion != lastEmittedLogVersion) {
                        cachedSnapLogs = logs.toList()
                        lastEmittedLogVersion = logVersion
                    }
                    cachedSnapWarnings to cachedSnapLogs
                }
                if (!toolRunner.isCancelled()) {
                    onProgress(
                        BuildQueueState(
                            status = JobStatus.RUNNING,
                            taskName = "${initialProject.mode.label}: ${initialProject.name}",
                            stageLabel = stage,
                            currentFile = file,
                            progressPercent = clampedPct,
                            elapsedMs = elapsed,
                            etaMs = eta,
                            warnings = snapWarnings,
                            logLines = snapLogs,
                            folderOutputPath = folderOut,
                            isoOutputPath = isoOut
                        )
                    )
                }
            }
            val shouldNotify = lastNotifEmitAt == 0L ||
                (force && now - lastNotifEmitAt >= 300L) ||
                (clampedPct != lastNotifPct && now - lastNotifEmitAt >= 1500L)
            if (shouldNotify && !toolRunner.isCancelled()) {
                lastNotifEmitAt = now
                lastNotifPct = clampedPct
                AuthoringService.updateProgress(
                    context,
                    "DVD Author: ${initialProject.name}",
                    "$stage ($clampedPct%)",
                    clampedPct
                )
            }
        }

        val inventory = toolRunner.inventory()
        emit(2, "Checking environment & binaries", inventory.summaryLine(), logLine = "Tools: ${inventory.summaryLine()}", force = true)

        val safeName = initialProject.name.replace(Regex("[^a-zA-Z0-9._-]"), "_").ifEmpty { "DVD_Project" }
        val hasVideo = (initialProject.mode != ProjectMode.DVD_AUDIO) ||
            (initialProject.hybridVideoTs && initialProject.videoTitles.isNotEmpty())
        val hasAudio = (initialProject.mode != ProjectMode.DVD_VIDEO) ||
            (initialProject.hybridVideoTs && initialProject.audioTracks.isNotEmpty())

        val totalVideoSec = initialProject.videoTitles.sumOf { (it.durationMs / 1000.0).coerceAtLeast(1.0) }
        val maxAudioKbpsSum = if (initialProject.videoTitles.isNotEmpty()) {
            initialProject.videoTitles.maxOf { title ->
                val streams = title.audioStreams
                if (streams.isNotEmpty()) {
                    streams.sumOf { it.effectiveBitrateKbps() }
                } else {
                    initialProject.videoDefaults.effectiveAudioBitrateKbps()
                }
            }
        } else {
            initialProject.videoDefaults.effectiveAudioBitrateKbps()
        }
        val subtitleKbps = if (initialProject.subtitles.isNotEmpty()) {
            initialProject.subtitles.size.coerceAtMost(32) * 16
        } else {
            0
        }
        val menuOverheadBytes = if (hasVideo && initialProject.menuConfig.enabled && initialProject.menuConfig.buttons.isNotEmpty()) {
            ProjectValidator.ESTIMATED_MENU_OVERHEAD_BYTES
        } else {
            0L
        }
        val capEst = DvdCore.calculateCapacity(
            initialProject.capacityPreset.coreCode,
            initialProject.customCapacityBytes,
            totalVideoSec.coerceAtLeast(1.0),
            maxAudioKbpsSum,
            subtitleKbps,
            menuOverheadBytes,
            if (initialProject.videoDefaults.autoFitBitrate) 0 else initialProject.videoDefaults.videoBitrateKbps
        )
        // Immutable encoding snapshot created once at job start so mid-build UI changes cannot drift settings.
        val cfg = VideoEncodingConfig.snapshotFrom(initialProject, capEst.recommendedVideoKbps)
        val keepFolder = cfg.outputMode != BuildOutputMode.ISO_IMAGE
        val createIso = cfg.outputMode != BuildOutputMode.DISC_FOLDER

        val reuseWorkDir = resumeFromCheckpoint &&
            initialProject.checkpoint.workDirPath.isNotBlank() &&
            File(initialProject.checkpoint.workDirPath).exists()
        val workDir = if (reuseWorkDir) {
            File(initialProject.checkpoint.workDirPath)
        } else {
            File(repository.tempDir, "job_${safeName}_${System.currentTimeMillis()}").apply { mkdirs() }
        }
        val discOutDir = if (keepFolder) {
            File(repository.outputDir, "${safeName}_DISC").apply { mkdirs() }
        } else {
            File(workDir, "disc_stage").apply { mkdirs() }
        }
        val finalFolderPath = if (keepFolder) discOutDir.absolutePath else ""
        val isoFile = File(repository.outputDir, "$safeName.iso")
        val completedSteps = if (reuseWorkDir) {
            initialProject.checkpoint.completedSteps.toMutableSet()
        } else {
            mutableSetOf()
        }

        var checkpoint = BuildCheckpoint(
            workDirPath = workDir.absolutePath,
            completedSteps = completedSteps.toList(),
            folderOutputPath = finalFolderPath,
            isoOutputPath = if (createIso) isoFile.absolutePath else "",
            verifyAfterBuild = initialProject.verifyAfterBuild,
            lastUpdatedMs = System.currentTimeMillis()
        )
        onCheckpointSave(checkpoint)

        fun markDone(stepKey: String) {
            completedSteps.add(stepKey)
            checkpoint = checkpoint.copy(
                completedSteps = completedSteps.toList(),
                lastUpdatedMs = System.currentTimeMillis()
            )
            onCheckpointSave(checkpoint)
        }

        emit(
            3,
            "Locked encoding profile",
            "${cfg.standard.label} ${cfg.targetWidth}x${cfg.targetHeight} ${cfg.aspectRatio}",
            finalFolderPath,
            "",
            logLine = "Snapshot: mode=${cfg.outputMode.label}, std=${cfg.standard.label}, " +
                "profile=${cfg.resolutionProfile.label} (${cfg.targetWidth}x${cfg.targetHeight}), " +
                "aspect=${cfg.aspectRatio}, fit=${cfg.fitMode.label}, " +
                "rc=${cfg.rateControlMode}${if (cfg.twoPass) " 2-pass" else ""}, " +
                "video=${cfg.targetVideoBitrateKbps}k (min=${cfg.minBitrateKbps}k, max=${cfg.maxBitrateKbps}k, buf=${cfg.bufsizeKbps}k), " +
                "scan=${cfg.scanMode}, deint=${cfg.deinterlace}, pulldown=${cfg.pulldown23976}, " +
                "palSpeedup=${cfg.palSpeedup4Pct}, loudnorm=${cfg.audioNormalize}, " +
                "capacity=${cfg.capacityPreset.label} (${Formatters.formatBytes(cfg.capacityBytes)}), " +
                "estimated=${Formatters.formatBytes(capEst.estimatedBytes)}",
            force = true
        )

        val spaceCheck = storage.checkFreeSpaceForBuild(repository.outputDir, cfg.capacityBytes)
        if (!spaceCheck.hasMin) {
            throw IllegalStateException(
                DiagnosticMessage(
                    headline = "Insufficient storage space to start build",
                    cause = spaceCheck.message,
                    suggestion = "Free up device storage, pick a smaller disc preset, or lower video bitrate, then tap Retry."
                ).toFormattedText()
            )
        }
        if (!spaceCheck.hasRec) {
            appendWarning(spaceCheck.message)
        }

        if (!inventory.allToolsReady()) {
            val missing = buildList {
                if (inventory.ffmpeg == null) add("libffmpeg.so")
                if (inventory.ffprobe == null) add("libffprobe.so")
                if (inventory.dvdauthor == null) add("libdvdauthor.so")
                if (inventory.spumux == null) add("libspumux.so")
                if (inventory.dvdaAuthor == null) add("libdvda_author.so")
                if (inventory.mkisofs == null) add("libmkisofs.so")
            }
            throw IllegalStateException(
                DiagnosticMessage(
                    headline = "Missing required native authoring binaries",
                    cause = "Missing in ${inventory.nativeLibDir}: ${missing.joinToString(", ")}.",
                    suggestion = "Install the complete APK matching your device ABI, or check Settings & Licenses.",
                    detail = inventory.summaryLine()
                ).toFormattedText()
            )
        }

        if (!hasVideo && initialProject.audioTracks.isEmpty()) {
            throw IllegalStateException(
                DiagnosticMessage(
                    headline = "No audio tracks added for DVD-Audio build",
                    cause = "A DVD-Audio project must contain at least one audio track.",
                    suggestion = "Open the Audio Tracks tab, import at least one track, then tap Build Disc."
                ).toFormattedText()
            )
        }
        val tvStd = cfg.standard
        val tvStdCode = tvStd.code
        val aspectCode = cfg.aspectCode

        // DVD-Video Stage
        if (hasVideo) {
            if (initialProject.videoTitles.isEmpty()) {
                throw IllegalStateException(
                    DiagnosticMessage(
                        headline = "No video titles added for DVD-Video build",
                        cause = "A DVD-Video project must contain at least one video title.",
                        suggestion = "Open the Titles tab, import at least one video file, then tap Build Disc."
                    ).toFormattedText()
                )
            }

            if (storage.isFat32Risk(capEst.estimatedBytes)) {
                appendWarning("Estimated output (${Formatters.formatBytes(capEst.estimatedBytes)}) exceeds 4 GiB FAT32 single-file limit.")
            }
            if (!capEst.fitsOnDisc) {
                appendWarning(
                    "Estimated output (${Formatters.formatBytes(capEst.estimatedBytes)}) exceeds selected disc capacity " +
                        "(${Formatters.formatBytes(cfg.capacityBytes)}). Lower video/audio bitrate or select a larger disc."
                )
            }

            val stageDir = File(workDir, "video_stage").apply { mkdirs() }
            val finalVobPaths = ArrayList<XmlTitleInput>(initialProject.videoTitles.size)
            val titleThumbFiles = ArrayList<File>()

            initialProject.videoTitles.forEachIndexed { idx, title ->
                currentCoroutineContext().ensureActive()
                val titleNum = idx + 1
                val stepKey = "video_title_${title.id}"
                val mpgOut = File(stageDir, String.format(Locale.US, "title_%02d.mpg", titleNum))
                val subOut = File(stageDir, String.format(Locale.US, "title_%02d_sub.mpg", titleNum))

                val thumbFile = File(stageDir, String.format(Locale.US, "thumb_%02d.png", titleNum))
                val needEncode = !completedSteps.contains(stepKey) || !mpgOut.exists()
                val needThumb = !thumbFile.exists()
                fun resolveTitleSource(): File {
                    val cached = title.localCachedPath.takeIf { it.isNotBlank() }?.let { File(it) }
                        ?.takeIf { it.exists() && it.isFile && it.length() > 0L }
                    return cached ?: storage.resolveOrCopyToWorkFile(
                        title.sourceUri,
                        File(workDir, "sources"),
                        title.fileName.ifBlank { "title_$titleNum.mp4" }
                    )
                }
                val srcFile: File? = if (needEncode || needThumb) resolveTitleSource() else null

                if (needThumb && srcFile != null) {
                    toolRunner.extractThumbnailPng(srcFile, 2.0, thumbFile)
                }
                if (thumbFile.exists()) titleThumbFiles.add(thumbFile)

                val titleChapters = initialProject.chapters
                    .filter { it.titleId == title.id }
                    .sortedBy { it.timestampMs }
                val chaptersCsv = if (titleChapters.isNotEmpty()) {
                    titleChapters.joinToString(",") { DvdCore.formatChapterTimestamp(it.timestampMs) }
                } else {
                    "00:00:00.000"
                }
                val forceKeysCsv = DvdCore.buildForceKeyFrames(titleChapters.map { it.timestampMs }.toLongArray())

                val orderedStreams = title.audioStreams
                    .sortedByDescending { it.isDefault }
                    .ifEmpty {
                        listOf(
                            VideoAudioStream(
                                sourceStreamIndex = 0,
                                originalCodec = title.sourceAudioCodec,
                                language = title.settings.audioLanguage.ifBlank { initialProject.videoDefaults.audioLanguage },
                                codec = cfg.audioCodec,
                                channels = cfg.audioChannels,
                                sourceChannels = 2,
                                sampleRateHz = cfg.audioSampleRateHz,
                                bitrateKbps = cfg.audioBitrateKbps,
                                delayMs = title.settings.audioDelayMs,
                                isDefault = true
                            )
                        )
                    }
                    .take(8)

                if (!completedSteps.contains(stepKey) || !mpgOut.exists()) {
                    val basePct = 8 + (idx * 45) / initialProject.videoTitles.size.coerceAtLeast(1)
                    val titleBitrate = cfg.targetVideoBitrateKbps
                    val scanModeCode = cfg.scanModeCode
                    val fitMode = cfg.fitMode
                    val wantsFilter = (scanModeCode != 0) || cfg.deinterlace || (fitMode != VideoFitMode.PAD) ||
                        (cfg.resolutionProfile != ResolutionProfile.FULL_D1)
                    val needsProbeChannels = orderedStreams.any {
                        it.channels == 6 && (it.codecCode() == 0 || it.codecCode() == 3) && it.sourceChannels <= 2
                    }
                    val probedMedia = if ((needsProbeChannels || title.detectedAudioStreams.isEmpty() || title.fieldOrder.isBlank()) && srcFile != null) {
                        toolRunner.probeMediaFile(srcFile)
                    } else null
                    val effectiveSourceFps = probedMedia?.fps?.takeIf { it > 0.0 } ?: title.fps
                    val effectiveFieldOrder = probedMedia?.fieldOrder?.ifBlank { title.fieldOrder } ?: title.fieldOrder
                    if (effectiveFieldOrder.isNotBlank() && effectiveFieldOrder != "progressive" && scanModeCode != 0 && !cfg.deinterlace) {
                        appendWarning("Title $titleNum: source appears interlaced ($effectiveFieldOrder); enable Deinterlace before re-interlacing to avoid double-interlacing.")
                    }
                    if (scanModeCode == 3 && effectiveSourceFps > 30.5) {
                        appendWarning("Title $titleNum: tinterlace=6 preserves source rate (${String.format(Locale.US, "%.2f", effectiveSourceFps)} fps) which exceeds standard DVD frame rate.")
                    }

                    val streamPresets = orderedStreams.mapIndexed { sIdx, s ->
                        val detectedCh = probedMedia?.detectedAudioStreams
                            ?.firstOrNull { it.audioIndex == s.sourceStreamIndex }?.channels
                            ?: s.sourceChannels.takeIf { it > 0 }
                            ?: probedMedia?.audioChannels?.takeIf { it > 0 }
                            ?: 2
                        AudioStreamPresetInput(
                            sourceStreamIndex = s.sourceStreamIndex.coerceAtLeast(0),
                            codecCode = s.codecCode(),
                            bitrateKbps = s.effectiveBitrateKbps(),
                            channels = s.channels.coerceIn(1, 6),
                            sourceChannels = detectedCh,
                            sampleRateHz = 48000,
                            delayMs = s.delayMs,
                            language = DvdLanguages.normalizeCode(s.language),
                            isDefault = sIdx == 0
                        )
                    }
                    val hasDca = streamPresets.any { it.codecCode == 3 }
                    val targetAspectShort = if (cfg.aspectCode == 1) "4:3" else "16:9"
                    val sourceMatchesAspect = title.sourceDar.isNotBlank() && title.sourceDar.startsWith(targetAspectShort)
                    val sourceMatchesStandard = when (cfg.standard) {
                        TvStandard.PAL -> title.width == 720 && title.height == 576 && kotlin.math.abs(effectiveSourceFps - 25.0) < 0.25
                        TvStandard.NTSC -> title.width == 720 && title.height == 480 &&
                            (kotlin.math.abs(effectiveSourceFps - 29.97) < 0.25 || kotlin.math.abs(effectiveSourceFps - 30.0) < 0.25)
                    }
                    val isMpeg1 = title.isMpeg1Video
                    val isMpeg2 = title.isMpeg2Video
                    val isDvdFormat = title.isDvdFormatFile
                    val canRemux = !isMpeg1 && cfg.preferRemux &&
                        title.remuxEnabled &&
                        title.remuxCompatible &&
                        sourceMatchesStandard &&
                        (sourceMatchesAspect || (isDvdFormat && isMpeg2)) &&
                        (cfg.resolutionProfile == ResolutionProfile.FULL_D1 || (isDvdFormat && isMpeg2)) &&
                        (cfg.fitMode == VideoFitMode.PAD || (isDvdFormat && isMpeg2)) &&
                        !wantsFilter &&
                        !cfg.twoPass &&
                        !cfg.audioNormalize &&
                        streamPresets.size == 1 &&
                        !hasDca &&
                        streamPresets.first().delayMs == 0 &&
                        !(cfg.standard == TvStandard.PAL && cfg.palSpeedup4Pct) &&
                        !(cfg.standard == TvStandard.NTSC && cfg.pulldown23976)

                    if (isMpeg1) {
                        emit(
                            basePct,
                            "Transcoding MPEG-1 to MPEG-2 DVD for Title $titleNum/${initialProject.videoTitles.size}",
                            title.fileName,
                            finalFolderPath,
                            logLine = "Title $titleNum: MPEG-1 codec detected in ${title.fileName}; transcoding to MPEG-2 for DVD compliance."
                        )
                    } else if (canRemux && isDvdFormat && isMpeg2) {
                        emit(
                            basePct,
                            "Keeping MPEG-2 DVD (no re-encode) Title $titleNum/${initialProject.videoTitles.size}",
                            title.fileName,
                            finalFolderPath,
                            logLine = "Title $titleNum: Compliant MPEG-2 DVD detected in ${title.fileName}; keeping without re-encoding."
                        )
                    }

                    if (cfg.twoPass && !canRemux) {
                        val passLogDir = File(stageDir, "passlog_${titleNum}_${System.currentTimeMillis()}").apply { mkdirs() }
                        val passPrefix = File(passLogDir, "ffmpeg2pass").absolutePath
                        try {
                            val pass1Args = DvdCore.buildVideoTranscodeConfiguredArgs(
                                inputPath = srcFile!!.absolutePath,
                                outputPath = mpgOut.absolutePath,
                                tvStdCode = tvStdCode,
                                aspectCode = cfg.aspectCode,
                                fitModeCode = fitMode.code,
                                resolutionProfileCode = cfg.resolutionProfile.code,
                                videoKbps = titleBitrate,
                                rateControlCode = cfg.rateControlCode,
                                minBitrateKbps = cfg.minBitrateKbps,
                                maxBitrateKbps = cfg.maxBitrateKbps,
                                bufsizeKbps = cfg.bufsizeKbps,
                                passNumber = 1,
                                passLogPrefix = passPrefix,
                                pulldown23976 = cfg.pulldown23976,
                                palSpeedup4Pct = cfg.palSpeedup4Pct,
                                remuxCopy = false,
                                chaptersCsv = forceKeysCsv,
                                sourceFps = effectiveSourceFps,
                                scanModeCode = scanModeCode,
                                deinterlace = cfg.deinterlace,
                                audioNormalize = cfg.audioNormalize,
                                audioStreams = streamPresets
                            )
                            emit(
                                basePct,
                                "Encoding Title $titleNum/${initialProject.videoTitles.size} (Pass 1/2)",
                                title.fileName,
                                finalFolderPath,
                                logLine = "ffmpeg [pass1] ${pass1Args.joinToString(" ")}",
                                force = true
                            )
                            val res1 = toolRunner.runFfmpegWithProgress(pass1Args, title.durationMs.coerceAtLeast(1000L), tvStd) { subPct, status ->
                                val blended = (basePct + (subPct * 18 / initialProject.videoTitles.size.coerceAtLeast(1)) / 100).coerceAtMost(54)
                                emit(blended, "Title $titleNum (Pass 1/2): $status", title.fileName, finalFolderPath)
                            }
                            if (res1.cancelled) throw CancellationException("Cancelled")
                            if (res1.exitCode != 0) {
                                throw IllegalStateException(
                                    BuildDiagnostics.formatToolFailure(
                                        toolName = "FFmpeg",
                                        contextLabel = "Title $titleNum (${title.titleName}) Pass 1/2",
                                        exitCode = res1.exitCode,
                                        stderr = res1.stderr,
                                        stdout = res1.stdout
                                    )
                                )
                            }

                            val pass2Args = DvdCore.buildVideoTranscodeConfiguredArgs(
                                inputPath = srcFile.absolutePath,
                                outputPath = mpgOut.absolutePath,
                                tvStdCode = tvStdCode,
                                aspectCode = cfg.aspectCode,
                                fitModeCode = fitMode.code,
                                resolutionProfileCode = cfg.resolutionProfile.code,
                                videoKbps = titleBitrate,
                                rateControlCode = cfg.rateControlCode,
                                minBitrateKbps = cfg.minBitrateKbps,
                                maxBitrateKbps = cfg.maxBitrateKbps,
                                bufsizeKbps = cfg.bufsizeKbps,
                                passNumber = 2,
                                passLogPrefix = passPrefix,
                                pulldown23976 = cfg.pulldown23976,
                                palSpeedup4Pct = cfg.palSpeedup4Pct,
                                remuxCopy = false,
                                chaptersCsv = forceKeysCsv,
                                sourceFps = effectiveSourceFps,
                                scanModeCode = scanModeCode,
                                deinterlace = cfg.deinterlace,
                                audioNormalize = cfg.audioNormalize,
                                audioStreams = streamPresets
                            )
                            emit(
                                basePct,
                                "Encoding Title $titleNum/${initialProject.videoTitles.size} (Pass 2/2)",
                                title.fileName,
                                finalFolderPath,
                                logLine = "ffmpeg [pass2] ${pass2Args.joinToString(" ")}",
                                force = true
                            )
                            val res2 = toolRunner.runFfmpegWithProgress(pass2Args, title.durationMs.coerceAtLeast(1000L), tvStd) { subPct, status ->
                                val titleSpan = 40 / initialProject.videoTitles.size.coerceAtLeast(1)
                                val blended = (basePct + (titleSpan * 45) / 100 + (subPct * titleSpan * 55) / 10000).coerceAtMost(54)
                                emit(blended, "Title $titleNum (Pass 2/2): $status", title.fileName, finalFolderPath)
                            }
                            if (res2.cancelled) throw CancellationException("Cancelled")
                            if (res2.exitCode != 0 || !mpgOut.exists()) {
                                throw IllegalStateException(
                                    BuildDiagnostics.formatToolFailure(
                                        toolName = "FFmpeg",
                                        contextLabel = "Title $titleNum (${title.titleName}) Pass 2/2",
                                        exitCode = res2.exitCode,
                                        stderr = res2.stderr,
                                        stdout = res2.stdout
                                    )
                                )
                            }
                        } finally {
                            runCatching { passLogDir.deleteRecursively() }
                        }
                    } else {
                        val args = DvdCore.buildVideoTranscodeConfiguredArgs(
                            inputPath = srcFile!!.absolutePath,
                            outputPath = mpgOut.absolutePath,
                            tvStdCode = tvStdCode,
                            aspectCode = cfg.aspectCode,
                            fitModeCode = fitMode.code,
                            resolutionProfileCode = cfg.resolutionProfile.code,
                            videoKbps = titleBitrate,
                            rateControlCode = cfg.rateControlCode,
                            minBitrateKbps = cfg.minBitrateKbps,
                            maxBitrateKbps = cfg.maxBitrateKbps,
                            bufsizeKbps = cfg.bufsizeKbps,
                            passNumber = 0,
                            passLogPrefix = "",
                            pulldown23976 = cfg.pulldown23976,
                            palSpeedup4Pct = cfg.palSpeedup4Pct,
                            remuxCopy = canRemux,
                            chaptersCsv = forceKeysCsv,
                            sourceFps = effectiveSourceFps,
                            scanModeCode = scanModeCode,
                            deinterlace = cfg.deinterlace,
                            audioNormalize = cfg.audioNormalize,
                            audioStreams = streamPresets
                        )
                        emit(
                            basePct,
                            if (canRemux) "Remuxing Title $titleNum/${initialProject.videoTitles.size}" else "Encoding Title $titleNum/${initialProject.videoTitles.size}",
                            title.fileName,
                            finalFolderPath,
                            logLine = "ffmpeg ${args.joinToString(" ")}",
                            force = true
                        )
                        val res = toolRunner.runFfmpegWithProgress(args, title.durationMs.coerceAtLeast(1000L), tvStd) { subPct, status ->
                            val blended = (basePct + (subPct * 40 / initialProject.videoTitles.size.coerceAtLeast(1)) / 100).coerceAtMost(54)
                            emit(blended, "Title $titleNum: $status", title.fileName, finalFolderPath)
                        }
                        if (res.cancelled) throw CancellationException("Cancelled")
                        if (res.exitCode != 0 || !mpgOut.exists()) {
                            throw IllegalStateException(
                                BuildDiagnostics.formatToolFailure(
                                    toolName = "FFmpeg",
                                    contextLabel = "Title $titleNum (${title.titleName})",
                                    exitCode = res.exitCode,
                                    stderr = res.stderr,
                                    stdout = res.stdout
                                )
                            )
                        }
                    }

                    // Post-encode FFprobe verification against locked VideoEncodingConfig
                    val outProbe = toolRunner.probeMediaFile(mpgOut)
                    if (outProbe.width > 0 && outProbe.height > 0) {
                        val expectedDar = cfg.aspectRatio
                        val expectedDarSlash = expectedDar.replace(':', '/')
                        val darOk = outProbe.sourceDar.isBlank() ||
                            outProbe.sourceDar.startsWith(expectedDar) ||
                            outProbe.sourceDar.startsWith(expectedDarSlash)
                        val dimOk = outProbe.width == cfg.targetWidth && outProbe.height == cfg.targetHeight
                        val fpsOk = when (cfg.standard) {
                            TvStandard.PAL -> kotlin.math.abs(outProbe.fps - 25.0) < 0.35
                            TvStandard.NTSC -> kotlin.math.abs(outProbe.fps - 29.97) < 0.35 ||
                                kotlin.math.abs(outProbe.fps - 30.0) < 0.35 ||
                                (cfg.pulldown23976 && kotlin.math.abs(outProbe.fps - 23.976) < 0.35)
                        }
                        val audioSummary = outProbe.detectedAudioStreams.joinToString(", ") {
                            "${it.codec} ${it.channels}ch ${it.sampleRateHz}Hz"
                        }.ifBlank { "${outProbe.audioCodec} ${outProbe.audioChannels}ch" }
                        emit(
                            (basePct + 1).coerceAtMost(55),
                            "Verified Title $titleNum output",
                            mpgOut.name,
                            finalFolderPath,
                            logLine = "ffprobe[out] ${mpgOut.name}: ${outProbe.videoCodec} ${outProbe.width}x${outProbe.height} " +
                                "fps=${String.format(Locale.US, "%.3f", outProbe.fps)} r=${outProbe.rFrameRate} avg=${outProbe.avgFrameRate} " +
                                "field=${outProbe.fieldOrder.ifBlank { "unknown" }} sar=${outProbe.sourceSar} dar=${outProbe.sourceDar} " +
                                "audio=[$audioSummary] size=${Formatters.formatBytes(mpgOut.length())}",
                            force = true
                        )
                        if (!dimOk) {
                            appendWarning("Title $titleNum output resolution ${outProbe.width}x${outProbe.height} differs from target ${cfg.targetWidth}x${cfg.targetHeight}. If stream copy was enabled, disable Remux to re-encode cleanly.")
                        }
                        if (!darOk) {
                            appendWarning("Title $titleNum output DAR '${outProbe.sourceDar}' differs from target $expectedDar. Disable Remux if you want FFmpeg to enforce the selected aspect ratio.")
                        }
                        if (!fpsOk && outProbe.fps > 0.0) {
                            appendWarning("Title $titleNum output frame rate ${String.format(Locale.US, "%.2f", outProbe.fps)} fps differs from ${cfg.standard.label} target. Check TV Standard and interlacing settings.")
                        }
                    }
                    markDone(stepKey)
                }

                // Multi-track subtitles muxing via sequential spumux -s <streamIdx>
                val titleSubs = initialProject.subtitles
                    .filter { it.titleId == title.id && !it.isImageBased && it.cues.isNotEmpty() }
                    .sortedByDescending { it.isDefault }
                    .take(32)
                var activeMpg = mpgOut
                if (titleSubs.isNotEmpty()) {
                    val subKey = "sub_title_${title.id}"
                    if (!completedSteps.contains(subKey) || !subOut.exists()) {
                        var currentIn = mpgOut
                        titleSubs.forEachIndexed { sIdx, subTrack ->
                            currentCoroutineContext().ensureActive()
                            val stepOut = if (sIdx == titleSubs.lastIndex) {
                                subOut
                            } else {
                                File(stageDir, String.format(Locale.US, "title_%02d_sub_s%02d.mpg", titleNum, sIdx))
                            }
                            val subDir = File(stageDir, "subs_${titleNum}_s$sIdx")
                            if (subTrack.style.customFontPath.isNotBlank() && !File(subTrack.style.customFontPath).exists()) {
                                appendWarning("Title $titleNum subtitle '${subTrack.trackName.ifBlank { subTrack.fileName }}': custom font missing; fell back to default sans-serif.")
                            }
                            val shiftedCues = SrtAssParser.applySyncOffset(subTrack.cues, subTrack.syncOffsetMs)
                            val frames = MenuAndSubtitleRenderer.renderSubtitlePngs(
                                cues = shiftedCues,
                                standard = tvStd,
                                style = subTrack.style,
                                outDir = subDir,
                                aspectRatio = cfg.aspectRatio,
                                forceDisplay = subTrack.isForced
                            )
                            val spuXmlFile = File(subDir, "spumux.xml")
                            spuXmlFile.writeText(DvdCore.generateSubtitleSpumuxXml(tvStdCode, frames), Charsets.UTF_8)
                            emit(
                                56,
                                "Muxing subtitle ${sIdx + 1}/${titleSubs.size} into Title $titleNum",
                                subTrack.trackName.ifBlank { subTrack.fileName },
                                finalFolderPath,
                                logLine = "spumux -P${if (sIdx > 0) " -s $sIdx" else ""} subtitles for title $titleNum (${DvdLanguages.displayNameFor(subTrack.language)})",
                                force = true
                            )
                            val spuRes = toolRunner.runSpumuxPipe(spuXmlFile, currentIn, stepOut, tvStd, streamIndex = sIdx) { line ->
                                if (line.contains("INFO:") || line.contains("STAT:")) appendLog(line)
                            }
                            if (spuRes.cancelled) throw CancellationException("Cancelled")
                            if (spuRes.exitCode != 0 || !stepOut.exists()) {
                                throw IllegalStateException(
                                    BuildDiagnostics.formatToolFailure(
                                        toolName = "spumux",
                                        contextLabel = "Title $titleNum subtitle track ${sIdx + 1}",
                                        exitCode = spuRes.exitCode,
                                        stderr = spuRes.stderr,
                                        stdout = spuRes.stdout
                                    )
                                )
                            }
                            if (currentIn != mpgOut && currentIn != stepOut) {
                                runCatching { currentIn.delete() }
                            }
                            currentIn = stepOut
                        }
                        markDone(subKey)
                    }
                    activeMpg = subOut
                }

                finalVobPaths.add(
                    XmlTitleInput(
                        vobPath = activeMpg.absolutePath,
                        chaptersCsv = chaptersCsv,
                        audioLangs = orderedStreams.map { DvdLanguages.normalizeCode(it.language) },
                        audioCodecCodes = orderedStreams.map { it.codecCode() },
                        subLangs = titleSubs.map { DvdLanguages.normalizeCode(it.language) }
                    )
                )
            }

            // Menu generation + spumux muxing
            val menuDir = File(workDir, "menu_stage").apply { mkdirs() }
            val menuMpgWithButtons = File(menuDir, "menu_spu.mpg")
            var activeMenuButtons: List<XmlMenuButtonInput> = emptyList()
            if (initialProject.menuConfig.enabled && initialProject.menuConfig.buttons.isNotEmpty()) {
                val menuKey = "menu_mux_v2"
                if (!completedSteps.contains(menuKey) || !menuMpgWithButtons.exists()) {
                    emit(60, "Rendering DVD menu PNGs & <=4-color SPU overlays", "menu_bg.png", force = true)
                    val effectiveMenuConfig = initialProject.menuConfig.copy(
                        aspectRatio = if (aspectCode == 1) "4:3" else "16:9"
                    )
                    val assets = MenuAndSubtitleRenderer.renderMenuAssets(
                        context = context,
                        config = effectiveMenuConfig,
                        standard = tvStd,
                        outDir = menuDir,
                        thumbnailFiles = titleThumbFiles
                    )
                    activeMenuButtons = assets.spumuxButtons
                    val menuRawMpg = File(menuDir, "menu_raw.mpg")
                    val menuFfmpegArgs = mutableListOf("-y", "-loop", "1", "-i", assets.backgroundPng.absolutePath)
                    if (initialProject.menuConfig.backgroundMusicUri.isNotBlank()) {
                        val audioFile = storage.resolveOrCopyToWorkFile(
                            initialProject.menuConfig.backgroundMusicUri,
                            menuDir,
                            "menu_music"
                        )
                        menuFfmpegArgs.addAll(listOf("-i", audioFile.absolutePath, "-shortest"))
                    } else {
                        menuFfmpegArgs.addAll(listOf("-f", "lavfi", "-i", "anullsrc=channel_layout=stereo:sample_rate=48000", "-t", "5"))
                    }
                    val menuDar = if (aspectCode == 1) "4/3" else "16/9"
                    val menuSar = if (tvStd == TvStandard.PAL) {
                        if (aspectCode == 1) "16/15" else "64/45"
                    } else {
                        if (aspectCode == 1) "8/9" else "32/27"
                    }
                    menuFfmpegArgs.addAll(
                        listOf(
                            "-target", if (tvStd == TvStandard.PAL) "pal-dvd" else "ntsc-dvd",
                            "-c:v", "mpeg2video", "-b:v", "4500k",
                            "-aspect", if (aspectCode == 1) "4:3" else "16:9",
                            "-vf", "setsar=$menuSar,setdar=$menuDar",
                            "-pix_fmt", "yuv420p",
                            "-c:a", "ac3", "-b:a", "224k", "-ar", "48000", "-ac", "2",
                            "-f", "dvd", menuRawMpg.absolutePath
                        )
                    )
                    val encRes = toolRunner.runBinary(inventory.ffmpeg!!, menuFfmpegArgs, tvStd) { appendLog(it) }
                    if (encRes.cancelled) throw CancellationException("Cancelled")
                    if (encRes.exitCode != 0 || !menuRawMpg.exists()) {
                        throw IllegalStateException(
                            BuildDiagnostics.formatToolFailure(
                                toolName = "FFmpeg",
                                contextLabel = "DVD menu video encoding",
                                exitCode = encRes.exitCode,
                                stderr = encRes.stderr,
                                stdout = encRes.stdout
                            )
                        )
                    }

                    val menuXmlFile = File(menuDir, "menu_spumux.xml")
                    menuXmlFile.writeText(
                        DvdCore.generateMenuSpumuxXml(
                            tvStdCode,
                            assets.highlightPng.absolutePath,
                            assets.selectPng.absolutePath,
                            assets.spumuxButtons
                        ),
                        Charsets.UTF_8
                    )
                    emit(64, "Multiplexing menu button SPU", "menu_spu.mpg", force = true)
                    val spuRes = toolRunner.runSpumuxPipe(menuXmlFile, menuRawMpg, menuMpgWithButtons, tvStd) { appendLog(it) }
                    if (spuRes.cancelled) throw CancellationException("Cancelled")
                    if (spuRes.exitCode != 0 || !menuMpgWithButtons.exists()) {
                        throw IllegalStateException(
                            BuildDiagnostics.formatToolFailure(
                                toolName = "spumux",
                                contextLabel = "DVD menu button overlay",
                                exitCode = spuRes.exitCode,
                                stderr = spuRes.stderr,
                                stdout = spuRes.stdout
                            )
                        )
                    }
                    markDone(menuKey)
                } else {
                    activeMenuButtons = MenuAndSubtitleRenderer.computeMenuButtonRects(
                        initialProject.menuConfig,
                        MenuAndSubtitleRenderer.frameWidth(tvStd),
                        MenuAndSubtitleRenderer.frameHeight(tvStd)
                    )
                }
            } else if (!initialProject.menuConfig.enabled) {
                emit(60, "DVD Menu disabled — authoring direct-play disc", "VIDEO_TS", logLine = "Menu disabled; using direct-play (<fpc>jump title 1;</fpc>).", force = true)
            }

            // Run dvdauthor
            val dvdAuthorKey = "dvdauthor_build"
            val videoTsDir = File(discOutDir, "VIDEO_TS")
            DvdIsoSupport.normalizeDiscCasing(discOutDir)
            val existingVideoStatus = DvdIsoSupport.inspectDiscLayout(discOutDir)
            if (!completedSteps.contains(dvdAuthorKey) || !existingVideoStatus.videoTsComplete) {
                if (videoTsDir.exists()) {
                    videoTsDir.deleteRecursively()
                }
                val xmlFile = File(workDir, "dvdauthor.xml")
                val useMenu = initialProject.menuConfig.enabled && menuMpgWithButtons.exists() && activeMenuButtons.isNotEmpty()
                val menuButtonsForXml = if (useMenu) activeMenuButtons else emptyList()

                val xmlText = DvdCore.generateDvdAuthorXml(
                    destDir = discOutDir.absolutePath,
                    tvStdCode = tvStdCode,
                    aspectCode = aspectCode,
                    audioCodecCode = cfg.audioCodecCode,
                    menuMpgPath = if (useMenu) menuMpgWithButtons.absolutePath else "",
                    titles = finalVobPaths,
                    buttons = menuButtonsForXml
                )
                xmlFile.writeText(xmlText, Charsets.UTF_8)

                runDvdAuthorWithPtsRepair(
                    dvdauthorBin = inventory.dvdauthor!!,
                    xmlFile = xmlFile,
                    discOutDir = discOutDir,
                    videoTsDir = videoTsDir,
                    stageDir = stageDir,
                    workDir = workDir,
                    tvStd = tvStd,
                    tvStdCode = tvStdCode,
                    aspectCode = aspectCode,
                    audioCodecCode = cfg.audioCodecCode,
                    useMenu = useMenu,
                    menuMpgWithButtons = menuMpgWithButtons,
                    menuButtonsForXml = menuButtonsForXml,
                    finalVobPaths = finalVobPaths,
                    emitProgress = { pct, stage, file, logLine, force ->
                        emit(pct, stage, file, logLine = logLine, force = force)
                    },
                    appendLog = ::appendLog,
                    appendWarning = ::appendWarning
                )
                markDone(dvdAuthorKey)
            } else {
                emit(74, "Reusing existing VIDEO_TS (Resume)", "VIDEO_TS", logLine = "Reusing VIDEO_TS: ${DvdIsoSupport.describeDiscLayout(discOutDir)}", force = true)
            }
        }

        // DVD-Audio Stage
        if (hasAudio && initialProject.audioTracks.isNotEmpty()) {
            val grouped = initialProject.audioTracks.groupBy { it.groupNumber.coerceIn(1, 9) }.toSortedMap()
            val maxTracks = grouped.values.maxOfOrNull { it.size } ?: 0
            for (track in initialProject.audioTracks) {
                val audioCheck = DvdCore.checkAudioCompliance(
                    grouped.size, maxTracks, track.sampleRateHz, track.bitDepth, track.channels, track.codec.code
                )
                if (audioCheck.hardBlocked || !audioCheck.valid) {
                    throw IllegalStateException(
                        DiagnosticMessage(
                            headline = "Audio track '${track.title}' fails DVD-Audio compliance",
                            cause = audioCheck.errors.joinToString(" | "),
                            suggestion = "Adjust sample rate, bit depth, or channel count to stay within DVD-Audio limits (<= 9.6 Mbps)."
                        ).toFormattedText()
                    )
                }
                audioCheck.warnings.forEach { appendWarning("${track.title}: $it") }
            }

            val dvdaWork = File(workDir, "dvda_stage").apply { mkdirs() }
            val fallbackConf = File(dvdaWork, "dvda-author.conf")
            if (!fallbackConf.exists()) {
                fallbackConf.writeText("", Charsets.UTF_8)
            }
            // -W (--disable-lexer) skips reading build-host conf; -n = no-videozone ONLY when VIDEO_TS absent
            val dvdaArgs = mutableListOf("-W", "-o", discOutDir.absolutePath)
            val videoTsOut = File(discOutDir, "VIDEO_TS")
            if (hasVideo && videoTsOut.exists()) {
                dvdaArgs.addAll(listOf("-V", videoTsOut.absolutePath))
            } else {
                dvdaArgs.add("-n")
            }

            fun measureMlpBps(mlpFile: File, trackDurMs: Long): Long {
                val probed = toolRunner.probeMediaFile(mlpFile)
                val durMs = probed.durationMs.takeIf { it > 0L } ?: trackDurMs.coerceAtLeast(1000L)
                val fileBps = if (mlpFile.length() > 0L) (mlpFile.length() * 8L * 1000L) / durMs else 0L
                return maxOf(fileBps, probed.bitrateKbps.toLong() * 1000L)
            }

            var trackIndexGlobal = 0
            val downmixSources = mutableListOf<Triple<AudioTrack, File, String>>()

            grouped.forEach { (groupNo, tracks) ->
                val groupDir = File(dvdaWork, "group_$groupNo").apply { mkdirs() }
                val groupPaths = mutableListOf<String>()
                tracks.sortedBy { it.trackNumber }.forEach { track ->
                    currentCoroutineContext().ensureActive()
                    trackIndexGlobal++
                    val cachedAudio = track.localCachedPath.takeIf { it.isNotBlank() }?.let { File(it) }
                        ?.takeIf { it.exists() && it.isFile && it.length() > 0L }
                    val src = cachedAudio ?: storage.resolveOrCopyToWorkFile(
                        track.sourceUri,
                        File(workDir, "audio_sources"),
                        track.fileName.ifBlank { "track_$trackIndexGlobal.wav" }
                    )

                    if (track.codec == DvdaAudioCodecOption.MLP) {
                        val mlpOut = File(groupDir, String.format(Locale.US, "g%d_t%02d.mlp", groupNo, track.trackNumber))
                        val mlpKey = "dvda_mlp_${track.id}"
                        if (!completedSteps.contains(mlpKey) || !mlpOut.exists()) {
                            emit(76, "Encoding MLP (~5 ms restart blocks, G$groupNo T${track.trackNumber})", track.fileName, force = true)
                            var chosenSr = track.sampleRateHz
                            var chosenBits = track.bitDepth
                            var chosenCh = track.channels
                            var chosenLossy = false
                            val srcAudioCh = if (chosenCh == 6) {
                                toolRunner.probeMediaFile(src).audioChannels.takeIf { it > 0 } ?: 2
                            } else {
                                2
                            }
                            var lastRes = toolRunner.runFfmpegWithProgress(
                                DvdCore.buildDvdaMlpArgs(src.absolutePath, mlpOut.absolutePath, chosenSr, chosenBits, chosenCh, 6, false, srcAudioCh),
                                track.durationMs.coerceAtLeast(1000L),
                                tvStd
                            ) { subPct, _ ->
                                val blended = 76 + (subPct / 20)
                                emit(blended, "Encoding MLP G$groupNo T${track.trackNumber}", track.fileName)
                            }
                            if (lastRes.cancelled) throw CancellationException("Cancelled")
                            if (lastRes.exitCode != 0 || !mlpOut.exists() || mlpOut.length() <= 0L) {
                                throw IllegalStateException(
                                    BuildDiagnostics.formatToolFailure(
                                        toolName = "FFmpeg",
                                        contextLabel = "MLP encoding for '${track.title}'",
                                        exitCode = lastRes.exitCode,
                                        stderr = lastRes.stderr,
                                        stdout = lastRes.stdout
                                    )
                                )
                            }

                            var actualBps = measureMlpBps(mlpOut, track.durationMs)
                            if (actualBps > 9_600_000L) {
                                if (!initialProject.dvdaMlpAutoFallback) {
                                    throw IllegalStateException(
                                        DiagnosticMessage(
                                            headline = "MLP bitrate exceeds 9.6 Mbps limit",
                                            cause = "'${track.title}' encoded to ${String.format(Locale.US, "%.2f", actualBps / 1_000_000.0)} Mbps, above the DVD-Audio 9.6 Mbps ceiling.",
                                            suggestion = "Enable MLP auto-fallback in Settings, or lower the track's sample rate, bit depth, or channel count."
                                        ).toFormattedText()
                                    )
                                }
                                data class MlpFallbackStep(val sr: Int, val bits: Int, val ch: Int, val lossy: Boolean, val desc: String)
                                val candidates = mutableListOf<MlpFallbackStep>()
                                candidates.add(MlpFallbackStep(chosenSr, chosenBits, chosenCh, true, "ultrasonic bandlimit preprocessing"))
                                if (chosenBits > 20) candidates.add(MlpFallbackStep(chosenSr, 20, chosenCh, true, "20-bit quantization fallback"))
                                if (chosenBits > 16) candidates.add(MlpFallbackStep(chosenSr, 16, chosenCh, true, "16-bit quantization fallback"))
                                val downSr = when (chosenSr) {
                                    192000 -> 96000
                                    176400 -> 88200
                                    96000 -> 48000
                                    88200 -> 44100
                                    else -> 48000
                                }
                                if (downSr != chosenSr) {
                                    candidates.add(MlpFallbackStep(downSr, chosenBits, chosenCh, false, "${downSr / 1000.0} kHz sample rate fallback"))
                                    candidates.add(MlpFallbackStep(downSr, 16, chosenCh, true, "${downSr / 1000.0} kHz / 16-bit fallback"))
                                }
                                if (chosenCh > 2) {
                                    candidates.add(MlpFallbackStep(downSr, chosenBits, 2, false, "stereo (2.0) downmix fallback"))
                                    candidates.add(MlpFallbackStep(downSr, 16, 2, true, "stereo (2.0) / 16-bit fallback"))
                                }
                                for (step in candidates) {
                                    currentCoroutineContext().ensureActive()
                                    emit(78, "MLP >9.6 Mbps — trying ${step.desc}", track.fileName, force = true)
                                    lastRes = toolRunner.runFfmpegWithProgress(
                                        DvdCore.buildDvdaMlpArgs(src.absolutePath, mlpOut.absolutePath, step.sr, step.bits, step.ch, 6, step.lossy, srcAudioCh),
                                        track.durationMs.coerceAtLeast(1000L),
                                        tvStd
                                    ) { _, _ -> }
                                    if (lastRes.cancelled) throw CancellationException("Cancelled")
                                    if (lastRes.exitCode == 0 && mlpOut.exists() && mlpOut.length() > 0L) {
                                        actualBps = measureMlpBps(mlpOut, track.durationMs)
                                        if (actualBps <= 9_600_000L) {
                                            chosenSr = step.sr
                                            chosenBits = step.bits
                                            chosenCh = step.ch
                                            chosenLossy = step.lossy
                                            appendWarning("${track.title}: Applied MLP ${step.desc} (${String.format(Locale.US, "%.2f", actualBps / 1_000_000.0)} Mbps <= 9.60 Mbps).")
                                            break
                                        }
                                    }
                                }
                                if (actualBps > 9_600_000L) {
                                    throw IllegalStateException(
                                        DiagnosticMessage(
                                            headline = "MLP bitrate exceeds 9.6 Mbps after fallbacks",
                                            cause = "'${track.title}' remained at ${String.format(Locale.US, "%.2f", actualBps / 1_000_000.0)} Mbps after trying all automatic fallback profiles.",
                                            suggestion = "Manually lower the track's sample rate (e.g., 48 kHz), bit depth (16-bit), or switch to stereo (2.0)."
                                        ).toFormattedText()
                                    )
                                }
                            }
                            appendLog(
                                "MLP G$groupNo·T${track.trackNumber}: ${chosenSr}Hz ${chosenBits}-bit ${chosenCh}ch " +
                                    "(restart=6 AUs/~5ms, lossyPre=$chosenLossy, ${String.format(Locale.US, "%.2f", actualBps / 1_000_000.0)} Mbps)"
                            )
                            markDone(mlpKey)
                        }
                        groupPaths.add(mlpOut.absolutePath)
                        if (initialProject.dvdaMlpStereoDownmix && track.channels > 2) {
                            downmixSources.add(Triple(track, src, mlpOut.name))
                        }
                    } else {
                        val effectiveBits = if (track.bitDepth == 20) {
                            appendWarning("${track.title}: LPCM uses 16-bit or 24-bit WAV; promoted 20-bit to 24-bit.")
                            24
                        } else {
                            track.bitDepth
                        }
                        val wavOut = File(groupDir, String.format(Locale.US, "g%d_t%02d.wav", groupNo, track.trackNumber))
                        val wavKey = "dvda_wav_${track.id}"
                        if (!completedSteps.contains(wavKey) || !wavOut.exists()) {
                            val convArgs = DvdCore.buildDvdaWavArgs(
                                src.absolutePath, wavOut.absolutePath,
                                track.sampleRateHz, effectiveBits, track.channels
                            )
                            emit(76, "Preparing LPCM WAV (Group $groupNo Track ${track.trackNumber})", track.fileName, force = true)
                            val convRes = toolRunner.runFfmpegWithProgress(convArgs, track.durationMs.coerceAtLeast(1000L), tvStd) { _, _ -> }
                            if (convRes.cancelled) throw CancellationException("Cancelled")
                            if (convRes.exitCode != 0 || !wavOut.exists()) {
                                throw IllegalStateException(
                                    BuildDiagnostics.formatToolFailure(
                                        toolName = "FFmpeg",
                                        contextLabel = "LPCM WAV conversion for '${track.title}'",
                                        exitCode = convRes.exitCode,
                                        stderr = convRes.stderr,
                                        stdout = convRes.stdout
                                    )
                                )
                            }
                            markDone(wavKey)
                        }
                        groupPaths.add(wavOut.absolutePath)
                    }
                }
                if (groupPaths.isNotEmpty()) {
                    dvdaArgs.add("-g")
                    dvdaArgs.addAll(groupPaths)
                }
            }

            if (downmixSources.isNotEmpty() && grouped.size < 9) {
                val downmixGroup = (1..9).firstOrNull { !grouped.containsKey(it) }
                if (downmixGroup != null) {
                    val dmDir = File(dvdaWork, "group_$downmixGroup").apply { mkdirs() }
                    val dmPaths = mutableListOf<String>()
                    downmixSources.sortedBy { it.first.trackNumber }.take(99).forEachIndexed { dmIdx, (track, src, _) ->
                        currentCoroutineContext().ensureActive()
                        val dmOut = File(dmDir, String.format(Locale.US, "g%d_t%02d_stereo.mlp", downmixGroup, dmIdx + 1))
                        val dmKey = "dvda_mlp_dm_${track.id}"
                        if (!completedSteps.contains(dmKey) || !dmOut.exists()) {
                            emit(80, "Packing Stereo 2.0 MLP companion (G$downmixGroup T${dmIdx + 1})", track.fileName, force = true)
                            val dmRes = toolRunner.runFfmpegWithProgress(
                                DvdCore.buildDvdaMlpArgs(src.absolutePath, dmOut.absolutePath, track.sampleRateHz, track.bitDepth, 2, 6, false, 2),
                                track.durationMs.coerceAtLeast(1000L),
                                tvStd
                            ) { _, _ -> }
                            if (dmRes.cancelled) throw CancellationException("Cancelled")
                            if (dmRes.exitCode != 0 || !dmOut.exists() || dmOut.length() <= 0L) {
                                val detail = BuildDiagnostics.extractRelevantOutput(dmRes.stderr, dmRes.stdout, maxChars = 180)
                                    .ifBlank { "exit ${dmRes.exitCode}" }
                                appendWarning("${track.title}: Stereo downmix MLP group skipped ($detail).")
                            } else {
                                markDone(dmKey)
                            }
                        }
                        if (dmOut.exists() && dmOut.length() > 0L) {
                            dmPaths.add(dmOut.absolutePath)
                        }
                    }
                    if (dmPaths.isNotEmpty()) {
                        dvdaArgs.add("-g")
                        dvdaArgs.addAll(dmPaths)
                        appendLog("Packed Group $downmixGroup stereo (2.0) MLP downmix companion (${dmPaths.size} track(s)).")
                    }
                }
            }

            val dvdaKey = "dvda_author_build"
            val audioTsDir = File(discOutDir, "AUDIO_TS")
            if (!completedSteps.contains(dvdaKey) || !File(audioTsDir, "AUDIO_TS.IFO").exists()) {
                if (audioTsDir.exists() && !File(audioTsDir, "AUDIO_TS.IFO").exists()) {
                    audioTsDir.deleteRecursively()
                }
                emit(82, "Authoring AUDIO_TS with dvda-author", "AUDIO_TS.IFO", logLine = "dvda-author ${dvdaArgs.joinToString(" ")}", force = true)
                val daRes = toolRunner.runBinary(inventory.dvdaAuthor!!, dvdaArgs, tvStd, dvdaWork) { line ->
                    appendLog(BuildDiagnostics.stripAnsi(line))
                }
                if (daRes.cancelled) throw CancellationException("Cancelled")
                if (daRes.exitCode != 0 || !audioTsDir.exists()) {
                    throw IllegalStateException(
                        BuildDiagnostics.formatToolFailure(
                            toolName = "dvda-author",
                            contextLabel = "AUDIO_TS authoring",
                            exitCode = daRes.exitCode,
                            stderr = daRes.stderr,
                            stdout = daRes.stdout
                        )
                    )
                }
                markDone(dvdaKey)
            }
        }

        // ISO Creation Stage via mkisofs
        var finalIsoPath = ""
        if (createIso) {
            val isoKey = "mkisofs_iso"
            if (!completedSteps.contains(isoKey) || !isoFile.exists() || isoFile.length() <= 0L) {
                DvdIsoSupport.normalizeDiscCasing(discOutDir)
                if (hasVideo && !hasAudio) {
                    DvdIsoSupport.ensureEmptyAudioTsForVideo(discOutDir)
                }
                val plan = when (
                    val built = DvdIsoSupport.buildMkisofsPlan(
                        discOutDir = discOutDir,
                        isoFile = isoFile,
                        rawVolumeLabel = initialProject.discLabel,
                        expectVideo = hasVideo,
                        expectAudio = hasAudio
                    )
                ) {
                    is IsoCommandPlan.Ready -> built
                    is IsoCommandPlan.Error -> throw IllegalStateException(
                        DiagnosticMessage(
                            headline = "Cannot build ISO image",
                            cause = built.message,
                            suggestion = "Ensure dvdauthor or dvda-author finished creating VIDEO_TS/AUDIO_TS IFO files, then tap Retry."
                        ).toFormattedText()
                    )
                }

                val pctRegex = Regex("""(\d{1,3}(?:\.\d+)?)\s*%""")
                fun runMkisofsAttempt(args: List<String>, cwd: File): com.example.nativebridge.ProcessExecResult {
                    if (isoFile.exists() && isoFile.length() == 0L) isoFile.delete()
                    emit(
                        86,
                        "Creating UDF/ISO image with mkisofs",
                        isoFile.name,
                        finalFolderPath,
                        isoFile.absolutePath,
                        "mkisofs ${args.joinToString(" ")}",
                        force = true
                    )
                    return toolRunner.runBinary(inventory.mkisofs!!, args, tvStd, cwd) { line ->
                        val m = pctRegex.find(line)
                        if (m != null) {
                            val fPct = m.groupValues[1].toFloatOrNull() ?: 0f
                            val scaled = (86 + (fPct * 0.11f).toInt()).coerceIn(86, 97)
                            emit(scaled, "mkisofs: ${m.groupValues[1]}% done", isoFile.name, finalFolderPath, isoFile.absolutePath)
                        } else {
                            appendLog(line)
                        }
                    }
                }

                var mkRes = runMkisofsAttempt(plan.args, workDir)
                if (mkRes.cancelled) throw CancellationException("Cancelled")

                val firstErr = (mkRes.stderr + "\n" + mkRes.stdout).trim()
                val isVideoTsLookupFail = plan.modeFlag == "-dvd-video" &&
                    firstErr.contains("Could not find correct 'VIDEO_TS' directory", ignoreCase = true)
                if ((mkRes.exitCode != 0 || !isoFile.exists() || isoFile.length() <= 0L) && isVideoTsLookupFail) {
                    val relArgs = DvdIsoSupport.buildRelativeMkisofsArgs(plan, isoFile)
                    emit(
                        86,
                        "Retrying mkisofs with relative disc root",
                        isoFile.name,
                        finalFolderPath,
                        isoFile.absolutePath,
                        "Retrying mkisofs from ${discOutDir.absolutePath} with '.'",
                        force = true
                    )
                    mkRes = runMkisofsAttempt(relArgs, discOutDir)
                    if (mkRes.cancelled) throw CancellationException("Cancelled")
                }

                if (mkRes.exitCode != 0 || !isoFile.exists() || isoFile.length() <= 0L) {
                    if (isoFile.exists() && isoFile.length() == 0L) isoFile.delete()
                    val layoutInfo = DvdIsoSupport.describeDiscLayout(discOutDir)
                    throw IllegalStateException(
                        BuildDiagnostics.formatToolFailure(
                            toolName = "mkisofs",
                            contextLabel = "ISO image creation (${isoFile.name})",
                            exitCode = mkRes.exitCode,
                            stderr = mkRes.stderr,
                            stdout = mkRes.stdout,
                            extraNote = layoutInfo
                        )
                    )
                }
                markDone(isoKey)
            }
            finalIsoPath = isoFile.absolutePath
        } else {
            appendLog("Output mode is '${cfg.outputMode.label}'; skipping mkisofs ISO creation.")
        }

        // Verification stage
        val verifyNotes = mutableListOf<String>()
        if (initialProject.verifyAfterBuild) {
            emit(98, "Verifying disc structure & ISO-9660/UDF headers", if (createIso) isoFile.name else discOutDir.name, finalFolderPath, finalIsoPath, force = true)
            val layout = DvdIsoSupport.inspectDiscLayout(discOutDir)
            if (hasVideo) {
                val ifo = File(discOutDir, "VIDEO_TS/VIDEO_TS.IFO")
                verifyNotes.add(
                    if (layout.videoTsComplete) {
                        "VIDEO_TS structure verified (VIDEO_TS.IFO ${ifo.length()} B)"
                    } else {
                        "Warning: VIDEO_TS incomplete (${layout.issues.joinToString("; ")})"
                    }
                )
            }
            if (hasAudio) {
                val ifo = File(discOutDir, "AUDIO_TS/AUDIO_TS.IFO")
                verifyNotes.add(if (layout.audioTsComplete) "AUDIO_TS/AUDIO_TS.IFO verified (${ifo.length()} B)" else "Warning: AUDIO_TS.IFO missing")
            }
            if (createIso && finalIsoPath.isNotEmpty() && isoFile.exists()) {
                val isoRes = ToolRunner.verifyIsoImage(isoFile)
                verifyNotes.addAll(isoRes.details)
                if (!isoRes.valid) {
                    appendWarning("ISO verification reported structural issues; inspect log.")
                }
            }
        }

        // Measure actual sizes BEFORE deleting temp staging (disc_stage for ISO_IMAGE)
        val folderSize = if (keepFolder) repository.getFolderSizeBytes(discOutDir) else 0L
        val isoSize = if (createIso && finalIsoPath.isNotEmpty() && isoFile.exists()) isoFile.length() else 0L
        val totalOutputBytes = when {
            createIso && !keepFolder -> isoSize
            !createIso && keepFolder -> folderSize
            else -> isoSize.takeIf { it > 0L } ?: folderSize
        }
        val sizeSummary = buildString {
            append("Estimated size: ${Formatters.formatBytes(capEst.estimatedBytes)} | Actual output: ")
            when {
                keepFolder && createIso -> append("Folder ${Formatters.formatBytes(folderSize)}, ISO ${Formatters.formatBytes(isoSize)}")
                createIso -> append("ISO ${Formatters.formatBytes(isoSize)} (temp stage removed)")
                else -> append("Folder ${Formatters.formatBytes(folderSize)} (no ISO created)")
            }
        }
        verifyNotes.add(sizeSummary)

        // Optional automatic export to user-selected SAF content:// output folder
        var safDestinationSummary = ""
        val safUriStr = initialProject.outputFolderUri
        if (safUriStr.startsWith("content://")) {
            emit(99, "Saving output to SAF folder", if (createIso) isoFile.name else discOutDir.name, finalFolderPath, finalIsoPath, force = true)
            val treeUri = Uri.parse(safUriStr)
            if (!storage.hasTreeUriWritePermission(safUriStr)) {
                appendWarning("SAF output folder permission missing or revoked; local build saved in ${repository.outputDir.absolutePath}.")
            } else {
                val savedParts = mutableListOf<String>()
                if (keepFolder) {
                    val (copiedCount, subUri) = storage.exportFolderToSubfolderInTreeUri(discOutDir, treeUri, discOutDir.name)
                    if (copiedCount > 0 && subUri != null) {
                        savedParts.add(subUri)
                        verifyNotes.add("SAF folder exported ($copiedCount files): $subUri")
                    } else {
                        appendWarning("Failed to copy disc folder to SAF output location; local copy kept at ${discOutDir.absolutePath}.")
                    }
                }
                if (createIso && finalIsoPath.isNotEmpty() && isoFile.exists()) {
                    val isoUri = storage.exportFileToTreeUri(isoFile, treeUri, isoFile.name, "application/octet-stream")
                    if (isoUri != null) {
                        savedParts.add(isoUri.toString())
                        verifyNotes.add("SAF ISO exported: $isoUri")
                    } else {
                        appendWarning("Failed to copy ISO image to SAF output location; local copy kept at $finalIsoPath.")
                    }
                }
                safDestinationSummary = savedParts.firstOrNull().orEmpty()
            }
        }

        // Clean up temporary intermediate staging (including disc_stage when ISO_IMAGE is selected)
        runCatching { workDir.deleteRecursively() }
        onCheckpointSave(
            checkpoint.copy(
                workDirPath = "",
                completedSteps = emptyList(),
                folderOutputPath = finalFolderPath,
                isoOutputPath = finalIsoPath,
                lastUpdatedMs = System.currentTimeMillis()
            )
        )
        val (finalWarnings, finalLogs) = synchronized(lock) {
            warnings.toList() to logs.toList()
        }
        repository.appendBuildHistory(
            BuildHistoryItem(
                projectName = initialProject.name,
                outputType = cfg.outputMode.label,
                outputPath = safDestinationSummary.ifBlank { if (createIso && finalIsoPath.isNotEmpty()) finalIsoPath else finalFolderPath },
                sizeBytes = totalOutputBytes,
                success = true,
                note = verifyNotes.firstOrNull() ?: "Authoring completed cleanly",
                logExcerpt = (verifyNotes + finalLogs.takeLast(40)).joinToString("\n")
            )
        )

        val verifyWarnings = verifyNotes.filter { it.startsWith("Warning:", ignoreCase = true) }
        val combinedWarnings = (finalWarnings + verifyWarnings).distinct()
        return BuildQueueState(
            status = JobStatus.COMPLETED,
            taskName = "${initialProject.mode.label}: ${initialProject.name}",
            stageLabel = verifyNotes.firstOrNull() ?: "Build complete",
            currentFile = if (createIso && finalIsoPath.isNotEmpty()) isoFile.name else discOutDir.name,
            progressPercent = 100,
            elapsedMs = System.currentTimeMillis() - startMs,
            etaMs = 0L,
            warnings = combinedWarnings,
            errors = emptyList(),
            logLines = finalLogs + verifyNotes,
            folderOutputPath = finalFolderPath,
            isoOutputPath = finalIsoPath,
            canResume = false
        )
    }

    private suspend fun runDvdAuthorWithPtsRepair(
        dvdauthorBin: File,
        xmlFile: File,
        discOutDir: File,
        videoTsDir: File,
        stageDir: File,
        workDir: File,
        tvStd: TvStandard,
        tvStdCode: Int,
        aspectCode: Int,
        audioCodecCode: Int,
        useMenu: Boolean,
        menuMpgWithButtons: File,
        menuButtonsForXml: List<XmlMenuButtonInput>,
        finalVobPaths: List<XmlTitleInput>,
        emitProgress: (pct: Int, stage: String, file: String, logLine: String?, force: Boolean) -> Unit,
        appendLog: (String) -> Unit,
        appendWarning: (String) -> Unit
    ) {
        emitProgress(68, "Authoring VIDEO_TS IFO/VOB with dvdauthor", "dvdauthor.xml", "dvdauthor -x ${xmlFile.name}", true)
        var warnLineCount = 0
        val daOnLine: (String) -> Unit = { line ->
            when {
                line.contains("ERR") -> emitProgress(74, "dvdauthor: ${line.take(64)}", "VIDEO_TS", line, true)
                line.contains("WARN") -> {
                    warnLineCount++
                    if (warnLineCount <= 6) {
                        emitProgress(74, "dvdauthor: ${line.take(64)}", "VIDEO_TS", line, false)
                    }
                }
                line.contains("STAT:") || line.contains("INFO:") -> {
                    emitProgress(74, "dvdauthor: ${line.take(64)}", "VIDEO_TS", line, false)
                }
            }
        }
        var daRes = toolRunner.runBinary(dvdauthorBin, listOf("-x", xmlFile.absolutePath), tvStd, workDir, onLine = daOnLine)
        if (warnLineCount > 6) {
            appendLog("dvdauthor: suppressed ${warnLineCount - 6} additional WARN line(s).")
        }
        if (daRes.cancelled) throw CancellationException("Cancelled")
        DvdIsoSupport.normalizeDiscCasing(discOutDir)
        var postVideoStatus = DvdIsoSupport.inspectDiscLayout(discOutDir)

        // Self-healing retry when dvdauthor rejects backwards/overlapping PTS (e.g., FFmpeg pcm_dvd muxer bug or raw remuxed VOB)
        val daCombinedLow = "${daRes.stderr}\n${daRes.stdout}".lowercase(Locale.US)
        val isPtsBackwardsFailure = (daRes.exitCode != 0 || !postVideoStatus.videoTsComplete) &&
            !daCombinedLow.contains("that form of jumping") &&
            !daCombinedLow.contains("cannot jump to title") &&
            (daCombinedLow.contains("moves backwards") || daCombinedLow.contains("please remultiplex"))
        if (isPtsBackwardsFailure) {
            val isLpcmIssue = daCombinedLow.contains("channel 16") ||
                daCombinedLow.contains("audio[16]") ||
                finalVobPaths.any { it.audioCodecCodes.any { c -> c == 2 } }
            appendWarning(
                if (isLpcmIssue) {
                    "dvdauthor reported overlapping LPCM (pcm_dvd) timestamps; automatically repairing audio to DVD-compliant AC-3 (48 kHz) and retrying."
                } else {
                    "dvdauthor reported backwards stream timestamps; automatically remultiplexing with repaired 48 kHz AC-3 audio and retrying."
                }
            )
            emitProgress(71, "Repairing stream PTS & retrying dvdauthor", "VIDEO_TS", "Auto-repair: re-muxing title stream(s) to fix backwards audio PTS.", true)
            val repairedTitles = ArrayList<XmlTitleInput>(finalVobPaths.size)
            var repairOk = true
            for ((tIdx, tXml) in finalVobPaths.withIndex()) {
                currentCoroutineContext().ensureActive()
                val srcMpg = File(tXml.vobPath)
                val needRepair = !isLpcmIssue || tXml.audioCodecCodes.isEmpty() || tXml.audioCodecCodes.any { it == 2 }
                if (!needRepair || !srcMpg.exists()) {
                    repairedTitles.add(tXml)
                    continue
                }
                val repairedMpg = File(stageDir, String.format(Locale.US, "title_%02d_repaired.mpg", tIdx + 1))
                val repairArgs = listOf(
                    "-y",
                    "-fflags", "+genpts",
                    "-i", srcMpg.absolutePath,
                    "-map", "0:v:0",
                    "-map", "0:a",
                    "-map", "0:s?",
                    "-c:v", "copy",
                    "-c:s", "copy",
                    "-c:a", "ac3",
                    "-b:a", "224k",
                    "-ar", "48000",
                    "-af", "aresample=48000:async=1:first_pts=0",
                    "-avoid_negative_ts", "make_zero",
                    "-f", "dvd",
                    repairedMpg.absolutePath
                )
                appendLog("ffmpeg [pts-repair] ${repairArgs.joinToString(" ")}")
                val repRes = toolRunner.runFfmpegWithProgress(repairArgs, 0L, tvStd) { _, _ -> }
                if (repRes.cancelled) throw CancellationException("Cancelled")
                if (repRes.exitCode == 0 && repairedMpg.exists() && repairedMpg.length() > 0L) {
                    repairedTitles.add(
                        tXml.copy(
                            vobPath = repairedMpg.absolutePath,
                            audioCodecCodes = if (tXml.audioCodecCodes.isEmpty()) listOf(0) else tXml.audioCodecCodes.map { 0 }
                        )
                    )
                } else {
                    appendLog("Auto-repair failed for title ${tIdx + 1}: ${BuildDiagnostics.extractRelevantOutput(repRes.stderr, repRes.stdout, 200)}")
                    repairOk = false
                    break
                }
            }
            if (repairOk) {
                if (videoTsDir.exists()) videoTsDir.deleteRecursively()
                val repairedXml = DvdCore.generateDvdAuthorXml(
                    destDir = discOutDir.absolutePath,
                    tvStdCode = tvStdCode,
                    aspectCode = aspectCode,
                    audioCodecCode = if (isLpcmIssue) 0 else audioCodecCode,
                    menuMpgPath = if (useMenu) menuMpgWithButtons.absolutePath else "",
                    titles = repairedTitles,
                    buttons = menuButtonsForXml
                )
                xmlFile.writeText(repairedXml, Charsets.UTF_8)
                warnLineCount = 0
                emitProgress(73, "Retrying dvdauthor with repaired timestamps", "dvdauthor.xml", "dvdauthor [retry] -x ${xmlFile.name}", true)
                daRes = toolRunner.runBinary(dvdauthorBin, listOf("-x", xmlFile.absolutePath), tvStd, workDir, onLine = daOnLine)
                if (warnLineCount > 6) {
                    appendLog("dvdauthor [retry]: suppressed ${warnLineCount - 6} additional WARN line(s).")
                }
                if (daRes.cancelled) throw CancellationException("Cancelled")
                DvdIsoSupport.normalizeDiscCasing(discOutDir)
                postVideoStatus = DvdIsoSupport.inspectDiscLayout(discOutDir)
            }
        }

        if (daRes.exitCode != 0 || !postVideoStatus.videoTsComplete) {
            val issueNote = buildString {
                if (postVideoStatus.issues.isNotEmpty()) {
                    append("Missing: ${postVideoStatus.issues.joinToString("; ")}. ")
                }
                append(DvdIsoSupport.describeDiscLayout(discOutDir))
            }
            throw IllegalStateException(
                BuildDiagnostics.formatToolFailure(
                    toolName = "dvdauthor",
                    contextLabel = "VIDEO_TS authoring",
                    exitCode = daRes.exitCode,
                    stderr = daRes.stderr,
                    stdout = daRes.stdout,
                    extraNote = issueNote
                )
            )
        }
    }
}
