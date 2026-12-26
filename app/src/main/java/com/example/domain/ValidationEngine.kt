package com.example.domain

object ValidationEngine {

    private val VALID_DVD_AUDIO_RATES = setOf(44100, 48000, 88200, 96000, 176400, 192000)
    private val VALID_DVD_AUDIO_BITS = setOf(16, 24)
    private val VALID_AUDIO_FORMATS = setOf("WAV", "FLAC", "AIFF", "PCM", "AIF")

    fun estimateVideoTitleBytes(title: VideoTitle): Long {
        val durationSec = if (title.durationMs > 0L) title.durationMs / 1000.0 else 0.0
        return if (durationSec > 0.0) {
            val totalKbps = title.settings.videoBitrateKbps + title.settings.audioBitrateKbps + 240
            ((totalKbps * 1000.0 / 8.0) * durationSec).toLong()
        } else {
            title.fileSizeBytes
        }
    }

    fun estimateAudioTrackBytes(track: AudioTrack): Long {
        val durationSec = if (track.durationMs > 0L) track.durationMs / 1000.0 else 0.0
        return if (durationSec > 0.0) {
            val bytesPerSec = track.sampleRateHz.toLong() * (track.bitDepth / 8) * track.channels
            (bytesPerSec * durationSec).toLong() + 4096L
        } else {
            track.fileSizeBytes
        }
    }

    fun estimateProjectBytes(project: DvdProject): Long {
        var total = 1048576L * 4 // 4 MiB UDF/IFO/BUP overhead
        if (project.mode != ProjectMode.DVD_AUDIO) {
            total += project.videoTitles.sumOf { estimateVideoTitleBytes(it) }
        }
        if (project.mode != ProjectMode.DVD_VIDEO) {
            total += project.audioTracks.sumOf { estimateAudioTrackBytes(it) }
        }
        return total
    }

    fun validateProject(project: DvdProject): List<ValidationIssue> {
        val issues = mutableListOf<ValidationIssue>()

        if (project.name.isBlank()) {
            issues.add(ValidationIssue(ValidationSeverity.ERROR, "Project", "Project name cannot be empty."))
        }
        if (project.discLabel.length > 32) {
            issues.add(ValidationIssue(ValidationSeverity.WARNING, "Project", "Disc volume label should be 32 characters or fewer for ISO-9660/UDF compliance."))
        }

        if (project.mode == ProjectMode.DVD_VIDEO || project.mode == ProjectMode.HYBRID) {
            if (project.videoTitles.isEmpty()) {
                issues.add(ValidationIssue(ValidationSeverity.ERROR, "DVD-Video", "No video titles added. VIDEO_TS cannot be authored without at least one title."))
            }
            project.videoTitles.forEach { title ->
                issues.addAll(validateVideoSettings(title.titleName, title.settings))
                val titleChapters = project.chapters.filter { it.titleId == title.id }.sortedBy { it.timestampMs }
                issues.addAll(validateChapters(title, titleChapters))
            }
            project.subtitles.forEach { sub ->
                issues.addAll(validateSubtitleTrack(sub))
            }
        }

        if (project.mode == ProjectMode.DVD_AUDIO || project.mode == ProjectMode.HYBRID) {
            if (project.audioTracks.isEmpty()) {
                issues.add(ValidationIssue(ValidationSeverity.ERROR, "DVD-Audio", "No audio tracks added. AUDIO_TS requires at least one track."))
            }
            project.audioTracks.forEach { track ->
                issues.addAll(validateAudioTrack(track))
            }
        }

        if (project.mode == ProjectMode.HYBRID) {
            issues.add(
                ValidationIssue(
                    ValidationSeverity.WARNING,
                    "Hybrid Disc",
                    "Hybrid DVD-A/DVD-V authoring requires both verified dvda-author and dvdauthor native binaries; ensure AUDIO_TS and VIDEO_TS share compatible UDF layout."
                )
            )
        }

        val estimated = estimateProjectBytes(project)
        val capacity = project.targetCapacityBytes()
        if (estimated > capacity) {
            issues.add(
                ValidationIssue(
                    ValidationSeverity.ERROR,
                    "Capacity",
                    "Estimated size (${Formatters.formatBytes(estimated)}) exceeds target disc capacity (${Formatters.formatBytes(capacity)})."
                )
            )
        } else if (estimated > (capacity * 0.92).toLong()) {
            issues.add(
                ValidationIssue(
                    ValidationSeverity.WARNING,
                    "Capacity",
                    "Project uses over 92% of disc capacity (${Formatters.formatBytes(estimated)} / ${Formatters.formatBytes(capacity)})."
                )
            )
        }

        if (issues.none { it.severity == ValidationSeverity.ERROR }) {
            issues.add(ValidationIssue(ValidationSeverity.INFO, "Summary", "Project configuration passes DVD specification checks."))
        }

        return issues
    }

