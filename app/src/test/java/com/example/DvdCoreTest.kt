package com.example

import com.example.nativebridge.DvdCore
import com.example.nativebridge.XmlMenuButtonInput
import com.example.nativebridge.XmlTitleInput
import org.junit.Assert.*
import org.junit.Test

class DvdCoreTest {

    @Test
    fun `capacity calculator computes valid DVD-5 bitrate and fits flag`() {
        val cap = DvdCore.calculateCapacity(
            capacityCode = 0, // DVD-5
            customBytes = 0L,
            totalVideoSeconds = 3600.0,
            audioKbps = 224,
            subtitleKbps = 32,
            extraAudioZoneBytes = 0L,
            manualVideoKbps = 0
        )
        assertEquals(4707319808L, cap.discBytes)
        assertTrue(cap.recommendedVideoKbps in 7000..9000)
        assertTrue(cap.fitsOnDisc)
    }

    @Test
    fun `dvd audio blocks streams exceeding 9_6 Mbps ceiling`() {
        // 192 kHz * 24-bit * 6 ch = 27.648 Mbps (blocked)
        val blocked = DvdCore.checkAudioCompliance(
            groupCount = 1,
            maxTracksInGroup = 4,
            sampleRateHz = 192000,
            bitsPerSample = 24,
            channels = 6
        )
        assertFalse(blocked.valid)
        assertTrue(blocked.hardBlocked)
        assertTrue(blocked.bitrateBps > 9_600_000L)

        // 96 kHz * 24-bit * 2 ch = 4.608 Mbps (allowed)
        val ok = DvdCore.checkAudioCompliance(
            groupCount = 2,
            maxTracksInGroup = 10,
            sampleRateHz = 96000,
            bitsPerSample = 24,
            channels = 2
        )
        assertTrue(ok.valid)
        assertFalse(ok.hardBlocked)
        assertEquals(4_608_000L, ok.bitrateBps)
    }

    @Test
    fun `chapter interval generator and force_key_frames formatting`() {
        val csv = DvdCore.generateIntervalChapters(185_000L, 60)
        assertEquals("00:00:00.000,00:01:00.000,00:02:00.000,00:03:00.000", csv)

        val keys = DvdCore.buildForceKeyFrames(longArrayOf(0L, 60_000L, 120_500L))
        assertEquals("60.000,120.500", keys)
    }

    @Test
    fun `video transcode and remux arg builders produce expected flags`() {
        val remux = DvdCore.buildVideoTranscodeArgs(
            "/tmp/in.mpg", "/tmp/out.mpg",
            0, 0, 6000, 0, 224, 2,
            pulldown23976 = false, palSpeedup4Pct = false, remuxCopy = true, chaptersCsv = ""
        )
        assertTrue(remux.contains("-c") && remux.contains("copy") && remux.contains("-f") && remux.contains("dvd"))

        val palSpeedup = DvdCore.buildVideoTranscodeArgs(
            "/tmp/film.mkv", "/tmp/out.mpg",
            1, 0, 5500, 0, 224, 2,
            pulldown23976 = false, palSpeedup4Pct = true, remuxCopy = false, chaptersCsv = "60.000"
        )
        assertTrue(palSpeedup.contains("pal-dvd"))
        assertTrue(palSpeedup.any { it.contains("atempo=1.0427083") })
        assertTrue(palSpeedup.contains("-force_key_frames"))
    }

    @Test
    fun `dvdauthor xml escapes special path characters`() {
        val xml = DvdCore.generateDvdAuthorXml(
            destDir = "/data/user/0/A&B\"C",
            tvStdCode = 0,
            aspectCode = 0,
            audioCodecCode = 0,
            menuMpgPath = "/tmp/menu_spu.mpg",
            titles = listOf(XmlTitleInput("/tmp/title1.mpg", "00:00:00.000,00:05:00.000", listOf("en"), listOf("en"))),
            buttons = listOf(XmlMenuButtonInput("Play & Watch", 1, 80, 180, 360, 224))
        )
        assertTrue(xml.contains("A&amp;B&quot;C"))
        assertTrue(xml.contains("Play &amp; Watch"))
        assertTrue(xml.contains("jump title 1;"))
    }

