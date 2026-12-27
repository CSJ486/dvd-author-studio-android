package com.example.service

import android.content.Context
import android.net.Uri
import com.example.data.MenuAndSubtitleRenderer
import com.example.data.ProjectRepository
import com.example.data.StorageHelper
import com.example.domain.*
import com.example.nativebridge.DvdCore
import com.example.nativebridge.ToolRunner
import com.example.nativebridge.XmlMenuButtonInput
import com.example.nativebridge.XmlTitleInput
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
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
    ): BuildQueueState {
        toolRunner.resetCancel()
        val startMs = System.currentTimeMillis()
        val logs = mutableListOf<String>()
        val warnings = mutableListOf<String>()

        fun emit(
            pct: Int,
            stage: String,
            file: String,
            folderOut: String = "",
            isoOut: String = "",
            logLine: String? = null
        ) {
            if (!logLine.isNullOrBlank()) {
                logs.add(logLine)
                if (logs.size > 400) logs.removeAt(0)
            }
            val elapsed = System.currentTimeMillis() - startMs
            val eta = if (pct in 5..99) ((elapsed.toDouble() * (100 - pct)) / pct.toDouble()).toLong() else 0L
            onProgress(
                BuildQueueState(
                    status = JobStatus.RUNNING,
                    taskName = "${initialProject.mode.label}: ${initialProject.name}",
                    stageLabel = stage,
                    currentFile = file,
                    progressPercent = pct.coerceIn(0, 99),
                    elapsedMs = elapsed,
                    etaMs = eta,
                    warnings = warnings.toList(),
                    logLines = logs.toList(),
                    folderOutputPath = folderOut,
                    isoOutputPath = isoOut
                )
            )
            AuthoringService.updateProgress(context, "DVD Author: ${initialProject.name}", "$stage ($pct%)", pct)
        }

        val inventory = toolRunner.inventory()
        emit(2, "Checking environment & binaries", inventory.summaryLine(), logLine = "Tools: ${inventory.summaryLine()}")

        val safeName = initialProject.name.replace(Regex("[^a-zA-Z0-9._-]"), "_").ifEmpty { "DVD_Project" }
        val discOutDir = File(repository.outputDir, "${safeName}_DISC").apply { mkdirs() }
        val isoFile = File(repository.outputDir, "$safeName.iso")

        val reuseWorkDir = resumeFromCheckpoint &&
            initialProject.checkpoint.workDirPath.isNotBlank() &&
            File(initialProject.checkpoint.workDirPath).exists()
        val workDir = if (reuseWorkDir) {
            File(initialProject.checkpoint.workDirPath)
        } else {
            File(repository.tempDir, "job_${safeName}_${System.currentTimeMillis()}").apply { mkdirs() }
        }
        val completedSteps = if (reuseWorkDir) {
            initialProject.checkpoint.completedSteps.toMutableSet()
        } else {
            mutableSetOf()
        }

        var checkpoint = BuildCheckpoint(
            workDirPath = workDir.absolutePath,
            completedSteps = completedSteps.toList(),
            folderOutputPath = discOutDir.absolutePath,
            isoOutputPath = if (initialProject.outputMode != BuildOutputMode.DISC_FOLDER) isoFile.absolutePath else "",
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

        val spaceCheck = storage.checkFreeSpaceForBuild(repository.outputDir, initialProject.targetCapacityBytes())
        if (!spaceCheck.hasMin) {
            throw IllegalStateException(spaceCheck.message)
        }
        if (!spaceCheck.hasRec) {
            warnings.add(spaceCheck.message)
        }

        if (!inventory.allToolsReady()) {
            throw IllegalStateException(
                "Missing native authoring binaries in ${inventory.nativeLibDir} (${inventory.summaryLine()}). " +
                    "Build them via native/build.sh or GitHub Actions."
            )
        }

        val hasVideo = (initialProject.mode != ProjectMode.DVD_AUDIO) ||
            (initialProject.hybridVideoTs && initialProject.videoTitles.isNotEmpty())
        val hasAudio = (initialProject.mode != ProjectMode.DVD_VIDEO) ||
            (initialProject.hybridVideoTs && initialProject.audioTracks.isNotEmpty())
        val tvStd = initialProject.videoDefaults.standard
        val tvStdCode = tvStd.code
        val aspectCode = initialProject.videoDefaults.aspectCode()

        // DVD-Video Stage
        if (hasVideo) {
            if (initialProject.videoTitles.isEmpty()) {
                throw IllegalStateException("DVD-Video requires at least 1 title.")
            }

            val totalVideoSec = initialProject.videoTitles.sumOf { (it.durationMs / 1000.0).coerceAtLeast(1.0) }
            val capEst = DvdCore.calculateCapacity(
                initialProject.capacityPreset.coreCode,
                initialProject.customCapacityBytes,
                totalVideoSec,
                initialProject.videoDefaults.audioBitrateKbps,
                if (initialProject.subtitles.isNotEmpty()) 32 else 0,
                0L,
                if (initialProject.videoDefaults.autoFitBitrate) 0 else initialProject.videoDefaults.videoBitrateKbps
            )
            if (storage.isFat32Risk(capEst.estimatedBytes)) {
                warnings.add("Estimated output (${Formatters.formatBytes(capEst.estimatedBytes)}) exceeds 4 GiB FAT32 single-file limit.")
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

                val srcFile = storage.resolveOrCopyToWorkFile(
                    title.sourceUri,
                    File(workDir, "sources"),
                    title.fileName.ifBlank { "title_$titleNum.mp4" }
                )

                val thumbFile = File(stageDir, String.format(Locale.US, "thumb_%02d.png", titleNum))
                if (!thumbFile.exists()) {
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

                if (!completedSteps.contains(stepKey) || !mpgOut.exists()) {
                    val basePct = 8 + (idx * 45) / initialProject.videoTitles.size.coerceAtLeast(1)
                    val titleBitrate = if (title.settings.autoFitBitrate) capEst.recommendedVideoKbps else title.settings.videoBitrateKbps
                    val args = DvdCore.buildVideoTranscodeArgs(
                        inputPath = srcFile.absolutePath,
                        outputPath = mpgOut.absolutePath,
                        tvStdCode = tvStdCode,
                        aspectCode = title.settings.aspectCode(),
                        videoKbps = titleBitrate,
                        audioCodecCode = title.settings.audioCodecCode(),
                        audioKbps = title.settings.audioBitrateKbps,
                        audioChannels = title.settings.audioChannelsInt(),
                        pulldown23976 = title.settings.pulldown23976,
                        palSpeedup4Pct = title.settings.palSpeedup4Pct,
                        remuxCopy = title.remuxEnabled && title.remuxCompatible,
                        chaptersCsv = forceKeysCsv
                    )
                    emit(basePct, "Encoding Title $titleNum/${initialProject.videoTitles.size}", title.fileName, logLine = "ffmpeg ${args.joinToString(" ")}")
                    val res = toolRunner.runFfmpegWithProgress(args, title.durationMs.coerceAtLeast(1000L), tvStd) { subPct, status ->
                        val blended = (basePct + (subPct * 40 / initialProject.videoTitles.size.coerceAtLeast(1)) / 100).coerceAtMost(54)
                        emit(blended, "Title $titleNum: $status", title.fileName)
                    }
                    if (res.cancelled) throw CancellationException("Cancelled")
                    if (res.exitCode != 0 || !mpgOut.exists()) {
                        throw IllegalStateException("FFmpeg failed on title ${title.titleName} (exit ${res.exitCode}): ${res.stderr.takeLast(400)}")
                    }
                    markDone(stepKey)
                }

                // Subtitles muxing via spumux if attached
                val titleSubs = initialProject.subtitles.filter { it.titleId == title.id && it.cues.isNotEmpty() }
                var activeMpg = mpgOut
                if (titleSubs.isNotEmpty()) {
                    val subKey = "sub_title_${title.id}"
                    if (!completedSteps.contains(subKey) || !subOut.exists()) {
                        val subTrack = titleSubs.first()
                        val subDir = File(stageDir, "subs_$titleNum")
                        val frames = MenuAndSubtitleRenderer.renderSubtitlePngs(subTrack.cues, tvStd, subTrack.style, subDir)
                        val spuXmlFile = File(subDir, "spumux.xml")
                        spuXmlFile.writeText(DvdCore.generateSubtitleSpumuxXml(tvStdCode, frames), Charsets.UTF_8)
                        emit(56, "Muxing subtitles into Title $titleNum", subTrack.fileName, logLine = "spumux subtitles for title $titleNum")
                        val spuRes = toolRunner.runSpumuxPipe(spuXmlFile, mpgOut, subOut, tvStd) { line ->
                            if (line.contains("INFO:") || line.contains("STAT:")) logs.add(line)
                        }
                        if (spuRes.cancelled) throw CancellationException("Cancelled")
                        if (spuRes.exitCode != 0 || !subOut.exists()) {
                            throw IllegalStateException("spumux failed on subtitles (exit ${spuRes.exitCode}): ${spuRes.stderr.takeLast(300)}")
                        }
                        markDone(subKey)
                    }
                    activeMpg = subOut
                }

                finalVobPaths.add(
                    XmlTitleInput(
                        vobPath = activeMpg.absolutePath,
                        chaptersCsv = chaptersCsv,
                        audioLangs = title.audioStreams.map { it.language }.ifEmpty { listOf("en") },
                        subLangs = titleSubs.map { it.language }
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
                    emit(60, "Rendering DVD menu PNGs & <=4-color SPU overlays", "menu_bg.png")
                    val assets = MenuAndSubtitleRenderer.renderMenuAssets(
                        context = context,
                        config = initialProject.menuConfig,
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
                    menuFfmpegArgs.addAll(
                        listOf(
                            "-target", if (tvStd == TvStandard.PAL) "pal-dvd" else "ntsc-dvd",
                            "-c:v", "mpeg2video", "-b:v", "4500k",
                            "-aspect", if (aspectCode == 1) "4:3" else "16:9",
                            "-pix_fmt", "yuv420p",
                            "-c:a", "ac3", "-b:a", "224k", "-ar", "48000", "-ac", "2",
                            "-f", "dvd", menuRawMpg.absolutePath
                        )
                    )
                    val encRes = toolRunner.runBinary(inventory.ffmpeg!!, menuFfmpegArgs, tvStd) { logs.add(it) }
                    if (encRes.cancelled) throw CancellationException("Cancelled")
                    if (encRes.exitCode != 0 || !menuRawMpg.exists()) {
                        throw IllegalStateException("FFmpeg menu encoding failed: ${encRes.stderr.takeLast(300)}")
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
                    emit(64, "Multiplexing menu button SPU", "menu_spu.mpg")
                    val spuRes = toolRunner.runSpumuxPipe(menuXmlFile, menuRawMpg, menuMpgWithButtons, tvStd) { logs.add(it) }
                    if (spuRes.cancelled) throw CancellationException("Cancelled")
                    if (spuRes.exitCode != 0 || !menuMpgWithButtons.exists()) {
                        throw IllegalStateException("spumux menu failed: ${spuRes.stderr.takeLast(300)}")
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
                emit(60, "DVD Menu disabled — authoring direct-play disc", "VIDEO_TS", logLine = "Menu disabled; using direct-play (<fpc>jump title 1;</fpc>).")
            }

            // Run dvdauthor
            val dvdAuthorKey = "dvdauthor_build"
            val videoTsDir = File(discOutDir, "VIDEO_TS")
            if (!completedSteps.contains(dvdAuthorKey) || !File(videoTsDir, "VIDEO_TS.IFO").exists()) {
                val xmlFile = File(workDir, "dvdauthor.xml")
                val useMenu = initialProject.menuConfig.enabled && menuMpgWithButtons.exists() && activeMenuButtons.isNotEmpty()
                val menuButtonsForXml = if (useMenu) activeMenuButtons else emptyList()

                val xmlText = DvdCore.generateDvdAuthorXml(
                    destDir = discOutDir.absolutePath,
                    tvStdCode = tvStdCode,
                    aspectCode = aspectCode,
                    audioCodecCode = initialProject.videoDefaults.audioCodecCode(),
                    menuMpgPath = if (useMenu) menuMpgWithButtons.absolutePath else "",
                    titles = finalVobPaths,
                    buttons = menuButtonsForXml
                )
                xmlFile.writeText(xmlText, Charsets.UTF_8)

                emit(68, "Authoring VIDEO_TS IFO/VOB with dvdauthor", "dvdauthor.xml", logLine = "dvdauthor -x ${xmlFile.name}")
                val daRes = toolRunner.runBinary(inventory.dvdauthor!!, listOf("-x", xmlFile.absolutePath), tvStd, workDir) { line ->
                    if (line.contains("STAT:") || line.contains("INFO:") || line.contains("WARN") || line.contains("ERR")) {
                        emit(74, "dvdauthor: ${line.take(64)}", "VIDEO_TS", logLine = line)
                    }
                }
                if (daRes.cancelled) throw CancellationException("Cancelled")
                if (daRes.exitCode != 0 || !File(videoTsDir, "VIDEO_TS.IFO").exists()) {
                    throw IllegalStateException("dvdauthor failed (exit ${daRes.exitCode}): ${daRes.stderr.takeLast(400)}")
                }
                markDone(dvdAuthorKey)
            }
        }

        // DVD-Audio Stage
        if (hasAudio && initialProject.audioTracks.isNotEmpty()) {
            val grouped = initialProject.audioTracks.groupBy { it.groupNumber.coerceIn(1, 9) }.toSortedMap()
            val maxTracks = grouped.values.maxOfOrNull { it.size } ?: 0
            for (track in initialProject.audioTracks) {
                val audioCheck = DvdCore.checkAudioCompliance(
                    grouped.size, maxTracks, track.sampleRateHz, track.bitDepth, track.channels
                )
                if (audioCheck.hardBlocked || !audioCheck.valid) {
                    throw IllegalStateException("${track.title}: ${audioCheck.errors.joinToString("\n")}")
                }
            }

            val dvdaWork = File(workDir, "dvda_stage").apply { mkdirs() }
            // Provide a blank dvda-author.conf in cwd as fallback alongside -W (--disable-lexer)
            val fallbackConf = File(dvdaWork, "dvda-author.conf")
            if (!fallbackConf.exists()) {
                fallbackConf.writeText("", Charsets.UTF_8)
            }
            // Use uppercase -W (--disable-lexer) so dvda-author skips reading build-host dvda-author.conf
            val dvdaArgs = mutableListOf("-W", "-o", discOutDir.absolutePath)
            if (hasVideo && File(discOutDir, "VIDEO_TS").exists()) {
                dvdaArgs.add("-n")
            }
            var trackIndexGlobal = 0
            grouped.forEach { (groupNo, tracks) ->
                val groupDir = File(dvdaWork, "group_$groupNo").apply { mkdirs() }
                val wavPaths = mutableListOf<String>()
                tracks.sortedBy { it.trackNumber }.forEach { track ->
                    currentCoroutineContext().ensureActive()
                    trackIndexGlobal++
                    val wavOut = File(groupDir, String.format(Locale.US, "g%d_t%02d.wav", groupNo, track.trackNumber))
                    val wavKey = "dvda_wav_${track.id}"
                    if (!completedSteps.contains(wavKey) || !wavOut.exists()) {
                        val src = storage.resolveOrCopyToWorkFile(
                            track.sourceUri,
                            File(workDir, "audio_sources"),
                            track.fileName.ifBlank { "track_$trackIndexGlobal.wav" }
                        )
                        val convArgs = DvdCore.buildDvdaWavArgs(
                            src.absolutePath, wavOut.absolutePath,
                            track.sampleRateHz, track.bitDepth, track.channels
                        )
                        emit(76, "Preparing LPCM WAV (Group $groupNo Track ${track.trackNumber})", track.fileName)
                        val convRes = toolRunner.runFfmpegWithProgress(convArgs, track.durationMs.coerceAtLeast(1000L), tvStd) { _, _ -> }
                        if (convRes.cancelled) throw CancellationException("Cancelled")
                        if (convRes.exitCode != 0 || !wavOut.exists()) {
                            throw IllegalStateException("FFmpeg WAV conversion failed for ${track.title}: ${convRes.stderr.takeLast(300)}")
                        }
                        markDone(wavKey)
                    }
                    wavPaths.add(wavOut.absolutePath)
                }
                if (wavPaths.isNotEmpty()) {
                    dvdaArgs.add("-g")
                    dvdaArgs.addAll(wavPaths)
                }
            }

            val dvdaKey = "dvda_author_build"
            val audioTsDir = File(discOutDir, "AUDIO_TS")
            if (!completedSteps.contains(dvdaKey) || !File(audioTsDir, "AUDIO_TS.IFO").exists()) {
                if (audioTsDir.exists() && !File(audioTsDir, "AUDIO_TS.IFO").exists()) {
                    audioTsDir.deleteRecursively()
                }
                emit(82, "Authoring AUDIO_TS with dvda-author", "AUDIO_TS.IFO", logLine = "dvda-author ${dvdaArgs.joinToString(" ")}")
                val daRes = toolRunner.runBinary(inventory.dvdaAuthor!!, dvdaArgs, tvStd, dvdaWork) { line ->
                    logs.add(line.replace(Regex("\u001B\\[[;\\d]*m"), ""))
                }
                if (daRes.cancelled) throw CancellationException("Cancelled")
                if (daRes.exitCode != 0 || !audioTsDir.exists()) {
                    val combinedErr = (daRes.stderr + "\n" + daRes.stdout)
                        .replace(Regex("\u001B\\[[;\\d]*m"), "")
                        .trim()
                        .takeLast(400)
                    throw IllegalStateException("dvda-author failed (exit ${daRes.exitCode}): $combinedErr")
                }
                markDone(dvdaKey)
            }
        }

        // ISO Creation Stage via mkisofs
        var finalIsoPath = ""
        if (initialProject.outputMode != BuildOutputMode.DISC_FOLDER) {
            val isoKey = "mkisofs_iso"
            if (!completedSteps.contains(isoKey) || !isoFile.exists()) {
                val volLabel = initialProject.discLabel.uppercase(Locale.US)
                    .replace(Regex("[^A-Z0-9_]"), "_")
                    .take(32)
                    .ifEmpty { "DVD_AUTHOR" }
                val mkArgs = mutableListOf("-V", volLabel, "-o", isoFile.absolutePath)
                when {
                    hasVideo && hasAudio && File(discOutDir, "VIDEO_TS").exists() && File(discOutDir, "AUDIO_TS").exists() ->
                        mkArgs.add("-dvd-hybrid")
                    hasAudio && File(discOutDir, "AUDIO_TS").exists() ->
                        mkArgs.add("-dvd-audio")
                    else ->
                        mkArgs.add("-dvd-video")
                }
                mkArgs.add(discOutDir.absolutePath)

                val pctRegex = Regex("""(\d{1,3}(?:\.\d+)?)\s*%""")
                emit(86, "Creating UDF/ISO image with mkisofs", isoFile.name, discOutDir.absolutePath, isoFile.absolutePath, "mkisofs ${mkArgs.joinToString(" ")}")
                val mkRes = toolRunner.runBinary(inventory.mkisofs!!, mkArgs, tvStd, workDir) { line ->
                    val m = pctRegex.find(line)
                    if (m != null) {
                        val fPct = m.groupValues[1].toFloatOrNull() ?: 0f
                        val scaled = (86 + (fPct * 0.11f).toInt()).coerceIn(86, 97)
                        emit(scaled, "mkisofs: ${m.groupValues[1]}% done", isoFile.name, discOutDir.absolutePath, isoFile.absolutePath)
                    } else {
                        logs.add(line)
                    }
                }
                if (mkRes.cancelled) throw CancellationException("Cancelled")
                if (mkRes.exitCode != 0 || !isoFile.exists()) {
                    throw IllegalStateException("mkisofs failed (exit ${mkRes.exitCode}): ${mkRes.stderr.takeLast(400)}")
                }
                markDone(isoKey)
            }
            finalIsoPath = isoFile.absolutePath
        }

        // Verification stage
        val verifyNotes = mutableListOf<String>()
        if (initialProject.verifyAfterBuild) {
            emit(98, "Verifying disc structure & ISO-9660/UDF headers", discOutDir.name, discOutDir.absolutePath, finalIsoPath)
            if (hasVideo) {
                val ifo = File(discOutDir, "VIDEO_TS/VIDEO_TS.IFO")
                verifyNotes.add(if (ifo.exists()) "VIDEO_TS/VIDEO_TS.IFO verified (${ifo.length()} B)" else "Warning: VIDEO_TS.IFO missing")
            }
            if (hasAudio) {
                val ifo = File(discOutDir, "AUDIO_TS/AUDIO_TS.IFO")
                verifyNotes.add(if (ifo.exists()) "AUDIO_TS/AUDIO_TS.IFO verified (${ifo.length()} B)" else "Warning: AUDIO_TS.IFO missing")
            }
            if (finalIsoPath.isNotEmpty() && isoFile.exists()) {
                val isoRes = ToolRunner.verifyIsoImage(isoFile)
                verifyNotes.addAll(isoRes.details)
                if (!isoRes.valid) {
                    warnings.add("ISO verification reported structural issues; inspect log.")
                }
            }
        }

        // Optional automatic export to user-selected SAF content:// output folder
        var safDestinationSummary = ""
        val safUriStr = initialProject.outputFolderUri
        if (safUriStr.startsWith("content://")) {
            emit(99, "Saving output to SAF folder", discOutDir.name, discOutDir.absolutePath, finalIsoPath)
            val treeUri = Uri.parse(safUriStr)
            if (!storage.hasTreeUriWritePermission(safUriStr)) {
                warnings.add("SAF output folder permission missing or revoked; local build saved in ${repository.outputDir.absolutePath}.")
            } else {
                val savedParts = mutableListOf<String>()
                if (initialProject.outputMode != BuildOutputMode.ISO_IMAGE) {
                    val (copiedCount, subUri) = storage.exportFolderToSubfolderInTreeUri(discOutDir, treeUri, discOutDir.name)
                    if (copiedCount > 0 && subUri != null) {
                        savedParts.add(subUri)
                        verifyNotes.add("SAF folder exported ($copiedCount files): $subUri")
                    } else {
                        warnings.add("Failed to copy disc folder to SAF output location; local copy kept at ${discOutDir.absolutePath}.")
                    }
                }
                if (initialProject.outputMode != BuildOutputMode.DISC_FOLDER && finalIsoPath.isNotEmpty() && isoFile.exists()) {
                    val isoUri = storage.exportFileToTreeUri(isoFile, treeUri, isoFile.name, "application/octet-stream")
                    if (isoUri != null) {
                        savedParts.add(isoUri.toString())
                        verifyNotes.add("SAF ISO exported: $isoUri")
                    } else {
                        warnings.add("Failed to copy ISO image to SAF output location; local copy kept at $finalIsoPath.")
                    }
                }
                safDestinationSummary = savedParts.firstOrNull().orEmpty()
            }
        }

        val folderSize = repository.getFolderSizeBytes(discOutDir)
        val totalOutputBytes = if (finalIsoPath.isNotEmpty() && isoFile.exists()) isoFile.length() else folderSize
        repository.appendBuildHistory(
            BuildHistoryItem(
                projectName = initialProject.name,
                outputType = initialProject.outputMode.label,
                outputPath = safDestinationSummary.ifBlank { if (finalIsoPath.isNotEmpty()) finalIsoPath else discOutDir.absolutePath },
                sizeBytes = totalOutputBytes,
                success = true,
                note = verifyNotes.firstOrNull() ?: "Authoring completed cleanly",
                logExcerpt = (verifyNotes + logs.takeLast(40)).joinToString("\n")
            )
        )

        return BuildQueueState(
            status = JobStatus.COMPLETED,
            taskName = "${initialProject.mode.label}: ${initialProject.name}",
            stageLabel = verifyNotes.firstOrNull() ?: "Build complete",
            currentFile = if (finalIsoPath.isNotEmpty()) isoFile.name else discOutDir.name,
            progressPercent = 100,
            elapsedMs = System.currentTimeMillis() - startMs,
            etaMs = 0L,
            warnings = warnings + verifyNotes,
            errors = emptyList(),
            logLines = logs + verifyNotes,
            folderOutputPath = discOutDir.absolutePath,
            isoOutputPath = finalIsoPath,
            canResume = false
        )
    }
}
