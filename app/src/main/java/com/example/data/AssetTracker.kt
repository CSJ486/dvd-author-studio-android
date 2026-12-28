package com.example.data

import com.example.domain.AssetHealthStatus
import com.example.domain.AssetKind
import com.example.domain.DvdProject
import com.example.domain.TrackedAssetRecord
import java.io.File

data class AssetVerificationSummary(
    val totalCount: Int,
    val readyCount: Int,
    val missingCount: Int,
    val totalTrackedBytes: Long,
    val assets: List<TrackedAssetRecord>
)

object AssetTracker {

    fun computeStatus(uriReadable: Boolean, cacheReadable: Boolean): AssetHealthStatus = when {
        uriReadable && cacheReadable -> AssetHealthStatus.READY
        uriReadable -> AssetHealthStatus.SAF_ONLY
        cacheReadable -> AssetHealthStatus.CACHED_ONLY
        else -> AssetHealthStatus.MISSING
    }

    /**
     * Reconciles all media assets referenced anywhere inside [project] with its persisted
     * [DvdProject.trackedAssets] list so every video, audio track, subtitle, menu background/music,
     * and slideshow resource is tracked consistently across edits and app sessions.
     */
    fun syncTrackedAssets(project: DvdProject, nowMs: Long = System.currentTimeMillis()): List<TrackedAssetRecord> {
        val prevByKey = project.trackedAssets.associateBy { "${it.kind.name}::${it.refId}" }
        val result = mutableListOf<TrackedAssetRecord>()

        fun upsert(
            kind: AssetKind,
            refId: String,
            displayName: String,
            sourceUri: String,
            cachedPath: String = "",
            sizeBytes: Long = 0L
        ) {
            if (sourceUri.isBlank() && cachedPath.isBlank()) return
            val key = "${kind.name}::$refId"
            val prev = prevByKey[key]
            val sameSource = prev != null && prev.sourceUri == sourceUri
            val resolvedCache = cachedPath.ifBlank { if (sameSource) prev?.cachedPath.orEmpty() else "" }
            val resolvedSize = when {
                sizeBytes > 0L -> sizeBytes
                sameSource && (prev?.sizeBytes ?: 0L) > 0L -> prev!!.sizeBytes
                resolvedCache.isNotBlank() -> runCatching { File(resolvedCache).length() }.getOrDefault(0L)
                else -> 0L
            }
            val initialStatus = when {
                sourceUri.isNotBlank() && resolvedCache.isNotBlank() -> prev?.status ?: AssetHealthStatus.READY
                sourceUri.isNotBlank() -> prev?.status ?: AssetHealthStatus.SAF_ONLY
                resolvedCache.isNotBlank() -> AssetHealthStatus.CACHED_ONLY
                else -> AssetHealthStatus.MISSING
            }
            result.add(
                TrackedAssetRecord(
                    id = prev?.id ?: "${kind.name.lowercase()}_$refId",
                    kind = kind,
                    refId = refId,
                    displayName = displayName.ifBlank { prev?.displayName.orEmpty() }.ifBlank { refId },
                    sourceUri = sourceUri,
                    cachedPath = resolvedCache,
                    sizeBytes = resolvedSize,
                    addedAtMs = prev?.addedAtMs?.takeIf { it > 0L } ?: nowMs,
                    lastVerifiedMs = if (sameSource) (prev?.lastVerifiedMs ?: 0L) else 0L,
                    status = initialStatus
                )
            )
        }

        project.videoTitles.forEach { t ->
            upsert(
                kind = AssetKind.VIDEO,
                refId = t.id,
                displayName = t.fileName.ifBlank { t.titleName },
                sourceUri = t.sourceUri,
                cachedPath = t.localCachedPath,
                sizeBytes = t.fileSizeBytes
            )
        }
        project.audioTracks.forEach { a ->
            upsert(
                kind = AssetKind.AUDIO,
                refId = a.id,
                displayName = a.fileName.ifBlank { a.title },
                sourceUri = a.sourceUri,
                cachedPath = a.localCachedPath,
                sizeBytes = a.fileSizeBytes
            )
        }
        project.subtitles.forEach { s ->
            upsert(
                kind = AssetKind.SUBTITLE,
                refId = s.id,
                displayName = s.fileName.ifBlank { "Subtitle (${s.language})" },
                sourceUri = s.sourceUri
            )
            if (s.style.customFontPath.isNotBlank()) {
                upsert(
                    kind = AssetKind.FONT,
                    refId = "font_${s.id}",
                    displayName = s.style.customFontName.ifBlank { File(s.style.customFontPath).name },
                    sourceUri = "",
                    cachedPath = s.style.customFontPath
                )
            }
        }
        if (project.menuConfig.backgroundImageUri.isNotBlank()) {
            upsert(
                kind = AssetKind.MENU_IMAGE,
                refId = "menu_bg",
                displayName = project.menuConfig.backgroundImageUri.substringAfterLast('/').substringAfterLast(':').ifBlank { "Menu Background" },
                sourceUri = project.menuConfig.backgroundImageUri
            )
        }
        if (project.menuConfig.backgroundMusicUri.isNotBlank()) {
            upsert(
                kind = AssetKind.MENU_AUDIO,
                refId = "menu_audio",
                displayName = project.menuConfig.backgroundMusicUri.substringAfterLast('/').substringAfterLast(':').ifBlank { "Menu Music" },
                sourceUri = project.menuConfig.backgroundMusicUri
            )
        }
        project.slideshow.imageUris.forEachIndexed { idx, uriStr ->
            upsert(
                kind = AssetKind.SLIDESHOW_IMAGE,
                refId = "slide_$idx",
                displayName = "Slide ${idx + 1}",
                sourceUri = uriStr
            )
        }
        if (project.slideshow.backgroundMusicUri.isNotBlank()) {
            upsert(
                kind = AssetKind.SLIDESHOW_AUDIO,
                refId = "slideshow_audio",
                displayName = "Slideshow Audio",
                sourceUri = project.slideshow.backgroundMusicUri
            )
        }
        return result
    }