    @Test
    fun `menu spumux xml omits autooutline and matches dvdauthor button names`() {
        val buttons = listOf(
            XmlMenuButtonInput("btn_1", 1, 80, 180, 420, 224),
            XmlMenuButtonInput("btn_2", 2, 80, 268, 420, 312),
            XmlMenuButtonInput("btn_3", 1, 80, 344, 420, 388)
        )
        val spuXml = DvdCore.generateMenuSpumuxXml(0, "/tmp/hi.png", "/tmp/sel.png", buttons)
        val dvdXml = DvdCore.generateDvdAuthorXml(
            destDir = "/tmp/disc",
            tvStdCode = 0,
            aspectCode = 0,
            audioCodecCode = 0,
            menuMpgPath = "/tmp/menu_spu.mpg",
            titles = listOf(XmlTitleInput("/tmp/t1.mpg", "00:00:00.000")),
            buttons = buttons
        )
        assertFalse("spumux XML must not set autooutline when explicit buttons are supplied", spuXml.contains("autooutline"))
        buttons.forEach { b ->
            assertTrue(spuXml.contains("<button name=\"${b.name}\""))
            assertTrue(dvdXml.contains("<button name=\"${b.name}\">"))
        }
    }

    @Test
    fun `dvd video lpcm forces 16-bit pcm_dvd sample format`() {
        val lpcmArgs = DvdCore.buildVideoTranscodeArgs(
            "/tmp/in.mp4", "/tmp/out.mpg",
            0, 0, 5000, 2, 1536, 2,
            pulldown23976 = false, palSpeedup4Pct = false, remuxCopy = false, chaptersCsv = ""
        )
        val cIdx = lpcmArgs.indexOf("-c:a")
        assertTrue(cIdx >= 0 && lpcmArgs[cIdx + 1] == "pcm_dvd")
        val sfIdx = lpcmArgs.indexOf("-sample_fmt")
        assertTrue(sfIdx >= 0 && lpcmArgs[sfIdx + 1] == "s16")
        val afIdx = lpcmArgs.indexOf("-af")
        assertTrue(afIdx >= 0 && lpcmArgs[afIdx + 1].contains("aresample=48000:async=1:first_pts=0"))

        val remuxArgs = DvdCore.buildVideoTranscodeArgs(
            "/tmp/in.mpg", "/tmp/out.mpg",
            0, 0, 5000, 0, 224, 2,
            pulldown23976 = false, palSpeedup4Pct = false, remuxCopy = true, chaptersCsv = ""
        )
        assertTrue(remuxArgs.contains("-fflags") && remuxArgs.contains("+genpts"))
        assertTrue(remuxArgs.contains("-avoid_negative_ts") && remuxArgs.contains("make_zero"))

        val lpcmXml = DvdCore.generateDvdAuthorXml(
            destDir = "/tmp/disc_pcm",
            tvStdCode = 0,
            aspectCode = 0,
            audioCodecCode = 2,
            menuMpgPath = "",
            titles = listOf(
                XmlTitleInput(
                    vobPath = "/tmp/out.mpg",
                    chaptersCsv = "00:00:00.000",
                    audioLangs = listOf("en"),
                    audioCodecCodes = listOf(2)
                )
            ),
            buttons = emptyList()
        )
        assertTrue(lpcmXml.contains("<audio format=\"pcm\" quant=\"16bps\" samplerate=\"48khz\" lang=\"en\"/>"))
    }

