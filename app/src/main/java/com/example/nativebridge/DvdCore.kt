package com.example.nativebridge

import android.os.Build
import java.util.Locale
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToLong

data class CapacityEstimate(
    val discBytes: Long,
    val reservedOverheadBytes: Long,
    val availableMediaBytes: Long,
    val estimatedBytes: Long,
    val recommendedVideoKbps: Int,
    val fitsOnDisc: Boolean
) {
    val fillRatio: Double
        get() = if (discBytes > 0L) estimatedBytes.toDouble() / discBytes.toDouble() else 0.0
}

data class ComplianceCheckResult(
    val valid: Boolean,
    val hardBlocked: Boolean,
    val bitrateBps: Long,
    val errors: List<String>,
    val warnings: List<String>
)

data class XmlTitleInput(
    val vobPath: String,
    val chaptersCsv: String,
    val audioLangs: List<String> = listOf("en"),
    val subLangs: List<String> = emptyList(),
    val audioCodecCodes: List<Int> = emptyList()
)

data class AudioStreamPresetInput(
    val sourceStreamIndex: Int = 0,
    val codecCode: Int = 0,
    val bitrateKbps: Int = 224,
    val channels: Int = 2,
    val sourceChannels: Int = 2,
    val sampleRateHz: Int = 48000,
    val delayMs: Int = 0,
    val language: String = "en",
    val isDefault: Boolean = false
)

data class XmlMenuButtonInput(
    val name: String,
    val targetTitle: Int,
    val x0: Int,
    val y0: Int,
    val x1: Int,
    val y1: Int
)

data class XmlSubtitleFrameInput(
    val startMs: Long,
    val endMs: Long,
    val pngPath: String,
    val force: Boolean = false
)

object DvdCore {

    @Volatile
    private var nativeAvailable: Boolean = false

    init {
        nativeAvailable = try {
            System.loadLibrary("dvdcore")
            true
        } catch (_: UnsatisfiedLinkError) {
            false
        }
    }

    val isNativeLoaded: Boolean
        get() = nativeAvailable

    fun getPrimaryAbi(): String =
        runCatching { Build.SUPPORTED_ABIS.firstOrNull() ?: "arm64-v8a" }.getOrDefault("jvm")

    fun version(): String = if (nativeAvailable) {
        nativeVersion()
    } else {
        "libdvdcore 1.1.0_5 (JVM fallback)"
    }

    fun calculateCapacity(
        capacityCode: Int,
        customBytes: Long,
        totalVideoSeconds: Double,
        audioKbps: Int,
        subtitleKbps: Int,
        extraAudioZoneBytes: Long,
        manualVideoKbps: Int = 0
    ): CapacityEstimate {
        if (nativeAvailable) {
            val raw = nativeCalculateCapacity(
                capacityCode, customBytes, totalVideoSeconds,
                audioKbps, subtitleKbps, extraAudioZoneBytes, manualVideoKbps
            )
            if (raw.size >= 6) {
                return CapacityEstimate(
                    discBytes = raw[0],
                    reservedOverheadBytes = raw[1],
                    availableMediaBytes = raw[2],
                    estimatedBytes = raw[3],
                    recommendedVideoKbps = raw[4].toInt(),
                    fitsOnDisc = raw[5] != 0L
                )
            }
        }
        return jvmCalculateCapacity(
            capacityCode, customBytes, totalVideoSeconds,
            audioKbps, subtitleKbps, extraAudioZoneBytes, manualVideoKbps
        )
    }

    fun checkVideoCompliance(
        tvStdCode: Int,
        width: Int,
        height: Int,
        fps: Double,
        videoKbps: Int,
        audioCodecCode: Int,
        audioSampleRateHz: Int,
        audioKbps: Int,
        audioChannels: Int,
        titleCount: Int,
        audioTrackCount: Int,
        subtitleTrackCount: Int
    ): ComplianceCheckResult {
        val raw = if (nativeAvailable) {
            nativeCheckVideoCompliance(
                tvStdCode, width, height, fps, videoKbps,
                audioCodecCode, audioSampleRateHz, audioKbps, audioChannels,
                titleCount, audioTrackCount, subtitleTrackCount
            )
        } else {
            jvmCheckVideoCompliance(
                tvStdCode, width, height, fps, videoKbps,
                audioCodecCode, audioSampleRateHz, audioKbps, audioChannels,
                titleCount, audioTrackCount, subtitleTrackCount
            )
        }
        return parseComplianceResponse(raw, bitrateBps = 0L)
    }

    fun checkAudioCompliance(
        groupCount: Int,
        maxTracksInGroup: Int,
        sampleRateHz: Int,
        bitsPerSample: Int,
        channels: Int,
        audioCodecCode: Int = 0
    ): ComplianceCheckResult {
        val raw = if (nativeAvailable) {
            nativeCheckAudioCompliance(groupCount, maxTracksInGroup, sampleRateHz, bitsPerSample, channels, audioCodecCode)
        } else {
            jvmCheckAudioCompliance(groupCount, maxTracksInGroup, sampleRateHz, bitsPerSample, channels, audioCodecCode)
        }
        val lines = raw.lines().filter { it.isNotBlank() }
        val header = lines.firstOrNull().orEmpty()
        val bps = header.substringAfter('|', "0").toLongOrNull()
            ?: (sampleRateHz.toLong() * bitsPerSample.toLong() * channels.toLong())
        return parseComplianceResponse(raw, bitrateBps = bps)
    }

    fun generateIntervalChapters(durationMs: Long, intervalSeconds: Int): String =
        if (nativeAvailable) nativeGenerateIntervalChapters(durationMs, intervalSeconds)
        else jvmGenerateIntervalChapters(durationMs, intervalSeconds)

    fun buildForceKeyFrames(millisArray: LongArray): String =
        if (nativeAvailable) nativeBuildForceKeyFrames(millisArray)
        else millisArray.filter { it > 0L }.joinToString(",") {
            String.format(Locale.US, "%.3f", it / 1000.0)
        }

    fun buildVideoTranscodeArgs(
        inputPath: String,
        outputPath: String,
        tvStdCode: Int,
        aspectCode: Int,
        videoKbps: Int,
        audioCodecCode: Int,
        audioKbps: Int,
        audioChannels: Int,
        pulldown23976: Boolean,
        palSpeedup4Pct: Boolean,
        remuxCopy: Boolean,
        chaptersCsv: String,
        sourceFps: Double = 29.97,
        scanModeCode: Int = 0,
        deinterlace: Boolean = false,
        sourceAudioChannels: Int = 2
    ): List<String> {
        if (nativeAvailable) {
            return nativeBuildVideoTranscodeArgs(
                inputPath, outputPath, tvStdCode, aspectCode, videoKbps,
                audioCodecCode, audioKbps, audioChannels, pulldown23976,
                palSpeedup4Pct, remuxCopy, chaptersCsv,
                sourceFps, scanModeCode, deinterlace, sourceAudioChannels
            ).toList()
        }
        return jvmBuildVideoTranscodeArgs(
            inputPath, outputPath, tvStdCode, aspectCode, videoKbps,
            audioCodecCode, audioKbps, audioChannels, pulldown23976,
            palSpeedup4Pct, remuxCopy, chaptersCsv,
            sourceFps, scanModeCode, deinterlace, sourceAudioChannels
        )
    }

    fun buildVideoFitFilter(
        tvStdCode: Int,
        aspectCode: Int,
        fitModeCode: Int,
        resolutionProfileCode: Int = 0
    ): String =
        if (nativeAvailable) {
            if (resolutionProfileCode != 0) {
                nativeBuildVideoFitFilterEx(tvStdCode, aspectCode, fitModeCode, resolutionProfileCode)
            } else {
                nativeBuildVideoFitFilter(tvStdCode, aspectCode, fitModeCode)
            }
        } else {
            jvmBuildVideoFitFilter(tvStdCode, aspectCode, fitModeCode, resolutionProfileCode)
        }

