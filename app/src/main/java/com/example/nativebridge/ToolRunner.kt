package com.example.nativebridge

import android.content.Context
import android.media.MediaMetadataRetriever
import com.example.domain.DetectedAudioStream
import com.example.domain.DetectedSubtitleStream
import com.example.domain.DvdLanguages
import com.example.domain.TvStandard
import org.json.JSONObject
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.io.RandomAccessFile
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs

data class BinaryInventory(
    val nativeLibDir: String,
    val ffmpeg: File?,
    val ffprobe: File?,
    val dvdauthor: File?,
    val spumux: File?,
    val dvdaAuthor: File?,
    val mkisofs: File?
) {
    fun allToolsReady(): Boolean =
        ffmpeg != null && ffprobe != null && dvdauthor != null && spumux != null && dvdaAuthor != null && mkisofs != null

    fun summaryLine(): String {
        val items = listOf(
            "ffmpeg" to (ffmpeg != null),
            "ffprobe" to (ffprobe != null),
            "dvdauthor" to (dvdauthor != null),
            "spumux" to (spumux != null),
            "dvda-author" to (dvdaAuthor != null),
            "mkisofs" to (mkisofs != null)
        )
        return items.joinToString(" · ") { (name, ok) -> "$name:${if (ok) "OK" else "MISSING"}" }
    }
}

data class FfmpegCapabilities(
    val encoders: Set<String> = emptySet(),
    val filters: Set<String> = emptySet(),
    val tinterlaceModes: Set<String> = emptySet()
)

data class ProbeResult(
    val durationMs: Long = 0L,
    val width: Int = 0,
    val height: Int = 0,
    val fps: Double = 29.97,
    val avgFps: Double = 0.0,
    val rFrameRate: String = "",
    val avgFrameRate: String = "",
    val fieldOrder: String = "",
    val timeBase: String = "",
    val sourceSar: String = "",
    val sourceDar: String = "",
    val videoCodec: String = "",
    val audioCodec: String = "",
    val audioSampleRateHz: Int = 48000,
    val audioChannels: Int = 2,
    val bitDepth: Int = 16,
    val bitrateKbps: Int = 0,
    val chapterTimestampsMs: List<Long> = emptyList(),
    val detectedAudioStreams: List<DetectedAudioStream> = emptyList(),
    val detectedSubtitleStreams: List<DetectedSubtitleStream> = emptyList()
) {
    val isInterlaced: Boolean
        get() = fieldOrder.lowercase(Locale.US) in setOf("tt", "bb", "tb", "bt")

    val isMpeg2Video: Boolean
        get() = videoCodec.equals("mpeg2video", ignoreCase = true) ||
            videoCodec.equals("mpeg2", ignoreCase = true)

    val isMpeg1Video: Boolean
        get() = videoCodec.equals("mpeg1video", ignoreCase = true) ||
            videoCodec.equals("mpeg1", ignoreCase = true)

    fun isDvdVideoRemuxCompliant(standard: TvStandard): Boolean {
        if (isMpeg1Video) return false
        if (!isMpeg2Video) return false
        val audioOk = audioCodec.equals("ac3", ignoreCase = true) ||
            audioCodec.equals("mp2", ignoreCase = true) ||
            audioCodec.equals("dts", ignoreCase = true) ||
            audioCodec.equals("dca", ignoreCase = true) ||
            audioCodec.startsWith("pcm_dvd", ignoreCase = true) ||
            detectedAudioStreams.any {
                it.codec.equals("ac3", ignoreCase = true) ||
                it.codec.equals("mp2", ignoreCase = true) ||
                it.codec.equals("dts", ignoreCase = true) ||
                it.codec.equals("dca", ignoreCase = true) ||
                it.codec.startsWith("pcm", ignoreCase = true)
            }
        val rateOk = audioSampleRateHz == 48000 || detectedAudioStreams.any { it.sampleRateHz == 48000 }
        if (!audioOk || !rateOk) return false
        return if (standard == TvStandard.NTSC) {
            val resOk = (width == 720 && height == 480) || (width == 704 && height == 480) ||
                (width == 352 && height == 480) || (width == 352 && height == 240)
            val fpsOk = abs(fps - 29.97) < 0.25 || abs(fps - 23.976) < 0.25 || abs(fps - 30.0) < 0.25
            resOk && fpsOk
        } else {
            val resOk = (width == 720 && height == 576) || (width == 704 && height == 576) ||
                (width == 352 && height == 576) || (width == 352 && height == 288)
            val fpsOk = abs(fps - 25.0) < 0.25
            resOk && fpsOk
        }
    }
}

