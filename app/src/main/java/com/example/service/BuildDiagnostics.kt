package com.example.service

import com.example.domain.ProjectValidationResult
import com.example.domain.ValidationIssue
import java.io.FileNotFoundException
import java.io.IOException
import java.util.Locale

data class DiagnosticMessage(
    val headline: String,
    val cause: String,
    val suggestion: String,
    val detail: String = ""
) {
    fun toFormattedText(): String = buildString {
        appendLine(headline)
        if (cause.isNotBlank()) {
            appendLine("Cause: $cause")
        }
        if (suggestion.isNotBlank()) {
            appendLine("Fix: $suggestion")
        }
        if (detail.isNotBlank()) {
            append("Details: $detail")
        }
    }.trim()
}

/**
 * Translates raw native subprocess failures (FFmpeg, dvdauthor, spumux, dvda-author, mkisofs)
 * and runtime exceptions into clear, actionable error and warning diagnostics.
 */
object BuildDiagnostics {

    private val ANSI_REGEX = Regex("\u001B\\[[;\\d]*[A-Za-z]")
    private val ERROR_LINE_REGEX = Regex(
        """(ERR:|ERROR:|FATAL:|FAIL|invalid|cannot|could not|no such|permission denied|no space|read-only|not found|unknown|unsupported|exceeds|corrupt|mismatch|broken pipe|segmentation fault|killed)""",
        RegexOption.IGNORE_CASE
    )

    private val STRONG_ERROR_LINE_REGEX = Regex(
        """(\bERR:|\bERROR:|\bFATAL:|assertion\s+failed|segmentation\s+fault|\bkilled\b|no\s+space\s+left|read-only\s+file\s+system|permission\s+denied|no\s+such\s+file|unknown\s+encoder|could\s+not\s+find)""",
        RegexOption.IGNORE_CASE
    )

    fun stripAnsi(input: String): String = input.replace(ANSI_REGEX, "")

    /**
     * Picks the most informative lines from combined tool output instead of blindly slicing
     * the tail, which often contains only footer/statistics text.
     */
    fun extractRelevantOutput(stderr: String, stdout: String = "", maxChars: Int = 420): String {
        val cleaned = listOf(stripAnsi(stderr), stripAnsi(stdout))
            .filter { it.isNotBlank() }
            .joinToString("\n")
            .lines()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("... [middle output omitted") }

        if (cleaned.isEmpty()) return ""