    fun buildVideoTranscodeConfiguredArgs(
        inputPath: String,
        outputPath: String,
        tvStdCode: Int,
        aspectCode: Int,
        fitModeCode: Int,
        resolutionProfileCode: Int = 0,
        videoKbps: Int,
        rateControlCode: Int = 0,
        minBitrateKbps: Int = 0,
        maxBitrateKbps: Int = 9000,
        bufsizeKbps: Int = 1835,
        passNumber: Int = 0,
        passLogPrefix: String = "",
        pulldown23976: Boolean = false,
        palSpeedup4Pct: Boolean = false,
        remuxCopy: Boolean = false,
        chaptersCsv: String = "",
        sourceFps: Double = 29.97,
        scanModeCode: Int = 0,
        deinterlace: Boolean = false,
        audioNormalize: Boolean = false,
        audioStreams: List<AudioStreamPresetInput>
    ): List<String> {
        if (nativeAvailable) {
            return nativeBuildVideoTranscodeConfiguredArgs(
                inputPath = inputPath,
                outputPath = outputPath,
                tvStdCode = tvStdCode,
                aspectCode = aspectCode,
                fitModeCode = fitModeCode,
                resolutionProfileCode = resolutionProfileCode,
                videoKbps = videoKbps,
                rateControlCode = rateControlCode,
                minBitrateKbps = minBitrateKbps,
                maxBitrateKbps = maxBitrateKbps,
                bufsizeKbps = bufsizeKbps,
                passNumber = passNumber,
                passLogPrefix = passLogPrefix,
                pulldown23976 = pulldown23976,
                palSpeedup4Pct = palSpeedup4Pct,
                remuxCopy = remuxCopy,
                chaptersCsv = chaptersCsv,
                sourceFps = sourceFps,
                scanModeCode = scanModeCode,
                deinterlace = deinterlace,
                audioNormalize = audioNormalize,
                streamSourceIndices = audioStreams.map { it.sourceStreamIndex }.toIntArray(),
                streamCodecCodes = audioStreams.map { it.codecCode }.toIntArray(),
                streamBitratesKbps = audioStreams.map { it.bitrateKbps }.toIntArray(),
                streamChannels = audioStreams.map { it.channels }.toIntArray(),
                streamSourceChannels = audioStreams.map { it.sourceChannels }.toIntArray(),
                streamSampleRates = audioStreams.map { it.sampleRateHz }.toIntArray(),
                streamDelaysMs = audioStreams.map { it.delayMs }.toIntArray(),
                streamLangs = audioStreams.map { it.language }.toTypedArray()
            ).toList()
        }
        return jvmBuildVideoTranscodeConfiguredArgs(
            inputPath = inputPath,
            outputPath = outputPath,
            tvStdCode = tvStdCode,
            aspectCode = aspectCode,
            fitModeCode = fitModeCode,
            resolutionProfileCode = resolutionProfileCode,
            videoKbps = videoKbps,
            rateControlCode = rateControlCode,
            minBitrateKbps = minBitrateKbps,
            maxBitrateKbps = maxBitrateKbps,
            bufsizeKbps = bufsizeKbps,
            passNumber = passNumber,
            passLogPrefix = passLogPrefix,
            pulldown23976 = pulldown23976,
            palSpeedup4Pct = palSpeedup4Pct,
            remuxCopy = remuxCopy,
            chaptersCsv = chaptersCsv,
            sourceFps = sourceFps,
            scanModeCode = scanModeCode,
            deinterlace = deinterlace,
            audioNormalize = audioNormalize,
            audioStreams = audioStreams
        )
    }

    fun buildVideoTranscodeMultiAudioArgs(
        inputPath: String,
        outputPath: String,
        tvStdCode: Int,
        aspectCode: Int,
        fitModeCode: Int,
        videoKbps: Int,
        pulldown23976: Boolean,
        palSpeedup4Pct: Boolean,
        remuxCopy: Boolean,
        chaptersCsv: String,
        sourceFps: Double = 29.97,
        scanModeCode: Int = 0,
        deinterlace: Boolean = false,
        audioStreams: List<AudioStreamPresetInput>
    ): List<String> {
        if (nativeAvailable) {
            return nativeBuildVideoTranscodeMultiAudioArgs(
                inputPath = inputPath,
                outputPath = outputPath,
                tvStdCode = tvStdCode,
                aspectCode = aspectCode,
                fitModeCode = fitModeCode,
                videoKbps = videoKbps,
                pulldown23976 = pulldown23976,
                palSpeedup4Pct = palSpeedup4Pct,
                remuxCopy = remuxCopy,
                chaptersCsv = chaptersCsv,
                sourceFps = sourceFps,
                scanModeCode = scanModeCode,
                deinterlace = deinterlace,
                streamSourceIndices = audioStreams.map { it.sourceStreamIndex }.toIntArray(),
                streamCodecCodes = audioStreams.map { it.codecCode }.toIntArray(),
                streamBitratesKbps = audioStreams.map { it.bitrateKbps }.toIntArray(),
                streamChannels = audioStreams.map { it.channels }.toIntArray(),
                streamSourceChannels = audioStreams.map { it.sourceChannels }.toIntArray(),
                streamSampleRates = audioStreams.map { it.sampleRateHz }.toIntArray(),
                streamDelaysMs = audioStreams.map { it.delayMs }.toIntArray(),
                streamLangs = audioStreams.map { it.language }.toTypedArray()
            ).toList()
        }
        return jvmBuildVideoTranscodeConfiguredArgs(
            inputPath = inputPath,
            outputPath = outputPath,
            tvStdCode = tvStdCode,
            aspectCode = aspectCode,
            fitModeCode = fitModeCode,
            resolutionProfileCode = 0,
            videoKbps = videoKbps,
            rateControlCode = 0,
            minBitrateKbps = 0,
            maxBitrateKbps = 9000,
            bufsizeKbps = 1835,
            passNumber = 0,
            passLogPrefix = "",
            pulldown23976 = pulldown23976,
            palSpeedup4Pct = palSpeedup4Pct,
            remuxCopy = remuxCopy,
            chaptersCsv = chaptersCsv,
            sourceFps = sourceFps,
            scanModeCode = scanModeCode,
            deinterlace = deinterlace,
            audioNormalize = false,
            audioStreams = audioStreams
        )
    }

    fun describeInterlaceFilter(
        tvStdCode: Int,
        sourceFps: Double,
        scanModeCode: Int,
        deinterlace: Boolean,
        fieldOrder: String = ""
    ): String {
        if (scanModeCode !in 1..3) return ""
        val isPal = (tvStdCode == 1)
        val effectiveFps = if (sourceFps > 0.0) {
            if (deinterlace) sourceFps * 2.0 else sourceFps
        } else {
            if (deinterlace) (if (isPal) 50.0 else 59.94) else (if (isPal) 25.0 else 29.97)
        }
        val fpsLabel = String.format(Locale.US, "%.2f", effectiveFps)
        val srcNote = if (fieldOrder.isNotBlank()) " [src field_order=$fieldOrder]" else ""
        return when (scanModeCode) {
            3 -> {
                val outFps = String.format(Locale.US, "%.2f", effectiveFps * 2.0)
                "Double Frame Rate (tinterlace=6,setfield=tff)$srcNote: keeps full height, outputs $outFps fps. Warning: exceeds standard DVD-Video ${if (isPal) "25" else "29.97"} fps rate."
            }
            1 -> if (effectiveFps >= 45.0) {
                "TFF$srcNote: tinterlace=mode=interleave_top (-flags +ilme+ildct -top 1) -> ${if (isPal) "25" else "29.97"}i"
            } else {
                val prep = if (isPal) "fps=50" else "fps=60000/1001"
                "TFF ($fpsLabel fps)$srcNote: $prep,tinterlace=mode=interleave_top (-flags +ilme+ildct -top 1) -> ${if (isPal) "25" else "29.97"}i"
            }
            else -> if (effectiveFps >= 45.0) {
                "BFF$srcNote: tinterlace=mode=interleave_bottom (-flags +ilme+ildct -top 0) -> ${if (isPal) "25" else "29.97"}i"
            } else {
                val prep = if (isPal) "fps=50" else "fps=60000/1001"
                "BFF ($fpsLabel fps)$srcNote: $prep,tinterlace=mode=interleave_bottom (-flags +ilme+ildct -top 0) -> ${if (isPal) "25" else "29.97"}i"
            }
        }
    }

