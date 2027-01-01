package com.example.data

import com.example.domain.Formatters
import com.example.domain.SubtitleCue
import com.example.domain.SubtitleTrack
import com.example.nativebridge.DvdCore
import com.example.nativebridge.XmlSubtitleFrameInput
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.util.Locale
import kotlin.math.roundToLong

data class SubtitleParseResult(
    val format: String,
    val cues: List<SubtitleCue>,
    val warning: String = "",
    val error: String = "",
    val detectedFps: Double? = null
) {
    val isSuccess: Boolean get() = error.isBlank() && cues.isNotEmpty()
}

object SrtAssParser {

    val SUPPORTED_EXTENSIONS: Set<String> = setOf("srt", "sub", "ssa", "ass", "txt", "aqt", "jss", "js")
    const val SUPPORTED_FORMATS_LABEL = ".srt, .sub (text), .ssa, .ass, .txt, .aqt, .jss / .js"

    private const val DEFAULT_FALLBACK_FPS = 25.0
    private const val DEFAULT_JSS_TICKS_PER_SEC = 30.0
    private const val MIN_CUE_DURATION_MS = 100L
    private const val DEFAULT_OPEN_CUE_DURATION_MS = 3000L

    private val MICRODVD_LINE_REGEX = Regex("""^\{(\d+)\}\{(\d+)\}(.*)$""")
    private val MPL2_LINE_REGEX = Regex("""^\[(\d+)\]\[(\d+)\](.*)$""")
    private val SUBVIEWER_TIME_REGEX = Regex("""^(\d{1,2}:\d{2}:\d{2}[.,]\d{1,3})\s*,\s*(\d{1,2}:\d{2}:\d{2}[.,]\d{1,3})$""")
    private val AQT_TIME_REGEX = Regex("""^-->>\s*(\d+)\s*$""")
    private val TMPLAYER_LINE_REGEX = Regex("""^(?:\[)?(\d{1,2}:[0-5]?\d:[0-5]?\d)(?:\])?[:=,\s]+(.*)$""")
    private val JSS_TIMED_LINE_REGEX = Regex("""^(\d{1,2}:[0-5]?\d:[0-5]?\d(?:[.:]\d{1,3})?)\s+(\d{1,2}:[0-5]?\d:[0-5]?\d(?:[.:]\d{1,3})?)\s+(.*)$""")
    private val JSS_SHIFT_LINE_REGEX = Regex("""^@(\d+)\s+@(\d+)\s+(.*)$""")
    private val JSS_TICK_DIRECTIVE_REGEX = Regex("""^#T\s*(\d+(?:\.\d+)?)""", RegexOption.IGNORE_CASE)
    private val JSS_DURATION_DIRECTIVE_REGEX = Regex("""^#D\s*(\d+(?:\.\d+)?)""", RegexOption.IGNORE_CASE)
    private val JSS_SHIFT_DIRECTIVE_REGEX = Regex("""^#S\s*(-?\d+)""", RegexOption.IGNORE_CASE)
    private val STYLE_TAGS_HTML = Regex("""</?[ibuIBU]>|<font[^>]*>|</font>|<[cC]\.[^>]*>|</[cC]>""", RegexOption.IGNORE_CASE)
    private val ASS_OVERRIDE_TAGS = Regex("""\{[^\}]*\}""")
    private val MICRODVD_TAGS = Regex("""\{[yYfFcCsSP][^\}]*\}""")
    private val JSS_DIRECTIVE_TAG = Regex("""\\\[[^\]]*\]""")
    private val FPS_VALUE_REGEX = Regex("""^\s*(\d{2}(?:[.,]\d{1,4})?)\s*(?:fps)?\s*$""", RegexOption.IGNORE_CASE)
    private val INVALID_IDX_ERROR =
        "Graphic VobSub (.idx / binary .sub) subtitles are not supported. Only text-based .sub formats (MicroDVD, SubViewer, MPL2) or .srt/.ssa/.ass/.txt/.aqt/.jss/.js can be imported."

    fun stripBom(content: String): String =
        if (content.startsWith('\uFEFF')) content.substring(1) else content

