package com.example

import com.example.domain.AudioTrack
import com.example.domain.DiscCapacityPreset
import com.example.domain.DvdProject
import com.example.domain.MenuConfig
import com.example.domain.ProjectMode
import com.example.domain.ProjectValidator
import com.example.domain.ValidationIssue
import com.example.domain.ValidationSeverity
import com.example.domain.VideoTitle
import com.example.service.BuildDiagnostics
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.FileNotFoundException
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30])
class BuildDiagnosticsTest {

    @Test
    fun `stripAnsi removes terminal color escape sequences`() {
        val raw = "\u001B[31mERROR:\u001B[0m \u001B[1;33mDisk full\u001B[0m"
        assertEquals("ERROR: Disk full", BuildDiagnostics.stripAnsi(raw))
    }

    @Test
    fun `extractRelevantOutput prioritizes error lines over trailing summary lines`() {
        val stderr = """
            frame=10 fps=5 q=2.0 size=100kB
            ERROR: Invalid data found when processing input
            video:1200kB audio:128kB subtitle:0kB other streams:0kB
            global headers:0kB muxing overhead: 1.2%
            Total elapsed: 4.2s
            Goodbye
        """.trimIndent()
        val relevant = BuildDiagnostics.extractRelevantOutput(stderr)
        assertTrue(relevant.contains("Invalid data found when processing input"))
        assertFalse(relevant.contains("Goodbye"))
    }

    @Test
    fun `diagnoseToolFailure classifies common exit codes and tool-specific failures`() {
        val oom = BuildDiagnostics.diagnoseToolFailure("ffmpeg", "Title 1", 137, "Killed")
        assertTrue(oom.cause.contains("memory", ignoreCase = true))
        assertTrue(oom.suggestion.contains("1-Pass", ignoreCase = true))

        val missingBin = BuildDiagnostics.diagnoseToolFailure("dvdauthor", "", 127, "not found")
        assertTrue(missingBin.cause.contains("missing", ignoreCase = true))
        assertTrue(missingBin.suggestion.contains("APK", ignoreCase = true))

        val enospc = BuildDiagnostics.diagnoseToolFailure("ffmpeg", "Title 1", 1, "No space left on device")
        assertTrue(enospc.cause.contains("storage", ignoreCase = true))
        assertTrue(enospc.suggestion.contains("Free up storage", ignoreCase = true))

        val eacces = BuildDiagnostics.diagnoseToolFailure("mkisofs", "disc.iso", 1, "Permission denied")
        assertTrue(eacces.cause.contains("permission", ignoreCase = true))

        val corrupt = BuildDiagnostics.diagnoseToolFailure("ffmpeg", "bad.mp4", 1, "Invalid data found when processing input")
        assertTrue(corrupt.cause.contains("corrupted", ignoreCase = true))

        val unknownEnc = BuildDiagnostics.diagnoseToolFailure("ffmpeg", "Title 1", 1, "Unknown encoder 'libdca'")
        assertTrue(unknownEnc.cause.contains("encoder", ignoreCase = true))

        val badFilter = BuildDiagnostics.diagnoseToolFailure("ffmpeg", "Title 1", 1, "Invalid argument in tinterlace filter")
        assertTrue(badFilter.cause.contains("filter", ignoreCase = true))

        val spu = BuildDiagnostics.diagnoseToolFailure("spumux", "sub.mpg", 1, "WARN: too many colors in palette PNG")
        assertTrue(spu.cause.contains("4 colors", ignoreCase = true))

        val dvdauth = BuildDiagnostics.diagnoseToolFailure("dvdauthor", "VIDEO_TS", 1, "ERR: SCR / audio header mismatch")
        assertTrue(dvdauth.cause.contains("NAV", ignoreCase = true) || dvdauth.cause.contains("audio", ignoreCase = true))

        val dvda = BuildDiagnostics.diagnoseToolFailure("dvda-author", "Audio", 1, "Invalid WAV sample rate")
        assertTrue(dvda.cause.contains("sample rate", ignoreCase = true))

        val mkiso = BuildDiagnostics.diagnoseToolFailure("mkisofs", "out.iso", 255, "Could not find correct 'VIDEO_TS' directory")
        assertTrue(mkiso.cause.contains("VIDEO_TS", ignoreCase = false))
    }

