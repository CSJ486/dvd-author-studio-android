package com.example.data

import com.example.domain.Formatters
import com.example.domain.SubtitleCue
import com.example.domain.SubtitleTrack
import com.example.nativebridge.DvdCore
import com.example.nativebridge.XmlSubtitleFrameInput
import java.util.Locale

object SrtAssParser {

    fun stripBom(content: String): String =
        if (content.startsWith('\uFEFF')) content.substring(1) else content

    fun detectFormat(content: String, fileName: String = ""): String {
        val lower = fileName.lowercase(Locale.US)
        val clean = stripBom(content)
        return when {
            lower.endsWith(".ass") -> "ASS"
            lower.endsWith(".ssa") -> "SSA"
            lower.endsWith(".srt") -> "SRT"
            clean.contains("[V4+ Styles]", ignoreCase = true) -> "ASS"
            clean.contains("[Script Info]", ignoreCase = true) || clean.contains("Dialogue:", ignoreCase = true) -> "SSA"
            else -> "SRT"
        }
    }

    fun parseAuto(content: String, fileName: String = ""): List<SubtitleCue> {
        val clean = stripBom(content)
        val fmt = detectFormat(clean, fileName)
        return if (fmt == "ASS" || fmt == "SSA") parseAss(clean) else parseSrt(clean)
    }

    fun applySyncOffset(cues: List<SubtitleCue>, offsetMs: Long): List<SubtitleCue> {
        if (offsetMs == 0L) return cues
        return cues.mapIndexed { idx, cue ->
            val dur = (cue.endMs - cue.startMs).coerceAtLeast(100L)
            val newStart = (cue.startMs + offsetMs).coerceAtLeast(0L)
            val newEnd = (cue.endMs + offsetMs).coerceAtLeast(newStart + dur)
            cue.copy(index = idx + 1, startMs = newStart, endMs = newEnd)
        }
    }

    fun parseSrt(content: String): List<SubtitleCue> {
        val normalized = stripBom(content).replace("\r\n", "\n").replace('\r', '\n').trim()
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
            val start = Formatters.parseTimestamp(parts[0]) ?: continue
            val end = Formatters.parseTimestamp(parts[1]) ?: continue
            val text = lines.drop(timeLineIndex + 1)
                .joinToString("\n") { it.replace(Regex("</?[ibuIBU]>"), "").replace(Regex("<font[^>]*>|</font>", RegexOption.IGNORE_CASE), "") }
                .trim()
            if (end > start && text.isNotBlank()) {
                cues.add(SubtitleCue(idx, start, end, text))
                autoIndex++
            }
        }
        return cues
    }

    fun parseAss(content: String): List<SubtitleCue> {
        val lines = stripBom(content).replace("\r\n", "\n").replace('\r', '\n').lines()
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
                if (parts.size <= textCol) continue
                val startMs = parseAssTimestamp(parts[startCol]) ?: continue
                val endMs = parseAssTimestamp(parts[endCol]) ?: continue
                val rawText = parts[textCol]
                    .replace(Regex("""\{[^}]*}"""), "")
                    .replace("\\N", "\n")
                    .replace("\\n", "\n")
                    .replace("\\h", " ")
                    .trim()
                if (endMs > startMs && rawText.isNotBlank()) {
                    cues.add(SubtitleCue(idx++, startMs, endMs, rawText))
                }
            }
        }
        return cues
    }

    private fun parseAssTimestamp(raw: String): Long? {
        val m = Regex("""^(\d{1,2}):([0-5]\d):([0-5]\d)\.(\d{1,3})$""").matchEntire(raw.trim()) ?: return null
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