    @Test
    fun `dvd audio mlp compliance and ffmpeg args cover 16-20-24 bit, 5ms restart blocks, and 5_1 back`() {
        // 96 kHz / 24-bit / 6ch = 13.824 Mbps raw: allowed for MLP (warns about packing <= 9.6 Mbps)
        val mlpSurround = DvdCore.checkAudioCompliance(
            groupCount = 1,
            maxTracksInGroup = 4,
            sampleRateHz = 96000,
            bitsPerSample = 24,
            channels = 6,
            audioCodecCode = 1
        )
        assertTrue(mlpSurround.valid)
        assertFalse(mlpSurround.hardBlocked)
        assertTrue(mlpSurround.warnings.isNotEmpty())

        // 20-bit valid for MLP, invalid for LPCM
        val mlp20 = DvdCore.checkAudioCompliance(1, 2, 192000, 20, 2, audioCodecCode = 1)
        assertTrue(mlp20.valid)
        val lpcm20 = DvdCore.checkAudioCompliance(1, 2, 96000, 20, 2, audioCodecCode = 0)
        assertFalse(lpcm20.valid)

        // 192 kHz / 6ch always blocked (> 2ch max at 192 kHz)
        val mlp192Surround = DvdCore.checkAudioCompliance(1, 2, 192000, 24, 6, audioCodecCode = 1)
        assertFalse(mlp192Surround.valid)
        assertTrue(mlp192Surround.hardBlocked)

        val args = DvdCore.buildDvdaMlpArgs(
            "/tmp/in.flac", "/tmp/out.mlp",
            sampleRateHz = 96000, bitsPerSample = 20, channels = 6,
            restartIntervalFrames = 6, lossyFallback = true
        )
        assertTrue(args.contains("-c:a") && args[args.indexOf("-c:a") + 1] == "mlp")
        assertTrue(args.contains("-max_interval") && args[args.indexOf("-max_interval") + 1] == "6")
        assertTrue(args.contains("-bits_per_raw_sample") && args[args.indexOf("-bits_per_raw_sample") + 1] == "20")
        assertTrue(args.any { it.contains("channel_layouts=5.1") })
        assertTrue(args.any { it.contains("highpass=f=18") })
    }