    @Test
    fun `formatThrowable formats exceptions clearly and avoids double wrapping`() {
        val sec = BuildDiagnostics.formatThrowable("Build", SecurityException("SAF revoked"))
        assertTrue(sec.contains("Build failed"))
        assertTrue(sec.contains("permission", ignoreCase = true))
        assertTrue(sec.contains("Fix:"))

        val fnf = BuildDiagnostics.formatThrowable("Import", FileNotFoundException("/missing/file.mp4"))
        assertTrue(fnf.contains("Import failed"))
        assertTrue(fnf.contains("could not be opened", ignoreCase = true))

        val oom = BuildDiagnostics.formatThrowable("Build", OutOfMemoryError("Java heap space"))
        assertTrue(oom.contains("JVM memory", ignoreCase = true))

        val ioSpace = BuildDiagnostics.formatThrowable("Export", IOException("No space left on device"))
        assertTrue(ioSpace.contains("free space", ignoreCase = true))

        val alreadyFormatted = BuildDiagnostics.formatToolFailure("ffmpeg", "Title 1", 1, "No space left on device")
        val wrappedAgain = BuildDiagnostics.formatThrowable("Build", RuntimeException(alreadyFormatted))
        assertEquals(alreadyFormatted, wrappedAgain)
    }

    @Test
    fun `formatIssueLine and formatValidationDialogMessage include actionable suggestions`() {
        val err = ValidationIssue(
            ValidationSeverity.ERROR,
            "Native Tools",
            "Missing ffmpeg",
            "Reinstall the APK."
        )
        val warn = ValidationIssue(
            ValidationSeverity.WARNING,
            "Output Folder",
            "No SAF folder selected",
            "Choose a folder via SAF."
        )
        assertTrue(BuildDiagnostics.formatIssueLine(err).contains("Fix: Reinstall the APK."))
        assertTrue(BuildDiagnostics.formatIssueLine(warn).contains("WARN [Output Folder]"))

        val project = DvdProject(
            capacityPreset = DiscCapacityPreset.CUSTOM,
            customCapacityBytes = 0L,
            videoTitles = listOf(
                VideoTitle(
                    titleNumber = 1,
                    titleName = "Clip",
                    fileName = "clip.mp4",
                    sourceUri = "content://ok/clip.mp4",
                    durationMs = 0L,
                    width = 0,
                    height = 0
                )
            ),
            menuConfig = MenuConfig(enabled = true, buttons = emptyList())
        )
        val result = ProjectValidator.validate(
            project = project,
            missingTools = listOf("ffmpeg"),
            uriReadableCheck = { true },
            fileExistsCheck = { true }
        )
        val dialogMsg = BuildDiagnostics.formatValidationDialogMessage(result)
        assertTrue(dialogMsg.contains("Errors that must be fixed"))
        assertTrue(dialogMsg.contains("Fix:"))
        assertTrue(dialogMsg.contains("Warnings"))
        assertTrue(dialogMsg.contains("Tip:"))
    }

