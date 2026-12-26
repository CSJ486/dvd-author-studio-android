package com.example.domain

import java.util.UUID

enum class ProjectMode(val label: String) {
    DVD_VIDEO("DVD-Video (VIDEO_TS)"),
    DVD_AUDIO("DVD-Audio (AUDIO_TS)"),
    HYBRID("Hybrid (VIDEO_TS + AUDIO_TS)")
}

enum class TvStandard(val label: String, val width: Int, val height: Int, val fps: Double, val maxGop: Int) {
    NTSC("NTSC (720×480, 29.97 fps)", 720, 480, 29.97, 18),
    PAL("PAL (720×576, 25 fps)", 720, 576, 25.0, 15)
}

enum class DiscCapacityPreset(val label: String, val sizeBytes: Long) {
    DVD_5("DVD-5 (4.7 GB / 4482 MiB)", 4700000000L),
    DVD_9("DVD-9 (8.5 GB / 8147 MiB)", 8540000000L),
    CUSTOM("Custom Capacity", 4700000000L)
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
    val videoBitrateKbps: Int = 4500,
    val maxBitrateKbps: Int = 8500,
    val gopSize: Int = 15,
    val profileLevel: String = "MP@ML",
    val pixelFormat: String = "yuv420p",
    val frameRateLabel: String = "29.97 fps (NTSC)",
    val scanMode: String = "Progressive",
    val scalingMode: String = "Letterbox",
    val deinterlace: Boolean = false,
    val cropEnabled: Boolean = false,
    val padEnabled: Boolean = true,
    val audioCodec: String = "AC-3",
    val audioChannelLayout: String = "Stereo (2.0)",
    val audioBitrateKbps: Int = 224,
    val audioSampleRateHz: Int = 48000,
    val audioDelayMs: Int = 0,
    val audioNormalize: Boolean = true,
    val audioLanguage: String = "en"
)

data class ChapterEntry(
    val id: String = UUID.randomUUID().toString(),
    val titleId: String,
    val name: String,
    val timestampMs: Long
)

data class SubtitleCue(
    val index: Int,
    val startMs: Long,
    val endMs: Long,
    val text: String
)

data class SubtitleTrack(
    val id: String = UUID.randomUUID().toString(),
    val titleId: String,
    val fileName: String,
    val sourceUri: String,
    val language: String = "en",
    val cues: List<SubtitleCue> = emptyList(),
    val verticalOffsetPx: Int = 24
)

data class VideoTitle(
    val id: String = UUID.randomUUID().toString(),
    val titleNumber: Int,
    val titleName: String,
    val fileName: String,
    val sourceUri: String,
    val durationMs: Long = 0L,
    val fileSizeBytes: Long = 0L,
    val width: Int = 0,
    val height: Int = 0,
    val mimeType: String = "",
    val settings: VideoConversionSettings = VideoConversionSettings()
)

data class AudioTrack(
    val id: String = UUID.randomUUID().toString(),
    val groupNumber: Int = 1,
    val trackNumber: Int = 1,
    val fileName: String,
    val sourceUri: String,
    val title: String,
    val artist: String = "",
    val album: String = "",
    val durationMs: Long = 0L,
    val sampleRateHz: Int = 48000,
    val bitDepth: Int = 24,
    val channels: Int = 2,
    val fileSizeBytes: Long = 0L,
    val format: String = "WAV",
    val mlpExperimental: Boolean = false
)

data class MenuButton(
    val id: String = UUID.randomUUID().toString(),
    val label: String,
    val targetType: String = "TITLE",
    val targetIndex: Int = 1,
    val xPercent: Int = 15,
    val yPercent: Int = 35
)

data class MenuConfig(
    val menuType: String = "Main Menu",
    val templateName: String = "Classic Indigo Title Menu",
    val aspectRatio: String = "16:9",
    val backgroundTitle: String = "DVD Author Studio",
    val backgroundSubtitle: String = "Select a title or audio group",
    val backgroundImageUri: String = "",
    val hasMotionBackground: Boolean = false,
    val buttons: List<MenuButton> = listOf(
        MenuButton(label = "Play All", targetType = "TITLE", targetIndex = 1, xPercent = 12, yPercent = 42),
        MenuButton(label = "Chapters", targetType = "MENU", targetIndex = 2, xPercent = 12, yPercent = 58),
        MenuButton(label = "Audio Groups", targetType = "AUDIO", targetIndex = 1, xPercent = 12, yPercent = 74)
    )
)

data class BuildHistoryItem(
    val id: String = UUID.randomUUID().toString(),
    val timestampMs: Long = System.currentTimeMillis(),
    val projectName: String,
    val outputType: String,
    val outputPath: String,
    val sizeBytes: Long,
    val success: Boolean,
    val note: String
)

data class DvdProject(
    val id: String = UUID.randomUUID().toString(),
    val name: String = "Untitled_DVD",
    val discLabel: String = "DVD_AUTHOR_STUDIO",
    val mode: ProjectMode = ProjectMode.DVD_VIDEO,
    val capacityPreset: DiscCapacityPreset = DiscCapacityPreset.DVD_5,
    val customCapacityBytes: Long = 4700000000L,
    val createdAtMs: Long = System.currentTimeMillis(),
    val updatedAtMs: Long = System.currentTimeMillis(),
    val albumTitle: String = "",
    val albumArtist: String = "",
    val outputFolderUri: String = "",
    val savedFilePath: String = "",
    val videoTitles: List<VideoTitle> = emptyList(),
    val audioTracks: List<AudioTrack> = emptyList(),
    val chapters: List<ChapterEntry> = emptyList(),
    val subtitles: List<SubtitleTrack> = emptyList(),
    val menuConfig: MenuConfig = MenuConfig(),
    val videoDefaults: VideoConversionSettings = VideoConversionSettings()
) {
    fun targetCapacityBytes(): Long =
        if (capacityPreset == DiscCapacityPreset.CUSTOM) customCapacityBytes else capacityPreset.sizeBytes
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
    val outputPath: String = ""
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
        return String.format("%02d:%02d:%02d.%03d", hours, minutes, seconds, millis)
    }

    fun parseTimestamp(raw: String): Long? {
        val trimmed = raw.trim().replace(',', '.')
        val regex = Regex("""^(\d{1,2}):([0-5]\d):([0-5]\d)(?:\.(\d{1,3}))?$""")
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
            safe >= 1073741824L -> String.format("%.2f GB", safe / 1073741824.0)
            safe >= 1048576L -> String.format("%.1f MB", safe / 1048576.0)
            safe >= 1024L -> String.format("%.1f KB", safe / 1024.0)
            else -> "$safe B"
        }
    }

    fun formatDurationShort(ms: Long): String {
        val safe = (ms.coerceAtLeast(0L)) / 1000L
        val h = safe / 3600L
        val m = (safe % 3600L) / 60L
        val s = safe % 60L
        return if (h > 0) String.format("%d:%02d:%02d", h, m, s) else String.format("%02d:%02d", m, s)
    }
}
