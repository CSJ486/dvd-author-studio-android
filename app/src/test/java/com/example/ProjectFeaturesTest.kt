package com.example

import com.example.data.ProjectJsonCodec
import com.example.domain.ChapterEntry
import com.example.domain.DvdLanguages
import com.example.domain.DvdProject
import com.example.domain.ProjectValidator
import com.example.domain.SubtitleAlign
import com.example.domain.SubtitleCue
import com.example.domain.SubtitlePosition
import com.example.domain.SubtitleStyle
import com.example.domain.SubtitleTrack
import com.example.domain.TvStandard
import com.example.domain.VideoAudioStream
import com.example.domain.VideoConversionSettings
import com.example.domain.VideoFitMode
import com.example.domain.VideoTitle
import com.example.nativebridge.AudioStreamPresetInput
import com.example.nativebridge.DvdCore
import com.example.nativebridge.ToolRunner
import com.example.nativebridge.XmlSubtitleFrameInput
import com.example.nativebridge.XmlTitleInput
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30])
class ProjectFeaturesTest {

    @Test
    fun `dvd languages registry normalizes ISO 639-2 codes and accepts empty none`() {
        assertEquals("en", DvdLanguages.normalizeCode("eng"))
        assertEquals("id", DvdLanguages.normalizeCode("ind"))
        assertEquals("ja", DvdLanguages.normalizeCode("jpn"))
        assertEquals("fr", DvdLanguages.normalizeCode("fra"))
        assertEquals("fr", DvdLanguages.normalizeCode("fre"))
        assertEquals("", DvdLanguages.normalizeCode("und"))
        assertEquals("", DvdLanguages.normalizeCode(""))
        assertTrue(DvdLanguages.isValidCode(""))
        assertTrue(DvdLanguages.isValidCode("pl"))
        assertFalse(DvdLanguages.isValidCode("english"))
        assertFalse(DvdLanguages.isValidCode("12"))
        assertTrue(DvdLanguages.COMMON_LANGUAGES.size >= 17)
    }

    @Test
    fun `project json round trip preserves subtitle style, multi-audio streams, and fit mode`() {
        val style = SubtitleStyle(
            fontSizeSp = 30f,
            textColorArgb = 0xFFFFEB3B.toInt(),
            outlineColorArgb = 0xFF0D1B2A.toInt(),
            outlineThicknessPx = 4.5f,
            shadowIntensity = 2,
            backgroundOpacity = 60,
            bottomMarginPx = 56,
            horizontalMarginPx = 64,
            lineSpacingMultiplier = 1.4f,
            maxLines = 4,
            autoWrap = true,
            alignment = SubtitleAlign.LEFT,
            position = SubtitlePosition.TOP,
            bold = false,
            italic = true,
            customFontId = "abc12345",
            customFontPath = "/data/user/0/app/files/subtitle_fonts/abc12345_test.ttf",
            customFontName = "StudioSans"
        )
        val proj = DvdProject(
            name = "MultiAudioTest",
            videoDefaults = VideoConversionSettings(
                standard = TvStandard.PAL,
                aspectRatio = "16:9",
                fitMode = VideoFitMode.COVER,
                scalingMode = VideoFitMode.COVER.label
            ),
            videoTitles = listOf(
                VideoTitle(
                    id = "t1",
                    titleNumber = 1,
                    titleName = "Feature Film",
                    fileName = "film.mkv",
                    sourceUri = "content://example/film.mkv",
                    durationMs = 120_000L,
                    sourceSar = "1:1",
                    sourceDar = "16:9",
                    bitrateKbps = 4500,
                    audioStreams = listOf(
                        VideoAudioStream(sourceStreamIndex = 0, originalCodec = "aac", language = "en", codec = "AC-3", channels = 6, sourceChannels = 2, bitrateKbps = 384, isDefault = true),
                        VideoAudioStream(sourceStreamIndex = 1, originalCodec = "ac3", language = "id", codec = "DCA / DTS", channels = 2, sourceChannels = 2, bitrateKbps = 768, delayMs = -200, isDefault = false)
                    )
                )
            ),
            subtitles = listOf(
                SubtitleTrack(
                    id = "s1",
                    titleId = "t1",
                    trackName = "Indonesian Forced",
                    fileName = "id.srt",
                    sourceUri = "content://example/id.srt",
                    language = "id",
                    isDefault = true,
                    isForced = true,
                    syncOffsetMs = 350L,
                    cues = listOf(SubtitleCue(1, 1000L, 4000L, "Halo dunia")),
                    style = style
                )
            )
        )

        val json = ProjectJsonCodec.toJson(proj)
        val decoded = ProjectJsonCodec.fromJson(json)
        assertEquals(VideoFitMode.COVER, decoded.videoDefaults.effectiveFitMode())
        assertEquals(2, decoded.videoTitles.first().audioStreams.size)
        assertEquals("id", decoded.videoTitles.first().audioStreams[1].language)
        assertEquals(-200, decoded.videoTitles.first().audioStreams[1].delayMs)
        assertEquals("16:9", decoded.videoTitles.first().sourceDar)
        val decodedSub = decoded.subtitles.first()
        assertEquals("Indonesian Forced", decodedSub.trackName)
        assertTrue(decodedSub.isForced)
        assertEquals(350L, decodedSub.syncOffsetMs)
        assertEquals(style, decodedSub.style)
    }