data class ProcessExecResult(
    val exitCode: Int,
    val cancelled: Boolean,
    val stdout: String,
    val stderr: String
)

data class IsoVerificationResult(
    val valid: Boolean,
    val volumeId: String,
    val sectorCount: Long,
    val fileSizeBytes: Long,
    val hasIso9660Pvd: Boolean,
    val hasUdfBridge: Boolean,
    val details: List<String>
)

class ToolRunner(private val context: Context) {

    private val activeProcess = AtomicReference<Process?>(null)
    private val cancelledFlag = AtomicBoolean(false)
    @Volatile
    private var cachedCapabilities: FfmpegCapabilities? = null

    /**
     * Queries `libffmpeg.so` once for DVD-relevant encoders, filters, and supported `tinterlace` modes.
     */
    fun detectCapabilities(forceRefresh: Boolean = false): FfmpegCapabilities {
        if (!forceRefresh) cachedCapabilities?.let { return it }
        val bin = inventory().ffmpeg ?: return FfmpegCapabilities()

        val foundEncoders = mutableSetOf<String>()
        val targetEncoders = setOf("ac3", "mp2", "pcm_dvd", "dca", "mpeg2video", "mlp")
        val encRegex = Regex("""^\s*[A-Z.]{6}\s+([a-zA-Z0-9_]+)\b""")
        val encRes = runCatching {
            runBinary(bin, listOf("-hide_banner", "-encoders")) { line ->
                val m = encRegex.find(line) ?: return@runBinary
                val name = m.groupValues[1]
                if (name in targetEncoders) foundEncoders.add(name)
            }
        }.getOrNull()

        val foundFilters = mutableSetOf<String>()
        val targetFilters = setOf("scale", "crop", "pad", "setsar", "setdar", "fps", "bwdif", "tinterlace", "setfield", "loudnorm", "surround", "atempo", "aresample")
        val fltRegex = Regex("""^\s*[T.S.C]{3}\s+([a-zA-Z0-9_]+)\b""")
        runCatching {
            runBinary(bin, listOf("-hide_banner", "-filters")) { line ->
                val m = fltRegex.find(line) ?: return@runBinary
                val name = m.groupValues[1]
                if (name in targetFilters) foundFilters.add(name)
            }
        }

        val foundModes = mutableSetOf<String>()
        if ("tinterlace" in foundFilters) {
            val modeNames = listOf("interleave_top", "interleave_bottom", "interlacex2")
            runCatching {
                runBinary(bin, listOf("-hide_banner", "-h", "filter=tinterlace")) { line ->
                    val low = line.lowercase(Locale.US)
                    modeNames.forEach { m -> if (low.contains(m)) foundModes.add(m) }
                }
            }
        }

        val caps = FfmpegCapabilities(
            encoders = if (encRes != null && encRes.exitCode == 0) foundEncoders else emptySet(),
            filters = foundFilters,
            tinterlaceModes = foundModes
        )
        if (caps.encoders.isNotEmpty() || caps.filters.isNotEmpty()) {
            cachedCapabilities = caps
        }
        return caps
    }

    /**
     * Queries `libffmpeg.so -hide_banner -encoders` once and caches the available
     * DVD-compliant encoder names (e.g., ac3, mp2, pcm_dvd, dca, mpeg2video, mlp).
     */
    fun detectAvailableEncoders(forceRefresh: Boolean = false): Set<String> =
        detectCapabilities(forceRefresh).encoders

    fun inventory(): BinaryInventory {
        val nativeLibPath = context.applicationInfo?.nativeLibraryDir
        val dir = if (!nativeLibPath.isNullOrBlank()) File(nativeLibPath) else null
        fun findBin(soName: String): File? {
            val baseDir = dir ?: return null
            val f = File(baseDir, soName)
            return if (f.exists() && f.length() > 0L) f else null
        }
        return BinaryInventory(
            nativeLibDir = dir?.absolutePath.orEmpty(),
            ffmpeg = findBin("libffmpeg.so"),
            ffprobe = findBin("libffprobe.so"),
            dvdauthor = findBin("libdvdauthor.so"),
            spumux = findBin("libspumux.so"),
            dvdaAuthor = findBin("libdvda_author.so"),
            mkisofs = findBin("libmkisofs.so")
        )
    }