    @Test
    fun `dvd video interlacing uses interleave_top, interleave_bottom, and low-fps tinterlace=6`() {
        // Double frame rate 59.94 -> TFF uses interleave_top
        val tffDouble = DvdCore.buildVideoTranscodeArgs(
            "/tmp/60p.mp4", "/tmp/out.mpg",
            tvStdCode = 0, aspectCode = 0, videoKbps = 5000,
            audioCodecCode = 0, audioKbps = 224, audioChannels = 2,
            pulldown23976 = false, palSpeedup4Pct = false, remuxCopy = false,
            chaptersCsv = "", sourceFps = 59.94, scanModeCode = 1, deinterlace = false
        )
        val tffVf = tffDouble[tffDouble.indexOf("-vf") + 1]
        assertTrue(tffVf.contains("pad=720:480"))
        assertTrue(tffVf.contains("setsar=32/27"))
        assertTrue(tffVf.contains("tinterlace=mode=interleave_top"))
        assertTrue(tffDouble.contains("-flags") && tffDouble[tffDouble.indexOf("-flags") + 1] == "+ilme+ildct")
        assertTrue(tffDouble.contains("-top") && tffDouble[tffDouble.indexOf("-top") + 1] == "1")

        // Double frame rate 50.0 PAL -> BFF uses interleave_bottom
        val bffDouble = DvdCore.buildVideoTranscodeArgs(
            "/tmp/50p.mp4", "/tmp/out.mpg",
            tvStdCode = 1, aspectCode = 0, videoKbps = 5000,
            audioCodecCode = 0, audioKbps = 224, audioChannels = 2,
            pulldown23976 = false, palSpeedup4Pct = false, remuxCopy = false,
            chaptersCsv = "", sourceFps = 50.0, scanModeCode = 2, deinterlace = false
        )
        val bffVf = bffDouble[bffDouble.indexOf("-vf") + 1]
        assertTrue(bffVf.contains("pad=720:576"))
        assertTrue(bffVf.contains("setsar=64/45"))
        assertTrue(bffVf.contains("tinterlace=mode=interleave_bottom"))
        assertTrue(bffDouble.contains("-top") && bffDouble[bffDouble.indexOf("-top") + 1] == "0")

        // Low framerate (29.97 / 25 fps) explicit TFF/BFF inserts double-rate fps before interleave_top/bottom
        val tffLow = DvdCore.buildVideoTranscodeArgs(
            "/tmp/29_97p.mp4", "/tmp/out.mpg",
            tvStdCode = 0, aspectCode = 0, videoKbps = 5000,
            audioCodecCode = 0, audioKbps = 224, audioChannels = 2,
            pulldown23976 = false, palSpeedup4Pct = false, remuxCopy = false,
            chaptersCsv = "", sourceFps = 29.97, scanModeCode = 1, deinterlace = false
        )
        val lowVf = tffLow[tffLow.indexOf("-vf") + 1]
        assertTrue(lowVf.contains("fps=60000/1001,tinterlace=mode=interleave_top"))
        assertFalse(lowVf.contains("tinterlace=6"))

        val bffLow = DvdCore.buildVideoTranscodeArgs(
            "/tmp/25p.mp4", "/tmp/out.mpg",
            tvStdCode = 1, aspectCode = 0, videoKbps = 5000,
            audioCodecCode = 0, audioKbps = 224, audioChannels = 2,
            pulldown23976 = false, palSpeedup4Pct = false, remuxCopy = false,
            chaptersCsv = "", sourceFps = 25.0, scanModeCode = 2, deinterlace = false
        )
        val bffLowVf = bffLow[bffLow.indexOf("-vf") + 1]
        assertTrue(bffLowVf.contains("fps=50,tinterlace=mode=interleave_bottom"))
        assertFalse(bffLowVf.contains("tinterlace=6"))

        // Explicit Double Frame Rate (scanModeCode = 3) uses tinterlace=6,setfield=tff
        val x2Args = DvdCore.buildVideoTranscodeArgs(
            "/tmp/25p.mp4", "/tmp/out_x2.mpg",
            tvStdCode = 1, aspectCode = 0, videoKbps = 5000,
            audioCodecCode = 0, audioKbps = 224, audioChannels = 2,
            pulldown23976 = false, palSpeedup4Pct = false, remuxCopy = false,
            chaptersCsv = "", sourceFps = 25.0, scanModeCode = 3, deinterlace = false
        )
        val x2Vf = x2Args[x2Args.indexOf("-vf") + 1]
        assertTrue(x2Vf.contains("tinterlace=6,setfield=tff"))

        // Deinterlace + Interlace (bwdif=mode=send_field doubles fps -> interleave_top)
        val reinterlace = DvdCore.buildVideoTranscodeArgs(
            "/tmp/29_97i.mp4", "/tmp/out.mpg",
            tvStdCode = 0, aspectCode = 0, videoKbps = 5000,
            audioCodecCode = 0, audioKbps = 224, audioChannels = 2,
            pulldown23976 = false, palSpeedup4Pct = false, remuxCopy = false,
            chaptersCsv = "", sourceFps = 29.97, scanModeCode = 1, deinterlace = true
        )
        val reintVf = reinterlace[reinterlace.indexOf("-vf") + 1]
        assertTrue(reintVf.startsWith("bwdif=mode=send_field,"))
        assertTrue(reintVf.contains("tinterlace=mode=interleave_top"))

        // UI helper preview
        assertTrue(DvdCore.describeInterlaceFilter(0, 59.94, 1, false).contains("interleave_top"))
        assertTrue(DvdCore.describeInterlaceFilter(0, 29.97, 2, false).contains("interleave_bottom"))
        assertTrue(DvdCore.describeInterlaceFilter(0, 29.97, 3, false).contains("tinterlace=6"))
        assertEquals("", DvdCore.describeInterlaceFilter(0, 29.97, 0, false))
    }

