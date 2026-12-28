package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.data.AssetTracker
import com.example.data.ProjectJsonCodec
import com.example.data.ProjectRepository
import com.example.domain.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30])
class ProjectManagementTest {

    @Test
    fun `asset tracker syncs, verifies statuses, and relinks across all asset kinds`() {
        val project = DvdProject(
            id = "proj_assets",
            name = "AssetTest",
            videoTitles = listOf(
                VideoTitle(
                    id = "v1",
                    titleNumber = 1,
                    titleName = "Clip 1",
                    fileName = "clip1.mp4",
                    sourceUri = "content://saf/video1",
                    localCachedPath = "/cache/clip1.mp4",
                    fileSizeBytes = 1024L
                )
            ),
            audioTracks = listOf(
                AudioTrack(
                    id = "a1",
                    groupNumber = 1,
                    trackNumber = 1,
                    fileName = "song.wav",
                    sourceUri = "content://saf/audio1",
                    localCachedPath = "",
                    title = "Song",
                    fileSizeBytes = 2048L
                )
            ),
            subtitles = listOf(
                SubtitleTrack(
                    id = "s1",
                    titleId = "v1",
                    fileName = "subs.srt",
                    sourceUri = "content://saf/sub1"
                )
            ),
            menuConfig = MenuConfig(
                backgroundImageUri = "content://saf/menu_bg",
                backgroundMusicUri = "content://saf/menu_music"
            ),
            slideshow = SlideshowProjectSpec(
                imageUris = listOf("content://saf/slide0"),
                backgroundMusicUri = "content://saf/slide_music"
            )
        )

        val synced = AssetTracker.syncTrackedAssets(project, nowMs = 1000L)
        assertEquals(7, synced.size)
        assertEquals(
            setOf(
                AssetKind.VIDEO,
                AssetKind.AUDIO,
                AssetKind.SUBTITLE,
                AssetKind.MENU_IMAGE,
                AssetKind.MENU_AUDIO,
                AssetKind.SLIDESHOW_IMAGE,
                AssetKind.SLIDESHOW_AUDIO
            ),
            synced.map { it.kind }.toSet()
        )

        val verified = AssetTracker.verifyAssets(
            project = project.copy(trackedAssets = synced),
            uriReadableCheck = { uri -> uri == "content://saf/video1" || uri == "content://saf/menu_bg" },
            fileSizeCheck = { path -> if (path == "/cache/clip1.mp4") 1024L else 0L },
            nowMs = 2000L
        )
        assertEquals(7, verified.totalCount)
        assertEquals(2, verified.readyCount)
        assertEquals(5, verified.missingCount)
        assertEquals(3072L, verified.totalTrackedBytes)

        val videoRec = verified.assets.first { it.kind == AssetKind.VIDEO }
        val audioRec = verified.assets.first { it.kind == AssetKind.AUDIO }
        assertEquals(AssetHealthStatus.READY, videoRec.status)
        assertEquals(AssetHealthStatus.MISSING, audioRec.status)

        // Relink missing audio track via SAF
        val relinked = AssetTracker.relinkAsset(
            project = project.copy(trackedAssets = verified.assets),
            targetAsset = audioRec,
            newUri = "content://saf/audio1_relinked",
            newDisplayName = "song_hq.flac",
            newCachedPath = "/cache/song_hq.flac",
            newSizeBytes = 4096L,
            nowMs = 3000L
        )
        assertEquals("content://saf/audio1_relinked", relinked.audioTracks.first().sourceUri)
        assertEquals("song_hq.flac", relinked.audioTracks.first().fileName)
        val relinkedRec = relinked.trackedAssets.first { it.kind == AssetKind.AUDIO }
        assertEquals(AssetHealthStatus.READY, relinkedRec.status)
        assertEquals(4096L, relinkedRec.sizeBytes)

        // Relink slideshow image
        val slideRec = verified.assets.first { it.kind == AssetKind.SLIDESHOW_IMAGE }
        val relinkedSlide = AssetTracker.relinkAsset(
            project = relinked,
            targetAsset = slideRec,
            newUri = "content://saf/slide0_new",
            newDisplayName = "photo_new.jpg"
        )
        assertEquals("content://saf/slide0_new", relinkedSlide.slideshow.imageUris.first())
    }

    @Test
    fun `json codec v3 preserves safWorkspaceDirUri and trackedAssets`() {
        val asset = TrackedAssetRecord(
            id = "video_v1",
            kind = AssetKind.VIDEO,
            refId = "v1",
            displayName = "movie.mp4",
            sourceUri = "content://saf/movie",
            cachedPath = "/tmp/movie.mp4",
            sizeBytes = 55_000L,
            addedAtMs = 111L,
            lastVerifiedMs = 222L,
            status = AssetHealthStatus.READY
        )
        val proj = DvdProject(
            id = "p_v3",
            name = "SafProject",
            safWorkspaceDirUri = "content://com.android.externalstorage.documents/tree/primary%3ADVD_Workspace",
            trackedAssets = listOf(asset)
        )

        val json = ProjectJsonCodec.toJson(proj)
        assertEquals(3, json.getInt("schemaVersion"))
        val restored = ProjectJsonCodec.fromJson(json)
        assertEquals(proj.safWorkspaceDirUri, restored.safWorkspaceDirUri)
        assertEquals(1, restored.trackedAssets.size)
        assertEquals(asset.displayName, restored.trackedAssets.first().displayName)
        assertEquals(AssetHealthStatus.READY, restored.trackedAssets.first().status)
    }