    fun buildDvdaWavArgs(
        inputPath: String,
        outputWavPath: String,
        sampleRateHz: Int,
        bitsPerSample: Int,
        channels: Int
    ): List<String> {
        if (nativeAvailable) {
            return nativeBuildDvdaWavArgs(inputPath, outputWavPath, sampleRateHz, bitsPerSample, channels).toList()
        }
        val sr = if (sampleRateHz > 0) sampleRateHz else 96000
        val bits = if (bitsPerSample == 16) 16 else 24
        val ch = channels.coerceIn(1, 6)
        return listOf(
            "-y", "-i", inputPath, "-vn",
            "-map_metadata", "-1",
            "-flags", "+bitexact",
            "-c:a", if (bits == 16) "pcm_s16le" else "pcm_s24le",
            "-ar", sr.toString(),
            "-ac", ch.toString(),
            "-f", "wav",
            outputWavPath
        )
    }

    fun buildDvdaMlpArgs(
        inputPath: String,
        outputMlpPath: String,
        sampleRateHz: Int,
        bitsPerSample: Int,
        channels: Int,
        restartIntervalFrames: Int = 6,
        lossyFallback: Boolean = false,
        sourceChannels: Int = 2
    ): List<String> {
        if (nativeAvailable) {
            return nativeBuildDvdaMlpArgs(
                inputPath, outputMlpPath, sampleRateHz, bitsPerSample,
                channels, restartIntervalFrames, lossyFallback, sourceChannels
            ).toList()
        }
        val sr = if (sampleRateHz > 0) sampleRateHz else 96000
        val bits = if (bitsPerSample == 16 || bitsPerSample == 20) bitsPerSample else 24
        val ch = channels.coerceIn(1, 6)
        val interval = restartIntervalFrames.coerceIn(6, 128)
        val layout = when (ch) {
            1 -> "mono"
            2 -> "stereo"
            3 -> "3.0"
            4 -> "quad"
            5 -> "5.0"
            else -> "5.1"
        }
        val sfmt = if (bits == 16) "s16p" else "s32p"
        val useSurroundUpmix = (ch == 6 && sourceChannels in 1..2)
        val af = buildString {
            if (useSurroundUpmix) {
                append("surround=chl_out=5.1,")
            }
            if (lossyFallback) {
                val lpHz = if (sr >= 88200) 28000 else 18500
                append("highpass=f=18,lowpass=f=").append(lpHz).append(',')
            }
            append("aresample=").append(sr).append(",aformat=sample_fmts=").append(sfmt).append(":channel_layouts=").append(layout)
        }
        val args = mutableListOf(
            "-y", "-i", inputPath, "-vn",
            "-map_metadata", "-1",
            "-af", af,
            "-c:a", "mlp",
            "-strict", "-2",
            "-sample_fmt", sfmt,
            "-ar", sr.toString(),
            "-max_interval", interval.toString()
        )
        if (bits != 16) {
            args.addAll(listOf("-bits_per_raw_sample", bits.toString()))
        }
        args.addAll(listOf("-f", "mlp", outputMlpPath))
        return args
    }

    fun buildStandaloneConvertArgs(
        presetId: String,
        inputPath: String,
        outputPath: String,
        tvStdCode: Int
    ): List<String> {
        if (nativeAvailable) {
            return nativeBuildStandaloneConvertArgs(presetId, inputPath, outputPath, tvStdCode).toList()
        }
        val isPal = tvStdCode == 1
        val target = if (isPal) "pal-dvd" else "ntsc-dvd"
        val vf = if (isPal) {
            "scale=720:576:force_original_aspect_ratio=decrease,pad=720:576:(ow-iw)/2:(oh-ih)/2,setsar=1"
        } else {
            "scale=720:480:force_original_aspect_ratio=decrease,pad=720:480:(ow-iw)/2:(oh-ih)/2,setsar=1"
        }
        return when (presetId) {
            "dvd_mpeg2" -> listOf(
                "-y", "-i", inputPath, "-target", target,
                "-c:v", "mpeg2video", "-b:v", "6000k", "-maxrate", "9000k", "-bufsize", "1835k",
                "-vf", vf, "-pix_fmt", "yuv420p",
                "-c:a", "ac3", "-b:a", "224k", "-ar", "48000",
                "-f", "dvd", outputPath
            )
            "mpeg2_elementary" -> listOf(
                "-y", "-i", inputPath,
                "-c:v", "mpeg2video", "-b:v", "6000k", "-maxrate", "9000k", "-bufsize", "1835k",
                "-vf", vf, "-pix_fmt", "yuv420p", "-an",
                "-f", "mpeg2video", outputPath
            )
            "ac3_48k" -> listOf("-y", "-i", inputPath, "-vn", "-c:a", "ac3", "-b:a", "384k", "-ar", "48000", "-f", "ac3", outputPath)
            "lpcm_16_48" -> listOf("-y", "-i", inputPath, "-vn", "-c:a", "pcm_s16le", "-ar", "48000", "-ac", "2", "-f", "wav", outputPath)
            "lpcm_24_96" -> listOf("-y", "-i", inputPath, "-vn", "-c:a", "pcm_s24le", "-ar", "96000", "-ac", "2", "-f", "wav", outputPath)
            else -> listOf("-y", "-i", inputPath, "-vn", "-c:a", "flac", "-f", "flac", outputPath)
        }
    }

    fun buildSlideshowArgs(
        concatListPath: String,
        audioPath: String,
        outputMpgPath: String,
        tvStdCode: Int,
        aspectCode: Int,
        videoKbps: Int,
        totalSeconds: Double
    ): List<String> {
        if (nativeAvailable) {
            return nativeBuildSlideshowArgs(
                concatListPath, audioPath, outputMpgPath,
                tvStdCode, aspectCode, videoKbps, totalSeconds
            ).toList()
        }
        val isPal = tvStdCode == 1
        val w = 720
        val h = if (isPal) 576 else 480
        val vKbps = videoKbps.coerceIn(2000, 8500)
        val vf = "scale=$w:$h:force_original_aspect_ratio=decrease,pad=$w:$h:(ow-iw)/2:(oh-ih)/2,setsar=1,format=yuv420p"
        val args = mutableListOf("-y", "-f", "concat", "-safe", "0", "-i", concatListPath)
        if (audioPath.isNotBlank()) {
            args.addAll(listOf("-stream_loop", "-1", "-i", audioPath, "-shortest"))
        } else {
            args.addAll(listOf("-f", "lavfi", "-i", "anullsrc=channel_layout=stereo:sample_rate=48000"))
            if (totalSeconds > 0.0) {
                args.addAll(listOf("-t", totalSeconds.toString()))
            }
        }
        args.addAll(
            listOf(
                "-target", if (isPal) "pal-dvd" else "ntsc-dvd",
                "-c:v", "mpeg2video", "-b:v", "${vKbps}k", "-maxrate", "9000k", "-bufsize", "1835k",
                "-aspect", if (aspectCode == 1) "4:3" else "16:9",
                "-vf", vf,
                "-c:a", "ac3", "-b:a", "224k", "-ar", "48000", "-ac", "2",
                "-f", "dvd", outputMpgPath
            )
        )
        return args
    }

    fun generateDvdAuthorXml(
        destDir: String,
        tvStdCode: Int,
        aspectCode: Int,
        audioCodecCode: Int,
        menuMpgPath: String,
        titles: List<XmlTitleInput>,
        buttons: List<XmlMenuButtonInput>
    ): String {
        val vobs = titles.map { it.vobPath }.toTypedArray()
        val chaps = titles.map { it.chaptersCsv }.toTypedArray()
        val aud = titles.map { it.audioLangs.joinToString("|") }.toTypedArray()
        val audCodecs = titles.map { it.audioCodecCodes.joinToString("|") }.toTypedArray()
        val sub = titles.map { it.subLangs.joinToString("|") }.toTypedArray()
        val bNames = buttons.map { it.name }.toTypedArray()
        val bTargets = buttons.map { it.targetTitle }.toIntArray()
        val bRects = IntArray(buttons.size * 4)
        buttons.forEachIndexed { idx, b ->
            bRects[idx * 4 + 0] = b.x0
            bRects[idx * 4 + 1] = b.y0
            bRects[idx * 4 + 2] = b.x1
            bRects[idx * 4 + 3] = b.y1
        }
        return if (nativeAvailable) {
            if (titles.any { it.audioCodecCodes.isNotEmpty() || it.audioLangs.any(String::isEmpty) || it.subLangs.any(String::isEmpty) }) {
                nativeGenerateDvdAuthorXmlEx(
                    destDir, tvStdCode, aspectCode, audioCodecCode, menuMpgPath,
                    vobs, chaps, aud, audCodecs, sub, bNames, bTargets, bRects
                )
            } else {
                nativeGenerateDvdAuthorXml(
                    destDir, tvStdCode, aspectCode, audioCodecCode, menuMpgPath,
                    vobs, chaps, aud, sub, bNames, bTargets, bRects
                )
            }
        } else {
            jvmGenerateDvdAuthorXml(destDir, tvStdCode, aspectCode, audioCodecCode, menuMpgPath, titles, buttons)
        }
    }