    fun markCancelled() {
        cancelledFlag.set(true)
    }

    fun isCancelled(): Boolean = cancelledFlag.get()

    fun cancelActiveProcess() {
        cancelledFlag.set(true)
        val proc = activeProcess.getAndSet(null) ?: return
        runCatching { proc.outputStream.close() }
        runCatching { proc.inputStream.close() }
        runCatching { proc.errorStream.close() }
        runCatching { proc.destroy() }
        if (android.os.Build.VERSION.SDK_INT >= 26) {
            runCatching {
                if (proc.isAlive) {
                    proc.waitFor(250L, java.util.concurrent.TimeUnit.MILLISECONDS)
                    if (proc.isAlive) proc.destroyForcibly()
                }
            }
        }
    }

    fun resetCancel() {
        cancelledFlag.set(false)
    }

    fun runBinary(
        binary: File,
        args: List<String>,
        tvStandard: TvStandard = TvStandard.NTSC,
        workDir: File? = null,
        captureStdout: Boolean = true,
        onLine: (String) -> Unit = {}
    ): ProcessExecResult {
        if (cancelledFlag.get()) {
            return ProcessExecResult(-1, true, "", "Cancelled before launch")
        }
        if (!binary.exists()) {
            return ProcessExecResult(
                127,
                false,
                "",
                "Native executable ${binary.name} is missing in ${binary.parentFile?.absolutePath}. Build native binaries with native/build.sh."
            )
        }
        if (!binary.canExecute()) {
            runCatching { binary.setExecutable(true, false) }
        }

        val cmd = ArrayList<String>(1 + args.size)
        cmd.add(binary.absolutePath)
        cmd.addAll(args)

        val pb = ProcessBuilder(cmd)
        workDir?.let {
            it.mkdirs()
            pb.directory(it)
        }
        val env = pb.environment()
        env["TMPDIR"] = context.cacheDir.apply { mkdirs() }.absolutePath
        env["HOME"] = context.filesDir.apply { mkdirs() }.absolutePath
        env["VIDEO_FORMAT"] = if (tvStandard == TvStandard.PAL) "PAL" else "NTSC"

        val process = try {
            pb.start()
        } catch (ioe: Exception) {
            return ProcessExecResult(
                126,
                false,
                "",
                "Failed to launch ${binary.name}: ${ioe.message ?: ioe.javaClass.simpleName}. Verify app permissions and native library installation."
            )
        }
        activeProcess.set(process)
        if (cancelledFlag.get()) {
            activeProcess.compareAndSet(process, null)
            runCatching { process.destroy() }
            return ProcessExecResult(-1, true, "", "Cancelled")
        }

        val stdoutBuf = StringBuilder()
        val stderrBuf = RollingStderrBuffer()

        val tOut = Thread {
            runCatching { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND) }
            runCatching {
                BufferedReader(InputStreamReader(process.inputStream)).use { reader ->
                    var line: String?
                    while (reader.readLine().also { line = it } != null) {
                        val l = line ?: continue
                        if (captureStdout && stdoutBuf.length < 65_536) stdoutBuf.appendLine(l)
                        if (!cancelledFlag.get()) onLine(l)
                    }
                }
            }
        }
        val tErr = Thread {
            runCatching { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND) }
            runCatching {
                BufferedReader(InputStreamReader(process.errorStream)).use { reader ->
                    var line: String?
                    while (reader.readLine().also { line = it } != null) {
                        val l = line ?: continue
                        stderrBuf.appendLine(l)
                        if (!cancelledFlag.get()) onLine(l)
                    }
                }
            }
        }

        tOut.start()
        tErr.start()

        val exitCode = try {
            process.waitFor()
        } catch (_: InterruptedException) {
            cancelledFlag.set(true)
            runCatching { process.destroy() }
            Thread.currentThread().interrupt()
            -1
        } finally {
            activeProcess.compareAndSet(process, null)
        }
        runCatching { tOut.join(1500) }
        runCatching { tErr.join(1500) }

        return ProcessExecResult(
            exitCode = exitCode,
            cancelled = cancelledFlag.get(),
            stdout = stdoutBuf.toString(),
            stderr = stderrBuf.build()
        )
    }

    private val ffmpegThreadBudget: Int
        get() {
            val cores = Runtime.getRuntime().availableProcessors().coerceAtLeast(1)
            return when {
                cores <= 2 -> 1
                cores <= 6 -> 2
                else -> (cores / 3).coerceIn(2, 3)
            }
        }

    fun runFfmpegWithProgress(
        args: List<String>,
        totalDurationMs: Long,
        tvStandard: TvStandard = TvStandard.NTSC,
        onProgress: (percent: Int, statusLine: String) -> Unit
    ): ProcessExecResult {
        val inv = inventory()
        val bin = inv.ffmpeg
            ?: return ProcessExecResult(127, false, "", "libffmpeg.so not installed in nativeLibraryDir")
        val fullArgs = ArrayList<String>(args.size + 6)
        fullArgs.addAll(args.dropLast(1))
        if (!args.contains("-threads")) {
            fullArgs.add("-threads")
            fullArgs.add(ffmpegThreadBudget.toString())
        }
        fullArgs.add("-progress")
        fullArgs.add("pipe:1")
        fullArgs.add("-nostats")
        fullArgs.add(args.last())

        var lastEmitMs = 0L
        var lastSpeed = ""
        return runBinary(bin, fullArgs, tvStandard, captureStdout = false) { line ->
            if (cancelledFlag.get()) return@runBinary
            when {
                line.startsWith("speed=") -> {
                    val sp = line.removePrefix("speed=").trim()
                    if (sp.isNotEmpty() && sp != "N/A") lastSpeed = " ($sp)"
                }
                line.startsWith("out_time_us=") -> {
                    val now = android.os.SystemClock.elapsedRealtime()
                    if (now - lastEmitMs >= 400L) {
                        lastEmitMs = now
                        val us = line.removePrefix("out_time_us=").trim().toLongOrNull() ?: 0L
                        val pct = if (totalDurationMs > 0L) {
                            ((us / 1000.0) / totalDurationMs.toDouble() * 100.0).toInt().coerceIn(0, 99)
                        } else 0
                        onProgress(pct, "FFmpeg encoding ${FormattersHelper.msToClock(us / 1000L)}$lastSpeed")
                    }
                }
                line.startsWith("progress=end") -> {
                    onProgress(100, "FFmpeg finished")
                }
            }
        }
    }

    fun runSpumuxPipe(
        xmlFile: File,
        inputMpg: File,
        outputMpg: File,
        tvStandard: TvStandard,
        streamIndex: Int = 0,
        onLine: (String) -> Unit = {}
    ): ProcessExecResult {
        val bin = inventory().spumux
            ?: return ProcessExecResult(127, false, "", "libspumux.so not installed")
        if (cancelledFlag.get()) return ProcessExecResult(-1, true, "", "Cancelled")
        if (!bin.canExecute()) runCatching { bin.setExecutable(true, false) }

        val pb = if (streamIndex > 0) {
            ProcessBuilder(bin.absolutePath, "-s", streamIndex.toString(), "-P", xmlFile.absolutePath)
        } else {
            ProcessBuilder(bin.absolutePath, "-P", xmlFile.absolutePath)
        }
        pb.directory(xmlFile.parentFile)
        val env = pb.environment()
        env["TMPDIR"] = context.cacheDir.apply { mkdirs() }.absolutePath
        env["HOME"] = context.filesDir.apply { mkdirs() }.absolutePath
        env["VIDEO_FORMAT"] = if (tvStandard == TvStandard.PAL) "PAL" else "NTSC"

        val process = pb.start()
        activeProcess.set(process)
        if (cancelledFlag.get()) {
            activeProcess.compareAndSet(process, null)
            runCatching { process.destroy() }
            return ProcessExecResult(-1, true, "", "Cancelled")
        }

        val stderrBuf = RollingStderrBuffer()
        val copyError = AtomicReference<Throwable?>(null)

        val tIn = Thread {
            runCatching { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND) }
            runCatching {
                inputMpg.inputStream().buffered(65536).use { src ->
                    process.outputStream.buffered(65536).use { dst ->
                        src.copyTo(dst)
                    }
                }
            }.onFailure { copyError.compareAndSet(null, it) }
        }
        val tOut = Thread {
            runCatching { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND) }
            runCatching {
                process.inputStream.buffered(65536).use { src ->
                    outputMpg.outputStream().buffered(65536).use { dst ->
                        src.copyTo(dst)
                    }
                }
            }.onFailure { copyError.compareAndSet(null, it) }
        }
        val tErr = Thread {
            runCatching { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND) }
            runCatching {
                BufferedReader(InputStreamReader(process.errorStream)).use { reader ->
                    var line: String?
                    while (reader.readLine().also { line = it } != null) {
                        val l = line ?: continue
                        stderrBuf.appendLine(l)
                        if (!cancelledFlag.get()) onLine(l)
                    }
                }
            }
        }

        tIn.start()
        tOut.start()
        tErr.start()

        val exitCode = try {
            process.waitFor()
        } catch (_: InterruptedException) {
            cancelledFlag.set(true)
            runCatching { process.destroy() }
            Thread.currentThread().interrupt()
            -1
        } finally {
            activeProcess.compareAndSet(process, null)
        }
        runCatching { tIn.join(1500) }
        runCatching { tOut.join(1500) }
        runCatching { tErr.join(1500) }

        val ioErr = copyError.get()
        if (ioErr != null && exitCode == 0 && !cancelledFlag.get()) {
            return ProcessExecResult(1, false, "", "spumux stream error: ${ioErr.message}\n${stderrBuf.build()}")
        }
        return ProcessExecResult(exitCode, cancelledFlag.get(), "", stderrBuf.build())
    }

    fun probeMediaFile(file: File): ProbeResult {
        val bin = inventory().ffprobe
        if (bin != null && file.exists()) {
            val res = runBinary(
                bin,
                listOf(
                    "-v", "quiet",
                    "-print_format", "json",
                    "-show_format",
                    "-show_streams",
                    "-show_chapters",
                    file.absolutePath
                )
            )
            if (res.exitCode == 0 && res.stdout.trim().startsWith("{")) {
                parseFfprobeJson(res.stdout)?.let { parsed ->
                    if (parsed.bitrateKbps == 0 && parsed.durationMs > 0L && file.length() > 0L) {
                        val calcKbps = ((file.length() * 8L) / parsed.durationMs).toInt()
                        return parsed.copy(bitrateKbps = calcKbps)
                    }
                    return parsed
                }
            }
        }
        return fallbackMediaMetadataRetriever(file)
    }

    fun extractThumbnailPng(mediaFile: File, timeSeconds: Double, outPng: File): Boolean {
        val bin = inventory().ffmpeg ?: return false
        if (!mediaFile.exists()) return false
        outPng.parentFile?.mkdirs()
        val res = runBinary(
            bin,
            listOf(
                "-y",
                "-ss", String.format(Locale.US, "%.2f", timeSeconds.coerceAtLeast(0.0)),
                "-i", mediaFile.absolutePath,
                "-vframes", "1",
                "-s", "160x90",
                outPng.absolutePath
            )
        )
        return res.exitCode == 0 && outPng.exists() && outPng.length() > 0L
    }

    fun detectSceneTimestampsMs(mediaFile: File, threshold: Double = 0.35): List<Long> {
        val bin = inventory().ffmpeg ?: return emptyList()
        if (!mediaFile.exists()) return emptyList()
        val hits = mutableListOf(0L)
        val regex = Regex("""pts_time:([0-9]+(?:\.[0-9]+)?)""")
        runBinary(
            bin,
            listOf(
                "-i", mediaFile.absolutePath,
                "-vf", "select='gt(scene,$threshold)',showinfo",
                "-an",
                "-f", "null",
                "-"
            )
        ) { line ->
            val m = regex.find(line)
            if (m != null) {
                val sec = m.groupValues[1].toDoubleOrNull() ?: return@runBinary
                val ms = (sec * 1000.0).toLong()
                if (ms - hits.last() >= 5000L && hits.size < 99) {
                    hits.add(ms)
                }
            }
        }
        return hits
    }

    internal fun parseFfprobeJson(jsonStr: String): ProbeResult? {
        return runCatching {
            val root = JSONObject(jsonStr)
            val fmt = root.optJSONObject("format")
            val durationMs = ((fmt?.optString("duration")?.toDoubleOrNull() ?: 0.0) * 1000.0).toLong()
            val bitrateKbps = ((fmt?.optString("bit_rate")?.toLongOrNull() ?: 0L) / 1000L).toInt()

            var width = 0
            var height = 0
            var fps = 29.97
            var avgFps = 0.0
            var rFrameRate = ""
            var avgFrameRate = ""
            var fieldOrder = ""
            var timeBase = ""
            var sourceSar = ""
            var sourceDar = ""
            var videoCodec = ""
            var audioCodec = ""
            var audioSampleRate = 48000
            var audioChannels = 2
            var bitDepth = 16
            val detectedAudio = mutableListOf<DetectedAudioStream>()
            val detectedSubs = mutableListOf<DetectedSubtitleStream>()
            var audioIdxCounter = 0
            var subIdxCounter = 0

            val streams = root.optJSONArray("streams")
            if (streams != null) {
                for (i in 0 until streams.length()) {
                    val s = streams.getJSONObject(i)
                    val type = s.optString("codec_type")
                    val containerIdx = s.optInt("index", i)
                    val tags = s.optJSONObject("tags")
                    val rawLang = tags?.optString("language").orEmpty()
                    val normLang = DvdLanguages.normalizeCode(rawLang)
                    val streamTitle = tags?.optString("title").orEmpty()

                    if (type == "video" && videoCodec.isEmpty()) {
                        videoCodec = s.optString("codec_name")
                        width = s.optInt("width", 0)
                        height = s.optInt("height", 0)
                        sourceSar = s.optString("sample_aspect_ratio").takeIf { it != "0:1" && it != "N/A" }.orEmpty()
                        sourceDar = s.optString("display_aspect_ratio").takeIf { it != "0:1" && it != "N/A" }.orEmpty()
                        rFrameRate = s.optString("r_frame_rate").takeIf { it != "0/0" && it != "N/A" }.orEmpty()
                        avgFrameRate = s.optString("avg_frame_rate").takeIf { it != "0/0" && it != "N/A" }.orEmpty()
                        fieldOrder = s.optString("field_order").takeIf { it != "unknown" && it != "N/A" }.orEmpty()
                        timeBase = s.optString("time_base").takeIf { it != "0/0" && it != "N/A" }.orEmpty()
                        fps = parseFrameRate(rFrameRate.ifBlank { avgFrameRate })
                        avgFps = if (avgFrameRate.isNotBlank()) parseFrameRate(avgFrameRate) else 0.0
                    } else if (type == "audio") {
                        val sCodec = s.optString("codec_name")
                        val sRate = s.optString("sample_rate").toIntOrNull() ?: 48000
                        val sCh = s.optInt("channels", 2).coerceAtLeast(1)
                        val sLayout = s.optString("channel_layout").ifBlank {
                            when (sCh) {
                                1 -> "mono"
                                2 -> "stereo"
                                6 -> "5.1"
                                else -> "${sCh}ch"
                            }
                        }
                        val sBitrateKbps = ((s.optString("bit_rate").toLongOrNull() ?: 0L) / 1000L).toInt()
                        val sDurMs = ((s.optString("duration").toDoubleOrNull() ?: 0.0) * 1000.0).toLong()
                            .takeIf { it > 0L } ?: durationMs

                        detectedAudio.add(
                            DetectedAudioStream(
                                audioIndex = audioIdxCounter++,
                                containerStreamIndex = containerIdx,
                                codec = sCodec,
                                channels = sCh,
                                channelLayout = sLayout,
                                sampleRateHz = sRate,
                                bitrateKbps = sBitrateKbps,
                                durationMs = sDurMs,
                                language = normLang,
                                title = streamTitle
                            )
                        )
                        if (audioCodec.isEmpty()) {
                            audioCodec = sCodec
                            audioSampleRate = sRate
                            audioChannels = sCh
                            val bitsRaw = s.optInt("bits_per_raw_sample", 0)
                            val bitsSample = s.optInt("bits_per_sample", 0)
                            bitDepth = when {
                                bitsRaw > 0 -> bitsRaw
                                bitsSample > 0 -> bitsSample
                                audioCodec.contains("24") -> 24
                                else -> 16
                            }
                        }
                    } else if (type == "subtitle") {
                        val sCodec = s.optString("codec_name")
                        detectedSubs.add(
                            DetectedSubtitleStream(
                                subtitleIndex = subIdxCounter++,
                                containerStreamIndex = containerIdx,
                                codec = sCodec,
                                language = normLang,
                                title = streamTitle
                            )
                        )
                    }
                }
            }

            val chapters = mutableListOf<Long>()
            val chArr = root.optJSONArray("chapters")
            if (chArr != null) {
                for (i in 0 until chArr.length()) {
                    val c = chArr.getJSONObject(i)
                    val startSec = c.optString("start_time").toDoubleOrNull() ?: continue
                    chapters.add((startSec * 1000.0).toLong())
                }
            }

            ProbeResult(
                durationMs = durationMs,
                width = width,
                height = height,
                fps = fps,
                avgFps = avgFps,
                rFrameRate = rFrameRate,
                avgFrameRate = avgFrameRate,
                fieldOrder = fieldOrder,
                timeBase = timeBase,
                sourceSar = sourceSar,
                sourceDar = sourceDar,
                videoCodec = videoCodec,
                audioCodec = audioCodec,
                audioSampleRateHz = audioSampleRate,
                audioChannels = audioChannels,
                bitDepth = bitDepth,
                bitrateKbps = bitrateKbps,
                chapterTimestampsMs = chapters,
                detectedAudioStreams = detectedAudio,
                detectedSubtitleStreams = detectedSubs
            )
        }.getOrNull()
    }

    private fun parseFrameRate(raw: String): Double {
        if (raw.contains('/')) {
            val parts = raw.split('/')
            val num = parts.getOrNull(0)?.toDoubleOrNull() ?: 0.0
            val den = parts.getOrNull(1)?.toDoubleOrNull() ?: 1.0
            if (den > 0.0 && num > 0.0) return num / den
        }
        return raw.toDoubleOrNull() ?: 29.97
    }

    private fun fallbackMediaMetadataRetriever(file: File): ProbeResult {
        val mmr = MediaMetadataRetriever()
        return try {
            mmr.setDataSource(file.absolutePath)
            val dur = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            val w = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
            val h = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
            val br = ((mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITRATE)?.toLongOrNull() ?: 0L) / 1000L).toInt()
            val sr = if (android.os.Build.VERSION.SDK_INT >= 29) {
                mmr.extractMetadata(38)?.toIntOrNull() ?: 48000
            } else {
                48000
            }
            ProbeResult(durationMs = dur, width = w, height = h, bitrateKbps = br, audioSampleRateHz = sr)
        } catch (_: Throwable) {
            ProbeResult()
        } finally {
            runCatching { mmr.release() }
        }
    }

    companion object {
        fun verifyIsoImage(isoFile: File): IsoVerificationResult {
            val details = mutableListOf<String>()
            if (!isoFile.exists() || isoFile.length() < 34_816L) {
                return IsoVerificationResult(
                    valid = false,
                    volumeId = "",
                    sectorCount = 0L,
                    fileSizeBytes = isoFile.length(),
                    hasIso9660Pvd = false,
                    hasUdfBridge = false,
                    details = listOf("ISO image is missing or smaller than LBA 17.")
                )
            }

            val fileSize = isoFile.length()
            var hasPvd = false
            var hasUdf = false
            var volumeId = ""
            var pvdSectors = 0L

            RandomAccessFile(isoFile, "r").use { raf ->
                val pvd = ByteArray(2048)
                raf.seek(16L * 2048L)
                raf.readFully(pvd)
                val typeCode = pvd[0].toInt() and 0xFF
                val stdId = String(pvd, 1, 5, Charsets.US_ASCII)
                hasPvd = (typeCode == 1 && stdId == "CD001")
                if (hasPvd) {
                    volumeId = String(pvd, 40, 32, Charsets.US_ASCII).trim()
                    pvdSectors = ((pvd[80].toInt() and 0xFF).toLong()) or
                        (((pvd[81].toInt() and 0xFF).toLong()) shl 8) or
                        (((pvd[82].toInt() and 0xFF).toLong()) shl 16) or
                        (((pvd[83].toInt() and 0xFF).toLong()) shl 24)
                    details.add("ISO-9660 PVD (LBA 16): OK · Volume='$volumeId' · Sectors=$pvdSectors")
                } else {
                    details.add("ISO-9660 PVD (LBA 16): MISSING or invalid CD001 signature.")
                }

                // Check UDF VRS descriptors (BEA01/NSR02/NSR03) in LBA 17..24
                var foundBea = false
                var foundNsr = false
                for (lba in 17L..24L) {
                    if ((lba + 1L) * 2048L > fileSize) break
                    val sec = ByteArray(2048)
                    raf.seek(lba * 2048L)
                    raf.readFully(sec)
                    val id = String(sec, 1, 5, Charsets.US_ASCII)
                    if (id == "BEA01") foundBea = true
                    if (id == "NSR02" || id == "NSR03") foundNsr = true
                }

                // Check UDF AVDP at LBA 256 (tag identifier 2 in first 2 bytes little endian)
                var hasAvdp = false
                if (257L * 2048L <= fileSize) {
                    val avdp = ByteArray(2048)
                    raf.seek(256L * 2048L)
                    raf.readFully(avdp)
                    val tagId = (avdp[0].toInt() and 0xFF) or ((avdp[1].toInt() and 0xFF) shl 8)
                    hasAvdp = (tagId == 2)
                }
                hasUdf = foundBea && foundNsr && hasAvdp
                if (hasUdf) {
                    details.add("UDF 1.02 Bridge: BEA01 + NSR02 + AVDP (LBA 256) verified.")
                } else {
                    details.add("UDF 1.02 Bridge: incomplete (BEA01=$foundBea, NSR=$foundNsr, AVDP256=$hasAvdp).")
                }
            }

            if (fileSize % 2048L != 0L) {
                details.add("Warning: ISO size ($fileSize bytes) is not aligned to 2048-byte sectors.")
            } else {
                details.add("Sector alignment: 2048-byte aligned (${fileSize / 2048L} sectors).")
            }

            return IsoVerificationResult(
                valid = hasPvd && hasUdf,
                volumeId = volumeId,
                sectorCount = pvdSectors.takeIf { it > 0L } ?: (fileSize / 2048L),
                fileSizeBytes = fileSize,
                hasIso9660Pvd = hasPvd,
                hasUdfBridge = hasUdf,
                details = details
            )
        }
    }
}

