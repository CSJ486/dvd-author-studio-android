package com.example.data

import com.example.domain.Formatters
import com.example.domain.SubtitleCue
import com.example.domain.SubtitleTrack

object SrtParser {

    fun parse(content: String): List<SubtitleCue> {
        val blocks = content.replace("\r\n", "\n").trim().split(Regex("\n{2,}"))
        val cues = mutableListOf<SubtitleCue>()
        var autoIndex = 1
        for (block in blocks) {
            val lines = block.lines().map { it.trim() }.filter { it.isNotEmpty() }
            if (lines.size < 2) continue
            val timeLineIndex = if (lines[0].contains("-->")) 0 else if (lines.size >= 2 && lines[1].contains("-->")) 1 else continue
            val idx = if (timeLineIndex == 1) lines[0].toIntOrNull() ?: autoIndex else autoIndex
            val parts = lines[timeLineIndex].split("-->").map { it.trim() }
            if (parts.size != 2) continue
            val start = Formatters.parseTimestamp(parts[0]) ?: continue
            val end = Formatters.parseTimestamp(parts[1]) ?: continue
            val text = lines.drop(timeLineIndex + 1).joinToString("\n")
            cues.add(SubtitleCue(idx, start, end, text))
            autoIndex++
        }
        return cues
    }

    fun toSrt(cues: List<SubtitleCue>): String {
        return cues.mapIndexed { i, cue ->
            val start = Formatters.formatTimestamp(cue.startMs).replace('.', ',')
            val end = Formatters.formatTimestamp(cue.endMs).replace('.', ',')
            "${i + 1}\n$start --> $end\n${cue.text}"
        }.joinToString("\n\n")
    }

    fun toSpumuxXml(track: SubtitleTrack, standardWidth: Int, standardHeight: Int, fontName: String = "Roboto-Regular.ttf"): String {
        val sb = StringBuilder()
        sb.appendLine("""<?xml version="1.0" encoding="UTF-8"?>""")
        sb.appendLine("""<subpictures format="${if (standardHeight == 576) "PAL" else "NTSC"}">""")
        sb.appendLine("  <stream>")
        sb.appendLine(
            """    <textsub filename="${escapeXml(track.fileName)}" characterset="UTF-8" fontsize="24.0" font="$fontName" horizontal-alignment="center" vertical-alignment="bottom" bottom-margin="${track.verticalOffsetPx}" movie-width="$standardWidth" movie-height="$standardHeight" />"""
        )
        sb.appendLine("  </stream>")
        sb.appendLine("</subpictures>")
        return sb.toString()
    }

    private fun escapeXml(s: String): String =
        s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
}
