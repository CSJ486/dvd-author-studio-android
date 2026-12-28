package com.example.domain

import java.util.Locale
import java.util.UUID

enum class ProjectMode(val label: String) {
    DVD_VIDEO("DVD-Video (VIDEO_TS)"),
    DVD_AUDIO("DVD-Audio (AUDIO_TS)"),
    HYBRID("Hybrid (VIDEO_TS + AUDIO_TS)")
}

enum class TvStandard(
    val code: Int,
    val label: String,
    val width: Int,
    val height: Int,
    val fps: Double,
    val maxGop: Int
) {
    NTSC(0, "NTSC (720×480, 29.97 fps)", 720, 480, 29.97, 18),
    PAL(1, "PAL (720×576, 25 fps)", 720, 576, 25.0, 15)
}

enum class AspectRatioOption(val code: Int, val label: String) {
    RATIO_16_9(0, "16:9"),
    RATIO_4_3(1, "4:3")
}

enum class DiscCapacityPreset(val coreCode: Int, val label: String, val sizeBytes: Long) {
    DVD_5(0, "DVD-5 (4.7 GB)", 4_707_319_808L),
    DVD_9(1, "DVD-9 (8.5 GB)", 8_543_666_176L),
    DISC_8CM(2, "8 cm Mini-DVD (1.4 GB)", 1_460_000_000L),
    CUSTOM(2, "Custom Capacity", 4_707_319_808L)
}

enum class VideoAudioCodecOption(val code: Int, val label: String) {
    AC3(0, "AC-3 (Dolby Digital)"),
    MP2(1, "MP2 (MPEG Layer II)"),
    LPCM(2, "LPCM 16-bit (48 kHz)"),
    DCA(3, "DCA / DTS (Experimental)")
}

enum class DvdaAudioCodecOption(val code: Int, val label: String) {
    MLP(1, "MLP (Meridian Lossless Packing)"),
    LPCM(0, "LPCM (Uncompressed WAV)")
}

enum class BuildOutputMode(val label: String) {
    DISC_FOLDER("Disc Folder Only"),
    ISO_IMAGE("ISO Image Only"),
    BOTH("Disc Folder + ISO")
}

enum class ResolutionProfile(val label: String, val ntscW: Int, val ntscH: Int, val palW: Int, val palH: Int) {
    FULL_D1("Full D1 (720)", 720, 480, 720, 576),
    D1_704("704-wide D1", 704, 480, 704, 576),
    HALF_D1("Half D1 (352)", 352, 480, 352, 576),
    SIF("SIF (352×240/288)", 352, 240, 352, 288)
}

enum class VideoFitMode(val code: Int, val label: String, val description: String) {
    PAD(0, "Pad (Black Letterbox)", "Preserves the full picture with black bars where needed."),
    COVER(1, "Cover (Crop)", "Fills the DVD frame with no black bars by cropping edges."),
    STRETCH(2, "Stretch (Scale Max)", "Warning: stretches video to fill the frame and may distort proportions.")
}

enum class SubtitleAlign(val label: String) {
    LEFT("Left"),
    CENTER("Center"),
    RIGHT("Right")
}

enum class SubtitlePosition(val label: String) {
    BOTTOM("Bottom"),
    MIDDLE("Middle"),
    TOP("Top")
}

enum class ValidationSeverity { INFO, WARNING, ERROR }

data class ValidationIssue(
    val severity: ValidationSeverity,
    val section: String,
    val message: String
)