    @Test
    fun `dvd video ac3 dca and dvd audio mlp use surround chl_out 5_1 for mono or stereo upmix`() {
        val ac3Upmix = DvdCore.buildVideoTranscodeArgs(
            "/tmp/stereo.mp4", "/tmp/ac3_51.mpg",
            tvStdCode = 0, aspectCode = 0, videoKbps = 5000,
            audioCodecCode = 0, audioKbps = 384, audioChannels = 6,
            pulldown23976 = false, palSpeedup4Pct = false, remuxCopy = false,
            chaptersCsv = "", sourceAudioChannels = 2
        )
        assertTrue(ac3Upmix.contains("-af") && ac3Upmix[ac3Upmix.indexOf("-af") + 1] == "surround=chl_out=5.1")
        assertTrue(ac3Upmix.contains("-ac") && ac3Upmix[ac3Upmix.indexOf("-ac") + 1] == "6")

        val dcaUpmix = DvdCore.buildVideoTranscodeArgs(
            "/tmp/mono.mp4", "/tmp/dca_51.mpg",
            tvStdCode = 0, aspectCode = 0, videoKbps = 5000,
            audioCodecCode = 3, audioKbps = 768, audioChannels = 6,
            pulldown23976 = false, palSpeedup4Pct = false, remuxCopy = false,
            chaptersCsv = "", sourceAudioChannels = 1
        )
        assertTrue(dcaUpmix.contains("-c:a") && dcaUpmix[dcaUpmix.indexOf("-c:a") + 1] == "dca")
        assertTrue(dcaUpmix.contains("-strict") && dcaUpmix[dcaUpmix.indexOf("-strict") + 1] == "-2")
        assertTrue(dcaUpmix.contains("-b:a") && dcaUpmix[dcaUpmix.indexOf("-b:a") + 1] == "768k")
        assertTrue(dcaUpmix.contains("-af") && dcaUpmix[dcaUpmix.indexOf("-af") + 1] == "surround=chl_out=5.1")

        val ac3Native51 = DvdCore.buildVideoTranscodeArgs(
            "/tmp/51.mp4", "/tmp/ac3_native.mpg",
            tvStdCode = 0, aspectCode = 0, videoKbps = 5000,
            audioCodecCode = 0, audioKbps = 384, audioChannels = 6,
            pulldown23976 = false, palSpeedup4Pct = false, remuxCopy = false,
            chaptersCsv = "", sourceAudioChannels = 6
        )
        assertFalse(ac3Native51.any { it.contains("surround=chl_out=5.1") })

        val mlpUpmix = DvdCore.buildDvdaMlpArgs(
            "/tmp/stereo.flac", "/tmp/out51.mlp",
            sampleRateHz = 96000, bitsPerSample = 24, channels = 6,
            restartIntervalFrames = 6, lossyFallback = false, sourceChannels = 2
        )
        assertTrue(mlpUpmix.any { it.contains("surround=chl_out=5.1") })

        val mlpNative51 = DvdCore.buildDvdaMlpArgs(
            "/tmp/51.flac", "/tmp/out51_native.mlp",
            sampleRateHz = 96000, bitsPerSample = 24, channels = 6,
            restartIntervalFrames = 6, lossyFallback = false, sourceChannels = 6
        )
        assertFalse(mlpNative51.any { it.contains("surround=chl_out=5.1") })

        val dtsXml = DvdCore.generateDvdAuthorXml(
            destDir = "/tmp/disc",
            tvStdCode = 0,
            aspectCode = 0,
            audioCodecCode = 3,
            menuMpgPath = "",
            titles = listOf(XmlTitleInput("/tmp/dca_51.mpg", "00:00:00.000")),
            buttons = emptyList()
        )
        assertTrue(dtsXml.contains("<audio format=\"dts\" lang=\"en\"/>"))

        val dcaCompliance = DvdCore.checkVideoCompliance(
            tvStdCode = 0, width = 720, height = 480, fps = 29.97,
            videoKbps = 5000, audioCodecCode = 3, audioSampleRateHz = 48000,
            audioKbps = 768, audioChannels = 6, titleCount = 1,
            audioTrackCount = 1, subtitleTrackCount = 0
        )
        assertTrue(dcaCompliance.valid)
        assertTrue(dcaCompliance.warnings.any { it.contains("DCA/DTS") })
    }