    @Test
    fun `ffprobe json parser detects multiple audio streams, subtitle streams, and sar dar`() {
        val sampleJson = """
            {
              "streams": [
                { "index": 0, "codec_type": "video", "codec_name": "h264", "width": 1920, "height": 1080, "r_frame_rate": "24000/1001", "sample_aspect_ratio": "1:1", "display_aspect_ratio": "16:9", "bit_rate": "6000000" },
                { "index": 1, "codec_type": "audio", "codec_name": "aac", "channels": 2, "channel_layout": "stereo", "sample_rate": "48000", "bit_rate": "192000", "tags": { "language": "eng", "title": "English" } },
                { "index": 2, "codec_type": "audio", "codec_name": "ac3", "channels": 6, "channel_layout": "5.1(side)", "sample_rate": "48000", "bit_rate": "384000", "tags": { "language": "ind", "title": "Indonesian 5.1" } },
                { "index": 3, "codec_type": "subtitle", "codec_name": "hdmv_pgs_subtitle", "tags": { "language": "jpn", "title": "Japanese PGS" } }
              ],
              "format": { "duration": "125.5", "bit_rate": "6500000" },
              "chapters": [ { "start_time": "0.0" }, { "start_time": "60.5" } ]
            }
        """.trimIndent()
        val runner = ToolRunner(androidx.test.core.app.ApplicationProvider.getApplicationContext())
        val parsed = runner.parseFfprobeJson(sampleJson)!!
        assertEquals(1920, parsed.width)
        assertEquals(1080, parsed.height)
        assertEquals("1:1", parsed.sourceSar)
        assertEquals("16:9", parsed.sourceDar)
        assertEquals(2, parsed.detectedAudioStreams.size)
        assertEquals("en", parsed.detectedAudioStreams[0].language)
        assertEquals(6, parsed.detectedAudioStreams[1].channels)
        assertEquals(1, parsed.detectedAudioStreams[1].audioIndex)
        assertEquals(1, parsed.detectedSubtitleStreams.size)
        assertTrue(parsed.detectedSubtitleStreams[0].isImageBased)
        assertEquals(2, parsed.chapterTimestampsMs.size)
    }