    fun generateMenuSpumuxXml(
        tvStdCode: Int,
        highlightPngPath: String,
        selectPngPath: String,
        buttons: List<XmlMenuButtonInput>
    ): String {
        val bNames = buttons.map { it.name }.toTypedArray()
        val bRects = IntArray(buttons.size * 4)
        buttons.forEachIndexed { idx, b ->
            bRects[idx * 4 + 0] = b.x0
            bRects[idx * 4 + 1] = b.y0
            bRects[idx * 4 + 2] = b.x1
            bRects[idx * 4 + 3] = b.y1
        }
        return if (nativeAvailable) {
            nativeGenerateMenuSpumuxXml(tvStdCode, highlightPngPath, selectPngPath, bNames, bRects)
        } else {
            jvmGenerateMenuSpumuxXml(tvStdCode, highlightPngPath, selectPngPath, buttons)
        }
    }

    fun generateSubtitleSpumuxXml(
        tvStdCode: Int,
        frames: List<XmlSubtitleFrameInput>
    ): String {
        val starts = frames.map { it.startMs }.toLongArray()
        val ends = frames.map { it.endMs }.toLongArray()
        val paths = frames.map { it.pngPath }.toTypedArray()
        val forces = frames.map { it.force }.toBooleanArray()
        return if (nativeAvailable) {
            if (frames.any { it.force }) {
                nativeGenerateSubtitleSpumuxXmlEx(tvStdCode, starts, ends, paths, forces)
            } else {
                nativeGenerateSubtitleSpumuxXml(tvStdCode, starts, ends, paths)
            }
        } else {
            jvmGenerateSubtitleSpumuxXml(tvStdCode, frames)
        }
    }

    fun xmlEscape(s: String): String = buildString(s.length + 16) {
        for (c in s) {
            when (c) {
                '&' -> append("&amp;")
                '<' -> append("&lt;")
                '>' -> append("&gt;")
                '"' -> append("&quot;")
                '\'' -> append("&apos;")
                else -> append(c)
            }
        }
    }

    fun formatChapterTimestamp(millis: Long): String {
        val clamped = max(0L, millis)
        val totalSec = clamped / 1000L
        val ms = clamped % 1000L
        val h = totalSec / 3600L
        val m = (totalSec % 3600L) / 60L
        val s = totalSec % 60L
        return String.format(Locale.US, "%02d:%02d:%02d.%03d", h, m, s, ms)
    }

    private fun formatMsToSpumux(millis: Long): String {
        val clamped = max(0L, millis)
        val totalSec = clamped / 1000L
        val cs = (clamped % 1000L) / 10L
        val h = totalSec / 3600L
        val m = (totalSec % 3600L) / 60L
        val s = totalSec % 60L
        return String.format(Locale.US, "%02d:%02d:%02d.%02d", h, m, s, cs)
    }

    private fun parseComplianceResponse(raw: String, bitrateBps: Long): ComplianceCheckResult {
        val lines = raw.lines().filter { it.isNotBlank() }
        val status = lines.firstOrNull()?.substringBefore('|').orEmpty()
        val errors = lines.drop(1).filter { it.startsWith("E:") }.map { it.removePrefix("E:") }
        val warnings = lines.drop(1).filter { it.startsWith("W:") }.map { it.removePrefix("W:") }
        return ComplianceCheckResult(
            valid = status == "OK",
            hardBlocked = status == "BLOCKED",
            bitrateBps = bitrateBps,
            errors = errors,
            warnings = warnings
        )
    }

    // --- Pure JVM fallbacks mirroring C++17 logic for host Robolectric / JVM tests ---

    private fun jvmCalculateCapacity(
        capacityCode: Int,
        customBytes: Long,
        totalVideoSeconds: Double,
        audioKbps: Int,
        subtitleKbps: Int,
        extraAudioZoneBytes: Long,
        manualVideoKbps: Int
    ): CapacityEstimate {
        val discBytes = when (capacityCode) {
            1 -> 8543666176L
            2 -> max(customBytes, 700000000L)
            else -> 4707319808L
        }
        val pctReserve = (discBytes.toDouble() * 0.025).toLong()
        val fixedReserve = 16L * 1024L * 1024L
        val overhead = pctReserve + fixedReserve
        val available = max(0L, discBytes - overhead - max(0L, extraAudioZoneBytes))

        if (totalVideoSeconds <= 0.1) {
            val rec = if (manualVideoKbps > 0) manualVideoKbps.coerceIn(1500, 9000) else 6000
            val est = max(0L, extraAudioZoneBytes)
            return CapacityEstimate(discBytes, overhead, available, est, rec, est <= (discBytes - overhead))
        }
        val totalTotalKbps = ((available.toDouble() * 8.0) / totalVideoSeconds) / 1000.0
        val audioSub = max(0, audioKbps) + max(0, subtitleKbps)
        val maxAllowed = max(1500, 9800 - audioSub)
        val rec = (floor(totalTotalKbps).toInt() - audioSub).coerceIn(1500, min(9000, maxAllowed))
        val usedV = if (manualVideoKbps > 0) manualVideoKbps.coerceIn(1500, maxAllowed) else rec
        val mediaBytes = (((usedV + audioSub).toDouble() * 1000.0 / 8.0) * totalVideoSeconds * 1.03).roundToLong()
        val est = mediaBytes + max(0L, extraAudioZoneBytes)
        return CapacityEstimate(discBytes, overhead, available, est, rec, est <= (discBytes - overhead))
    }

    private fun jvmCheckVideoCompliance(
        tvStdCode: Int,
        width: Int,
        height: Int,
        fps: Double,
        videoKbps: Int,
        audioCodecCode: Int,
        audioSampleRateHz: Int,
        audioKbps: Int,
        audioChannels: Int,
        titleCount: Int,
        audioTrackCount: Int,
        subtitleTrackCount: Int
    ): String {
        val errors = mutableListOf<String>()
        val warnings = mutableListOf<String>()
        if (titleCount !in 1..99) errors.add("DVD-Video supports between 1 and 99 titles.")
        if (audioTrackCount !in 1..8) errors.add("Each DVD-Video title allows 1 to 8 audio streams.")
        if (subtitleTrackCount !in 0..32) errors.add("Each DVD-Video title allows up to 32 subtitle streams.")
        if (tvStdCode == 0) {
            val okRes = (width == 720 && height == 480) || (width == 704 && height == 480) ||
                (width == 352 && height == 480) || (width == 352 && height == 240)
            if (!okRes) warnings.add("Source resolution will be scaled to NTSC 720x480.")
            if (abs(fps - 29.97) > 0.15 && abs(fps - 23.976) > 0.15) {
                warnings.add("Source frame rate will be conformed to NTSC 29.97 fps.")
            }
        } else {
            val okRes = (width == 720 && height == 576) || (width == 704 && height == 576) ||
                (width == 352 && height == 576) || (width == 352 && height == 288)
            if (!okRes) warnings.add("Source resolution will be scaled to PAL 720x576.")
            if (abs(fps - 25.0) > 0.15) {
                warnings.add("Source frame rate will be conformed to PAL 25 fps.")
            }
        }
        if (audioSampleRateHz != 48000) warnings.add("DVD-Video audio requires 48 kHz; FFmpeg will resample automatically.")
        val effectiveAudioKbps = if (audioCodecCode == 2) {
            if (audioChannels <= 1) 768 else 1536
        } else audioKbps
        if (videoKbps > 9800) errors.add("Video bitrate exceeds DVD-Video maximum of 9800 kbps.")
        if (videoKbps + effectiveAudioKbps > 10080) errors.add("Combined video + audio bitrate exceeds DVD-Video 10.08 Mbps mux limit.")
        if (audioCodecCode == 2 && audioChannels > 2) {
            warnings.add("DVD-Video 16-bit LPCM uses stereo/mono (1536/768 kbps); 5.1 requires AC-3 or DCA/DTS.")
        }
        if (audioCodecCode == 3) {
            warnings.add("DCA/DTS uses FFmpeg's experimental encoder (-strict -2); 768 or 1536 kbps recommended and some players expect AC-3 as primary audio.")
        }
        return buildString {
            appendLine(if (errors.isEmpty()) "OK" else "ERR")
            errors.forEach { appendLine("E:$it") }
            warnings.forEach { appendLine("W:$it") }
        }
    }