    /**
     * Checks whether raw bytes look like a binary graphic VobSub (.sub) or non-text file.
     * UTF-16LE/BE files with BOM are valid text and return false.
     */
    fun isBinaryVobSub(bytes: ByteArray, fileName: String = ""): Boolean {
        val lower = fileName.lowercase(Locale.US)
        if (lower.endsWith(".idx")) return true
        if (bytes.isEmpty()) return false

        // Valid UTF-16 BOM text files contain lots of 0x00 bytes — allow them.
        if (hasUtf16Bom(bytes) || hasUtf8Bom(bytes)) return false

        // MPEG-2 Program Stream pack header (00 00 01 BA) — classic binary VobSub .sub signature.
        if (bytes.size >= 4 &&
            bytes[0] == 0x00.toByte() &&
            bytes[1] == 0x00.toByte() &&
            bytes[2] == 0x01.toByte() &&
            bytes[3] == 0xBA.toByte()
        ) {
            return true
        }

        val sampleLen = bytes.size.coerceAtMost(4096)
        var nullCount = 0
        var controlCount = 0
        for (i in 0 until sampleLen) {
            val b = bytes[i].toInt() and 0xFF
            if (b == 0) {
                nullCount++
            } else if (b < 0x09 || (b in 0x0E..0x1F && b != 0x1B)) {
                controlCount++
            }
        }
        if (nullCount > sampleLen / 50) return true
        if (controlCount > sampleLen / 10) return true
        return false
    }

