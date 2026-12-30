package com.example.service

import java.io.File
import java.util.Locale

data class DiscZoneStatus(
    val videoTsDir: File,
    val hasVideoTs: Boolean,
    val videoTsComplete: Boolean,
    val audioTsDir: File,
    val hasAudioTs: Boolean,
    val audioTsComplete: Boolean,
    val issues: List<String>
)

sealed class IsoCommandPlan {
    data class Ready(val args: List<String>, val modeFlag: String, val volumeLabel: String) : IsoCommandPlan()
    data class Error(val message: String) : IsoCommandPlan()
}

object DvdIsoSupport {

    private val VTS_IFO_REGEX = Regex("""^VTS_\d{2}_0\.IFO$""")
    private val VTS_VOB_REGEX = Regex("""^VTS_\d{2}_[1-9]\.VOB$""")

    fun sanitizeVolumeLabel(rawLabel: String): String =
        rawLabel.uppercase(Locale.US)
            .replace(Regex("[^A-Z0-9_]"), "_")
            .take(32)
            .ifEmpty { "DVD_AUTHOR" }

    /**
     * Ensures DVD zone directories (`VIDEO_TS`, `AUDIO_TS`) and their files use strict
     * uppercase names required by ISO-9660/UDF DVD parsers on case-sensitive filesystems.
     */
    fun normalizeDiscCasing(discOutDir: File) {
        if (!discOutDir.exists() || !discOutDir.isDirectory) return
        val children = discOutDir.listFiles() ?: return
        for (child in children) {
            if (!child.isDirectory) continue
            val upperName = child.name.uppercase(Locale.US)
            if ((upperName == "VIDEO_TS" || upperName == "AUDIO_TS") && child.name != upperName) {
                val target = File(discOutDir, upperName)
                if (!target.exists()) {
                    child.renameTo(target)
                }
            }
        }
        listOf("VIDEO_TS", "AUDIO_TS").forEach { zoneName ->
            val zoneDir = File(discOutDir, zoneName)
            if (zoneDir.exists() && zoneDir.isDirectory) {
                zoneDir.listFiles()?.forEach { f ->
                    if (f.isFile) {
                        val upper = f.name.uppercase(Locale.US)
                        if (f.name != upper) {
                            val target = File(zoneDir, upper)
                            if (!target.exists()) {
                                f.renameTo(target)
                            }
                        }
                    }
                }
            }
        }
    }

    /**
     * Creates an empty uppercase `AUDIO_TS` directory alongside `VIDEO_TS` for broad
     * standalone DVD-Video player compatibility.
     */
    fun ensureEmptyAudioTsForVideo(discOutDir: File) {
        val audioTs = File(discOutDir, "AUDIO_TS")
        if (!audioTs.exists()) {
            audioTs.mkdirs()
        }
    }

    fun inspectDiscLayout(discOutDir: File): DiscZoneStatus {
        val videoTsDir = File(discOutDir, "VIDEO_TS")
        val audioTsDir = File(discOutDir, "AUDIO_TS")
        val hasVideoTs = videoTsDir.exists() && videoTsDir.isDirectory
        val hasAudioTs = audioTsDir.exists() && audioTsDir.isDirectory
        val issues = mutableListOf<String>()

        var videoComplete = false
        if (hasVideoTs) {
            val vmgIfo = File(videoTsDir, "VIDEO_TS.IFO")
            val vmgBup = File(videoTsDir, "VIDEO_TS.BUP")
            val entries = videoTsDir.listFiles()?.filter { it.isFile }.orEmpty()
            val hasVtsIfo = entries.any { VTS_IFO_REGEX.matches(it.name) && it.length() > 0L }
            val hasVtsVob = entries.any { VTS_VOB_REGEX.matches(it.name) && it.length() > 0L }
            if (!vmgIfo.isFile || vmgIfo.length() <= 0L) issues.add("VIDEO_TS/VIDEO_TS.IFO missing or empty")
            if (!vmgBup.isFile || vmgBup.length() <= 0L) issues.add("VIDEO_TS/VIDEO_TS.BUP missing or empty")
            if (!hasVtsIfo) issues.add("No non-empty VTS_xx_0.IFO found in VIDEO_TS")
            if (!hasVtsVob) issues.add("No non-empty VTS_xx_1.VOB found in VIDEO_TS")
            videoComplete = vmgIfo.isFile && vmgIfo.length() > 0L &&
                vmgBup.isFile && vmgBup.length() > 0L &&
                hasVtsIfo && hasVtsVob
        } else {
            issues.add("VIDEO_TS directory not found in ${discOutDir.name}")
        }

        val audioIfo = File(audioTsDir, "AUDIO_TS.IFO")
        val audioComplete = hasAudioTs && audioIfo.isFile && audioIfo.length() > 0L

        return DiscZoneStatus(
            videoTsDir = videoTsDir,
            hasVideoTs = hasVideoTs,
            videoTsComplete = videoComplete,
            audioTsDir = audioTsDir,
            hasAudioTs = hasAudioTs,
            audioTsComplete = audioComplete,
            issues = issues
        )
    }