    private fun jvmCheckAudioCompliance(
        groupCount: Int,
        maxTracksInGroup: Int,
        sampleRateHz: Int,
        bitsPerSample: Int,
        channels: Int,
        audioCodecCode: Int
    ): String {
        val isMlp = (audioCodecCode == 1)
        val errors = mutableListOf<String>()
        val warnings = mutableListOf<String>()
        val validRate = sampleRateHz in listOf(44100, 48000, 88200, 96000, 176400, 192000)
        if (groupCount !in 1..9) errors.add("DVD-Audio supports 1 to 9 audio groups.")
        if (maxTracksInGroup !in 1..99) errors.add("Each DVD-Audio group allows 1 to 99 tracks.")
        if (!validRate) errors.add("DVD-Audio sample rate must be 44.1, 48, 88.2, 96, 176.4, or 192 kHz.")
        if (isMlp) {
            if (bitsPerSample != 16 && bitsPerSample != 20 && bitsPerSample != 24) {
                errors.add("MLP supports 16-, 20-, or 24-bit audio.")
            }
        } else {
            if (bitsPerSample != 16 && bitsPerSample != 24) {
                errors.add("Uncompressed LPCM supports 16-bit or 24-bit (select MLP for 20-bit).")
            }
        }
        if (channels !in 1..6) errors.add("DVD-Audio supports 1 to 6 channels (mono up to 5.1 surround).")
        if ((sampleRateHz == 176400 || sampleRateHz == 192000) && channels > 2) {
            errors.add("176.4 kHz and 192 kHz DVD-Audio tracks are limited to mono or stereo (<= 2 channels).")
        }
        val bps = sampleRateHz.toLong() * bitsPerSample.toLong() * channels.toLong()
        if (!isMlp) {
            if (bps > 9600000L) {
                val mbps = String.format(Locale.US, "%.2f", bps / 1_000_000.0)
                errors.add("Uncompressed LPCM stream rate ($mbps Mbps) exceeds the DVD-Audio 9.6 Mbps hardware ceiling. Switch to MLP lossless packing or lower rate/channels.")
            }
        } else {
            val estMlpBps = (bps * 62L) / 100L
            if (estMlpBps > 9600000L) {
                warnings.add("Estimated MLP stream rate approaches 9.6 Mbps ceiling; lossy quantization fallback will engage automatically if needed.")
            } else if (bps > 9600000L) {
                warnings.add("Uncompressed PCM exceeds 9.6 Mbps; MLP packs this stream within the 9.6 Mbps DVD-Audio ceiling.")
            }
        }
        return buildString {
            append(if (errors.isEmpty()) "OK" else "BLOCKED").append('|').appendLine(bps)
            errors.forEach { appendLine("E:$it") }
            warnings.forEach { appendLine("W:$it") }
        }
    }

    private fun jvmGenerateIntervalChapters(durationMs: Long, intervalSeconds: Int): String {
        val safeInterval = max(5, intervalSeconds)
        val out = mutableListOf(formatChapterTimestamp(0L))
        if (durationMs > 1000L) {
            val stepMs = safeInterval * 1000L
            var pos = stepMs
            while (pos < durationMs - 500L) {
                out.add(formatChapterTimestamp(pos))
                pos += stepMs
            }
        }
        return out.joinToString(",")
    }

    private fun jvmBuildVideoFitFilter(
        tvStdCode: Int,
        aspectCode: Int,
        fitModeCode: Int,
        resolutionProfileCode: Int = 0
    ): String {
        val isPal = (tvStdCode == 1)
        val is169 = (aspectCode != 1)
        val (w, h, tsar) = when (resolutionProfileCode) {
            1 -> if (isPal) Triple(704, 576, if (is169) "16/11" else "12/11")
                else Triple(704, 480, if (is169) "40/33" else "10/11")
            2 -> if (isPal) Triple(352, 576, if (is169) "32/11" else "24/11")
                else Triple(352, 480, if (is169) "80/33" else "20/11")
            3 -> if (isPal) Triple(352, 288, if (is169) "16/11" else "12/11")
                else Triple(352, 240, if (is169) "40/33" else "10/11")
            else -> if (isPal) Triple(720, 576, if (is169) "64/45" else "16/15")
                else Triple(720, 480, if (is169) "32/27" else "8/9")
        }
        val tdar = if (is169) "16/9" else "4/3"
        return when (fitModeCode) {
            1 -> "scale=w='if(gt(dar,($tdar)),max($w,ceil($h*dar/($tsar)/2)*2),$w)':" +
                "h='if(gt(dar,($tdar)),$h,max($h,ceil($w*($tsar)/dar/2)*2))'," +
                "crop=$w:$h:(iw-$w)/2:(ih-$h)/2,setsar=$tsar,setdar=$tdar"
            2 -> "scale=$w:$h,setsar=$tsar,setdar=$tdar"
            else -> "scale=w='if(gt(dar,($tdar)),$w,max(2,min($w,trunc($h*dar/($tsar)/2)*2)))':" +
                "h='if(gt(dar,($tdar)),max(2,min($h,trunc($w*($tsar)/dar/2)*2)),$h)'," +
                "pad=$w:$h:(ow-iw)/2:(oh-ih)/2:color=black,setsar=$tsar,setdar=$tdar"
        }
    }