    @Test
    fun `fit modes produce valid ffmpeg filter expressions for all standards and aspects`() {
        val ntsc169Pad = DvdCore.buildVideoFitFilter(0, 0, VideoFitMode.PAD.code)
        assertTrue(ntsc169Pad.contains("pad=720:480"))
        assertTrue(ntsc169Pad.contains("setsar=32/27"))

        val pal43Cover = DvdCore.buildVideoFitFilter(1, 1, VideoFitMode.COVER.code)
        assertTrue(pal43Cover.contains("crop=720:576"))
        assertTrue(pal43Cover.contains("setsar=16/15"))

        val ntsc43Stretch = DvdCore.buildVideoFitFilter(0, 1, VideoFitMode.STRETCH.code)
        assertTrue(ntsc43Stretch.contains("scale=720:480"))
        assertFalse(ntsc43Stretch.contains("pad="))
        assertFalse(ntsc43Stretch.contains("crop="))
        assertTrue(ntsc43Stretch.contains("setsar=8/9"))
    }

    @Test
    fun `multi-audio transcode and extended xml omit empty language and mark forced spu`() {
        val args = DvdCore.buildVideoTranscodeMultiAudioArgs(
            inputPath = "/tmp/in.mkv",
            outputPath = "/tmp/out.mpg",
            tvStdCode = 0,
            aspectCode = 0,
            videoKbps = 4500,
            fitModeCode = VideoFitMode.PAD.code,
            audioStreams = listOf(
                AudioStreamPresetInput(0, 0, 384, 6, 2, 48000, 0, "en", true),
                AudioStreamPresetInput(1, 3, 768, 2, 2, 48000, 150, "", false)
            ),
            pulldown23976 = false,
            palSpeedup4Pct = false,
            remuxCopy = false,
            chaptersCsv = ""
        )
        assertTrue(args.contains("-map") && args.contains("0:v:0") && args.contains("0:a:1"))
        assertTrue(args.contains("-c:a:0") && args.contains("ac3"))
        assertTrue(args.contains("-c:a:1") && args.contains("dca"))
        assertTrue(args.contains("-strict") && args.contains("-2"))
        assertTrue(args.any { it == "surround=chl_out=5.1" })
        assertTrue(args.any { it.contains("adelay=150:all=1") })

        val xml = DvdCore.generateDvdAuthorXml(
            destDir = "/tmp/disc",
            tvStdCode = 0,
            aspectCode = 0,
            audioCodecCode = 0,
            menuMpgPath = "",
            titles = listOf(
                XmlTitleInput(
                    vobPath = "/tmp/out.mpg",
                    chaptersCsv = "00:00:00.000",
                    audioLangs = listOf("en", ""),
                    subLangs = listOf("id", ""),
                    audioCodecCodes = listOf(0, 3)
                )
            ),
            buttons = emptyList()
        )
        assertTrue(xml.contains("<audio format=\"ac3\" lang=\"en\"/>"))
        assertTrue(xml.contains("<audio format=\"dts\"/>"))
        assertTrue(xml.contains("<subpicture lang=\"id\"/>"))
        assertTrue(xml.contains("<subpicture/>"))

        val spuXml = DvdCore.generateSubtitleSpumuxXml(
            tvStdCode = 1,
            frames = listOf(XmlSubtitleFrameInput(0L, 2000L, "/tmp/s1.png", force = true))
        )
        assertTrue(spuXml.contains("force=\"yes\""))
    }

