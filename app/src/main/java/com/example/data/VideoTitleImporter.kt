package com.example.data

import android.content.ContentResolver
import android.content.Intent
import android.net.Uri
import com.example.AppContainer
import com.example.domain.ChapterEntry
import com.example.domain.DvdLanguages
import com.example.domain.VideoAudioStream
import com.example.domain.VideoTitle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

data class VideoImportBatchResult(
    val addedTitles: List<VideoTitle>,
    val addedChapters: List<ChapterEntry>,
    val failedImports: List<String>,
    val skippedLimitReached: Boolean
)

/**
 * Shared video title import helper used by both VideoTitlesTabFragment and ChaptersFragment
 * so imported videos behave identically (probing, MPEG-1/MPEG-2 compliance, audio streams,
 * and embedded chapter markers).
 */
object VideoTitleImporter {

    suspend fun importVideos(
        app: AppContainer,
        resolver: ContentResolver,
        uris: List<Uri>
    ): VideoImportBatchResult {
        val cur = app.project.value
        val remainingSlots = (99 - cur.videoTitles.size).coerceAtLeast(0)
        if (remainingSlots == 0) {
            return VideoImportBatchResult(emptyList(), emptyList(), emptyList(), skippedLimitReached = true)
        }
        val toImport = uris.take(remainingSlots)
        val addedTitles = mutableListOf<VideoTitle>()
        val addedChapters = mutableListOf<ChapterEntry>()
        val failedImports = mutableListOf<String>()
        val probeDir = File(app.repository.tempDir, "probed_sources").apply { mkdirs() }

        withContext(Dispatchers.IO) {
            toImport.forEachIndexed { idx, uri ->
                runCatching {
                    resolver.takePersistableUriPermission(
                        uri, Intent.FLAG_GRANT_READ_URI_PERMISSION
                    )
                }
                val name = runCatching {
                    app.storage.getDisplayName(uri, "title_${cur.videoTitles.size + idx + 1}.mp4")
                }.getOrDefault("title_${cur.videoTitles.size + idx + 1}.mp4")

                try {
                    val staged = app.storage.resolveOrCopyToWorkFile(uri.toString(), probeDir, name)
                    val probe = app.toolRunner.probeMediaFile(staged)
                    val tvStd = cur.videoDefaults.standard
                    val ext = name.substringAfterLast('.', "").lowercase(Locale.US)
                    val isDvdFormat = ext in setOf("vob", "mpg", "mpeg")
                    val isMpeg1 = probe.isMpeg1Video
                    val isMpeg2 = probe.isMpeg2Video
                    val remuxOk = !isMpeg1 && probe.isDvdVideoRemuxCompliant(tvStd)
                    val titleNum = cur.videoTitles.size + addedTitles.size + 1

                    val defaultCodecLabel = cur.videoDefaults.audioCodec
                    val defaultKbps = cur.videoDefaults.effectiveAudioBitrateKbps()
                    val initialAudio = if (probe.detectedAudioStreams.isNotEmpty()) {
                        probe.detectedAudioStreams.take(8).mapIndexed { aIdx, det ->
                            val normalizedLang = DvdLanguages.normalizeCode(det.language).ifBlank {
                                cur.videoDefaults.audioLanguage.ifBlank { "en" }
                            }
                            val targetCh = when {
                                det.channels >= 6 -> 6
                                det.channels == 1 -> 1
                                else -> 2
                            }
                            VideoAudioStream(
                                sourceStreamIndex = det.audioIndex,
                                originalCodec = det.codec,
                                language = normalizedLang,
                                codec = defaultCodecLabel,
                                channels = targetCh,
                                sourceChannels = det.channels.coerceAtLeast(1),
                                sampleRateHz = 48000,
                                bitrateKbps = if (defaultCodecLabel.contains("LPCM", ignoreCase = true)) {
                                    if (targetCh <= 1) 768 else 1536
                                } else defaultKbps,
                                durationMs = if (det.durationMs > 0L) det.durationMs else probe.durationMs,
                                isDefault = (aIdx == 0)
                            )
                        }
                    } else {
                        listOf(
                            VideoAudioStream(
                                sourceStreamIndex = 0,
                                originalCodec = probe.audioCodec,
                                language = DvdLanguages.normalizeCode(cur.videoDefaults.audioLanguage).ifBlank { "en" },
                                codec = defaultCodecLabel,
                                channels = cur.videoDefaults.audioChannelsInt(),
                                sourceChannels = probe.audioChannels.coerceAtLeast(1),
                                sampleRateHz = 48000,
                                bitrateKbps = defaultKbps,
                                durationMs = probe.durationMs,
                                isDefault = true
                            )
                        )
                    }

                    val targetAspectShort = if (cur.videoDefaults.aspectCode() == 1) "4:3" else "16:9"
                    val aspectMatches = probe.sourceDar.isNotBlank() && probe.sourceDar.startsWith(targetAspectShort)
                    val title = VideoTitle(
                        titleNumber = titleNum,
                        titleName = name.substringBeforeLast('.').ifBlank { "Title $titleNum" },
                        fileName = name,
                        sourceUri = uri.toString(),
                        localCachedPath = staged.absolutePath,
                        durationMs = probe.durationMs,
                        fileSizeBytes = staged.length(),
                        width = probe.width,
                        height = probe.height,
                        fps = probe.fps,
                        avgFps = probe.avgFps,
                        fieldOrder = probe.fieldOrder,
                        timeBase = probe.timeBase,
                        sourceSar = probe.sourceSar,
                        sourceDar = probe.sourceDar,
                        bitrateKbps = probe.bitrateKbps,
                        sourceVideoCodec = probe.videoCodec,
                        sourceAudioCodec = probe.audioCodec,
                        sourceAudioRateHz = probe.audioSampleRateHz,
                        detectedAudioStreams = probe.detectedAudioStreams,
                        detectedSubtitleStreams = probe.detectedSubtitleStreams,
                        audioStreams = initialAudio,
                        remuxCompatible = remuxOk,
                        remuxEnabled = !isMpeg1 && remuxOk && ((isDvdFormat && isMpeg2) || (aspectMatches && cur.videoDefaults.preferRemux && initialAudio.size <= 1)),
                        settings = cur.videoDefaults
                    )
                    addedTitles.add(title)
                    if (probe.chapterTimestampsMs.isNotEmpty()) {
                        probe.chapterTimestampsMs.take(99).forEachIndexed { cIdx, ms ->
                            addedChapters.add(ChapterEntry(titleId = title.id, name = "Chapter ${cIdx + 1}", timestampMs = ms))
                        }
                    } else {
                        addedChapters.add(ChapterEntry(titleId = title.id, name = "Chapter 1", timestampMs = 0L))
                    }
                } catch (t: Throwable) {
                    failedImports.add(com.example.service.BuildDiagnostics.formatThrowable("Import '$name'", t))
                }
            }
        }

        return VideoImportBatchResult(
            addedTitles = addedTitles,
            addedChapters = addedChapters,
            failedImports = failedImports,
            skippedLimitReached = false
        )
    }
}
