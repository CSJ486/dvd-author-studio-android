package com.example

import com.example.data.SrtAssParser
import org.junit.Assert.*
import org.junit.Test

class SrtAssParserTest {

    @Test
    fun `parses valid SRT subtitle blocks`() {
        val srt = """
            1
            00:00:01,500 --> 00:00:04,250
            Hello DVD World
            Line two

            2
            00:00:05,000 --> 00:00:07,000
            Second cue
        """.trimIndent()

        val cues = SrtAssParser.parseAuto(srt, "movie.srt")
        assertEquals(2, cues.size)
        assertEquals(1500L, cues[0].startMs)
        assertEquals(4250L, cues[0].endMs)
        assertEquals("Hello DVD World\nLine two", cues[0].text)
        assertEquals(5000L, cues[1].startMs)
    }

    @Test
    fun `parses ASS dialogue lines and strips override tags`() {
        val ass = """
            [Script Info]
            Title: Sample ASS

            [Events]
            Format: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text
            Dialogue: 0,0:00:02.10,0:00:05.50,Default,,0,0,0,,{\b1}Bold Title{\b0}\NLine 2
        """.trimIndent()

        val cues = SrtAssParser.parseAuto(ass, "subtitles.ass")
        assertEquals(1, cues.size)
        assertEquals(2100L, cues[0].startMs)
        assertEquals(5500L, cues[0].endMs)
        assertEquals("Bold Title\nLine 2", cues[0].text)
    }
}