data class VideoConversionSettings(
    val standard: TvStandard = TvStandard.NTSC,
    val aspectRatio: String = "16:9",
    val resolutionProfile: ResolutionProfile = ResolutionProfile.FULL_D1,
    val videoBitrateKbps: Int = 4500,
    val autoFitBitrate: Boolean = true,
    val rateControlMode: String = "VBR",
    val twoPass: Boolean = false,
    val maxBitrateKbps: Int = 9000,
    val gopSize: Int = 15,
    val profileLevel: String = "MP@ML",
    val pixelFormat: String = "yuv420p",
    val frameRateLabel: String = "29.97 fps (NTSC)",
    val scanMode: String = "Progressive",
    val scalingMode: String = "Pad (Black Letterbox)",
    val fitMode: VideoFitMode = VideoFitMode.PAD,
    val deinterlace: Boolean = false,
    val pulldown23976: Boolean = false,
    val palSpeedup4Pct: Boolean = false,
    val preferRemux: Boolean = true,
    val cropEnabled: Boolean = false,
    val padEnabled: Boolean = true,
    val audioCodec: String = "AC-3",
    val audioChannelLayout: String = "Stereo (2.0)",
    val audioBitrateKbps: Int = 224,
    val audioSampleRateHz: Int = 48000,
    val audioDelayMs: Int = 0,
    val audioNormalize: Boolean = true,
    val audioLanguage: String = "en",
    val presetName: String = "Standard DVD"
) {
    fun aspectCode(): Int = if (aspectRatio.startsWith("4:3")) 1 else 0
    fun effectiveFitMode(): VideoFitMode = when {
        scalingMode.contains("Cover", ignoreCase = true) || scalingMode.contains("Crop", ignoreCase = true) -> VideoFitMode.COVER
        scalingMode.contains("Stretch", ignoreCase = true) || scalingMode.contains("Scale Max", ignoreCase = true) -> VideoFitMode.STRETCH
        scalingMode.contains("Pad", ignoreCase = true) || scalingMode.contains("Letterbox", ignoreCase = true) -> VideoFitMode.PAD
        else -> fitMode
    }
    fun audioCodecCode(): Int = when {
        audioCodec.contains("DCA", ignoreCase = true) || audioCodec.contains("DTS", ignoreCase = true) -> 3
        audioCodec.contains("MP2", ignoreCase = true) -> 1
        audioCodec.contains("LPCM", ignoreCase = true) -> 2
        else -> 0
    }
    fun audioChannelsInt(): Int = when {
        audioChannelLayout.contains("5.1") -> 6
        audioChannelLayout.contains("Mono") -> 1
        else -> 2
    }
    fun effectiveAudioBitrateKbps(): Int = if (audioCodecCode() == 2) {
        if (audioChannelsInt() <= 1) 768 else 1536
    } else {
        audioBitrateKbps
    }
    fun scanModeCode(): Int = when {
        scanMode.contains("TFF", ignoreCase = true) -> 1
        scanMode.contains("BFF", ignoreCase = true) -> 2
        else -> 0
    }
}

data class VideoAudioStream(
    val id: String = UUID.randomUUID().toString(),
    val sourceStreamIndex: Int = 0,
    val originalCodec: String = "",
    val language: String = "en",
    val codec: String = "AC-3",
    val channels: Int = 2,
    val sourceChannels: Int = 2,
    val sampleRateHz: Int = 48000,
    val bitrateKbps: Int = 224,
    val delayMs: Int = 0,
    val durationMs: Long = 0L,
    val isDefault: Boolean = false
) {
    fun codecCode(): Int = when {
        codec.contains("DCA", ignoreCase = true) || codec.contains("DTS", ignoreCase = true) -> 3
        codec.contains("MP2", ignoreCase = true) -> 1
        codec.contains("LPCM", ignoreCase = true) || codec.contains("PCM", ignoreCase = true) -> 2
        else -> 0
    }
    fun effectiveBitrateKbps(): Int = if (codecCode() == 2) {
        if (channels <= 1) 768 else 1536
    } else bitrateKbps
}

data class DetectedAudioStream(
    val audioIndex: Int, // 0-based index among audio streams (0:a:<audioIndex>)
    val containerStreamIndex: Int,
    val codec: String,
    val channels: Int,
    val channelLayout: String,
    val sampleRateHz: Int,
    val bitrateKbps: Int,
    val durationMs: Long,
    val language: String,
    val title: String
)

data class DetectedSubtitleStream(
    val subtitleIndex: Int, // 0-based index among subtitle streams (0:s:<subtitleIndex>)
    val containerStreamIndex: Int,
    val codec: String,
    val language: String,
    val title: String
) {
    val isImageBased: Boolean
        get() = codec.lowercase(Locale.US) in setOf("hdmv_pgs_subtitle", "dvd_subtitle", "dvb_subtitle", "pgssub", "vobsub")
}