    @Test
    fun `repository persists session state and resets active project cleanly`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val repo = ProjectRepository(context)

        val workspaceTree = "content://com.android.externalstorage.documents/tree/primary%3ADVD_Proj"
        repo.setSafWorkspaceDirUri(workspaceTree)
        repo.saveSessionState(
            repo.getSessionState().copy(
                activeProjectId = "p_session",
                lastScreenId = "dvd_video",
                lastVideoTabIndex = 2,
                selectedVideoTitleId = "vt_9",
                lastSavedTimestampMs = 99999L
            )
        )

        val loadedSession = repo.getSessionState()
        assertEquals("p_session", loadedSession.activeProjectId)
        assertEquals(workspaceTree, loadedSession.safWorkspaceDirUri)
        assertEquals("dvd_video", loadedSession.lastScreenId)
        assertEquals(2, loadedSession.lastVideoTabIndex)
        assertEquals("vt_9", loadedSession.selectedVideoTitleId)
        assertEquals(99999L, loadedSession.lastSavedTimestampMs)

        // Prepare a dirty checkpoint directory on disk
        val staleWorkDir = File(repo.tempDir, "stale_job_dir").apply {
            mkdirs()
            File(this, "partial.vob").writeText("partial")
        }
        assertTrue(staleWorkDir.exists())

        val dirty = DvdProject(
            id = "p_session",
            name = "MyTestDisc",
            mode = ProjectMode.DVD_VIDEO,
            safWorkspaceDirUri = workspaceTree,
            outputFolderUri = "content://com.android.externalstorage.documents/tree/primary%3ADVD_Out",
            savedFilePath = "content://com.android.externalstorage.documents/document/42",
            videoTitles = listOf(VideoTitle(id = "vt_9", titleNumber = 1, titleName = "Intro", fileName = "intro.mp4", sourceUri = "content://saf/intro")),
            chapters = listOf(ChapterEntry(titleId = "vt_9", name = "Ch1", timestampMs = 0L)),
            subtitles = listOf(SubtitleTrack(titleId = "vt_9", fileName = "en.srt", sourceUri = "content://saf/en.srt")),
            menuConfig = MenuConfig(enabled = false, backgroundImageUri = "content://saf/bg"),
            slideshow = SlideshowProjectSpec(imageUris = listOf("content://saf/s1")),
            checkpoint = BuildCheckpoint(
                workDirPath = staleWorkDir.absolutePath,
                completedSteps = listOf("video_title_vt_9")
            )
        )

        // Reset keeping SAF links
        val resetKeepSaf = repo.createResetProject(dirty, clearSafFolders = false)
        assertFalse(staleWorkDir.exists())
        assertTrue(resetKeepSaf.videoTitles.isEmpty())
        assertTrue(resetKeepSaf.audioTracks.isEmpty())
        assertTrue(resetKeepSaf.chapters.isEmpty())
        assertTrue(resetKeepSaf.subtitles.isEmpty())
        assertTrue(resetKeepSaf.trackedAssets.isEmpty())
        assertTrue(resetKeepSaf.checkpoint.completedSteps.isEmpty())
        assertTrue(resetKeepSaf.menuConfig.enabled)
        assertEquals(workspaceTree, resetKeepSaf.safWorkspaceDirUri)
        assertEquals(dirty.outputFolderUri, resetKeepSaf.outputFolderUri)

        // Reset clearing SAF links as well
        val resetClearSaf = repo.createResetProject(dirty, clearSafFolders = true)
        assertEquals("", resetClearSaf.safWorkspaceDirUri)
        assertEquals("", resetClearSaf.outputFolderUri)
        assertEquals("", resetClearSaf.savedFilePath)
        assertEquals("", repo.getSafWorkspaceDirUri())
    }

    @Test
    fun `repository uses fast internal filesDir for staging instead of Android data and cleans temp caches`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val repo = ProjectRepository(context)

        assertFalse(repo.outputDir.absolutePath.contains("Android/data"))
        assertTrue(repo.outputDir.startsWith(context.filesDir))
        assertTrue(repo.tempDir.startsWith(context.cacheDir))

        val dummyTemp = File(repo.tempDir, "temp_job/stage.bin").apply {
            parentFile?.mkdirs()
            writeBytes(ByteArray(256))
        }
        assertTrue(dummyTemp.exists())
        val freed = repo.clearTempFiles()
        assertTrue(freed >= 256L)
        assertFalse(dummyTemp.exists())
    }
}