    private fun jvmBuildVideoTranscodeConfiguredArgs(
        inputPath: String,
        outputPath: String,
        tvStdCode: Int,
        aspectCode: Int,
        fitModeCode: Int,
        resolutionProfileCode: Int,
        videoKbps: Int,
        rateControlCode: Int,
        minBitrateKbps: Int,
        maxBitrateKbps: Int,
        bufsizeKbps: Int,
        passNumber: Int,
        passLogPrefix: String,
        pulldown23976: Boolean,
        palSpeedup4Pct: Boolean,
        remuxCopy: Boolean,
        chaptersCsv: String,
        sourceFps: Double,
        scanModeCode: Int,
        deinterlace: Boolean,
        audioNormalize: Boolean,
        audioStreams: List<AudioStreamPresetInput>,
        singleAudioCodecCode: Int = 0,
        singleAudioKbps: Int = 224,
        singleAudioChannels: Int = 2,
        singleSourceAudioChannels: Int = 2
    ): List<String> {
        val isPal = tvStdCode == 1
        val canRemux = remuxCopy &&
            audioStreams.size <= 1 &&
            fitModeCode == 0 &&
            resolutionProfileCode == 0 &&
            passNumber == 0 &&
            !audioNormalize &&
            scanModeCode == 0 &&
            !deinterlace &&
            !(isPal && palSpeedup4Pct) &&
            !(!isPal && pulldown23976)
        if (canRemux) {
            return listOf("-y", "-fflags", "+genpts", "-i", inputPath, "-c", "copy", "-avoid_negative_ts", "make_zero", "-f", "dvd", outputPath)
        }
        val vKbps = videoKbps.coerceIn(1500, 9000)
        val isCbr = rateControlCode == 1
        val effectivePass = if (isCbr) 0 else passNumber.coerceIn(0, 2)
        val isPass1 = effectivePass == 1
        val maxKbps = if (isCbr) vKbps else (if (maxBitrateKbps > 0) maxBitrateKbps else 9000).coerceIn(vKbps, 9800)
        val minKbps = if (isCbr) vKbps else (if (minBitrateKbps > 0) minBitrateKbps.coerceIn(0, vKbps) else 0)
        val bufKbps = (if (bufsizeKbps > 0) bufsizeKbps else 1835).coerceIn(512, 4096)

        val args = mutableListOf("-y", "-i", inputPath)
        if (!isPass1 && audioStreams.isNotEmpty()) {
            args.addAll(listOf("-map", "0:v:0"))
            audioStreams.forEach { s ->
                args.addAll(listOf("-map", "0:a:${max(0, s.sourceStreamIndex)}"))
            }
        }
        args.addAll(
            listOf(
                "-target", if (isPal) "pal-dvd" else "ntsc-dvd",
                "-c:v", "mpeg2video", "-b:v", "${vKbps}k"
            )
        )
        if (isCbr) {
            args.addAll(listOf("-minrate", "${vKbps}k", "-maxrate", "${vKbps}k"))
        } else {
            if (minKbps > 0) args.addAll(listOf("-minrate", "${minKbps}k"))
            args.addAll(listOf("-maxrate", "${maxKbps}k"))
        }
        args.addAll(
            listOf(
                "-bufsize", "${bufKbps}k",
                "-aspect", if (aspectCode == 1) "4:3" else "16:9",
                "-pix_fmt", "yuv420p"
            )
        )
        if (effectivePass == 1 || effectivePass == 2) {
            args.addAll(listOf("-pass", effectivePass.toString()))
            if (passLogPrefix.isNotEmpty()) {
                args.addAll(listOf("-passlogfile", passLogPrefix))
            }
        }

        val vf = StringBuilder()
        if (deinterlace) {
            vf.append(if (scanModeCode == 0) "bwdif=mode=send_frame," else "bwdif=mode=send_field,")
        }
        vf.append(jvmBuildVideoFitFilter(tvStdCode, aspectCode, fitModeCode, resolutionProfileCode))
        val isTff = scanModeCode == 1
        val isBff = scanModeCode == 2
        val isInterlaceX2 = scanModeCode == 3
        val useInterlace = isTff || isBff || isInterlaceX2
        if (isTff || isBff) {
            val effectiveFps = if (sourceFps > 0.0) {
                if (deinterlace) sourceFps * 2.0 else sourceFps
            } else {
                if (deinterlace) (if (isPal) 50.0 else 59.94) else (if (isPal) 25.0 else 29.97)
            }
            if (effectiveFps < 45.0) {
                vf.append(if (isPal) ",fps=50" else ",fps=60000/1001")
            }
            vf.append(if (isTff) ",tinterlace=mode=interleave_top" else ",tinterlace=mode=interleave_bottom")
            args.addAll(listOf("-flags", "+ilme+ildct", "-top", if (isTff) "1" else "0"))
        } else if (isInterlaceX2) {
            vf.append(",tinterlace=6,setfield=tff")
            args.addAll(listOf("-flags", "+ilme+ildct", "-top", "1"))
        }
        if (isPal && palSpeedup4Pct) vf.append(",setpts=PTS/1.0427083")
        args.addAll(listOf("-vf", vf.toString()))
        if (isPal && palSpeedup4Pct && !isInterlaceX2) {
            args.addAll(listOf("-r", "25"))
        } else if (!isPal && pulldown23976 && !useInterlace) {
            args.addAll(listOf("-r", "24000/1001"))
        }

        if (isPass1) {
            if (chaptersCsv.isNotBlank()) args.addAll(listOf("-force_key_frames", chaptersCsv))
            args.addAll(listOf("-an", "-f", "null", "/dev/null"))
            return args
        }

        if (audioStreams.isNotEmpty()) {
            if (audioStreams.any { it.codecCode == 3 }) {
                args.addAll(listOf("-strict", "-2"))
            }
            audioStreams.forEachIndexed { idx, s ->
                val ch = s.channels.coerceIn(1, 6)
                val useSurroundUpmix = (s.codecCode == 0 || s.codecCode == 3) && ch == 6 && s.sourceChannels in 1..2
                val afParts = mutableListOf<String>()
                if (isPal && palSpeedup4Pct) afParts.add("atempo=1.0427083")
                if (s.delayMs > 0) {
                    afParts.add("adelay=${s.delayMs}:all=1")
                } else if (s.delayMs < 0) {
                    afParts.add(String.format(Locale.US, "atrim=start=%.3f,asetpts=PTS-STARTPTS", -s.delayMs / 1000.0))
                }
                if (useSurroundUpmix) afParts.add("surround=chl_out=5.1")
                if (audioNormalize) afParts.add("loudnorm=I=-16:TP=-1.5:LRA=11")
                if (s.codecCode == 2) {
                    afParts.add("aresample=48000:async=1:first_pts=0")
                } else if ((isPal && palSpeedup4Pct) || s.delayMs != 0 || audioNormalize) {
                    afParts.add("aresample=48000")
                }
                if (afParts.isNotEmpty()) {
                    args.addAll(listOf("-filter:a:$idx", afParts.joinToString(",")))
                }
                when (s.codecCode) {
                    1 -> args.addAll(listOf("-c:a:$idx", "mp2", "-b:a:$idx", "${s.bitrateKbps.coerceIn(128, 384)}k", "-ar:a:$idx", "48000", "-ac:a:$idx", min(ch, 2).toString()))
                    2 -> args.addAll(listOf("-c:a:$idx", "pcm_dvd", "-sample_fmt:a:$idx", "s16", "-ar:a:$idx", "48000", "-ac:a:$idx", min(ch, 2).toString()))
                    3 -> args.addAll(listOf("-c:a:$idx", "dca", "-b:a:$idx", "${s.bitrateKbps.coerceIn(384, 1536)}k", "-ar:a:$idx", "48000", "-ac:a:$idx", ch.toString()))
                    else -> args.addAll(listOf("-c:a:$idx", "ac3", "-b:a:$idx", "${s.bitrateKbps.coerceIn(128, 448)}k", "-ar:a:$idx", "48000", "-ac:a:$idx", ch.toString()))
                }
            }
        } else {
            val ch = singleAudioChannels.coerceIn(1, 6)
            val useSurroundUpmix = (singleAudioCodecCode == 0 || singleAudioCodecCode == 3) && ch == 6 && singleSourceAudioChannels in 1..2
            val afParts = mutableListOf<String>()
            if (isPal && palSpeedup4Pct) afParts.add("atempo=1.0427083")
            if (useSurroundUpmix) afParts.add("surround=chl_out=5.1")
            if (audioNormalize) afParts.add("loudnorm=I=-16:TP=-1.5:LRA=11")
            if (singleAudioCodecCode == 2) {
                afParts.add("aresample=48000:async=1:first_pts=0")
            } else if ((isPal && palSpeedup4Pct) || audioNormalize) {
                afParts.add("aresample=48000")
            }
            if (afParts.isNotEmpty()) {
                args.addAll(listOf("-af", afParts.joinToString(",")))
            }
            when (singleAudioCodecCode) {
                1 -> args.addAll(listOf("-c:a", "mp2", "-b:a", "${singleAudioKbps.coerceIn(128, 384)}k", "-ar", "48000", "-ac", min(ch, 2).toString()))
                2 -> args.addAll(listOf("-c:a", "pcm_dvd", "-sample_fmt", "s16", "-ar", "48000", "-ac", min(ch, 2).toString()))
                3 -> args.addAll(listOf("-c:a", "dca", "-strict", "-2", "-b:a", "${singleAudioKbps.coerceIn(384, 1536)}k", "-ar", "48000", "-ac", ch.toString()))
                else -> args.addAll(listOf("-c:a", "ac3", "-b:a", "${singleAudioKbps.coerceIn(128, 448)}k", "-ar", "48000", "-ac", ch.toString()))
            }
        }
        if (chaptersCsv.isNotBlank()) args.addAll(listOf("-force_key_frames", chaptersCsv))
        args.addAll(listOf("-f", "dvd", outputPath))
        return args
    }

