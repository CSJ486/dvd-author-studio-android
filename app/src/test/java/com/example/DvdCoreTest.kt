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
}