private object FormattersHelper {
    fun msToClock(ms: Long): String {
        val sec = (ms / 1000L).coerceAtLeast(0L)
        val m = sec / 60L
        val s = sec % 60L
        return String.format(Locale.US, "%02d:%02d", m, s)
    }
}

/**
 * Captures the start of tool output, all high-severity error lines, and a rolling tail
 * so large streams of warnings (e.g. dvdauthor PTS warnings) never truncate the final error.
 */
internal class RollingStderrBuffer(
    private val maxHeadChars: Int = 12_000,
    private val maxErrorChars: Int = 12_000,
    private val maxTailChars: Int = 40_000
) {
    private val head = StringBuilder()
    private val errors = StringBuilder()
    private val tailLines = ArrayDeque<String>()
    private var tailChars = 0
    private var truncated = false

    fun appendLine(line: String) {
        val entry = line + "\n"
        if (head.length < maxHeadChars) {
            head.append(entry)
        } else {
            truncated = true
            tailLines.addLast(entry)
            tailChars += entry.length
            while (tailChars > maxTailChars && tailLines.isNotEmpty()) {
                tailChars -= tailLines.removeFirst().length
            }
        }
        if (errors.length < maxErrorChars && ERROR_PRIORITY_REGEX.containsMatchIn(line)) {
            errors.append(entry)
        }
    }

    fun build(): String {
        if (!truncated) return head.toString()
        val sb = StringBuilder(head.length + errors.length + tailChars + 128)
        sb.append(head)
        sb.append("\n... [middle output omitted; preserving error lines and final output] ...\n")
        if (errors.isNotEmpty()) {
            sb.append(errors)
            sb.append('\n')
        }
        for (l in tailLines) sb.append(l)
        return sb.toString()
    }

    companion object {
        private val ERROR_PRIORITY_REGEX = Regex(
            """(\bERR:|\bERROR:|\bFATAL:|Assertion\s+failed|segmentation\s+fault|\bkilled\b|no\s+space\s+left|read-only\s+file\s+system|permission\s+denied)""",
            RegexOption.IGNORE_CASE
        )
    }
}