    private fun jvmBuildVideoTranscodeArgs(
        inputPath: String,
        outputPath: String,
        tvStdCode: Int,
        aspectCode: Int,
        videoKbps: Int,
        audioCodecCode: Int,
        audioKbps: Int,
        audioChannels: Int,
        pulldown23976: Boolean,
        palSpeedup4Pct: Boolean,
        remuxCopy: Boolean,
        chaptersCsv: String,
        sourceFps: Double,
        scanModeCode: Int,
        deinterlace: Boolean,
        sourceAudioChannels: Int
    ): List<String> {
        return jvmBuildVideoTranscodeConfiguredArgs(
            inputPath = inputPath,
            outputPath = outputPath,
            tvStdCode = tvStdCode,
            aspectCode = aspectCode,
            fitModeCode = 0,
            resolutionProfileCode = 0,
            videoKbps = videoKbps,
            rateControlCode = 0,
            minBitrateKbps = 0,
            maxBitrateKbps = 9000,
            bufsizeKbps = 1835,
            passNumber = 0,
            passLogPrefix = "",
            pulldown23976 = pulldown23976,
            palSpeedup4Pct = palSpeedup4Pct,
            remuxCopy = remuxCopy,
            chaptersCsv = chaptersCsv,
            sourceFps = sourceFps,
            scanModeCode = scanModeCode,
            deinterlace = deinterlace,
            audioNormalize = false,
            audioStreams = emptyList(),
            singleAudioCodecCode = audioCodecCode,
            singleAudioKbps = audioKbps,
            singleAudioChannels = audioChannels,
            singleSourceAudioChannels = sourceAudioChannels
        )
    }

    private fun jvmGenerateDvdAuthorXml(
        destDir: String,
        tvStdCode: Int,
        aspectCode: Int,
        audioCodecCode: Int,
        menuMpgPath: String,
        titles: List<XmlTitleInput>,
        buttons: List<XmlMenuButtonInput>
    ): String {
        val fmt = if (tvStdCode == 1) "pal" else "ntsc"
        val aspect = if (aspectCode == 1) "4:3" else "16:9"
        val audFmt = when (audioCodecCode) {
            1 -> "mp2"
            2 -> "pcm"
            3 -> "dts"
            else -> "ac3"
        }
        val hasMenu = menuMpgPath.isNotEmpty() && buttons.isNotEmpty()

        data class ResolvedAudio(val format: String, val lang: String)
        data class TitlesetGroup(
            val audios: List<ResolvedAudio>,
            val subLangs: List<String>,
            val titleIndices: MutableList<Int>
        )

        val groups = mutableListOf<TitlesetGroup>()
        val globalToTsLocal = Array(titles.size) { 1 to 1 }

        titles.forEachIndexed { idx, t ->
            val audioCount = when {
                t.audioLangs.isNotEmpty() -> t.audioLangs.size
                t.audioCodecCodes.isNotEmpty() -> t.audioCodecCodes.size
                else -> 0
            }
            val resolvedAudios = if (audioCount == 0) {
                listOf(ResolvedAudio(audFmt, "en"))
            } else {
                (0 until audioCount).map { aIdx ->
                    val sFmt = when (t.audioCodecCodes.getOrNull(aIdx)) {
                        1 -> "mp2"
                        2 -> "pcm"
                        3 -> "dts"
                        0 -> "ac3"
                        else -> audFmt
                    }
                    ResolvedAudio(sFmt, t.audioLangs.getOrNull(aIdx).orEmpty())
                }
            }
            val canAppend = groups.isNotEmpty() &&
                groups.last().titleIndices.size < 99 &&
                groups.last().audios == resolvedAudios &&
                groups.last().subLangs == t.subLangs
            if (!canAppend) {
                groups.add(TitlesetGroup(resolvedAudios, t.subLangs, mutableListOf()))
            }
            val tsNum = groups.size
            val localNum = groups.last().titleIndices.size + 1
            groups.last().titleIndices.add(idx)
            globalToTsLocal[idx] = tsNum to localNum
        }

        val multiTitleset = groups.size > 1
        val routerMenuNum = if (hasMenu) 2 else 1

        return buildString {
            append("<dvdauthor dest=\"").append(xmlEscape(destDir)).append("\">\n")
            append("  <vmgm>\n")
            if (hasMenu) {
                append("    <menus>\n")
                append("      <video format=\"").append(fmt).append("\" aspect=\"").append(aspect).append("\"/>\n")
                append("      <pgc entry=\"title\">\n")
                append("        <vob file=\"").append(xmlEscape(menuMpgPath)).append("\" pause=\"inf\"/>\n")
                buttons.forEach { b ->
                    val tgt = if (titles.isNotEmpty()) b.targetTitle.coerceIn(1, titles.size) else max(1, b.targetTitle)
                    if (multiTitleset && titles.isNotEmpty()) {
                        val (tsNum, localNum) = globalToTsLocal[tgt - 1]
                        append("        <button name=\"").append(xmlEscape(b.name))
                            .append("\">jump titleset ").append(tsNum).append(" title ").append(localNum).append(";</button>\n")
                    } else {
                        append("        <button name=\"").append(xmlEscape(b.name))
                            .append("\">jump title ").append(tgt).append(";</button>\n")
                    }
                }
                append("      </pgc>\n")
                if (multiTitleset) {
                    append("      <pgc>\n        <pre>\n")
                    for (gIdx in 1 until groups.size) {
                        val tsNum = gIdx + 1
                        append("          if (g0 eq ").append(tsNum).append(") jump titleset ").append(tsNum).append(" title 1;\n")
                    }
                    append("          jump menu 1;\n")
                    append("        </pre>\n      </pgc>\n")
                }
                append("    </menus>\n")
            } else if (titles.isNotEmpty()) {
                append("    <fpc>jump title 1;</fpc>\n")
                if (multiTitleset) {
                    append("    <menus>\n")
                    append("      <video format=\"").append(fmt).append("\" aspect=\"").append(aspect).append("\"/>\n")
                    append("      <pgc entry=\"title\">\n        <pre>\n")
                    for (gIdx in 1 until groups.size) {
                        val tsNum = gIdx + 1
                        append("          if (g0 eq ").append(tsNum).append(") jump titleset ").append(tsNum).append(" title 1;\n")
                    }
                    append("          exit;\n")
                    append("        </pre>\n      </pgc>\n")
                    append("    </menus>\n")
                }
            }
            append("  </vmgm>\n")
            groups.forEachIndexed { gIdx, grp ->
                append("  <titleset>\n    <titles>\n")
                append("      <video format=\"").append(fmt).append("\" aspect=\"").append(aspect).append("\"/>\n")
                grp.audios.forEach { a ->
                    append("      <audio format=\"").append(a.format).append("\"")
                    if (a.format == "pcm") append(" quant=\"16bps\" samplerate=\"48khz\"")
                    if (a.lang.isNotEmpty()) append(" lang=\"").append(xmlEscape(a.lang)).append("\"")
                    append("/>\n")
                }
                grp.subLangs.forEach { sLang ->
                    append("      <subpicture")
                    if (sLang.isNotEmpty()) append(" lang=\"").append(xmlEscape(sLang)).append("\"")
                    append("/>\n")
                }
                grp.titleIndices.forEachIndexed { localIdx, globalIdx ->
                    val t = titles[globalIdx]
                    append("      <pgc>\n        <vob file=\"").append(xmlEscape(t.vobPath)).append("\"")
                    if (t.chaptersCsv.isNotEmpty()) append(" chapters=\"").append(xmlEscape(t.chaptersCsv)).append("\"")
                    append("/>\n")
                    val post = when {
                        localIdx + 1 < grp.titleIndices.size -> "jump title ${localIdx + 2};"
                        gIdx + 1 < groups.size -> "g0 = ${gIdx + 2}; call vmgm menu $routerMenuNum;"
                        hasMenu -> "call vmgm menu 1;"
                        else -> "exit;"
                    }
                    append("        <post>").append(post).append("</post>\n")
                    append("      </pgc>\n")
                }
                append("    </titles>\n  </titleset>\n")
            }
            append("</dvdauthor>\n")
        }
    }

