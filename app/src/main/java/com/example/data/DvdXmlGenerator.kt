package com.example.data

import com.example.domain.DvdProject
import com.example.domain.Formatters
import com.example.domain.ProjectMode
import com.example.domain.TvStandard
import com.example.domain.VideoTitle

object DvdXmlGenerator {

    fun generateDvdAuthorXml(project: DvdProject, outputDirName: String = "VIDEO_TS"): String {
        val sb = StringBuilder()
        val format = if (project.videoDefaults.standard == TvStandard.PAL) "pal" else "ntsc"
        sb.appendLine("""<?xml version="1.0" encoding="UTF-8"?>""")
        sb.appendLine("""<dvdauthor dest="$outputDirName">""")
        sb.appendLine("  <vmgm>")
        sb.appendLine("    <menus>")
        sb.appendLine("""      <video format="$format" aspect="${project.menuConfig.aspectRatio}" />""")
        sb.appendLine("      <pgc entry=\"title\">")
        project.menuConfig.buttons.forEachIndexed { idx, btn ->
            val target = when (btn.targetType) {
                "TITLE" -> "jump title ${btn.targetIndex};"
                "MENU" -> "jump titleset 1 menu;"
                else -> "jump title 1;"
            }
            sb.appendLine("""        <button name="btn_${idx + 1}">$target</button>""")
        }
        sb.appendLine("""        <vob file="menu_vmgm.mpg" pause="inf" />""")
        sb.appendLine("      </pgc>")
        sb.appendLine("    </menus>")
        sb.appendLine("  </vmgm>")

        sb.appendLine("  <titleset>")
        sb.appendLine("    <titles>")
        val std = if (project.videoDefaults.standard == TvStandard.PAL) "pal" else "ntsc"
        sb.appendLine("""      <video format="$std" aspect="${project.videoDefaults.aspectRatio}" />""")
        sb.appendLine("""      <audio lang="${project.videoDefaults.audioLanguage}" />""")
        project.videoTitles.forEachIndexed { idx, title ->
            val chaps = project.chapters.filter { it.titleId == title.id }
                .sortedBy { it.timestampMs }
                .joinToString(",") { Formatters.formatTimestamp(it.timestampMs) }
                .ifEmpty { "00:00:00.000" }
            val safeFile = title.fileName.substringBeforeLast('.') + "_dvd.mpg"
            sb.appendLine("      <pgc>")
            sb.appendLine("""        <vob file="${escapeXml(safeFile)}" chapters="$chaps" />""")
            val nextCmd = if (idx + 1 < project.videoTitles.size) "jump title ${idx + 2};" else "call vmgm menu;"
            sb.appendLine("        <post>$nextCmd</post>")
            sb.appendLine("      </pgc>")
        }
        sb.appendLine("    </titles>")
        sb.appendLine("  </titleset>")
        sb.appendLine("</dvdauthor>")
        return sb.toString()
    }

    fun generateDvdaAuthorCommand(project: DvdProject, outputDir: String): String {
        val sb = StringBuilder()
        sb.append("dvda-author -o \"").append(outputDir).append("\"")
        if (project.mode == ProjectMode.HYBRID) {
            sb.append(" -V \"").append(outputDir).append("/VIDEO_TS\"")
        }
        val grouped = project.audioTracks.groupBy { it.groupNumber }.toSortedMap()
        grouped.forEach { (group, tracks) ->
            sb.append(" -g")
            tracks.sortedBy { it.trackNumber }.forEach { t ->
                sb.append(" \"").append(t.fileName).append("\"")
            }
            sb.append(" # group ").append(group)
        }
        if (project.albumTitle.isNotBlank()) {
            sb.append(" --topmenu-label \"").append(project.albumTitle).append("\"")
        }
        return sb.toString()
    }

    fun generateFfmpegCommand(title: VideoTitle): String {
        val s = title.settings
        val target = if (s.standard == TvStandard.PAL) "pal-dvd" else "ntsc-dvd"
        val res = "${s.standard.width}x${s.standard.height}"
        val filters = mutableListOf<String>()
        if (s.deinterlace) filters.add("yadif=0:-1:0")
        when (s.scalingMode) {
            "Letterbox" -> filters.add("scale=${s.standard.width}:${s.standard.height}:force_original_aspect_ratio=decrease,pad=${s.standard.width}:${s.standard.height}:(ow-iw)/2:(oh-ih)/2")
            "Crop to Fill" -> filters.add("scale=${s.standard.width}:${s.standard.height}:force_original_aspect_ratio=increase,crop=${s.standard.width}:${s.standard.height}")
            else -> filters.add("scale=$res")
        }
        val acodec = when {
            s.audioCodec.contains("LPCM", true) -> "pcm_s16be"
            s.audioCodec.contains("MP2", true) -> "mp2"
            s.audioCodec.contains("DTS", true) || s.audioCodec.contains("DCA", true) -> "dca"
            else -> "ac3"
        }
        val ch = when {
            s.audioChannelLayout.contains("5.1") -> 6
            s.audioChannelLayout.contains("Mono") -> 1
            else -> 2
        }
        val outFile = title.fileName.substringBeforeLast('.') + "_dvd.mpg"
        return buildString {
            append("ffmpeg -y -i \"${title.fileName}\" ")
            append("-target $target ")
            append("-vf \"${filters.joinToString(",")}\" ")
            append("-pix_fmt ${s.pixelFormat} ")
            append("-b:v ${s.videoBitrateKbps}k -maxrate ${s.maxBitrateKbps}k -bufsize 1835k ")
            append("-g ${s.gopSize} ")
            append("-aspect ${s.aspectRatio} ")
            if (s.scanMode.contains("TFF")) append("-flags +ilme+ildct -top 1 ")
            else if (s.scanMode.contains("BFF")) append("-flags +ilme+ildct -top 0 ")
            append("-c:a $acodec -ar ${s.audioSampleRateHz} -ac $ch -b:a ${s.audioBitrateKbps}k ")
            if (s.audioNormalize) append("-af loudnorm ")
            append("\"$outFile\"")
        }
    }

    private fun escapeXml(s: String): String =
        s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
}
