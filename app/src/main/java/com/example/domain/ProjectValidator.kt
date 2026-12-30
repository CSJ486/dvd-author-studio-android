package com.example.domain

import com.example.nativebridge.DvdCore
import com.example.nativebridge.FfmpegCapabilities
import java.io.File
import java.util.Locale

data class ProjectValidationResult(
    val issues: List<ValidationIssue>,
    val estimatedBytes: Long,
    val discCapacityBytes: Long,
    val recommendedVideoKbps: Int
) {
    val errors: List<ValidationIssue> get() = issues.filter { it.severity == ValidationSeverity.ERROR }
    val warnings: List<ValidationIssue> get() = issues.filter { it.severity == ValidationSeverity.WARNING }
    val infos: List<ValidationIssue> get() = issues.filter { it.severity == ValidationSeverity.INFO }
    val canBuild: Boolean get() = errors.isEmpty()
}

/**
 * Comprehensive pre-authoring DVD validation covering source files, audio/subtitle tracks,
 * custom font files, chapter timestamps, aspect/fit modes, rate control, interlacing,
 * FFmpeg capabilities, and disc capacity (including menu & multi-audio overhead).
 */
object ProjectValidator {

    const val ESTIMATED_MENU_OVERHEAD_BYTES = 25L * 1024L * 1024L