data class ChapterEntry(
    val id: String = UUID.randomUUID().toString(),
    val titleId: String,
    val name: String,
    val timestampMs: Long,
    val thumbnailPath: String = ""
)

data class SubtitleCue(
    val index: Int,
    val startMs: Long,
    val endMs: Long,
    val text: String
)

data class SubtitleStyle(
    val fontSizeSp: Float = 26f,
    val textColorArgb: Int = 0xFFFFFFFF.toInt(),
    val outlineColorArgb: Int = 0xFF000000.toInt(),
    val shadowColorArgb: Int = 0xFF000000.toInt(),
    val outlineThicknessPx: Float = 3f,
    val shadowIntensity: Int = 0, // 0 = off, 1..4 = pixel offset
    val backgroundOpacity: Int = 0, // 0 = off, 1..100 = background box opacity (mapped to <=4-color SPU palette)
    val bottomMarginPx: Int = 44,
    val horizontalMarginPx: Int = 48,
    val lineSpacingMultiplier: Float = 1.25f,
    val maxLines: Int = 3,
    val autoWrap: Boolean = true,
    val alignment: SubtitleAlign = SubtitleAlign.CENTER,
    val position: SubtitlePosition = SubtitlePosition.BOTTOM,
    val bold: Boolean = true,
    val italic: Boolean = false,
    val customFontId: String = "",
    val customFontPath: String = "",
    val customFontName: String = ""
)

data class SubtitleTrack(
    val id: String = UUID.randomUUID().toString(),
    val titleId: String,
    val trackName: String = "",
    val fileName: String,
    val sourceUri: String,
    val language: String = "en",
    val isDefault: Boolean = false,
    val isForced: Boolean = false,
    val syncOffsetMs: Long = 0L,
    val isImageBased: Boolean = false,
    val cues: List<SubtitleCue> = emptyList(),
    val verticalOffsetPx: Int = 44,
    val style: SubtitleStyle = SubtitleStyle()
)

data class VideoTitle(
    val id: String = UUID.randomUUID().toString(),
    val titleNumber: Int,
    val titleName: String,
    val fileName: String,
    val sourceUri: String,
    val localCachedPath: String = "",
    val durationMs: Long = 0L,
    val fileSizeBytes: Long = 0L,
    val width: Int = 0,
    val height: Int = 0,
    val fps: Double = 29.97,
    val sourceSar: String = "",
    val sourceDar: String = "",
    val bitrateKbps: Int = 0,
    val sourceVideoCodec: String = "",
    val sourceAudioCodec: String = "",
    val sourceAudioRateHz: Int = 48000,
    val mimeType: String = "",
    val remuxCompatible: Boolean = false,
    val remuxEnabled: Boolean = false,
    val isSlideshow: Boolean = false,
    val detectedAudioStreams: List<DetectedAudioStream> = emptyList(),
    val detectedSubtitleStreams: List<DetectedSubtitleStream> = emptyList(),
    val audioStreams: List<VideoAudioStream> = listOf(VideoAudioStream()),
    val settings: VideoConversionSettings = VideoConversionSettings()
)

data class AudioTrack(
    val id: String = UUID.randomUUID().toString(),
    val groupNumber: Int = 1,
    val trackNumber: Int = 1,
    val fileName: String,
    val sourceUri: String,
    val localCachedPath: String = "",
    val title: String,
    val artist: String = "",
    val album: String = "",
    val durationMs: Long = 0L,
    val sampleRateHz: Int = 96000,
    val bitDepth: Int = 24,
    val channels: Int = 2,
    val fileSizeBytes: Long = 0L,
    val format: String = "WAV",
    val codec: DvdaAudioCodecOption = DvdaAudioCodecOption.LPCM,
    val mlpExperimental: Boolean = false
)

data class SlideshowProjectSpec(
    val titleName: String = "Photo Slideshow",
    val imageUris: List<String> = emptyList(),
    val secondsPerSlide: Double = 4.0,
    val backgroundMusicUri: String = ""
)

data class MenuButton(
    val id: String = UUID.randomUUID().toString(),
    val label: String,
    val targetType: String = "TITLE",
    val targetIndex: Int = 1,
    val xPercent: Int = 12,
    val yPercent: Int = 36
)