    @Test
    fun `project validator flags stretch distortion, missing font, missing encoder, and chapter bounds`() {
        val proj = DvdProject(
            videoDefaults = VideoConversionSettings(fitMode = VideoFitMode.STRETCH, scalingMode = VideoFitMode.STRETCH.label),
            videoTitles = listOf(
                VideoTitle(
                    id = "t1",
                    titleNumber = 1,
                    titleName = "Clip",
                    fileName = "clip.mp4",
                    sourceUri = "content://ok/clip.mp4",
                    durationMs = 30_000L,
                    audioStreams = listOf(VideoAudioStream(language = "en", codec = "DCA / DTS", bitrateKbps = 768))
                )
            ),
            chapters = listOf(ChapterEntry(titleId = "t1", name = "Too Late", timestampMs = 45_000L)),
            subtitles = listOf(
                SubtitleTrack(
                    titleId = "t1",
                    fileName = "s.srt",
                    sourceUri = "",
                    language = "en",
                    cues = listOf(SubtitleCue(1, 0L, 2000L, "Hi")),
                    style = SubtitleStyle(customFontId = "missing", customFontPath = "/nonexistent/font.ttf", customFontName = "MissingFont")
                )
            )
        )
        val res = ProjectValidator.validate(
            project = proj,
            availableEncoders = setOf("ac3", "mp2", "pcm_dvd"),
            uriReadableCheck = { true },
            fileExistsCheck = { false }
        )
        assertFalse(res.canBuild) // missing dca encoder
        assertTrue(res.warnings.any { it.message.contains("SAF", ignoreCase = true) })
        assertTrue(res.warnings.any { it.message.contains("Stretch", ignoreCase = true) })
        assertTrue(res.warnings.any { it.message.contains("font", ignoreCase = true) })
        assertTrue(res.warnings.any { it.message.contains("chapter", ignoreCase = true) || it.message.contains("duration", ignoreCase = true) })

        val resWithSaf = ProjectValidator.validate(
            project = proj.copy(outputFolderUri = "content://com.android.externalstorage.documents/tree/primary%3ADVD"),
            availableEncoders = setOf("ac3", "mp2", "pcm_dvd"),
            uriReadableCheck = { true },
            fileExistsCheck = { false }
        )
        assertFalse(resWithSaf.warnings.any { it.section.contains("Output Folder", ignoreCase = true) })
    }

    @Test
    fun `4_3 standard aspect ratio maps to code 1 and round-trips across defaults, menu, and titles`() {
        val settings43 = VideoConversionSettings(aspectRatio = "4:3")
        assertEquals(1, settings43.aspectCode())
        assertEquals(0, VideoConversionSettings(aspectRatio = "16:9").aspectCode())

        val proj = DvdProject(
            name = "Aspect43Test",
            videoDefaults = settings43,
            menuConfig = com.example.domain.MenuConfig(aspectRatio = "4:3"),
            videoTitles = listOf(
                VideoTitle(
                    id = "t43",
                    titleNumber = 1,
                    titleName = "Classic 4:3",
                    fileName = "classic.mp4",
                    sourceUri = "content://ok/classic.mp4",
                    sourceDar = "16:9",
                    remuxCompatible = true,
                    remuxEnabled = false,
                    settings = settings43
                )
            )
        )
        val decoded = ProjectJsonCodec.fromJson(ProjectJsonCodec.toJson(proj))
        assertEquals("4:3", decoded.videoDefaults.aspectRatio)
        assertEquals(1, decoded.videoDefaults.aspectCode())
        assertEquals("4:3", decoded.menuConfig.aspectRatio)
        assertEquals("4:3", decoded.videoTitles.first().settings.aspectRatio)
        assertEquals(1, decoded.videoTitles.first().settings.aspectCode())
    }