    @Test
    fun `4_3 standard aspect ratio enforces -aspect 4_3, DAR, SAR, and dvdauthor xml aspect attribute`() {
        val ntsc43Args = DvdCore.buildVideoTranscodeArgs(
            inputPath = "/tmp/wide.mp4",
            outputPath = "/tmp/out_ntsc_43.mpg",
            tvStdCode = 0,
            aspectCode = 1,
            videoKbps = 5000,
            audioCodecCode = 0,
            audioKbps = 224,
            audioChannels = 2,
            pulldown23976 = false,
            palSpeedup4Pct = false,
            remuxCopy = false,
            chaptersCsv = ""
        )
        assertTrue(ntsc43Args.contains("-aspect") && ntsc43Args[ntsc43Args.indexOf("-aspect") + 1] == "4:3")
        val ntscVf = ntsc43Args[ntsc43Args.indexOf("-vf") + 1]
        assertTrue(ntscVf.contains("setsar=8/9"))
        assertTrue(ntscVf.contains("setdar=4/3"))
        assertFalse(ntscVf.contains("16/9"))

        val pal43Multi = DvdCore.buildVideoTranscodeMultiAudioArgs(
            inputPath = "/tmp/wide.mkv",
            outputPath = "/tmp/out_pal_43.mpg",
            tvStdCode = 1,
            aspectCode = 1,
            fitModeCode = 1, // Cover
            videoKbps = 4500,
            pulldown23976 = false,
            palSpeedup4Pct = false,
            remuxCopy = false,
            chaptersCsv = "",
            audioStreams = listOf(
                com.example.nativebridge.AudioStreamPresetInput(0, 0, 224, 2, 2, 48000, 0, "en", true)
            )
        )
        assertTrue(pal43Multi.contains("-aspect") && pal43Multi[pal43Multi.indexOf("-aspect") + 1] == "4:3")
        val palVf = pal43Multi[pal43Multi.indexOf("-vf") + 1]
        assertTrue(palVf.contains("setsar=16/15"))
        assertTrue(palVf.contains("setdar=4/3"))
        assertTrue(palVf.contains("crop=720:576"))

        val slide43 = DvdCore.buildSlideshowArgs(
            concatListPath = "/tmp/list.txt",
            audioPath = "",
            outputMpgPath = "/tmp/slide_43.mpg",
            tvStdCode = 0,
            aspectCode = 1,
            videoKbps = 4500,
            totalSeconds = 10.0
        )
        assertTrue(slide43.contains("-aspect") && slide43[slide43.indexOf("-aspect") + 1] == "4:3")

        val xml43 = DvdCore.generateDvdAuthorXml(
            destDir = "/tmp/disc43",
            tvStdCode = 1,
            aspectCode = 1,
            audioCodecCode = 0,
            menuMpgPath = "/tmp/menu_43.mpg",
            titles = listOf(XmlTitleInput("/tmp/out_pal_43.mpg", "00:00:00.000")),
            buttons = listOf(XmlMenuButtonInput("btn_1", 1, 80, 180, 420, 224))
        )
        assertTrue(xml43.contains("aspect=\"4:3\""))
        assertFalse(xml43.contains("aspect=\"16:9\""))
    }