    fun validateVideoSettings(label: String, s: VideoConversionSettings): List<ValidationIssue> {
        val list = mutableListOf<ValidationIssue>()
        if (s.videoBitrateKbps !in 1000..9800) {
            list.add(ValidationIssue(ValidationSeverity.ERROR, "DVD-Video ($label)", "Video bitrate ${s.videoBitrateKbps} kbps must be between 1000 and 9800 kbps."))
        }
        if (s.maxBitrateKbps > 9800 || s.maxBitrateKbps < s.videoBitrateKbps) {
            list.add(ValidationIssue(ValidationSeverity.ERROR, "DVD-Video ($label)", "Max bitrate (${s.maxBitrateKbps} kbps) must be >= video bitrate and <= 9800 kbps."))
        }
        if (s.maxBitrateKbps + s.audioBitrateKbps > 10080) {
            list.add(ValidationIssue(ValidationSeverity.ERROR, "DVD-Video ($label)", "Combined video + audio bitrate exceeds DVD-Video 10.08 Mbps multiplex ceiling."))
        }
        if (s.gopSize > s.standard.maxGop) {
            list.add(ValidationIssue(ValidationSeverity.WARNING, "DVD-Video ($label)", "GOP size ${s.gopSize} exceeds ${s.standard.name} recommended max (${s.standard.maxGop})."))
        }
        if (s.audioSampleRateHz != 48000) {
            list.add(ValidationIssue(ValidationSeverity.ERROR, "DVD-Video ($label)", "DVD-Video audio must be 48000 Hz (found ${s.audioSampleRateHz} Hz)."))
        }
        if (s.pixelFormat != "yuv420p") {
            list.add(ValidationIssue(ValidationSeverity.ERROR, "DVD-Video ($label)", "DVD MPEG-2 requires yuv420p pixel format."))
        }
        if (s.audioCodec.contains("DTS", ignoreCase = true) || s.audioCodec.contains("DCA", ignoreCase = true)) {
            list.add(ValidationIssue(ValidationSeverity.WARNING, "DVD-Video ($label)", "DCA/DTS is optional in DVD-Video specs and experimental in FFmpeg builds."))
        }
        return list
    }

    fun validateAudioTrack(track: AudioTrack): List<ValidationIssue> {
        val list = mutableListOf<ValidationIssue>()
        val fmt = track.format.uppercase()
        if (fmt !in VALID_AUDIO_FORMATS) {
            list.add(ValidationIssue(ValidationSeverity.WARNING, "DVD-Audio (T${track.trackNumber})", "Format '$fmt' will need PCM/WAV conversion before dvda-author."))
        }
        if (track.sampleRateHz !in VALID_DVD_AUDIO_RATES) {
            list.add(ValidationIssue(ValidationSeverity.ERROR, "DVD-Audio (T${track.trackNumber})", "Sample rate ${track.sampleRateHz} Hz is not valid for DVD-Audio (44.1/48/88.2/96/176.4/192 kHz)."))
        }
        if (track.bitDepth !in VALID_DVD_AUDIO_BITS) {
            list.add(ValidationIssue(ValidationSeverity.ERROR, "DVD-Audio (T${track.trackNumber})", "Bit depth ${track.bitDepth}-bit is invalid (DVD-Audio supports 16 or 24-bit LPCM)."))
        }
        if (track.channels !in 1..6) {
            list.add(ValidationIssue(ValidationSeverity.ERROR, "DVD-Audio (T${track.trackNumber})", "Channel count ${track.channels} unsupported (1 to 6 channels)."))
        }
        if (track.sampleRateHz > 96000 && track.channels > 2) {
            list.add(ValidationIssue(ValidationSeverity.ERROR, "DVD-Audio (T${track.trackNumber})", "${track.sampleRateHz} Hz supports at most 2 channels (stereo) in DVD-Audio."))
        }
        if (track.mlpExperimental) {
            list.add(ValidationIssue(ValidationSeverity.WARNING, "DVD-Audio (T${track.trackNumber})", "MLP encoding/decoding is marked experimental and not guaranteed on all builds."))
        }
        if (track.groupNumber !in 1..9) {
            list.add(ValidationIssue(ValidationSeverity.ERROR, "DVD-Audio (T${track.trackNumber})", "Audio group must be between 1 and 9."))
        }
        return list
    }

    fun validateChapters(title: VideoTitle, chapters: List<ChapterEntry>): List<ValidationIssue> {
        val list = mutableListOf<ValidationIssue>()
        var prev = -1L
        chapters.forEach { ch ->
            if (ch.timestampMs < 0L) {
                list.add(ValidationIssue(ValidationSeverity.ERROR, "Chapters (${title.titleName})", "Negative timestamp on '${ch.name}'."))
            } else if (ch.timestampMs <= prev) {
                list.add(ValidationIssue(ValidationSeverity.ERROR, "Chapters (${title.titleName})", "Chapter '${ch.name}' timestamp must be strictly after previous chapter."))
            }
            if (title.durationMs > 0L && ch.timestampMs >= title.durationMs) {
                list.add(ValidationIssue(ValidationSeverity.WARNING, "Chapters (${title.titleName})", "Chapter '${ch.name}' exceeds title duration (${Formatters.formatTimestamp(title.durationMs)})."))
            }
            prev = ch.timestampMs
        }
        return list
    }

    fun validateSubtitleTrack(sub: SubtitleTrack): List<ValidationIssue> {
        val list = mutableListOf<ValidationIssue>()
        if (sub.cues.isEmpty()) {
            list.add(ValidationIssue(ValidationSeverity.WARNING, "Subtitles (${sub.fileName})", "No parsed cues found in subtitle track."))
            return list
        }
        var lastEnd = 0L
        var overlaps = 0
        sub.cues.forEach { cue ->
            if (cue.endMs <= cue.startMs) {
                list.add(ValidationIssue(ValidationSeverity.ERROR, "Subtitles (${sub.fileName})", "Cue #${cue.index} end time must be after start time."))
            }
            if (cue.startMs < lastEnd) overlaps++
            lastEnd = maxOf(lastEnd, cue.endMs)
        }
        if (overlaps > 0) {
            list.add(ValidationIssue(ValidationSeverity.WARNING, "Subtitles (${sub.fileName})", "$overlaps overlapping subtitle cues detected; spumux requires non-overlapping timestamps."))
        }
        return list
    }
}
