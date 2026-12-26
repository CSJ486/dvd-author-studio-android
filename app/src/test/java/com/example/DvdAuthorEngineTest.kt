package com.example

import com.example.data.DvdXmlGenerator
import com.example.data.IsoBuilderAndValidator
import com.example.data.SrtParser
import com.example.domain.*
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class DvdAuthorEngineTest {

    @Test
    fun timestamp_roundTrip_andParsing() {
        val ms = Formatters.parseTimestamp("01:02:03.456")
        assertEquals(3723456L, ms)
        assertEquals("01:02:03.456", Formatters.formatTimestamp(ms!!))
        assertNull(Formatters.parseTimestamp("invalid"))
    }

    @Test
    fun videoSettings_validation_enforcesDvdCeiling() {
        val bad = VideoConversionSettings(videoBitrateKbps = 9000, maxBitrateKbps = 9800, audioBitrateKbps = 448)
        val issues = ValidationEngine.validateVideoSettings("T1", bad)
        assertTrue(issues.any { it.severity == ValidationSeverity.ERROR && it.message.contains("10.08 Mbps") })
    }

    @Test
    fun dvdAudio_validation_rejects192kHzSurround() {
        val bad = AudioTrack(
            fileName = "song.wav",
            sourceUri = "",
            title = "HighRes",
            sampleRateHz = 192000,
            bitDepth = 24,
            channels = 6,
            format = "WAV"
        )
        val issues = ValidationEngine.validateAudioTrack(bad)
        assertTrue(issues.any { it.severity == ValidationSeverity.ERROR && it.message.contains("at most 2 channels") })
    }

    @Test
    fun srtParser_parsesAndGeneratesSpumuxXml() {
        val raw = """
            1
            00:00:01,000 --> 00:00:04,500
            Hello DVD World

            2
            00:00:05,000 --> 00:00:07,200
            Line one
            Line two
        """.trimIndent()
        val cues = SrtParser.parse(raw)
        assertEquals(2, cues.size)
        assertEquals("Hello DVD World", cues[0].text)
        val spu = SrtParser.toSpumuxXml(
            SubtitleTrack(titleId = "t1", fileName = "en.srt", sourceUri = "", cues = cues),
            720, 480
        )
        assertTrue(spu.contains("format=\"NTSC\""))
        assertTrue(spu.contains("en.srt"))
    }

    @Test
    fun xmlAndIso9660_buildAndValidate() {
        val tmp = File(System.getProperty("java.io.tmpdir"), "dvd_iso_test_${System.currentTimeMillis()}")
        tmp.mkdirs()
        try {
            val xml = File(tmp, "dvdauthor.xml")
            val project = DvdProject(name = "TestDisc", discLabel = "TEST_DISC", mode = ProjectMode.DVD_VIDEO)
            xml.writeText(DvdXmlGenerator.generateDvdAuthorXml(project))
            val isoFile = File(tmp, "test.iso")
            val len = IsoBuilderAndValidator.buildIso9660Archive(
                volumeLabelRaw = project.discLabel,
                sourceFiles = listOf(xml),
                outputIso = isoFile,
                hasVideoTs = true,
                hasAudioTs = false
            ) { _, _ -> }
            assertTrue(len >= 24L * 2048L)
            val valRes = IsoBuilderAndValidator.validateIsoFile(isoFile)
            assertTrue("Expected valid ISO CD001 volume", valRes.isValidVolume)
            assertEquals("TEST_DISC", valRes.volumeId)
            assertTrue(valRes.containsVideoTs)
        } finally {
            tmp.deleteRecursively()
        }
    }
}