    @Test
    fun `configured transcode supports resolution profiles, CBR, VBR 2-pass, and loudnorm`() {
        val halfD1 = DvdCore.buildVideoFitFilter(tvStdCode = 1, aspectCode = 1, fitModeCode = 0, resolutionProfileCode = 2)
        assertTrue(halfD1.contains("pad=352:576"))
        assertTrue(halfD1.contains("setsar=24/11"))
        assertTrue(halfD1.contains("setdar=4/3"))

        val cbrArgs = DvdCore.buildVideoTranscodeConfiguredArgs(
            inputPath = "/tmp/in.mp4",
            outputPath = "/tmp/cbr.mpg",
            tvStdCode = 0,
            aspectCode = 0,
            fitModeCode = 1,
            resolutionProfileCode = 1, // 704x480
            videoKbps = 5200,
            rateControlCode = 1, // CBR
            minBitrateKbps = 2000,
            maxBitrateKbps = 9000,
            bufsizeKbps = 1835,
            passNumber = 1, // ignored for CBR
            passLogPrefix = "/tmp/pass/p",
            audioNormalize = true,
            audioStreams = listOf(com.example.nativebridge.AudioStreamPresetInput(0, 0, 224, 2, 2, 48000, 0, "en", true))
        )
        assertEquals("5200k", cbrArgs[cbrArgs.indexOf("-b:v") + 1])
        assertEquals("5200k", cbrArgs[cbrArgs.indexOf("-minrate") + 1])
        assertEquals("5200k", cbrArgs[cbrArgs.indexOf("-maxrate") + 1])
        assertEquals("1835k", cbrArgs[cbrArgs.indexOf("-bufsize") + 1])
        assertFalse(cbrArgs.contains("-pass"))
        assertTrue(cbrArgs.any { it.contains("crop=704:480") && it.contains("setsar=40/33") })
        assertTrue(cbrArgs.any { it.contains("loudnorm=I=-16:TP=-1.5:LRA=11") })

        val pass1 = DvdCore.buildVideoTranscodeConfiguredArgs(
            inputPath = "/tmp/in.mp4",
            outputPath = "/tmp/vbr.mpg",
            tvStdCode = 1,
            aspectCode = 0,
            fitModeCode = 0,
            resolutionProfileCode = 0,
            videoKbps = 4500,
            rateControlCode = 0, // VBR
            minBitrateKbps = 1500,
            maxBitrateKbps = 8500,
            bufsizeKbps = 1835,
            passNumber = 1,
            passLogPrefix = "/tmp/pass/ffmpeg2pass",
            audioStreams = listOf(com.example.nativebridge.AudioStreamPresetInput(0, 0, 224, 2, 2, 48000, 0, "en", true))
        )
        assertEquals("1", pass1[pass1.indexOf("-pass") + 1])
        assertEquals("/tmp/pass/ffmpeg2pass", pass1[pass1.indexOf("-passlogfile") + 1])
        assertTrue(pass1.contains("-an"))
        assertEquals("null", pass1[pass1.indexOf("-f") + 1])
        assertEquals("/dev/null", pass1.last())

        val pass2 = DvdCore.buildVideoTranscodeConfiguredArgs(
            inputPath = "/tmp/in.mp4",
            outputPath = "/tmp/vbr.mpg",
            tvStdCode = 1,
            aspectCode = 0,
            fitModeCode = 0,
            resolutionProfileCode = 0,
            videoKbps = 4500,
            rateControlCode = 0, // VBR
            minBitrateKbps = 1500,
            maxBitrateKbps = 8500,
            bufsizeKbps = 1835,
            passNumber = 2,
            passLogPrefix = "/tmp/pass/ffmpeg2pass",
            audioStreams = listOf(com.example.nativebridge.AudioStreamPresetInput(0, 0, 224, 2, 2, 48000, 0, "en", true))
        )
        assertEquals("2", pass2[pass2.indexOf("-pass") + 1])
        assertEquals("dvd", pass2[pass2.indexOf("-f") + 1])
        assertEquals("/tmp/vbr.mpg", pass2.last())
    }