    /**
     * Decodes subtitle bytes supporting UTF-8 BOM, UTF-16LE/BE BOM, strict UTF-8,
     * and Windows-1252 fallback for legacy European/Indonesian subtitle scripts.
     */
    fun decodeSubtitleBytes(bytes: ByteArray): String {
        if (bytes.isEmpty()) return ""
        if (bytes.size >= 3 && hasUtf8Bom(bytes)) {
            return String(bytes, 3, bytes.size - 3, Charsets.UTF_8)
        }
        if (bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte()) {
            return String(bytes, 2, bytes.size - 2, Charsets.UTF_16LE)
        }
        if (bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte()) {
            return String(bytes, 2, bytes.size - 2, Charsets.UTF_16BE)
        }
        return try {
            Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes))
                .toString()
        } catch (_: CharacterCodingException) {
            val fallback = runCatching { Charset.forName("windows-1252") }.getOrDefault(Charsets.ISO_8859_1)
            String(bytes, fallback)
        }
    }

    private fun hasUtf8Bom(bytes: ByteArray): Boolean =
        bytes.size >= 3 &&
            bytes[0] == 0xEF.toByte() &&
            bytes[1] == 0xBB.toByte() &&
            bytes[2] == 0xBF.toByte()

    private fun hasUtf16Bom(bytes: ByteArray): Boolean =
        bytes.size >= 2 && (
            (bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte()) ||
                (bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte())
            )

    private fun normalizeLines(content: String): String =
        stripBom(content).replace("\r\n", "\n").replace('\r', '\n')

    private fun isVobSubIndexText(clean: String): Boolean {
        val head = clean.take(600)
        return head.contains("# VobSub index file", ignoreCase = true) ||
            (head.contains("size:", ignoreCase = true) && head.contains("palette:", ignoreCase = true) && head.contains("timestamp:", ignoreCase = true))
    }

    fun detectFormat(content: String, fileName: String = ""): String {
        val lower = fileName.lowercase(Locale.US)
        val clean = normalizeLines(content)

        if (lower.endsWith(".idx") || isVobSubIndexText(clean)) return "VobSub"
        if (lower.endsWith(".ass")) return "ASS"
        if (lower.endsWith(".ssa")) return "SSA"
        if (lower.endsWith(".aqt")) return "AQTitle"
        if (lower.endsWith(".jss") || lower.endsWith(".js")) return "JACOSub"
        if (lower.endsWith(".srt")) {
            return sniffTextFormat(clean) ?: "SRT"
        }
        if (lower.endsWith(".sub")) {
            return sniffSubFormat(clean) ?: "SUB"
        }
        // .txt or unknown extension: inspect content thoroughly
        return sniffTextFormat(clean) ?: if (lower.endsWith(".txt")) "TXT" else "SRT"
    }

    private fun sniffSubFormat(clean: String): String? {
        val nonEmpty = clean.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.take(80).toList()
        return when {
            nonEmpty.any { MICRODVD_LINE_REGEX.matches(it) } -> "MicroDVD"
            nonEmpty.any { SUBVIEWER_TIME_REGEX.matches(it) } ||
                clean.contains("[INFORMATION]", ignoreCase = true) -> "SubViewer"
            nonEmpty.any { MPL2_LINE_REGEX.matches(it) } -> "MPL2"
            nonEmpty.any { it.contains("-->") } -> "SRT"
            else -> null
        }
    }

    private fun sniffTextFormat(clean: String): String? {
        val lines = clean.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.take(120).toList()
        return when {
            isVobSubIndexText(clean) -> "VobSub"
            clean.contains("[V4+ Styles]", ignoreCase = true) -> "ASS"
            clean.contains("[Script Info]", ignoreCase = true) ||
                lines.any { it.startsWith("Dialogue:", ignoreCase = true) } -> "SSA"
            lines.any { it.contains("-->") } -> "SRT"
            lines.any { AQT_TIME_REGEX.matches(it) } -> "AQTitle"
            lines.any { MICRODVD_LINE_REGEX.matches(it) } -> "MicroDVD"
            lines.any { SUBVIEWER_TIME_REGEX.matches(it) } ||
                clean.contains("[INFORMATION]", ignoreCase = true) -> "SubViewer"
            lines.any { MPL2_LINE_REGEX.matches(it) } -> "MPL2"
            lines.any { JSS_TIMED_LINE_REGEX.matches(it) || JSS_SHIFT_LINE_REGEX.matches(it) } ||
                lines.any { JSS_TICK_DIRECTIVE_REGEX.containsMatchIn(it) } -> "JACOSub"
            lines.any { TMPLAYER_LINE_REGEX.matches(it) } -> "TXT"
            else -> null
        }
    }

    fun parseAuto(content: String, fileName: String = "", defaultFps: Double = DEFAULT_FALLBACK_FPS): List<SubtitleCue> =
        parseAutoDetailed(content, fileName, defaultFps).cues

    fun parseAutoDetailed(
        content: String,
        fileName: String = "",
        defaultFps: Double = DEFAULT_FALLBACK_FPS
    ): SubtitleParseResult {
        val safeFps = sanitizeFps(defaultFps)
        val clean = normalizeLines(content)
        val lower = fileName.lowercase(Locale.US)

        if (clean.isBlank()) {
            return SubtitleParseResult(
                format = "Empty",
                cues = emptyList(),
                error = "The selected subtitle file is empty."
            )
        }

        if (lower.endsWith(".idx") || isVobSubIndexText(clean)) {
            return SubtitleParseResult(
                format = "VobSub",
                cues = emptyList(),
                error = INVALID_IDX_ERROR
            )
        }

        val detected = detectFormat(clean, fileName)
        var warning = ""
        var detectedFps: Double? = null

        val rawCues: List<SubtitleCue> = when (detected) {
            "ASS", "SSA" -> parseAss(clean)
            "SRT" -> parseSrt(clean)
            "MicroDVD" -> {
                val (cues, fpsHeader) = parseMicroDvdWithFps(clean, safeFps)
                detectedFps = fpsHeader
                if (fpsHeader == null) {
                    warning = String.format(
                        Locale.US,
                        "MicroDVD .sub had no FPS header; used %.3f fps timing.",
                        safeFps
                    )
                }
                cues
            }
            "SubViewer" -> parseSubViewer(clean)
            "MPL2" -> parseMpl2(clean)
            "AQTitle" -> {
                warning = String.format(
                    Locale.US,
                    "AQTitle .aqt frame timings converted using %.3f fps.",
                    safeFps
                )
                parseAqTitle(clean, safeFps)
            }
            "JACOSub" -> parseJacoSub(clean)
            "SUB" -> {
                // Unknown .sub variant — try text parsers in order before flagging unsupported binary/unknown.
                parseMicroDvdWithFps(clean, safeFps).first
                    .ifEmpty { parseSubViewer(clean) }
                    .ifEmpty { parseMpl2(clean) }
                    .ifEmpty { parseSrt(clean) }
            }
            "TXT" -> {
                parseTmPlayer(clean)
                    .ifEmpty { parseSrt(clean) }
                    .ifEmpty { parseAss(clean) }
                    .ifEmpty { parseMicroDvdWithFps(clean, safeFps).first }
                    .ifEmpty { parseSubViewer(clean) }
                    .ifEmpty { parseMpl2(clean) }
                    .ifEmpty { parseAqTitle(clean, safeFps) }
                    .ifEmpty { parseJacoSub(clean) }
            }
            else -> parseSrt(clean)
        }

        val normalized = normalizeCues(rawCues)
        if (normalized.isEmpty()) {
            val errMsg = if (lower.endsWith(".sub")) {
                "No text-based .sub cues found. If this is a graphic VobSub (.idx/.sub) file, please convert or import a text subtitle format ($SUPPORTED_FORMATS_LABEL)."
            } else {
                "No valid subtitle cues found (detected format: $detected). Supported formats: $SUPPORTED_FORMATS_LABEL."
            }
            return SubtitleParseResult(
                format = detected,
                cues = emptyList(),
                warning = warning,
                error = errMsg,
                detectedFps = detectedFps
            )
        }

        return SubtitleParseResult(
            format = detected,
            cues = normalized,
            warning = warning,
            detectedFps = detectedFps
        )
    }

    private fun sanitizeFps(fps: Double): Double =
        if (fps.isFinite() && fps in 10.0..120.0) fps else DEFAULT_FALLBACK_FPS

    private fun normalizeCues(cues: List<SubtitleCue>): List<SubtitleCue> {
        if (cues.isEmpty()) return emptyList()
        return cues
            .filter { it.endMs > it.startMs && it.text.isNotBlank() }
            .sortedWith(compareBy<SubtitleCue> { it.startMs }.thenBy { it.endMs })
            .mapIndexed { idx, cue -> cue.copy(index = idx + 1) }
    }

    fun applySyncOffset(cues: List<SubtitleCue>, offsetMs: Long): List<SubtitleCue> {
        if (offsetMs == 0L) return cues
        return cues.mapIndexed { idx, cue ->
            val dur = (cue.endMs - cue.startMs).coerceAtLeast(MIN_CUE_DURATION_MS)
            val newStart = (cue.startMs + offsetMs).coerceAtLeast(0L)
            val newEnd = (cue.endMs + offsetMs).coerceAtLeast(newStart + dur)
            cue.copy(index = idx + 1, startMs = newStart, endMs = newEnd)
        }
    }

    fun parseSrt(content: String): List<SubtitleCue> {
        val normalized = normalizeLines(content).trim()
        val blocks = normalized.split(Regex("\n{2,}"))
        val cues = mutableListOf<SubtitleCue>()
        var autoIndex = 1
        for (block in blocks) {
            val lines = block.lines().map { it.trimEnd() }.filter { it.isNotBlank() }
            if (lines.size < 2) continue
            val timeLineIndex = when {
                lines[0].contains("-->") -> 0
                lines.size >= 2 && lines[1].contains("-->") -> 1
                else -> continue
            }
            val idx = if (timeLineIndex == 1) lines[0].trim().toIntOrNull() ?: autoIndex else autoIndex
            val timeLine = lines[timeLineIndex].trim().substringBefore(" X1:")
            val parts = timeLine.split("-->").map { it.trim().substringBefore(' ') }
            if (parts.size != 2) continue
            val start = parseFlexibleTimestamp(parts[0]) ?: continue
            val end = parseFlexibleTimestamp(parts[1]) ?: continue
            val text = lines.drop(timeLineIndex + 1)
                .joinToString("\n") { line ->
                    line.replace(STYLE_TAGS_HTML, "")
                        .replace(ASS_OVERRIDE_TAGS, "")
                        .trim()
                }
                .trim()
            if (end > start && text.isNotBlank()) {
                cues.add(SubtitleCue(idx, start, end, text))
                autoIndex++
            }
        }
        return normalizeCues(cues)
    }

    fun parseAss(content: String): List<SubtitleCue> {
        val lines = normalizeLines(content).lines()
        val cues = mutableListOf<SubtitleCue>()
        var inEvents = false
        var startCol = 1
        var endCol = 2
        var textCol = 9
        var idx = 1

        for (rawLine in lines) {
            val line = rawLine.trim()
            if (line.startsWith("[")) {
                inEvents = line.equals("[Events]", ignoreCase = true)
                continue
            }
            if (!inEvents && !line.startsWith("Dialogue:", ignoreCase = true)) continue
            if (line.startsWith("Format:", ignoreCase = true)) {
                val cols = line.substringAfter(":").split(",").map { it.trim().lowercase(Locale.US) }
                cols.indexOf("start").takeIf { it >= 0 }?.let { startCol = it }
                cols.indexOf("end").takeIf { it >= 0 }?.let { endCol = it }
                cols.indexOf("text").takeIf { it >= 0 }?.let { textCol = it }
                continue
            }
            if (line.startsWith("Dialogue:", ignoreCase = true)) {
                val payload = line.substringAfter(":")
                val parts = payload.split(",", limit = textCol + 1)
                if (parts.size <= maxOf(startCol, endCol, textCol)) continue
                val startMs = parseAssTimestamp(parts[startCol]) ?: continue
                val endMs = parseAssTimestamp(parts[endCol]) ?: continue
                val rawText = parts[textCol]
                    .replace(ASS_OVERRIDE_TAGS, "")
                    .replace("\\N", "\n")
                    .replace("\\n", "\n")
                    .replace("\\h", " ")
                    .trim()
                if (endMs > startMs && rawText.isNotBlank()) {
                    cues.add(SubtitleCue(idx++, startMs, endMs, rawText))
                }
            }
        }
        return normalizeCues(cues)
    }

    /**
     * Parses text-based MicroDVD .sub format: `{startFrame}{endFrame}Line 1|Line 2`.
     * Automatically detects embedded FPS header lines like `{1}{1}23.976`.
     */
    fun parseMicroDvd(content: String, defaultFps: Double = DEFAULT_FALLBACK_FPS): List<SubtitleCue> =
        parseMicroDvdWithFps(content, defaultFps).first

    private fun parseMicroDvdWithFps(content: String, defaultFps: Double): Pair<List<SubtitleCue>, Double?> {
        val lines = normalizeLines(content).lines()
        var fps = sanitizeFps(defaultFps)
        var detectedHeaderFps: Double? = null
        val cues = mutableListOf<SubtitleCue>()
        var idx = 1

        for (rawLine in lines) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue
            val m = MICRODVD_LINE_REGEX.matchEntire(line) ?: continue
            val startFrame = m.groupValues[1].toLongOrNull() ?: continue
            val endFrame = m.groupValues[2].toLongOrNull() ?: continue
            val rawBody = m.groupValues[3]

            // MicroDVD FPS declaration line: {1}{1}23.976 or {0}{0}25.000
            if (idx == 1 && cues.isEmpty() && startFrame <= 1L && endFrame <= 1L) {
                val fpsMatch = FPS_VALUE_REGEX.matchEntire(rawBody)
                if (fpsMatch != null) {
                    val parsedFps = fpsMatch.groupValues[1].replace(',', '.').toDoubleOrNull()
                    if (parsedFps != null && parsedFps in 10.0..120.0) {
                        fps = parsedFps
                        detectedHeaderFps = parsedFps
                        continue
                    }
                }
            }

            if (endFrame <= startFrame) continue
            val startMs = ((startFrame * 1000.0) / fps).roundToLong().coerceAtLeast(0L)
            val endMs = ((endFrame * 1000.0) / fps).roundToLong().coerceAtLeast(startMs + MIN_CUE_DURATION_MS)
            val text = rawBody
                .replace(MICRODVD_TAGS, "")
                .split('|')
                .joinToString("\n") { it.trim() }
                .trim()
            if (text.isNotBlank()) {
                cues.add(SubtitleCue(idx++, startMs, endMs, text))
            }
        }
        return normalizeCues(cues) to detectedHeaderFps
    }

    /**
     * Parses SubViewer 2.0 text-based .sub format (`HH:MM:SS.cc,HH:MM:SS.cc` + `[br]` line breaks).
     */
    fun parseSubViewer(content: String): List<SubtitleCue> {
        val lines = normalizeLines(content).lines()
        val cues = mutableListOf<SubtitleCue>()
        var inInfoBlock = false
        var i = 0
        var idx = 1

        while (i < lines.size) {
            val line = lines[i].trim()
            if (line.equals("[INFORMATION]", ignoreCase = true)) {
                inInfoBlock = true
                i++
                continue
            }
            if (line.equals("[END INFORMATION]", ignoreCase = true)) {
                inInfoBlock = false
                i++
                continue
            }
            if (inInfoBlock || line.startsWith("[")) {
                i++
                continue
            }
            val tm = SUBVIEWER_TIME_REGEX.matchEntire(line)
            if (tm != null) {
                val startMs = parseFlexibleTimestamp(tm.groupValues[1])
                val endMs = parseFlexibleTimestamp(tm.groupValues[2])
                val textLines = mutableListOf<String>()
                var j = i + 1
                while (j < lines.size && lines[j].trim().isNotEmpty() && !SUBVIEWER_TIME_REGEX.matches(lines[j].trim())) {
                    textLines.add(lines[j].trim())
                    j++
                }
                if (startMs != null && endMs != null && endMs > startMs) {
                    val text = textLines.joinToString("\n")
                        .replace(Regex("""\[br\]""", RegexOption.IGNORE_CASE), "\n")
                        .replace(STYLE_TAGS_HTML, "")
                        .trim()
                    if (text.isNotBlank()) {
                        cues.add(SubtitleCue(idx++, startMs, endMs, text))
                    }
                }
                i = j
            } else {
                i++
            }
        }
        return normalizeCues(cues)
    }

    /**
     * Parses MPL2 subtitle scripts: `[startDeci][endDeci]Line 1|Line 2` (1 unit = 100 ms).
     */
    fun parseMpl2(content: String): List<SubtitleCue> {
        val lines = normalizeLines(content).lines()
        val cues = mutableListOf<SubtitleCue>()
        var idx = 1
        for (rawLine in lines) {
            val line = rawLine.trim()
            val m = MPL2_LINE_REGEX.matchEntire(line) ?: continue
            val startDeci = m.groupValues[1].toLongOrNull() ?: continue
            val endDeci = m.groupValues[2].toLongOrNull() ?: continue
            if (endDeci <= startDeci) continue
            val startMs = startDeci * 100L
            val endMs = endDeci * 100L
            val text = m.groupValues[3]
                .split('|')
                .joinToString("\n") { it.trim().removePrefix("/") }
                .trim()
            if (text.isNotBlank()) {
                cues.add(SubtitleCue(idx++, startMs, endMs, text))
            }
        }
        return normalizeCues(cues)
    }

    /**
     * Parses AQTitle `.aqt` scripts (`-->> startFrame` followed by text lines and closing `-->> endFrame`).
     */
    fun parseAqTitle(content: String, defaultFps: Double = DEFAULT_FALLBACK_FPS): List<SubtitleCue> {
        val fps = sanitizeFps(defaultFps)
        val lines = normalizeLines(content).lines()
        val cues = mutableListOf<SubtitleCue>()
        var i = 0
        var idx = 1

        while (i < lines.size) {
            val line = lines[i].trim()
            val m = AQT_TIME_REGEX.matchEntire(line)
            if (m != null) {
                val startFrame = m.groupValues[1].toLongOrNull()
                val textLines = mutableListOf<String>()
                var j = i + 1
                while (j < lines.size && !AQT_TIME_REGEX.matches(lines[j].trim())) {
                    val bodyLine = lines[j].trim()
                    if (bodyLine.isNotEmpty()) textLines.add(bodyLine)
                    j++
                }
                if (startFrame != null && textLines.isNotEmpty()) {
                    val startMs = ((startFrame * 1000.0) / fps).roundToLong().coerceAtLeast(0L)
                    val endFrame = if (j < lines.size) {
                        AQT_TIME_REGEX.matchEntire(lines[j].trim())?.groupValues?.get(1)?.toLongOrNull()
                    } else null
                    val endMs = if (endFrame != null && endFrame > startFrame) {
                        ((endFrame * 1000.0) / fps).roundToLong().coerceAtLeast(startMs + MIN_CUE_DURATION_MS)
                    } else {
                        startMs + DEFAULT_OPEN_CUE_DURATION_MS
                    }
                    val text = textLines.joinToString("\n") { body ->
                        body.replace(Regex("""<br\s*/?>""", RegexOption.IGNORE_CASE), "\n")
                            .replace(STYLE_TAGS_HTML, "")
                            .trim()
                    }.trim()
                    if (text.isNotBlank()) {
                        cues.add(SubtitleCue(idx++, startMs, endMs, text))
                    }
                }
                i = j
            } else {
                i++
            }
        }
        return normalizeCues(cues)
    }

    /**
     * Parses JACOSub `.jss` / `.js` scripts supporting `#T` time resolution, `#D` default duration,
     * `#S` time shift directives, `#` comments, `HH:MM:SS.ticks HH:MM:SS.ticks [style] text`, and `@start @end text`.
     */
    fun parseJacoSub(content: String): List<SubtitleCue> {
        val lines = normalizeLines(content).lines()
        val cues = mutableListOf<SubtitleCue>()
        var ticksPerSec = DEFAULT_JSS_TICKS_PER_SEC
        var shiftMs = 0L
        var defaultDurationTicks = 30.0
        var idx = 1

        for (rawLine in lines) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue

            if (line.startsWith("#")) {
                JSS_TICK_DIRECTIVE_REGEX.find(line)?.groupValues?.get(1)?.toDoubleOrNull()?.let { v ->
                    if (v in 1.0..1000.0) ticksPerSec = v
                }
                JSS_DURATION_DIRECTIVE_REGEX.find(line)?.groupValues?.get(1)?.toDoubleOrNull()?.let { v ->
                    if (v > 0.0) defaultDurationTicks = v
                }
                JSS_SHIFT_DIRECTIVE_REGEX.find(line)?.groupValues?.get(1)?.toLongOrNull()?.let { ticks ->
                    shiftMs = ((ticks * 1000.0) / ticksPerSec).roundToLong()
                }
                continue
            }

            val timedMatch = JSS_TIMED_LINE_REGEX.matchEntire(line)
            if (timedMatch != null) {
                val startMs = parseJacoSubTimestamp(timedMatch.groupValues[1], ticksPerSec) ?: continue
                val endMs = parseJacoSubTimestamp(timedMatch.groupValues[2], ticksPerSec) ?: continue
                val text = cleanJacoSubText(timedMatch.groupValues[3])
                val adjStart = (startMs + shiftMs).coerceAtLeast(0L)
                val adjEnd = (endMs + shiftMs).coerceAtLeast(adjStart + MIN_CUE_DURATION_MS)
                if (endMs > startMs && text.isNotBlank()) {
                    cues.add(SubtitleCue(idx++, adjStart, adjEnd, text))
                }
                continue
            }

            val shiftMatch = JSS_SHIFT_LINE_REGEX.matchEntire(line)
            if (shiftMatch != null) {
                val startTicks = shiftMatch.groupValues[1].toDoubleOrNull() ?: continue
                val endTicksRaw = shiftMatch.groupValues[2].toDoubleOrNull() ?: (startTicks + defaultDurationTicks)
                val text = cleanJacoSubText(shiftMatch.groupValues[3])
                val startMs = (((startTicks * 1000.0) / ticksPerSec).roundToLong() + shiftMs).coerceAtLeast(0L)
                val endMs = (((endTicksRaw * 1000.0) / ticksPerSec).roundToLong() + shiftMs).coerceAtLeast(startMs + MIN_CUE_DURATION_MS)
                if (endTicksRaw > startTicks && text.isNotBlank()) {
                    cues.add(SubtitleCue(idx++, startMs, endMs, text))
                }
            }
        }
        return normalizeCues(cues)
    }

    private fun cleanJacoSubText(raw: String): String {
        var text = raw.trim()
        // Drop leading optional JACOSub style directive token (e.g. "D1", "JL", "JC", "JR", "VB", etc.)
        val directivePrefix = Regex("""^(?:[A-Z][A-Z0-9]{0,3}|\[[^\]]*\])\s+""")
        val firstToken = text.substringBefore(' ')
        if (firstToken.matches(Regex("""^(?:D\d+|J[LCRBTM]?|V[BMT]|R\d+|WL|WR|WC|\[[^\]]*\])$"""))) {
            text = directivePrefix.replaceFirst(text, "")
        }
        return text
            .replace(ASS_OVERRIDE_TAGS, "")
            .replace(JSS_DIRECTIVE_TAG, "")
            .replace("\\n", "\n")
            .replace("\\N", "\n")
            .replace("|", "\n")
            .replace("~", " ")
            .replace(STYLE_TAGS_HTML, "")
            .trim()
    }

    private fun parseJacoSubTimestamp(raw: String, ticksPerSec: Double): Long? {
        val m = Regex("""^(\d{1,2}):([0-5]?\d):([0-5]?\d)(?:[.:](\d{1,3}))?$""").matchEntire(raw.trim())
            ?: return null
        val h = m.groupValues[1].toLong()
        val min = m.groupValues[2].toLong()
        val sec = m.groupValues[3].toLong()
        val fracStr = m.groupValues[4]
        val fracMs = if (fracStr.isEmpty()) {
            0L
        } else {
            val ticks = fracStr.toDouble()
            if (fracStr.length == 3) ticks.roundToLong() else ((ticks * 1000.0) / ticksPerSec).roundToLong()
        }
        return (h * 3600L + min * 60L + sec) * 1000L + fracMs
    }

    /**
     * Parses TMPlayer / simple timestamped `.txt` scripts (`HH:MM:SS:Line 1|Line 2`).
     * Each cue ends at the next cue's start (capped at 6 s) or +3 s for the last cue.
     */
    fun parseTmPlayer(content: String): List<SubtitleCue> {
        val lines = normalizeLines(content).lines()
        val entries = mutableListOf<Pair<Long, String>>()
        for (rawLine in lines) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue
            val m = TMPLAYER_LINE_REGEX.matchEntire(line) ?: continue
            val startMs = parseFlexibleTimestamp(m.groupValues[1]) ?: continue
            val text = m.groupValues[2]
                .split('|')
                .joinToString("\n") { it.trim() }
                .replace(STYLE_TAGS_HTML, "")
                .trim()
            if (text.isNotBlank()) {
                entries.add(startMs to text)
            }
        }
        if (entries.isEmpty()) return emptyList()
        val sorted = entries.sortedBy { it.first }
        val cues = mutableListOf<SubtitleCue>()
        sorted.forEachIndexed { idx, (startMs, text) ->
            val nextStart = sorted.getOrNull(idx + 1)?.first
            val endMs = when {
                nextStart != null && nextStart > startMs -> minOf(nextStart, startMs + 6000L)
                else -> startMs + DEFAULT_OPEN_CUE_DURATION_MS
            }.coerceAtLeast(startMs + MIN_CUE_DURATION_MS)
            cues.add(SubtitleCue(idx + 1, startMs, endMs, text))
        }
        return normalizeCues(cues)
    }

    private fun parseFlexibleTimestamp(raw: String): Long? {
        val cleaned = raw.trim().replace(',', '.')
        Formatters.parseTimestamp(cleaned)?.let { return it }
        val m = Regex("""^(\d{1,2}):([0-5]?\d):([0-5]?\d)\.(\d+)$""").matchEntire(cleaned) ?: return null
        val h = m.groupValues[1].toLong()
        val min = m.groupValues[2].toLong()
        val sec = m.groupValues[3].toLong()
        val ms = m.groupValues[4].take(3).padEnd(3, '0').toLong()
        return (h * 3600L + min * 60L + sec) * 1000L + ms
    }

    private fun parseAssTimestamp(raw: String): Long? {
        val m = Regex("""^(\d{1,2}):([0-5]\d):([0-5]\d)[.,](\d{1,3})$""").matchEntire(raw.trim()) ?: return null
        val h = m.groupValues[1].toLong()
        val min = m.groupValues[2].toLong()
        val sec = m.groupValues[3].toLong()
        val frac = m.groupValues[4]
        val ms = when (frac.length) {
            1 -> frac.toLong() * 100L
            2 -> frac.toLong() * 10L
            else -> frac.take(3).toLong()
        }
        return (h * 3600L + min * 60L + sec) * 1000L + ms
    }

    fun toSrt(cues: List<SubtitleCue>): String {
        return cues.mapIndexed { i, cue ->
            val start = Formatters.formatTimestamp(cue.startMs).replace('.', ',')
            val end = Formatters.formatTimestamp(cue.endMs).replace('.', ',')
            "${i + 1}\n$start --> $end\n${cue.text}"
        }.joinToString("\n\n")
    }

    fun toSpumuxXmlPreview(track: SubtitleTrack, tvStdCode: Int): String {
        val shifted = applySyncOffset(track.cues, track.syncOffsetMs)
        val frames = shifted.mapIndexed { idx, cue ->
            XmlSubtitleFrameInput(
                startMs = cue.startMs,
                endMs = cue.endMs,
                pngPath = String.format(Locale.US, "sub_%04d.png", idx + 1),
                force = track.isForced
            )
        }
        return DvdCore.generateSubtitleSpumuxXml(tvStdCode, frames)
    }
}