data class MenuConfig(
    val enabled: Boolean = true,
    val menuType: String = "Main Menu",
    val templateName: String = "Classic Indigo Title Menu",
    val aspectRatio: String = "16:9",
    val backgroundTitle: String = "DVD Video/Audio Author",
    val backgroundSubtitle: String = "Select a title or chapter",
    val backgroundImageUri: String = "",
    val backgroundMusicUri: String = "",
    val highlightColorHex: String = "#FFEB3B",
    val selectColorHex: String = "#FF4081",
    val includeThumbnails: Boolean = true,
    val hasMotionBackground: Boolean = false,
    val buttons: List<MenuButton> = listOf(
        MenuButton(label = "Play Title 1", targetType = "TITLE", targetIndex = 1, xPercent = 12, yPercent = 40),
        MenuButton(label = "Title 2 / Extras", targetType = "TITLE", targetIndex = 2, xPercent = 12, yPercent = 56),
        MenuButton(label = "Audio Selection", targetType = "TITLE", targetIndex = 1, xPercent = 12, yPercent = 72)
    )
)

data class BuildCheckpoint(
    val workDirPath: String = "",
    val completedSteps: List<String> = emptyList(),
    val folderOutputPath: String = "",
    val isoOutputPath: String = "",
    val verifyAfterBuild: Boolean = true,
    val lastUpdatedMs: Long = 0L
)

data class BuildHistoryItem(
    val id: String = UUID.randomUUID().toString(),
    val timestampMs: Long = System.currentTimeMillis(),
    val projectName: String,
    val outputType: String,
    val outputPath: String,
    val sizeBytes: Long,
    val success: Boolean,
    val note: String,
    val logExcerpt: String = ""
)

data class SavedConversionPreset(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val settings: VideoConversionSettings
)

enum class AssetKind(val label: String) {
    VIDEO("Video Title"),
    AUDIO("DVD-Audio Track"),
    SUBTITLE("Subtitle"),
    MENU_IMAGE("Menu Image"),
    MENU_AUDIO("Menu Audio"),
    SLIDESHOW_IMAGE("Slideshow Photo"),
    SLIDESHOW_AUDIO("Slideshow Audio"),
    FONT("Subtitle Font")
}

enum class AssetHealthStatus(val label: String) {
    READY("Ready (SAF + Cache)"),
    SAF_ONLY("Ready (SAF content://)"),
    CACHED_ONLY("Local Cache Only"),
    MISSING("Missing — Relink Required")
}

data class TrackedAssetRecord(
    val id: String = UUID.randomUUID().toString(),
    val kind: AssetKind = AssetKind.VIDEO,
    val refId: String = "",
    val displayName: String = "",
    val sourceUri: String = "",
    val cachedPath: String = "",
    val sizeBytes: Long = 0L,
    val addedAtMs: Long = System.currentTimeMillis(),
    val lastVerifiedMs: Long = 0L,
    val status: AssetHealthStatus = AssetHealthStatus.SAF_ONLY
)

data class SessionState(
    val activeProjectId: String = "",
    val lastProjectPath: String = "",
    val lastProjectSafUri: String = "",
    val safWorkspaceDirUri: String = "",
    val lastScreenId: String = "manager",
    val lastVideoTabIndex: Int = 0,
    val selectedVideoTitleId: String = "",
    val lastSavedTimestampMs: Long = 0L
)