        val strongLines = cleaned.filter {
            !it.startsWith("WARN", ignoreCase = true) && STRONG_ERROR_LINE_REGEX.containsMatchIn(it)
        }
        val errorLines = if (strongLines.isNotEmpty()) {
            strongLines
        } else {
            cleaned.filter { ERROR_LINE_REGEX.containsMatchIn(it) }
        }
        val chosen = if (errorLines.isNotEmpty()) {
            errorLines.distinct().takeLast(6)
        } else {
            cleaned.takeLast(6)
        }
        val joined = chosen.joinToString(" | ")
        return if (joined.length > maxChars) joined.takeLast(maxChars) else joined
    }

    fun formatToolFailure(
        toolName: String,
        contextLabel: String,
        exitCode: Int,
        stderr: String,
        stdout: String = "",
        extraNote: String = ""
    ): String = diagnoseToolFailure(toolName, contextLabel, exitCode, stderr, stdout, extraNote)
        .toFormattedText()

    fun diagnoseToolFailure(
        toolName: String,
        contextLabel: String,
        exitCode: Int,
        stderr: String,
        stdout: String = "",
        extraNote: String = ""
    ): DiagnosticMessage {
        val combinedRaw = stripAnsi(listOf(stderr, stdout).filter { it.isNotBlank() }.joinToString("\n"))
        val low = combinedRaw.lowercase(Locale.US)
        val detailBase = extractRelevantOutput(stderr, stdout, maxChars = 360)
        val fullDetail = listOf(detailBase, extraNote.trim()).filter { it.isNotBlank() }.joinToString(" | ")
        val headline = if (contextLabel.isNotBlank()) {
            "$toolName failed on $contextLabel (exit $exitCode)"
        } else {
            "$toolName failed (exit $exitCode)"
        }

        val (cause, suggestion) = when {
            exitCode == 137 || low.contains("out of memory") || low.contains("cannot allocate memory") || low.contains("std::bad_alloc") ->
                "The process ran out of device memory (OOM) or was stopped by Android." to
                    "Close background apps, switch from 2-Pass to 1-Pass encoding, or lower the video bitrate/resolution profile and tap Retry."

            exitCode == 127 || low.contains("not found") && low.contains(".so") ->
                "Required native authoring executable ($toolName) is missing from the app package." to
                    "Reinstall the complete APK containing native libraries for your device ABI."

            exitCode == 126 || (low.contains("permission denied") && (low.contains("exec") || low.contains(".so"))) ->
                "Android blocked execution of the native $toolName binary." to
                    "Verify the app installation is intact and try reinstalling on supported Android storage."

            low.contains("no space left on device") || low.contains("enospc") || low.contains("disk full") ->
                "Device storage ran out of free space during processing." to
                    "Free up storage (recommend at least 3× target disc size), clean temp files in Settings, and tap Retry."

            low.contains("read-only file system") || low.contains("erofs") ->
                "Target output directory is read-only." to
                    "Choose a writable SAF output folder or build inside private app storage."

            low.contains("file too large") || low.contains("efbig") ->
                "Output file exceeded the storage filesystem's single-file limit (typically 4 GiB on FAT32)." to
                    "Switch Output Mode to 'Disc Folder Only' (1 GiB split VOBs) or save to exFAT/internal storage."

            low.contains("permission denied") || low.contains("eacces") ->
                "Storage or file access permission was denied." to
                    "Re-select the source file or re-grant SAF output folder permissions, then Retry."

            low.contains("invalid data found when processing input") || low.contains("moov atom not found") || low.contains("end of file") ->
                "The source media file appears corrupted, truncated, or uses an unsupported container." to
                    "Re-copy or re-encode the source file, or verify it plays completely in a media player before adding it."

            low.contains("no such file or directory") ->
                "An input file, temporary directory, or subtitle/font asset could not be found." to
                    "Check that all source files are still accessible (relink missing assets) and tap Validate before retrying."

            low.contains("unknown encoder") || low.contains("encoder") && low.contains("not found") ->
                "The requested codec encoder is unavailable in the bundled FFmpeg build." to
                    "Switch the audio codec to AC-3 or MP2 (or verify Settings diagnostics) and retry."

            low.contains("no such filter") || low.contains("filter not found") || low.contains("failed to configure input pad") || low.contains("invalid argument") && low.contains("tinterlace") ->
                "An FFmpeg video/audio filter is unavailable or incompatible with this source stream." to
                    "Disable Deinterlace, Loudness Normalization, or switch Interlacing Mode to Progressive, then retry."

            low.contains("could not find correct 'video_ts' directory") ->
                "mkisofs could not locate a valid uppercase VIDEO_TS directory structure." to
                    "Ensure dvdauthor finished cleanly and that VIDEO_TS/VIDEO_TS.IFO exists, then tap Retry."

            toolName.equals("spumux", ignoreCase = true) && (low.contains("color") || low.contains("palette") || low.contains("png")) ->
                "Subtitle/menu overlay PNG exceeded DVD SPU constraints (maximum 4 colors) or could not be decoded." to
                    "Simplify subtitle outline/shadow styling or reduce menu button overlap and retry."

            toolName.equals("dvdauthor", ignoreCase = true) && (low.contains("cannot jump to title") || low.contains("that form of jumping")) ->
                "dvdauthor rejected an illegal VMGM/titleset navigation jump command in dvdauthor.xml." to
                    "Use global 'jump title N;' commands inside VMGM menus/buttons and titleset-local jumps inside each titleset."

            toolName.equals("dvdauthor", ignoreCase = true) && (low.contains("moves backwards") || low.contains("please remultiplex")) ->
                if (low.contains("channel 16") || low.contains("audio[16]") || low.contains("pcm")) {
                    "dvdauthor rejected overlapping LPCM (pcm_dvd) audio timestamps in the multiplexed MPEG-2 stream." to
                        "Switch the title audio codec to AC-3 (48 kHz) in Settings/Titles and retry — AC-3 avoids FFmpeg's LPCM muxer PTS bug."
                } else {
                    "dvdauthor rejected non-monotonic (backwards) audio/video PTS timestamps in the MPEG-2 stream." to
                        "Disable Remux / stream copy or switch audio to AC-3 (48 kHz) so FFmpeg cleanly rebuilds DVD-compliant timestamps."
                }

            toolName.equals("dvdauthor", ignoreCase = true) && (low.contains("audio") || low.contains("vobus") || low.contains("scr") || low.contains("nav")) ->
                "dvdauthor rejected the multiplexed MPEG-2 stream timing, NAV packets, or audio headers." to
                    "Disable Remux / stream copy so FFmpeg cleanly re-encodes the title to DVD-compliant MPEG-2 + 48 kHz audio."

            toolName.equals("dvda-author", ignoreCase = true) && (low.contains("format") || low.contains("sample") || low.contains("header") || low.contains("wav") || low.contains("mlp")) ->
                "dvda-author rejected one of the audio files' format, sample rate, bit depth, or channel layout." to
                    "Confirm tracks use supported DVD-Audio rates (44.1–192 kHz, 16/24-bit) and stay at or below 9.6 Mbps."

            low.contains("unable to find a suitable output format") || low.contains("invalid argument") ->
                "$toolName received invalid encoding arguments or an incompatible output format." to
                    "Run Validate to check bitrate, aspect ratio, TV standard, and codec settings, then adjust and retry."

            else ->
                "$toolName exited with an error before completing this step." to
                    "Review the technical details below, run Validate to inspect settings, and tap Retry or Save Log (SAF) to report."
        }

        return DiagnosticMessage(headline, cause, suggestion, fullDetail)
    }

    fun formatThrowable(stage: String, throwable: Throwable): String {
        val root = when (throwable) {
            is ExceptionInInitializerError -> throwable.cause ?: throwable
            is java.lang.reflect.InvocationTargetException -> throwable.cause ?: throwable
            else -> throwable
        }
        val rawMsg = root.message?.trim().orEmpty()
        // If already formatted by BuildDiagnostics, avoid double-wrapping.
        if (rawMsg.contains("\nCause:") && rawMsg.contains("\nFix:")) {
            return rawMsg
        }
        val (cause, suggestion) = when (root) {
            is SecurityException ->
                "Access permission to a source file or SAF folder was denied or revoked." to
                    "Re-select the source file or tap Choose Folder (SAF) to re-grant access."
            is FileNotFoundException ->
                "A required file could not be opened or no longer exists." to
                    "Verify the source media is still on the device and relink it in Titles/Audio."
            is OutOfMemoryError ->
                "The app ran out of JVM memory while processing images, subtitles, or audio." to
                    "Close background apps, reduce menu/subtitle complexity, and retry."
            is IOException -> {
                val low = rawMsg.lowercase(Locale.US)
                when {
                    low.contains("no space") || low.contains("enospc") ->
                        "Storage ran out of free space." to "Free up disk space and retry."
                    low.contains("read-only") ->
                        "Target folder is read-only." to "Select a writable folder via SAF."
                    else ->
                        "A storage read/write error occurred." to "Check available storage space and SAF folder permissions."
                }
            }
            else ->
                (rawMsg.ifBlank { root.javaClass.simpleName }) to
                    "Run Validate to check project configuration, or export the log to inspect details."
        }
        val detail = if (rawMsg.isNotBlank() && rawMsg != cause) rawMsg.take(400) else ""
        return DiagnosticMessage(
            headline = "$stage failed",
            cause = cause,
            suggestion = suggestion,
            detail = detail
        ).toFormattedText()
    }

    fun formatIssueLine(issue: ValidationIssue): String {
        val prefix = when (issue.severity) {
            com.example.domain.ValidationSeverity.ERROR -> "ERROR"
            com.example.domain.ValidationSeverity.WARNING -> "WARN"
            com.example.domain.ValidationSeverity.INFO -> "INFO"
        }
        return if (issue.suggestion.isNotBlank()) {
            "$prefix [${issue.section}]: ${issue.message}\n  → Fix: ${issue.suggestion}"
        } else {
            "$prefix [${issue.section}]: ${issue.message}"
        }
    }

    fun formatValidationDialogMessage(result: ProjectValidationResult): String = buildString {
        if (result.errors.isNotEmpty()) {
            appendLine("Errors that must be fixed (${result.errors.size}):")
            result.errors.forEachIndexed { idx, issue ->
                appendLine("${idx + 1}. [${issue.section}] ${issue.message}")
                if (issue.suggestion.isNotBlank()) {
                    appendLine("   Fix: ${issue.suggestion}")
                }
            }
        }
        if (result.warnings.isNotEmpty()) {
            if (isNotEmpty()) appendLine()
            appendLine("Warnings (${result.warnings.size}):")
            result.warnings.forEach { issue ->
                appendLine("• [${issue.section}] ${issue.message}")
                if (issue.suggestion.isNotBlank()) {
                    appendLine("  Tip: ${issue.suggestion}")
                }
            }
        }
    }.trim()
}