    @Test
    fun `video encoding config snapshot, json persistence, and validator enforce dvd settings`() {
        val proj = DvdProject(
            name = "FullSettingsTest",
            outputMode = com.example.domain.BuildOutputMode.ISO_IMAGE,
            videoDefaults = VideoConversionSettings(
                standard = TvStandard.PAL,
                aspectRatio = "4:3",
                fitMode = VideoFitMode.COVER,
                scalingMode = VideoFitMode.COVER.label,
                resolutionProfile = com.example.domain.ResolutionProfile.HALF_D1,
                autoFitBitrate = false,
                videoBitrateKbps = 4200,
                minBitrateKbps = 1500,
                maxBitrateKbps = 8200,
                bufsizeKbps = 1835,
                rateControlMode = "VBR",
                twoPass = true,
                scanMode = "Double Frame Rate (tinterlace=6)",
                deinterlace = false,
                audioNormalize = true,
                audioPreset = com.example.domain.VideoAudioPreset.CINEMA_AC3_51.label
            ),
            videoTitles = listOf(
                VideoTitle(
                    id = "t1",
                    titleNumber = 1,
                    titleName = "Clip",
                    fileName = "clip.mp4",
                    sourceUri = "content://ok/clip.mp4",
                    durationMs = 60_000L,
                    fps = 50.0,
                    fieldOrder = "tt",
                    audioStreams = listOf(VideoAudioStream(codec = "MP2", channels = 6, bitrateKbps = 384))
                )
            )
        )
        val snap = com.example.domain.VideoEncodingConfig.snapshotFrom(proj, recommendedVideoKbps = 7000)
        assertEquals(TvStandard.PAL, snap.standard)
        assertEquals(352, snap.targetWidth)
        assertEquals(576, snap.targetHeight)
        assertEquals(4200, snap.targetVideoBitrateKbps)
        assertEquals(1500, snap.minBitrateKbps)
        assertEquals(8200, snap.maxBitrateKbps)
        assertTrue(snap.twoPass)
        assertEquals(3, snap.scanModeCode)
        assertTrue(snap.audioNormalize)
        assertEquals(com.example.domain.BuildOutputMode.ISO_IMAGE, snap.outputMode)

        // JSON round-trip preserves all new fields
        val decoded = ProjectJsonCodec.fromJson(ProjectJsonCodec.toJson(proj))
        assertEquals(com.example.domain.ResolutionProfile.HALF_D1, decoded.videoDefaults.resolutionProfile)
        assertEquals(1500, decoded.videoDefaults.minBitrateKbps)
        assertEquals(8200, decoded.videoDefaults.maxBitrateKbps)
        assertEquals(1835, decoded.videoDefaults.bufsizeKbps)
        assertEquals(com.example.domain.VideoAudioPreset.CINEMA_AC3_51.label, decoded.videoDefaults.audioPreset)
        assertEquals("tt", decoded.videoTitles.first().fieldOrder)
        assertTrue(decoded.videoTitles.first().isSourceInterlaced)

        // Validator catches tinterlace=6 >61fps error, double-interlacing, MP2 >2ch, and CBR+2-pass
        val cbrBad = proj.copy(
            videoDefaults = proj.videoDefaults.copy(rateControlMode = "CBR", twoPass = true, maxBitrateKbps = 9900)
        )
        val caps = com.example.nativebridge.FfmpegCapabilities(
            encoders = setOf("mpeg2video", "ac3", "mp2", "pcm_dvd"),
            filters = setOf("tinterlace", "bwdif"), // missing loudnorm
            tinterlaceModes = setOf("interleave_top", "interleave_bottom")
        )
        val vRes = ProjectValidator.validate(
            project = cbrBad,
            availableEncoders = caps.encoders,
            uriReadableCheck = { true },
            fileExistsCheck = { true },
            capabilities = caps
        )
        assertFalse(vRes.canBuild)
        assertTrue(vRes.errors.any { it.message.contains("tinterlace=6", ignoreCase = true) || it.message.contains("61", ignoreCase = true) })
        assertTrue(vRes.warnings.any { it.message.contains("loudnorm", ignoreCase = true) })
        assertTrue(vRes.warnings.any { it.message.contains("MP2", ignoreCase = true) })
        assertTrue(vRes.warnings.any { it.message.contains("double-interlac", ignoreCase = true) || it.message.contains("already interlaced", ignoreCase = true) })
        assertTrue(vRes.infos.any { it.message.contains("CBR", ignoreCase = true) })
        assertTrue(vRes.errors.any { it.message.contains("9800", ignoreCase = true) })
    }