data class DvdProject(
    val id: String = UUID.randomUUID().toString(),
    val name: String = "Untitled_DVD",
    val discLabel: String = "DVD_AUTHOR_STUDIO",
    val mode: ProjectMode = ProjectMode.DVD_VIDEO,
    val outputMode: BuildOutputMode = BuildOutputMode.BOTH,
    val verifyAfterBuild: Boolean = true,
    val capacityPreset: DiscCapacityPreset = DiscCapacityPreset.DVD_5,
    val customCapacityBytes: Long = 4_707_319_808L,
    val createdAtMs: Long = System.currentTimeMillis(),
    val updatedAtMs: Long = System.currentTimeMillis(),
    val albumTitle: String = "",
    val albumArtist: String = "",
    val hybridVideoTs: Boolean = false,
    val dvdaCodec: DvdaAudioCodecOption = DvdaAudioCodecOption.MLP,
    val dvdaMlpStereoDownmix: Boolean = true,
    val dvdaMlpAutoFallback: Boolean = true,
    val safWorkspaceDirUri: String = "",
    val outputFolderUri: String = "",
    val savedFilePath: String = "",
    val videoTitles: List<VideoTitle> = emptyList(),
    val audioTracks: List<AudioTrack> = emptyList(),
    val chapters: List<ChapterEntry> = emptyList(),
    val subtitles: List<SubtitleTrack> = emptyList(),
    val menuConfig: MenuConfig = MenuConfig(),
    val slideshow: SlideshowProjectSpec = SlideshowProjectSpec(),
    val videoDefaults: VideoConversionSettings = VideoConversionSettings(),
    val checkpoint: BuildCheckpoint = BuildCheckpoint(),
    val trackedAssets: List<TrackedAssetRecord> = emptyList()
) {
    fun targetCapacityBytes(): Long = when (capacityPreset) {
        DiscCapacityPreset.CUSTOM -> customCapacityBytes.coerceAtLeast(700_000_000L)
        DiscCapacityPreset.DISC_8CM -> DiscCapacityPreset.DISC_8CM.sizeBytes
        DiscCapacityPreset.DVD_9 -> DiscCapacityPreset.DVD_9.sizeBytes
        DiscCapacityPreset.DVD_5 -> DiscCapacityPreset.DVD_5.sizeBytes
    }
}

enum class JobStatus { IDLE, RUNNING, COMPLETED, CANCELLED, FAILED }

data class BuildQueueState(
    val status: JobStatus = JobStatus.IDLE,
    val taskName: String = "Idle",
    val stageLabel: String = "No active job",
    val currentFile: String = "-",
    val progressPercent: Int = 0,
    val elapsedMs: Long = 0L,
    val etaMs: Long = 0L,
    val warnings: List<String> = emptyList(),
    val errors: List<String> = emptyList(),
    val logLines: List<String> = emptyList(),
    val folderOutputPath: String = "",
    val isoOutputPath: String = "",
    val canResume: Boolean = false
)

data class NavItem(
    val id: String,
    val titleRes: Int,
    val iconRes: Int
)

object Formatters {
    fun formatTimestamp(ms: Long): String {
        val safe = ms.coerceAtLeast(0L)
        val hours = safe / 3600000L
        val minutes = (safe % 3600000L) / 60000L
        val seconds = (safe % 60000L) / 1000L
        val millis = safe % 1000L
        return String.format(Locale.US, "%02d:%02d:%02d.%03d", hours, minutes, seconds, millis)
    }

    fun parseTimestamp(raw: String): Long? {
        val trimmed = raw.trim().replace(',', '.')
        val regex = Regex("""^(\d{1,2}):([0-5]?\d):([0-5]?\d)(?:\.(\d{1,3}))?$""")
        val m = regex.matchEntire(trimmed) ?: return null
        val h = m.groupValues[1].toLong()
        val min = m.groupValues[2].toLong()
        val sec = m.groupValues[3].toLong()
        val msStr = m.groupValues[4].padEnd(3, '0')
        val ms = if (msStr.isBlank()) 0L else msStr.toLong()
        return (h * 3600L + min * 60L + sec) * 1000L + ms
    }

    fun formatBytes(bytes: Long): String {
        val safe = bytes.coerceAtLeast(0L)
        return when {
            safe >= 1073741824L -> String.format(Locale.US, "%.2f GB", safe / 1073741824.0)
            safe >= 1048576L -> String.format(Locale.US, "%.1f MB", safe / 1048576.0)
            safe >= 1024L -> String.format(Locale.US, "%.1f KB", safe / 1024.0)
            else -> "$safe B"
        }
    }

    fun formatDurationShort(ms: Long): String {
        val safe = (ms.coerceAtLeast(0L)) / 1000L
        val h = safe / 3600L
        val m = (safe % 3600L) / 60L
        val s = safe % 60L
        return if (h > 0) String.format(Locale.US, "%d:%02d:%02d", h, m, s)
        else String.format(Locale.US, "%02d:%02d", m, s)
    }
}