    /**
     * Verifies all synced assets against [uriReadableCheck] and [fileSizeCheck] to produce
     * up-to-date [TrackedAssetRecord] statuses and totals.
     */
    fun verifyAssets(
        project: DvdProject,
        uriReadableCheck: (String) -> Boolean,
        fileSizeCheck: (String) -> Long,
        nowMs: Long = System.currentTimeMillis()
    ): AssetVerificationSummary {
        val synced = syncTrackedAssets(project, nowMs)
        val verified = synced.map { rec ->
            val uriOk = rec.sourceUri.isNotBlank() && uriReadableCheck(rec.sourceUri)
            val cacheSize = if (rec.cachedPath.isNotBlank()) fileSizeCheck(rec.cachedPath) else 0L
            val cacheOk = cacheSize > 0L
            val status = computeStatus(uriOk, cacheOk)
            val size = if (rec.sizeBytes > 0L) rec.sizeBytes else cacheSize
            rec.copy(
                sizeBytes = size,
                lastVerifiedMs = nowMs,
                status = status
            )
        }
        return summarize(verified)
    }

    fun summarize(assets: List<TrackedAssetRecord>): AssetVerificationSummary {
        val missing = assets.count { it.status == AssetHealthStatus.MISSING }
        val ready = assets.size - missing
        val bytes = assets.sumOf { it.sizeBytes.coerceAtLeast(0L) }
        return AssetVerificationSummary(
            totalCount = assets.size,
            readyCount = ready,
            missingCount = missing,
            totalTrackedBytes = bytes,
            assets = assets
        )
    }

    /**
     * Updates both the owning asset field in [project] and its [TrackedAssetRecord] entry
     * after the user relinks a missing asset via SAF.
     */
    fun relinkAsset(
        project: DvdProject,
        targetAsset: TrackedAssetRecord,
        newUri: String,
        newDisplayName: String,
        newCachedPath: String = "",
        newSizeBytes: Long = 0L,
        nowMs: Long = System.currentTimeMillis()
    ): DvdProject {
        val updated = when (targetAsset.kind) {
            AssetKind.VIDEO -> project.copy(
                videoTitles = project.videoTitles.map { t ->
                    if (t.id == targetAsset.refId) {
                        t.copy(
                            sourceUri = newUri,
                            fileName = newDisplayName.ifBlank { t.fileName },
                            localCachedPath = newCachedPath.ifBlank { t.localCachedPath },
                            fileSizeBytes = if (newSizeBytes > 0L) newSizeBytes else t.fileSizeBytes
                        )
                    } else t
                }
            )
            AssetKind.AUDIO -> project.copy(
                audioTracks = project.audioTracks.map { a ->
                    if (a.id == targetAsset.refId) {
                        a.copy(
                            sourceUri = newUri,
                            fileName = newDisplayName.ifBlank { a.fileName },
                            localCachedPath = newCachedPath.ifBlank { a.localCachedPath },
                            fileSizeBytes = if (newSizeBytes > 0L) newSizeBytes else a.fileSizeBytes
                        )
                    } else a
                }
            )
            AssetKind.SUBTITLE -> project.copy(
                subtitles = project.subtitles.map { s ->
                    if (s.id == targetAsset.refId) {
                        s.copy(
                            sourceUri = newUri,
                            fileName = newDisplayName.ifBlank { s.fileName }
                        )
                    } else s
                }
            )
            AssetKind.MENU_IMAGE -> project.copy(
                menuConfig = project.menuConfig.copy(backgroundImageUri = newUri)
            )
            AssetKind.MENU_AUDIO -> project.copy(
                menuConfig = project.menuConfig.copy(backgroundMusicUri = newUri)
            )
            AssetKind.SLIDESHOW_IMAGE -> {
                val idx = targetAsset.refId.removePrefix("slide_").toIntOrNull()
                if (idx != null && idx in project.slideshow.imageUris.indices) {
                    val mutable = project.slideshow.imageUris.toMutableList()
                    mutable[idx] = newUri
                    project.copy(slideshow = project.slideshow.copy(imageUris = mutable))
                } else project
            }
            AssetKind.SLIDESHOW_AUDIO -> project.copy(
                slideshow = project.slideshow.copy(backgroundMusicUri = newUri)
            )
            AssetKind.FONT -> project.copy(
                subtitles = project.subtitles.map { s ->
                    if ("font_${s.id}" == targetAsset.refId) {
                        s.copy(
                            style = s.style.copy(
                                customFontPath = newCachedPath.ifBlank { s.style.customFontPath },
                                customFontName = newDisplayName.ifBlank { s.style.customFontName }
                            )
                        )
                    } else s
                }
            )
        }
        val synced = syncTrackedAssets(updated, nowMs).map { rec ->
            if (rec.kind == targetAsset.kind && rec.refId == targetAsset.refId) {
                rec.copy(
                    displayName = newDisplayName.ifBlank { rec.displayName },
                    cachedPath = newCachedPath.ifBlank { rec.cachedPath },
                    sizeBytes = if (newSizeBytes > 0L) newSizeBytes else rec.sizeBytes,
                    lastVerifiedMs = nowMs,
                    status = computeStatus(uriReadable = true, cacheReadable = newCachedPath.isNotBlank())
                )
            } else rec
        }
        return updated.copy(trackedAssets = synced)
    }
}