    fun validate(
        project: DvdProject,
        availableEncoders: Set<String> = emptySet(),
        uriReadableCheck: (String) -> Boolean = { true },
        fileExistsCheck: (String) -> Boolean = { path -> File(path).exists() },
        capabilities: FfmpegCapabilities? = null
    ): ProjectValidationResult {
        val issues = mutableListOf<ValidationIssue>()
        val encSet = capabilities?.encoders?.takeIf { it.isNotEmpty() } ?: availableEncoders
        val filterSet = capabilities?.filters.orEmpty()
        val tinterlaceModes = capabilities?.tinterlaceModes.orEmpty()
        val defaults = project.videoDefaults

        val hasVideo = (project.mode != ProjectMode.DVD_AUDIO) ||
            (project.hybridVideoTs && project.videoTitles.isNotEmpty())
        val hasAudio = (project.mode != ProjectMode.DVD_VIDEO) ||
            (project.hybridVideoTs && project.audioTracks.isNotEmpty())

        if (!hasVideo && project.audioTracks.isEmpty()) {
            issues.add(ValidationIssue(ValidationSeverity.ERROR, "Project", "Add at least one video title or DVD-Audio track."))
        }
        if (!project.outputFolderUri.startsWith("content://")) {
            issues.add(
                ValidationIssue(
                    ValidationSeverity.WARNING,
                    "Output Folder (SAF)",
                    "No SAF (content://) output folder placed yet — built files will stay in private app staging until exported."
                )
            )
        }

        var maxAudioKbpsSum = 0
        if (hasVideo) {
            if (project.videoTitles.isEmpty()) {
                issues.add(ValidationIssue(ValidationSeverity.ERROR, "DVD-Video", "No video titles added. Add at least 1 title in the Titles tab."))
            }
            if (project.videoTitles.size > 99) {
                issues.add(ValidationIssue(ValidationSeverity.ERROR, "DVD-Video", "DVD-Video allows at most 99 titles (currently ${project.videoTitles.size})."))
            }

            if (defaults.rateControlCode() == 1 && defaults.twoPass) {
                issues.add(ValidationIssue(ValidationSeverity.INFO, "Rate Control", "2-Pass encoding applies only to VBR and will be ignored for CBR."))
            }
            if (!defaults.autoFitBitrate && defaults.videoBitrateKbps > 9800) {
                issues.add(ValidationIssue(ValidationSeverity.ERROR, "Bitrate", "Target video bitrate (${defaults.videoBitrateKbps} kbps) exceeds DVD-Video 9800 kbps max."))
            }
            if (defaults.minBitrateKbps > 0 && !defaults.autoFitBitrate && defaults.minBitrateKbps > defaults.videoBitrateKbps) {
                issues.add(ValidationIssue(ValidationSeverity.ERROR, "Bitrate", "Min video bitrate (${defaults.minBitrateKbps} kbps) cannot exceed target bitrate (${defaults.videoBitrateKbps} kbps)."))
            }
            if (defaults.maxBitrateKbps > 9800) {
                issues.add(ValidationIssue(ValidationSeverity.ERROR, "Bitrate", "Max video bitrate (${defaults.maxBitrateKbps} kbps) exceeds DVD-Video 9800 kbps max."))
            }
            if (!defaults.autoFitBitrate && defaults.maxBitrateKbps < defaults.videoBitrateKbps) {
                issues.add(ValidationIssue(ValidationSeverity.ERROR, "Bitrate", "Max video bitrate (${defaults.maxBitrateKbps} kbps) cannot be below target bitrate (${defaults.videoBitrateKbps} kbps)."))
            }

            val scanCode = defaults.scanModeCode()
            if (filterSet.isNotEmpty()) {
                if (defaults.audioNormalize && "loudnorm" !in filterSet) {
                    issues.add(ValidationIssue(ValidationSeverity.WARNING, "FFmpeg", "Filter 'loudnorm' not reported by installed FFmpeg; loudness normalization may fail."))
                }
                if (scanCode in 1..3 && "tinterlace" !in filterSet) {
                    issues.add(ValidationIssue(ValidationSeverity.ERROR, "FFmpeg", "Filter 'tinterlace' is not available in the installed FFmpeg binary."))
                }
                if (defaults.deinterlace && "bwdif" !in filterSet) {
                    issues.add(ValidationIssue(ValidationSeverity.ERROR, "FFmpeg", "Filter 'bwdif' is not available in the installed FFmpeg binary."))
                }
            }
            if (tinterlaceModes.isNotEmpty()) {
                when (scanCode) {
                    1 -> if ("interleave_top" !in tinterlaceModes) {
                        issues.add(ValidationIssue(ValidationSeverity.ERROR, "Interlacing", "FFmpeg tinterlace does not support 'interleave_top' mode."))
                    }
                    2 -> if ("interleave_bottom" !in tinterlaceModes) {
                        issues.add(ValidationIssue(ValidationSeverity.ERROR, "Interlacing", "FFmpeg tinterlace does not support 'interleave_bottom' mode."))
                    }
                    3 -> if ("interlacex2" !in tinterlaceModes) {
                        issues.add(ValidationIssue(ValidationSeverity.ERROR, "Interlacing", "FFmpeg tinterlace does not support 'interlacex2' (tinterlace=6) mode."))
                    }
                }
            }

            val defaultAudioCode = defaults.audioCodecCode()
            if ((defaultAudioCode == 1 || defaultAudioCode == 2) && defaults.audioChannelsInt() > 2) {
                issues.add(ValidationIssue(ValidationSeverity.WARNING, "Default Audio", "${defaults.audioCodec} supports mono/stereo only on DVD-Video; channels will be clamped to 2.0."))
            }

            project.videoTitles.forEachIndexed { idx, title ->
                val label = "Title ${idx + 1} (${title.titleName})"
                val sourceOk = (title.sourceUri.isNotBlank() && uriReadableCheck(title.sourceUri)) ||
                    (title.localCachedPath.isNotBlank() && fileExistsCheck(title.localCachedPath))
                if (!sourceOk) {
                    issues.add(ValidationIssue(ValidationSeverity.ERROR, label, "Source video file is missing or unreadable. Relink it before building."))
                }
                if (defaults.effectiveFitMode() == VideoFitMode.STRETCH) {
                    issues.add(ValidationIssue(ValidationSeverity.WARNING, label, "Fit Mode is set to Stretch (Scale Max), which may distort video proportions."))
                }
                if (title.isMpeg1Video) {
                    issues.add(
                        ValidationIssue(
                            ValidationSeverity.INFO,
                            label,
                            "MPEG-1 video codec detected. Will be encoded to MPEG-2 for DVD-Video standard compliance."
                        )
                    )
                } else if (title.remuxEnabled && title.isDvdFormatFile && title.isMpeg2Video) {
                    issues.add(
                        ValidationIssue(
                            ValidationSeverity.INFO,
                            label,
                            "MPEG-2 DVD format detected — keeping original stream without re-encoding."
                        )
                    )
                }

                // Interlacing checks using FFprobe metadata
                if (scanCode in 1..3 && title.isSourceInterlaced && !defaults.deinterlace) {
                    issues.add(
                        ValidationIssue(
                            ValidationSeverity.WARNING,
                            label,
                            "Source is already interlaced (field_order=${title.fieldOrder}); enable Deinterlace (bwdif) before re-interlacing to avoid double-interlacing."
                        )
                    )
                }
                if (scanCode == 3) {
                    val effectiveInFps = if (defaults.deinterlace) title.fps * 2.0 else title.fps
                    val doubled = effectiveInFps * 2.0
                    val stdLimit = if (defaults.standard == TvStandard.PAL) 25.0 else 29.97
                    val fmtDoubled = String.format(Locale.US, "%.2f", doubled)
                    if (doubled > 61.0) {
                        issues.add(
                            ValidationIssue(
                                ValidationSeverity.ERROR,
                                label,
                                "Double Frame Rate (tinterlace=6) would output $fmtDoubled fps, which exceeds DVD-Video hardware limits. Choose TFF/BFF interleave or Progressive."
                            )
                        )
                    } else {
                        issues.add(
                            ValidationIssue(
                                ValidationSeverity.WARNING,
                                label,
                                "Double Frame Rate (tinterlace=6) outputs $fmtDoubled fps (non-standard vs ${defaults.standard.name} $stdLimit fps). Some DVD players may reject it."
                            )
                        )
                    }
                }

                // Multi-audio validation
                val streams = title.audioStreams
                if (streams.size > 8) {
                    issues.add(ValidationIssue(ValidationSeverity.ERROR, label, "DVD-Video supports up to 8 audio tracks per title (currently ${streams.size})."))
                }
                val streamKbpsTotal = streams.sumOf { it.effectiveBitrateKbps() }
                if (streamKbpsTotal > maxAudioKbpsSum) maxAudioKbpsSum = streamKbpsTotal
                streams.forEachIndexed { sIdx, s ->
                    if (!DvdLanguages.isValidCode(s.language)) {
                        issues.add(ValidationIssue(ValidationSeverity.ERROR, label, "Audio track ${sIdx + 1} has invalid ISO 639-1 language code '${s.language}'."))
                    }
                    val encoderName = when (s.codecCode()) {
                        1 -> "mp2"
                        2 -> "pcm_dvd"
                        3 -> "dca"
                        else -> "ac3"
                    }
                    if (encSet.isNotEmpty() && encoderName !in encSet) {
                        issues.add(ValidationIssue(ValidationSeverity.ERROR, label, "Audio encoder '$encoderName' is not available in the installed FFmpeg binary."))
                    }
                    if (s.codecCode() == 3) {
                        issues.add(ValidationIssue(ValidationSeverity.WARNING, label, "Audio track ${sIdx + 1} uses DCA/DTS (experimental FFmpeg encoder; some DVD players prefer AC-3 as track 1)."))
                    }
                    if (s.codecCode() == 2 && s.channels > 2) {
                        issues.add(ValidationIssue(ValidationSeverity.WARNING, label, "Audio track ${sIdx + 1} LPCM supports mono/stereo; channels will be clamped to 2.0."))
                    }
                    if (s.codecCode() == 1 && s.channels > 2) {
                        issues.add(ValidationIssue(ValidationSeverity.WARNING, label, "Audio track ${sIdx + 1} MP2 supports mono/stereo on DVD-Video; channels will be clamped to 2.0."))
                    }
                }

                // Per-title compliance using disc-level settings
                val primaryCodec = streams.firstOrNull()?.codecCode() ?: defaultAudioCode
                val primaryCh = streams.firstOrNull()?.channels ?: defaults.audioChannelsInt()
                val effectiveVideoKbps = if (defaults.autoFitBitrate) title.settings.videoBitrateKbps else defaults.videoBitrateKbps
                val comp = DvdCore.checkVideoCompliance(
                    tvStdCode = defaults.standard.code,
                    width = title.width,
                    height = title.height,
                    fps = title.fps,
                    videoKbps = effectiveVideoKbps,
                    audioCodecCode = primaryCodec,
                    audioSampleRateHz = streams.firstOrNull()?.sampleRateHz ?: 48000,
                    audioKbps = streamKbpsTotal.coerceAtLeast(128),
                    audioChannels = primaryCh,
                    titleCount = project.videoTitles.size,
                    audioTrackCount = streams.size.coerceAtLeast(1),
                    subtitleTrackCount = project.subtitles.count { it.titleId == title.id }
                )
                comp.errors.forEach { issues.add(ValidationIssue(ValidationSeverity.ERROR, label, it)) }
                comp.warnings.forEach { issues.add(ValidationIssue(ValidationSeverity.WARNING, label, it)) }

                if (defaults.rateControlCode() == 0 && defaults.maxBitrateKbps + streamKbpsTotal > 10080) {
                    issues.add(
                        ValidationIssue(
                            ValidationSeverity.WARNING,
                            label,
                            "Peak video (${defaults.maxBitrateKbps} kbps) + all audio (${streamKbpsTotal} kbps) exceeds 10,080 kbps DVD mux ceiling."
                        )
                    )
                }

                // Chapter timestamp validation
                val chaps = project.chapters.filter { it.titleId == title.id }
                if (chaps.size > 99) {
                    issues.add(ValidationIssue(ValidationSeverity.ERROR, label, "Too many chapters (${chaps.size}); DVD-Video limit is 99 per title."))
                }
                if (title.durationMs > 0L) {
                    chaps.filter { it.timestampMs >= title.durationMs }.forEach { bad ->
                        issues.add(ValidationIssue(ValidationSeverity.WARNING, label, "Chapter '${bad.name}' (${Formatters.formatTimestamp(bad.timestampMs)}) exceeds title duration."))
                    }
                }
            }

            // Subtitle & custom font validation
            val subsByTitle = project.subtitles.groupBy { it.titleId }
            subsByTitle.forEach { (titleId, list) ->
                if (list.size > 32) {
                    issues.add(ValidationIssue(ValidationSeverity.ERROR, "Subtitles", "DVD-Video supports up to 32 subtitle tracks per title (title $titleId has ${list.size})."))
                }
            }
            project.subtitles.forEachIndexed { idx, sub ->
                val label = "Subtitle ${idx + 1} (${sub.trackName.ifBlank { sub.fileName }})"
                if (sub.isImageBased) {
                    issues.add(ValidationIssue(ValidationSeverity.WARNING, label, "Image-based subtitle track cannot be re-wrapped with custom fonts; import SRT/ASS/SSA for text styling."))
                } else if (sub.cues.isEmpty()) {
                    issues.add(ValidationIssue(ValidationSeverity.WARNING, label, "Subtitle track has 0 cues and will be skipped."))
                }
                if (!DvdLanguages.isValidCode(sub.language)) {
                    issues.add(ValidationIssue(ValidationSeverity.ERROR, label, "Invalid subtitle language code '${sub.language}'. Use a 2-letter ISO 639-1 code or None."))
                }
                val fontPath = sub.style.customFontPath
                if (fontPath.isNotBlank() && !fileExistsCheck(fontPath)) {
                    issues.add(ValidationIssue(ValidationSeverity.WARNING, label, "Custom font '${sub.style.customFontName.ifBlank { fontPath }}' is missing; default sans-serif will be used."))
                }
            }
        }

        // DVD-Audio validation
        if (hasAudio && project.audioTracks.isNotEmpty()) {
            val grouped = project.audioTracks.groupBy { it.groupNumber.coerceIn(1, 9) }
            val maxTracks = grouped.values.maxOfOrNull { it.size } ?: 0
            project.audioTracks.forEach { track ->
                val ok = (track.sourceUri.isNotBlank() && uriReadableCheck(track.sourceUri)) ||
                    (track.localCachedPath.isNotBlank() && fileExistsCheck(track.localCachedPath))
                if (!ok) {
                    issues.add(ValidationIssue(ValidationSeverity.ERROR, "Audio: ${track.title}", "Source audio file is missing or unreadable."))
                }
                val check = DvdCore.checkAudioCompliance(
                    grouped.size, maxTracks, track.sampleRateHz, track.bitDepth, track.channels, track.codec.code
                )
                check.errors.forEach { issues.add(ValidationIssue(ValidationSeverity.ERROR, "Audio: ${track.title}", it)) }
                check.warnings.forEach { issues.add(ValidationIssue(ValidationSeverity.WARNING, "Audio: ${track.title}", it)) }
            }
        }

        // Capacity estimate (video + ALL audio streams + subtitles + menu + DVD-Audio zone)
        val totalVideoSec = project.videoTitles.sumOf { (it.durationMs / 1000.0).coerceAtLeast(1.0) }
        val audioKbps = if (maxAudioKbpsSum > 0) maxAudioKbpsSum else defaults.effectiveAudioBitrateKbps()
        val menuOverheadBytes = if (hasVideo && project.menuConfig.enabled && project.menuConfig.buttons.isNotEmpty()) {
            ESTIMATED_MENU_OVERHEAD_BYTES
        } else 0L
        val extraAudioBytes = if (hasAudio) {
            project.audioTracks.sumOf { t ->
                val bps = (t.sampleRateHz.toLong() * t.bitDepth.toLong() * t.channels.toLong())
                val durSec = (t.durationMs / 1000.0).coerceAtLeast(1.0)
                val est = ((bps / 8.0) * durSec).toLong()
                if (t.codec == DvdaAudioCodecOption.MLP) (est * 62L) / 100L else est
            }
        } else 0L
        val cap = DvdCore.calculateCapacity(
            capacityCode = project.capacityPreset.coreCode,
            customBytes = project.customCapacityBytes,
            totalVideoSeconds = if (hasVideo) totalVideoSec else 0.0,
            audioKbps = if (hasVideo) audioKbps else 0,
            subtitleKbps = if (project.subtitles.isNotEmpty()) project.subtitles.size.coerceAtMost(32) * 16 else 0,
            extraAudioZoneBytes = extraAudioBytes + menuOverheadBytes,
            manualVideoKbps = if (defaults.autoFitBitrate) 0 else defaults.videoBitrateKbps
        )
        if (!cap.fitsOnDisc) {
            issues.add(
                ValidationIssue(
                    ValidationSeverity.WARNING,
                    "Disc Capacity",
                    "Estimated size (${Formatters.formatBytes(cap.estimatedBytes)}) exceeds ${project.capacityPreset.label} (${Formatters.formatBytes(cap.discBytes)}). Estimate includes video, all audio, subtitles, and menu overhead; lower bitrate or choose a larger disc."
                )
            )
        } else {
            issues.add(
                ValidationIssue(
                    ValidationSeverity.INFO,
                    "Disc Capacity",
                    "Estimated size: ${Formatters.formatBytes(cap.estimatedBytes)} / ${Formatters.formatBytes(cap.discBytes)} (video + all audio + subs + menu estimate)."
                )
            )
        }

        return ProjectValidationResult(
            issues = issues,
            estimatedBytes = cap.estimatedBytes,
            discCapacityBytes = cap.discBytes,
            recommendedVideoKbps = cap.recommendedVideoKbps
        )
    }
}