    @Test
    fun `validator enforces new native tool, capacity, menu, metadata, and dvd-audio bounds`() {
        val videoProject = DvdProject(
            capacityPreset = DiscCapacityPreset.CUSTOM,
            customCapacityBytes = 0L,
            menuConfig = MenuConfig(enabled = true, buttons = emptyList()),
            videoTitles = listOf(
                VideoTitle(
                    titleNumber = 1,
                    titleName = "Incomplete",
                    fileName = "incomplete.mp4",
                    sourceUri = "content://ok/incomplete.mp4",
                    durationMs = 0L,
                    width = 0,
                    height = 0
                )
            )
        )
        val vRes = ProjectValidator.validate(
            project = videoProject,
            missingTools = listOf("dvdauthor", "mkisofs"),
            uriReadableCheck = { true },
            fileExistsCheck = { true }
        )
        assertFalse(vRes.canBuild)
        assertTrue(vRes.errors.any { it.section == "Native Tools" && it.message.contains("dvdauthor") })
        assertTrue(vRes.errors.any { it.section == "Disc Capacity" && it.message.contains("0 bytes") })
        assertTrue(vRes.warnings.any { it.section == "DVD Menu" && it.message.contains("no menu buttons") })
        assertTrue(vRes.warnings.any { it.message.contains("duration could not be detected") })
        assertTrue(vRes.warnings.any { it.message.contains("dimensions could not be detected") })

        val badGroupTracks = listOf(
            AudioTrack(
                title = "Bad Group",
                fileName = "t1.wav",
                sourceUri = "content://ok/t1.wav",
                groupNumber = 10,
                trackNumber = 1,
                sampleRateHz = 48000,
                bitDepth = 16,
                channels = 2
            )
        )
        val audioGroupRes = ProjectValidator.validate(
            project = DvdProject(mode = ProjectMode.DVD_AUDIO, audioTracks = badGroupTracks),
            uriReadableCheck = { true },
            fileExistsCheck = { true }
        )
        assertTrue(audioGroupRes.errors.any { it.section == "DVD-Audio" && it.message.contains("groups 1 through 9") })

        val tooManyTracks = (1..100).map { i ->
            AudioTrack(
                title = "Track $i",
                fileName = "t$i.wav",
                sourceUri = "content://ok/t$i.wav",
                groupNumber = 1,
                trackNumber = i,
                sampleRateHz = 48000,
                bitDepth = 16,
                channels = 2
            )
        }
        val audioTrackRes = ProjectValidator.validate(
            project = DvdProject(mode = ProjectMode.DVD_AUDIO, audioTracks = tooManyTracks),
            uriReadableCheck = { true },
            fileExistsCheck = { true }
        )
        assertTrue(audioTrackRes.errors.any { it.section == "DVD-Audio Group 1" && it.message.contains("100 tracks") })
    }

    @Test
    fun `rolling stderr buffer preserves fatal errors and tail across warning floods`() {
        val buf = com.example.nativebridge.RollingStderrBuffer(maxHeadChars = 200, maxErrorChars = 400, maxTailChars = 300)
        buf.appendLine("INFO: dvdauthor starting")
        repeat(400) { i ->
            buf.appendLine("WARN: Audio pts for channel 16 moves backwards by 109 at inoffset 0x${i.toString(16)}; please remultiplex input.")
        }
        buf.appendLine("ERR: Cannot infer pts for VOBU if there is no audio or video and it is the")
        buf.appendLine("STAT: VOBU 95 at 49MB, 1 PGCs")
        val built = buf.build()
        assertTrue(built.contains("INFO: dvdauthor starting"))
        assertTrue(built.contains("ERR: Cannot infer pts for VOBU"))
        assertTrue(built.contains("STAT: VOBU 95 at 49MB, 1 PGCs"))

        val relevant = BuildDiagnostics.extractRelevantOutput(built)
        assertTrue(relevant.contains("ERR: Cannot infer pts for VOBU"))
        assertFalse(relevant.contains("WARN: Audio pts for channel 16"))

        val diag = BuildDiagnostics.diagnoseToolFailure("dvdauthor", "VIDEO_TS authoring", 1, built)
        assertTrue(diag.cause.contains("LPCM", ignoreCase = true))
        assertTrue(diag.suggestion.contains("AC-3", ignoreCase = true))

        val jumpDiag = BuildDiagnostics.diagnoseToolFailure(
            "dvdauthor",
            "VIDEO_TS authoring",
            1,
            "ERR:  Cannot jump to title #2, only 1 exist\nERR:  in VTS pgc 0, <post>"
        )
        assertTrue(jumpDiag.cause.contains("navigation jump", ignoreCase = true))
        assertTrue(jumpDiag.cause.contains("titleset", ignoreCase = true))

        val illegalJumpDiag = BuildDiagnostics.diagnoseToolFailure(
            "dvdauthor",
            "VIDEO_TS authoring",
            1,
            "WARN: Audio pts moves backwards by 12; please remultiplex\nERR:  That form of jumping is not allowed\nERR:  in VMGM pgc 0, <pre>"
        )
        assertTrue(illegalJumpDiag.cause.contains("navigation jump", ignoreCase = true))
        assertFalse(illegalJumpDiag.cause.contains("PTS", ignoreCase = true))
    }
}