    @Test
    fun `tool runner cancel safely interrupts running process and is idempotent`() {
        val ctx = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        val runner = ToolRunner(ctx)
        runner.resetCancel()
        assertFalse(runner.isCancelled())

        // Run a lightweight shell command that sleeps if cancelled, validating zero pipe/thread crashes
        val sh = java.io.File("/bin/sh")
        if (sh.exists()) {
            val starter = Thread {
                Thread.sleep(80L)
                runner.cancelActiveProcess()
                runner.cancelActiveProcess()
            }
            starter.start()
            val res = runner.runBinary(sh, listOf("-c", "echo ready; sleep 5"))
            starter.join(2000L)
            assertTrue(res.cancelled)
        } else {
            runner.markCancelled()
            runner.cancelActiveProcess()
            runner.cancelActiveProcess()
            assertTrue(runner.isCancelled())
        }

        val container = com.example.AppContainer(ctx)
        container.cancelActiveBuild()
        container.cancelActiveBuild()
        assertTrue(container.toolRunner.isCancelled())
    }

    @Test
    fun `removeAudioTrackAt keeps at least one track and promotes replacement default`() {
        val s1 = VideoAudioStream(id = "a1", language = "en", isDefault = true)
        val s2 = VideoAudioStream(id = "a2", language = "ja", isDefault = false)
        val s3 = VideoAudioStream(id = "a3", language = "fr", isDefault = false)

        // Removing the default track promotes the next remaining track to default
        val afterDeleteDefault = com.example.ui.fragments.VideoTitlesTabFragment.removeAudioTrackAt(listOf(s1, s2, s3), 0)
        assertEquals(2, afterDeleteDefault.size)
        assertEquals("a2", afterDeleteDefault[0].id)
        assertTrue(afterDeleteDefault[0].isDefault)
        assertFalse(afterDeleteDefault[1].isDefault)

        // Removing a non-default track leaves the existing default intact
        val afterDeleteNonDefault = com.example.ui.fragments.VideoTitlesTabFragment.removeAudioTrackAt(afterDeleteDefault, 1)
        assertEquals(1, afterDeleteNonDefault.size)
        assertEquals("a2", afterDeleteNonDefault[0].id)
        assertTrue(afterDeleteNonDefault[0].isDefault)

        // Removing the final remaining track is blocked (keeps 1 track)
        val unchanged = com.example.ui.fragments.VideoTitlesTabFragment.removeAudioTrackAt(afterDeleteNonDefault, 0)
        assertEquals(1, unchanged.size)
        assertEquals("a2", unchanged[0].id)
    }

    @Test
    fun `version 1_1_0_4 and libdvdcore version string verification`() {
        val jvmVer = DvdCore.version()
        assertTrue(jvmVer.contains("1.1.0_4"))
    }