    fun describeDiscLayout(discOutDir: File): String {
        if (!discOutDir.exists()) return "Disc dir missing: ${discOutDir.absolutePath}"
        val rootEntries = discOutDir.listFiles()?.sortedBy { it.name }.orEmpty()
        if (rootEntries.isEmpty()) return "Disc dir is empty: ${discOutDir.absolutePath}"
        val parts = mutableListOf<String>()
        parts.add("Root[${rootEntries.joinToString(", ") { if (it.isDirectory) "${it.name}/" else "${it.name}(${it.length()}B)" }}]")
        listOf("VIDEO_TS", "AUDIO_TS").forEach { zone ->
            val zDir = File(discOutDir, zone)
            if (zDir.exists() && zDir.isDirectory) {
                val zFiles = zDir.listFiles()?.sortedBy { it.name }.orEmpty()
                val summary = if (zFiles.isEmpty()) {
                    "empty"
                } else {
                    zFiles.take(12).joinToString(", ") { "${it.name}(${it.length()}B)" } +
                        if (zFiles.size > 12) ", +${zFiles.size - 12} more" else ""
                }
                parts.add("$zone[$summary]")
            }
        }
        return parts.joinToString(" | ")
    }

    /**
     * Validates disc layout and constructs canonical `mkisofs` arguments.
     * Never falls through to `-dvd-video` when `VIDEO_TS` is absent or incomplete.
     */
    fun buildMkisofsPlan(
        discOutDir: File,
        isoFile: File,
        rawVolumeLabel: String,
        expectVideo: Boolean,
        expectAudio: Boolean
    ): IsoCommandPlan {
        val status = inspectDiscLayout(discOutDir)
        val volLabel = sanitizeVolumeLabel(rawVolumeLabel)

        val modeFlag = when {
            expectVideo && expectAudio && status.videoTsComplete && status.audioTsComplete -> "-dvd-hybrid"
            expectAudio && status.audioTsComplete && !status.videoTsComplete -> "-dvd-audio"
            status.videoTsComplete -> "-dvd-video"
            status.audioTsComplete -> "-dvd-audio"
            else -> {
                val reason = if (expectAudio && !expectVideo) {
                    "AUDIO_TS/AUDIO_TS.IFO is missing or empty."
                } else {
                    status.issues.joinToString("; ").ifBlank { "No valid VIDEO_TS or AUDIO_TS directory found." }
                }
                return IsoCommandPlan.Error(
                    "Cannot build ISO image: $reason (${describeDiscLayout(discOutDir)})"
                )
            }
        }

        val args = listOf(modeFlag, "-V", volLabel, "-o", isoFile.absolutePath, discOutDir.absolutePath)
        return IsoCommandPlan.Ready(args = args, modeFlag = modeFlag, volumeLabel = volLabel)
    }

    /**
     * Alternate invocation using `cwd = discOutDir` and `"."` as the source path in case
     * `cdrtools-3.02`'s DVD reader fails on a deep/prefixed absolute path.
     */
    fun buildRelativeMkisofsArgs(plan: IsoCommandPlan.Ready, isoFile: File): List<String> =
        listOf(plan.modeFlag, "-V", plan.volumeLabel, "-o", isoFile.absolutePath, ".")

    fun suggestNextIsoName(
        currentProjectName: String,
        isNameTaken: (String) -> Boolean
    ): String {
        val baseClean = currentProjectName.replace(Regex("""\(\d+\)$"""), "").trim().ifEmpty { "DVD_Project" }
        var counter = 1
        while (counter < 1000) {
            val candidate = "$baseClean($counter)"
            if (!isNameTaken(candidate)) {
                return candidate
            }
            counter++
        }
        return "${baseClean}_1"
    }

    fun checkIsoCollision(
        outputDir: File,
        projectName: String,
        safTreeUri: String? = null,
        isSafFileExisting: (String) -> Boolean = { false }
    ): IsoCollisionInfo {
        val safeName = projectName.replace(Regex("[^a-zA-Z0-9._-]"), "_").ifEmpty { "DVD_Project" }
        val localIso = File(outputDir, "$safeName.iso")
        val existsLocally = localIso.exists() && localIso.length() > 0L
        val existsInSaf = safTreeUri?.takeIf { it.startsWith("content://") }?.let {
            isSafFileExisting("$safeName.iso")
        } ?: false

        if (!existsLocally && !existsInSaf) {
            return IsoCollisionInfo(
                exists = false,
                existingName = "$safeName.iso",
                suggestedRename = safeName,
                localFile = null,
                existsInSaf = false,
                existingSizeBytes = 0L
            )
        }

        val suggested = suggestNextIsoName(safeName) { candidate ->
            val cSafe = candidate.replace(Regex("[^a-zA-Z0-9._-]"), "_")
            val cLocal = File(outputDir, "$cSafe.iso")
            val cLocalExists = cLocal.exists() && cLocal.length() > 0L
            val cSafExists = safTreeUri?.takeIf { it.startsWith("content://") }?.let {
                isSafFileExisting("$cSafe.iso")
            } ?: false
            cLocalExists || cSafExists
        }

        val sizeBytes = if (existsLocally) localIso.length() else 0L

        return IsoCollisionInfo(
            exists = true,
            existingName = "$safeName.iso",
            suggestedRename = suggested,
            localFile = if (existsLocally) localIso else null,
            existsInSaf = existsInSaf,
            existingSizeBytes = sizeBytes
        )
    }
}

data class IsoCollisionInfo(
    val exists: Boolean,
    val existingName: String,
    val suggestedRename: String,
    val localFile: File?,
    val existsInSaf: Boolean,
    val existingSizeBytes: Long
)

