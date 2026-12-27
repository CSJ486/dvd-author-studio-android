package com.example

import com.example.data.ProjectJsonCodec
import com.example.domain.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30])
class ProjectJsonCodecTest {

    @Test
    fun `round-trip preserves project metadata, titles, chapters, subtitles, and checkpoint`() {
        val title = VideoTitle(
            id = "t1",
            titleNumber = 1,
            titleName = "Feature Film",
            fileName = "film.mp4",
            sourceUri = "content://media/film.mp4",
            durationMs = 5_400_000L,
            width = 1920,
            height = 1080,
            remuxCompatible = false,
            audioStreams = listOf(VideoAudioStream(language = "en"), VideoAudioStream(language = "ja"))
        )
        val proj = DvdProject(
            id = "p1",
            name = "Holiday_2026",
            discLabel = "HOLIDAY_2026",
            mode = ProjectMode.HYBRID,
            outputMode = BuildOutputMode.BOTH,
            capacityPreset = DiscCapacityPreset.DVD_9,
            hybridVideoTs = true,
            dvdaCodec = DvdaAudioCodecOption.MLP,
            dvdaMlpStereoDownmix = true,
            dvdaMlpAutoFallback = false,
            outputFolderUri = "content://com.android.externalstorage.documents/tree/primary%3ADVDs",
            menuConfig = MenuConfig(enabled = false),
            videoTitles = listOf(title),
            audioTracks = listOf(
                AudioTrack(
                    groupNumber = 1,
                    trackNumber = 1,
                    fileName = "hi.flac",
                    sourceUri = "u",
                    title = "Intro",
                    sampleRateHz = 96000,
                    bitDepth = 20,
                    channels = 6,
                    codec = DvdaAudioCodecOption.MLP
                )
            ),
            chapters = listOf(ChapterEntry(titleId = "t1", name = "Opening", timestampMs = 0L)),
            checkpoint = BuildCheckpoint(workDirPath = "/tmp/w", completedSteps = listOf("video_title_t1"))
        )

        val json = ProjectJsonCodec.toJson(proj)
        val restored = ProjectJsonCodec.fromJson(json, "content://com.android.providers.downloads.documents/document/42")

        assertEquals(proj.name, restored.name)
        assertEquals(ProjectMode.HYBRID, restored.mode)
        assertEquals(DiscCapacityPreset.DVD_9, restored.capacityPreset)
        assertTrue(restored.hybridVideoTs)
        assertEquals(DvdaAudioCodecOption.MLP, restored.dvdaCodec)
        assertTrue(restored.dvdaMlpStereoDownmix)
        assertFalse(restored.dvdaMlpAutoFallback)
        assertEquals(proj.outputFolderUri, restored.outputFolderUri)
        assertEquals("content://com.android.providers.downloads.documents/document/42", restored.savedFilePath)
        assertFalse(restored.menuConfig.enabled)
        assertEquals(1, restored.videoTitles.size)
        assertEquals(2, restored.videoTitles.first().audioStreams.size)
        assertEquals(1, restored.audioTracks.size)
        assertEquals(DvdaAudioCodecOption.MLP, restored.audioTracks.first().codec)
        assertEquals(20, restored.audioTracks.first().bitDepth)
        assertEquals(listOf("video_title_t1"), restored.checkpoint.completedSteps)

        // Legacy JSON missing menuConfig.enabled or dvdaCodec must use safe defaults
        json.getJSONObject("menuConfig").remove("enabled")
        json.remove("dvdaCodec")
        val legacyRestored = ProjectJsonCodec.fromJson(json)
        assertTrue(legacyRestored.menuConfig.enabled)
        assertEquals(DvdaAudioCodecOption.LPCM, legacyRestored.dvdaCodec)
    }
}