    private fun jvmGenerateMenuSpumuxXml(
        tvStdCode: Int,
        highlightPngPath: String,
        selectPngPath: String,
        buttons: List<XmlMenuButtonInput>
    ): String {
        val fmt = if (tvStdCode == 1) "PAL" else "NTSC"
        return buildString {
            append("<subpictures format=\"").append(fmt).append("\">\n  <stream>\n")
            append("    <spu start=\"00:00:00.00\" force=\"yes\" highlight=\"").append(xmlEscape(highlightPngPath))
                .append("\" select=\"").append(xmlEscape(selectPngPath))
                .append("\">\n")
            buttons.forEach { b ->
                append("      <button name=\"").append(xmlEscape(b.name))
                    .append("\" x0=\"").append(b.x0).append("\" y0=\"").append(b.y0)
                    .append("\" x1=\"").append(b.x1).append("\" y1=\"").append(b.y1).append("\"/>\n")
            }
            append("    </spu>\n  </stream>\n</subpictures>\n")
        }
    }

    private fun jvmGenerateSubtitleSpumuxXml(
        tvStdCode: Int,
        frames: List<XmlSubtitleFrameInput>
    ): String {
        val fmt = if (tvStdCode == 1) "PAL" else "NTSC"
        return buildString {
            append("<subpictures format=\"").append(fmt).append("\">\n  <stream>\n")
            frames.forEach { f ->
                append("    <spu start=\"").append(formatMsToSpumux(f.startMs))
                    .append("\" end=\"").append(formatMsToSpumux(f.endMs))
                    .append("\" image=\"").append(xmlEscape(f.pngPath))
                    .append("\" xoffset=\"0\" yoffset=\"0\"")
                if (f.force) append(" force=\"yes\"")
                append("/>\n")
            }
            append("  </stream>\n</subpictures>\n")
        }
    }

    private external fun nativeVersion(): String
    private external fun nativeCalculateCapacity(
        capacityCode: Int,
        customBytes: Long,
        totalVideoSeconds: Double,
        audioKbps: Int,
        subtitleKbps: Int,
        extraAudioZoneBytes: Long,
        manualVideoKbps: Int
    ): LongArray

    private external fun nativeCheckVideoCompliance(
        tvStdCode: Int,
        width: Int,
        height: Int,
        fps: Double,
        videoKbps: Int,
        audioCodecCode: Int,
        audioSampleRateHz: Int,
        audioKbps: Int,
        audioChannels: Int,
        titleCount: Int,
        audioTrackCount: Int,
        subtitleTrackCount: Int
    ): String

    private external fun nativeCheckAudioCompliance(
        groupCount: Int,
        maxTracksInGroup: Int,
        sampleRateHz: Int,
        bitsPerSample: Int,
        channels: Int,
        audioCodecCode: Int
    ): String

    private external fun nativeGenerateIntervalChapters(durationMs: Long, intervalSeconds: Int): String
    private external fun nativeBuildForceKeyFrames(millisArray: LongArray): String

    private external fun nativeBuildVideoTranscodeArgs(
        inputPath: String,
        outputPath: String,
        tvStdCode: Int,
        aspectCode: Int,
        videoKbps: Int,
        audioCodecCode: Int,
        audioKbps: Int,
        audioChannels: Int,
        pulldown23976: Boolean,
        palSpeedup4Pct: Boolean,
        remuxCopy: Boolean,
        chaptersCsv: String,
        sourceFps: Double,
        scanModeCode: Int,
        deinterlace: Boolean,
        sourceAudioChannels: Int
    ): Array<String>

    private external fun nativeBuildDvdaWavArgs(
        inputPath: String,
        outputWavPath: String,
        sampleRateHz: Int,
        bitsPerSample: Int,
        channels: Int
    ): Array<String>

    private external fun nativeBuildDvdaMlpArgs(
        inputPath: String,
        outputMlpPath: String,
        sampleRateHz: Int,
        bitsPerSample: Int,
        channels: Int,
        restartIntervalFrames: Int,
        lossyFallback: Boolean,
        sourceChannels: Int
    ): Array<String>

    private external fun nativeBuildStandaloneConvertArgs(
        presetId: String,
        inputPath: String,
        outputPath: String,
        tvStdCode: Int
    ): Array<String>

    private external fun nativeBuildSlideshowArgs(
        concatListPath: String,
        audioPath: String,
        outputMpgPath: String,
        tvStdCode: Int,
        aspectCode: Int,
        videoKbps: Int,
        totalSeconds: Double
    ): Array<String>

    private external fun nativeGenerateDvdAuthorXml(
        destDir: String,
        tvStdCode: Int,
        aspectCode: Int,
        audioCodecCode: Int,
        menuMpgPath: String,
        titleVobPaths: Array<String>,
        titleChaptersCsv: Array<String>,
        titleAudioLangsPipe: Array<String>,
        titleSubLangsPipe: Array<String>,
        buttonNames: Array<String>,
        buttonTargets: IntArray,
        buttonRectsFlat: IntArray
    ): String

    private external fun nativeGenerateMenuSpumuxXml(
        tvStdCode: Int,
        highlightPngPath: String,
        selectPngPath: String,
        buttonNames: Array<String>,
        buttonRectsFlat: IntArray
    ): String

    private external fun nativeGenerateSubtitleSpumuxXml(
        tvStdCode: Int,
        startMsArray: LongArray,
        endMsArray: LongArray,
        pngPaths: Array<String>
    ): String

    private external fun nativeBuildVideoFitFilter(
        tvStdCode: Int,
        aspectCode: Int,
        fitModeCode: Int
    ): String

    private external fun nativeBuildVideoTranscodeMultiAudioArgs(
        inputPath: String,
        outputPath: String,
        tvStdCode: Int,
        aspectCode: Int,
        fitModeCode: Int,
        videoKbps: Int,
        pulldown23976: Boolean,
        palSpeedup4Pct: Boolean,
        remuxCopy: Boolean,
        chaptersCsv: String,
        sourceFps: Double,
        scanModeCode: Int,
        deinterlace: Boolean,
        streamSourceIndices: IntArray,
        streamCodecCodes: IntArray,
        streamBitratesKbps: IntArray,
        streamChannels: IntArray,
        streamSourceChannels: IntArray,
        streamSampleRates: IntArray,
        streamDelaysMs: IntArray,
        streamLangs: Array<String>
    ): Array<String>

    private external fun nativeGenerateDvdAuthorXmlEx(
        destDir: String,
        tvStdCode: Int,
        aspectCode: Int,
        audioCodecCode: Int,
        menuMpgPath: String,
        titleVobPaths: Array<String>,
        titleChaptersCsv: Array<String>,
        titleAudioLangsPipe: Array<String>,
        titleAudioCodecsPipe: Array<String>,
        titleSubLangsPipe: Array<String>,
        buttonNames: Array<String>,
        buttonTargets: IntArray,
        buttonRectsFlat: IntArray
    ): String

    private external fun nativeGenerateSubtitleSpumuxXmlEx(
        tvStdCode: Int,
        startMsArray: LongArray,
        endMsArray: LongArray,
        pngPaths: Array<String>,
        forceFlags: BooleanArray
    ): String

    private external fun nativeBuildVideoFitFilterEx(
        tvStdCode: Int,
        aspectCode: Int,
        fitModeCode: Int,
        resolutionProfileCode: Int
    ): String

    private external fun nativeBuildVideoTranscodeConfiguredArgs(
        inputPath: String,
        outputPath: String,
        tvStdCode: Int,
        aspectCode: Int,
        fitModeCode: Int,
        resolutionProfileCode: Int,
        videoKbps: Int,
        rateControlCode: Int,
        minBitrateKbps: Int,
        maxBitrateKbps: Int,
        bufsizeKbps: Int,
        passNumber: Int,
        passLogPrefix: String,
        pulldown23976: Boolean,
        palSpeedup4Pct: Boolean,
        remuxCopy: Boolean,
        chaptersCsv: String,
        sourceFps: Double,
        scanModeCode: Int,
        deinterlace: Boolean,
        audioNormalize: Boolean,
        streamSourceIndices: IntArray,
        streamCodecCodes: IntArray,
        streamBitratesKbps: IntArray,
        streamChannels: IntArray,
        streamSourceChannels: IntArray,
        streamSampleRates: IntArray,
        streamDelaysMs: IntArray,
        streamLangs: Array<String>
    ): Array<String>
}