    @Test
    fun `probe and video title accurately detect MPEG-1 and MPEG-2 DVD compliance`() {
        val mpeg1Probe = com.example.nativebridge.ProbeResult(
            videoCodec = "mpeg1video",
            width = 352,
            height = 240,
            fps = 29.97,
            audioCodec = "mp2",
            audioSampleRateHz = 48000
        )
        assertTrue(mpeg1Probe.isMpeg1Video)
        assertFalse(mpeg1Probe.isMpeg2Video)
        // MPEG-1 is strictly prohibited from remuxing/keeping as-is; it MUST be encoded to MPEG-2
        assertFalse(mpeg1Probe.isDvdVideoRemuxCompliant(TvStandard.NTSC))

        val mpeg2NtscProbe = com.example.nativebridge.ProbeResult(
            videoCodec = "mpeg2video",
            width = 720,
            height = 480,
            fps = 29.97,
            audioCodec = "ac3",
            audioSampleRateHz = 48000
        )
        assertFalse(mpeg2NtscProbe.isMpeg1Video)
        assertTrue(mpeg2NtscProbe.isMpeg2Video)
        assertTrue(mpeg2NtscProbe.isDvdVideoRemuxCompliant(TvStandard.NTSC))
        assertFalse(mpeg2NtscProbe.isDvdVideoRemuxCompliant(TvStandard.PAL))

        val mpeg2PalProbe = com.example.nativebridge.ProbeResult(
            videoCodec = "mpeg2",
            width = 720,
            height = 576,
            fps = 25.0,
            audioCodec = "mp2",
            audioSampleRateHz = 48000
        )
        assertTrue(mpeg2PalProbe.isMpeg2Video)
        assertTrue(mpeg2PalProbe.isDvdVideoRemuxCompliant(TvStandard.PAL))

        val vobTitle = VideoTitle(
            titleNumber = 1,
            titleName = "Track01",
            fileName = "VTS_01_1.VOB",
            sourceUri = "file:///tmp/VTS_01_1.VOB",
            sourceVideoCodec = "mpeg2video",
            remuxCompatible = true,
            remuxEnabled = true
        )
        assertTrue(vobTitle.isDvdFormatFile)
        assertTrue(vobTitle.isMpeg2Video)
        assertFalse(vobTitle.isMpeg1Video)

        val mpeg1Title = VideoTitle(
            titleNumber = 2,
            titleName = "OldClip",
            fileName = "clip.mpg",
            sourceUri = "file:///tmp/clip.mpg",
            sourceVideoCodec = "mpeg1video",
            remuxCompatible = false,
            remuxEnabled = false
        )
        assertTrue(mpeg1Title.isDvdFormatFile)
        assertTrue(mpeg1Title.isMpeg1Video)
        assertFalse(mpeg1Title.isMpeg2Video)

        val proj = DvdProject(
            name = "MpegCodecTest",
            videoTitles = listOf(vobTitle, mpeg1Title)
        )
        val validation = ProjectValidator.validate(proj)
        assertTrue(validation.warnings.any { it.message.contains("MPEG-1") } || validation.issues.any { it.message.contains("MPEG-1") })
        assertTrue(validation.issues.any { it.message.contains("MPEG-2 DVD format detected") })
    }

    @Test
    fun `suggestNextIsoName increments name index correctly`() {
        val takenSet = mutableSetOf("dvdfiles.iso", "dvdfiles(1).iso")

        val next1 = com.example.service.DvdIsoSupport.suggestNextIsoName("dvdfiles") { name ->
            takenSet.contains("$name.iso")
        }
        assertEquals("dvdfiles(2)", next1)

        val next2 = com.example.service.DvdIsoSupport.suggestNextIsoName("dvdfiles(1)") { name ->
            takenSet.contains("$name.iso")
        }
        assertEquals("dvdfiles(2)", next2)

        val fresh = com.example.service.DvdIsoSupport.suggestNextIsoName("my_movie") { false }
        assertEquals("my_movie(1)", fresh)
    }

    @Test
    fun `checkIsoCollision returns existing collision and suggested rename`() {
        val tempDir = java.io.File.createTempFile("iso_test", "_dir").apply {
            delete()
            mkdirs()
        }
        try {
            val existingIso = java.io.File(tempDir, "DVD_Project.iso").apply {
                writeBytes(ByteArray(2048))
            }
            val collision = com.example.service.DvdIsoSupport.checkIsoCollision(
                outputDir = tempDir,
                projectName = "DVD_Project"
            )
            assertTrue(collision.exists)
            assertEquals("DVD_Project.iso", collision.existingName)
            assertEquals("DVD_Project(1)", collision.suggestedRename)
            assertEquals(2048L, collision.existingSizeBytes)

            val noCollision = com.example.service.DvdIsoSupport.checkIsoCollision(
                outputDir = tempDir,
                projectName = "NonExistent"
            )
            assertFalse(noCollision.exists)
            assertEquals("NonExistent", noCollision.suggestedRename)
        } finally {
            tempDir.deleteRecursively()
        }
    }
}
