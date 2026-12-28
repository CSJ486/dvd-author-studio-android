package com.example

import com.example.service.DvdIsoSupport
import com.example.service.IsoCommandPlan
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.io.File

class DvdIsoSupportTest {

    private lateinit var tempDir: File

    @Before
    fun setUp() {
        tempDir = kotlin.io.path.createTempDirectory("dvd_iso_support_test").toFile()
    }

    @After
    fun tearDown() {
        tempDir.deleteRecursively()
    }

    private fun writeNonEmpty(dir: File, name: String, content: String = "DVD_DATA") {
        dir.mkdirs()
        File(dir, name).writeText(content, Charsets.UTF_8)
    }

    @Test
    fun `buildMkisofsPlan returns Error on empty disc folder instead of falling through to dvd-video`() {
        val isoFile = File(tempDir, "out.iso")
        val plan = DvdIsoSupport.buildMkisofsPlan(
            discOutDir = File(tempDir, "disc").apply { mkdirs() },
            isoFile = isoFile,
            rawVolumeLabel = "my disc",
            expectVideo = false,
            expectAudio = true
        )
        assertTrue(plan is IsoCommandPlan.Error)
        val msg = (plan as IsoCommandPlan.Error).message
        assertTrue("Expected AUDIO_TS explanation, got: $msg", msg.contains("AUDIO_TS"))
    }

    @Test
    fun `buildMkisofsPlan rejects VIDEO_TS with only VIDEO_TS_IFO`() {
        val discDir = File(tempDir, "disc")
        val videoTs = File(discDir, "VIDEO_TS")
        writeNonEmpty(videoTs, "VIDEO_TS.IFO")

        val plan = DvdIsoSupport.buildMkisofsPlan(
            discOutDir = discDir,
            isoFile = File(tempDir, "out.iso"),
            rawVolumeLabel = "TestDVD",
            expectVideo = true,
            expectAudio = false
        )
        assertTrue(plan is IsoCommandPlan.Error)
        val msg = (plan as IsoCommandPlan.Error).message
        assertTrue(msg.contains("VIDEO_TS.BUP"))
        assertTrue(msg.contains("VTS_xx_0.IFO"))
        assertTrue(msg.contains("VTS_xx_1.VOB"))
    }

    @Test
    fun `buildMkisofsPlan picks dvd-video even when empty AUDIO_TS exists`() {
        val discDir = File(tempDir, "disc")
        val videoTs = File(discDir, "VIDEO_TS")
        writeNonEmpty(videoTs, "VIDEO_TS.IFO")
        writeNonEmpty(videoTs, "VIDEO_TS.BUP")
        writeNonEmpty(videoTs, "VTS_01_0.IFO")
        writeNonEmpty(videoTs, "VTS_01_0.BUP")
        writeNonEmpty(videoTs, "VTS_01_1.VOB")
        DvdIsoSupport.ensureEmptyAudioTsForVideo(discDir)

        val isoFile = File(tempDir, "out.iso")
        val plan = DvdIsoSupport.buildMkisofsPlan(
            discOutDir = discDir,
            isoFile = isoFile,
            rawVolumeLabel = "dvd-author studio!",
            expectVideo = true,
            expectAudio = false
        )
        assertTrue(plan is IsoCommandPlan.Ready)
        val ready = plan as IsoCommandPlan.Ready
        assertEquals("-dvd-video", ready.modeFlag)
        assertEquals("DVD_AUTHOR_STUDIO_", ready.volumeLabel)
        assertEquals(
            listOf("-dvd-video", "-V", "DVD_AUTHOR_STUDIO_", "-o", isoFile.absolutePath, discDir.absolutePath),
            ready.args
        )
        assertEquals(
            listOf("-dvd-video", "-V", "DVD_AUTHOR_STUDIO_", "-o", isoFile.absolutePath, "."),
            DvdIsoSupport.buildRelativeMkisofsArgs(ready, isoFile)
        )
    }

    @Test
    fun `buildMkisofsPlan picks dvd-hybrid when both VIDEO_TS and AUDIO_TS are complete`() {
        val discDir = File(tempDir, "disc")
        val videoTs = File(discDir, "VIDEO_TS")
        val audioTs = File(discDir, "AUDIO_TS")
        writeNonEmpty(videoTs, "VIDEO_TS.IFO")
        writeNonEmpty(videoTs, "VIDEO_TS.BUP")
        writeNonEmpty(videoTs, "VTS_01_0.IFO")
        writeNonEmpty(videoTs, "VTS_01_1.VOB")
        writeNonEmpty(audioTs, "AUDIO_TS.IFO")

        val plan = DvdIsoSupport.buildMkisofsPlan(
            discOutDir = discDir,
            isoFile = File(tempDir, "hybrid.iso"),
            rawVolumeLabel = "HYBRID",
            expectVideo = true,
            expectAudio = true
        )
        assertTrue(plan is IsoCommandPlan.Ready)
        assertEquals("-dvd-hybrid", (plan as IsoCommandPlan.Ready).modeFlag)
    }

    @Test
    fun `buildMkisofsPlan picks dvd-audio when only AUDIO_TS is complete`() {
        val discDir = File(tempDir, "disc")
        writeNonEmpty(File(discDir, "AUDIO_TS"), "AUDIO_TS.IFO")

        val plan = DvdIsoSupport.buildMkisofsPlan(
            discOutDir = discDir,
            isoFile = File(tempDir, "audio.iso"),
            rawVolumeLabel = "AUDIO_DISC",
            expectVideo = false,
            expectAudio = true
        )
        assertTrue(plan is IsoCommandPlan.Ready)
        assertEquals("-dvd-audio", (plan as IsoCommandPlan.Ready).modeFlag)
    }

    @Test
    fun `normalizeDiscCasing uppercases lowercase zone folders and filenames`() {
        val discDir = File(tempDir, "disc")
        val lowerVideo = File(discDir, "video_ts")
        writeNonEmpty(lowerVideo, "video_ts.ifo")
        writeNonEmpty(lowerVideo, "vts_01_1.vob")

        DvdIsoSupport.normalizeDiscCasing(discDir)

        assertTrue(File(discDir, "VIDEO_TS/VIDEO_TS.IFO").isFile)
        assertTrue(File(discDir, "VIDEO_TS/VTS_01_1.VOB").isFile)
    }

    @Test
    fun `describeDiscLayout reports files and sizes`() {
        val discDir = File(tempDir, "disc")
        writeNonEmpty(File(discDir, "VIDEO_TS"), "VIDEO_TS.IFO", "12345")

        val desc = DvdIsoSupport.describeDiscLayout(discDir)
        assertTrue(desc.contains("VIDEO_TS/"))
        assertTrue(desc.contains("VIDEO_TS.IFO(5B)"))
    }
}