    @Test
    fun `25 uniform titles are grouped into a single titleset with valid local jumps`() {
        val titles = (1..25).map { i ->
            XmlTitleInput(
                vobPath = "/tmp/title_${i.toString().padStart(2, '0')}.mpg",
                chaptersCsv = "00:00:00.000",
                audioLangs = listOf("en"),
                audioCodecCodes = listOf(0)
            )
        }
        val xml = DvdCore.generateDvdAuthorXml(
            destDir = "/tmp/disc25",
            tvStdCode = 0,
            aspectCode = 1,
            audioCodecCode = 0,
            menuMpgPath = "",
            titles = titles,
            buttons = emptyList()
        )
        assertEquals(1, "<titleset>".toRegex().findAll(xml).count())
        assertEquals(25, "<pgc>".toRegex().findAll(xml).count())
        assertTrue(xml.contains("<post>jump title 2;</post>"))
        assertTrue(xml.contains("<post>jump title 25;</post>"))
        assertTrue(xml.contains("<post>exit;</post>"))
        assertFalse(xml.contains("call vmgm menu"))
    }

    @Test
    fun `mixed titlesets route cross-titleset jumps via vmgm router and clamp stale menu targets`() {
        val titles = listOf(
            XmlTitleInput("/tmp/t1.mpg", "00:00:00.000", listOf("en"), listOf("en"), listOf(0)),
            XmlTitleInput("/tmp/t2.mpg", "00:00:00.000", listOf("en"), listOf("en"), listOf(0)),
            XmlTitleInput("/tmp/t3.mpg", "00:00:00.000", listOf("ja"), emptyList(), listOf(0))
        )
        val buttons = listOf(
            XmlMenuButtonInput("b1", 1, 10, 10, 100, 40),
            XmlMenuButtonInput("b3", 3, 10, 50, 100, 80),
            XmlMenuButtonInput("bstale", 99, 10, 90, 100, 120)
        )
        val xml = DvdCore.generateDvdAuthorXml(
            destDir = "/tmp/disc_mixed",
            tvStdCode = 0,
            aspectCode = 0,
            audioCodecCode = 0,
            menuMpgPath = "/tmp/menu.mpg",
            titles = titles,
            buttons = buttons
        )
        assertEquals(2, "<titleset>".toRegex().findAll(xml).count())
        assertFalse(xml.contains("jump titleset"))
        assertTrue(xml.contains("<button name=\"b1\">jump title 1;</button>"))
        assertTrue(xml.contains("<button name=\"b3\">jump title 3;</button>"))
        assertTrue(xml.contains("<button name=\"bstale\">jump title 3;</button>"))
        assertTrue(xml.contains("<post>jump title 2;</post>"))
        assertTrue(xml.contains("<post>g0 = 2; call vmgm menu 2;</post>"))
        assertTrue(xml.contains("if (g0 eq 2) jump title 3;"))
        assertTrue(xml.contains("<post>call vmgm menu 1;</post>"))

        val noMenuXml = DvdCore.generateDvdAuthorXml(
            destDir = "/tmp/disc_mixed_nomenu",
            tvStdCode = 0,
            aspectCode = 0,
            audioCodecCode = 0,
            menuMpgPath = "",
            titles = titles,
            buttons = emptyList()
        )
        assertEquals(2, "<titleset>".toRegex().findAll(noMenuXml).count())
        assertFalse(noMenuXml.contains("jump titleset"))
        assertTrue(noMenuXml.contains("if (g0 eq 2) jump title 3;"))
        assertTrue(noMenuXml.contains("jump title 1;\n        </pre>"))
        assertTrue(noMenuXml.contains("<post>g0 = 2; call vmgm menu 1;</post>"))
    }
}
