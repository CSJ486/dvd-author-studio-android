package com.example

import com.example.data.SrtAssParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.charset.Charset

class SrtAssParserTest {

    @Test
    fun `parses valid SRT subtitle blocks with BOM and HTML tags`() {
        val srt = "\uFEFF" + """
            2
            00:00:05,000 --> 00:00:07,000
            Second cue

            1
            00:00:01.500 --> 00:00:04.250
            <i>Hello DVD World</i>
            <font color="#FFFF00">Line two</font>
        """.trimIndent()

        val result = SrtAssParser.parseAutoDetailed(srt, "movie.srt")
        assertTrue(result.isSuccess)
        assertEquals("SRT", result.format)
        assertEquals(2, result.cues.size)
        // Sorted chronologically and re-indexed
        assertEquals(1, result.cues[0].index)
        assertEquals(1500L, result.cues[0].startMs)
        assertEquals(4250L, result.cues[0].endMs)
        assertEquals("Hello DVD World\nLine two", result.cues[0].text)
        assertEquals(2, result.cues[1].index)
        assertEquals(5000L, result.cues[1].startMs)
    }

    @Test
    fun `parses ASS and SSA dialogue lines with custom format columns and strips override tags`() {
        val ass = """
            [Script Info]
            Title: Sample ASS

            [V4+ Styles]
            Format: Name, Fontname

            [Events]
            Format: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text
            Comment: 0,0:00:00.00,0:00:01.00,Default,,0,0,0,,Ignored comment
            Dialogue: 0,0:00:02.10,0:00:05.50,Default,,0,0,0,,{\b1}Bold Title{\b0}\NLine 2
        """.trimIndent()

        val assRes = SrtAssParser.parseAutoDetailed(ass, "subtitles.ass")
        assertTrue(assRes.isSuccess)
        assertEquals("ASS", assRes.format)
        assertEquals(1, assRes.cues.size)
        assertEquals(2100L, assRes.cues[0].startMs)
        assertEquals(5500L, assRes.cues[0].endMs)
        assertEquals("Bold Title\nLine 2", assRes.cues[0].text)

        val ssa = """
            [Script Info]
            Title: Classic SSA

            [Events]
            Format: Marked, Start, End, Style, Text
            Dialogue: Marked=0,0:00:01.00,0:00:03.25,Default,Hello\nSSA
        """.trimIndent()
        val ssaRes = SrtAssParser.parseAutoDetailed(ssa, "classic.ssa")
        assertTrue(ssaRes.isSuccess)
        assertEquals("SSA", ssaRes.format)
        assertEquals(1, ssaRes.cues.size)
        assertEquals(1000L, ssaRes.cues[0].startMs)
        assertEquals(3250L, ssaRes.cues[0].endMs)
        assertEquals("Hello\nSSA", ssaRes.cues[0].text)
    }

    @Test
    fun `parses MicroDVD text dot sub using embedded FPS header and strips style tags`() {
        val microDvd = """
            {1}{1}25.000
            {25}{100}{y:i}First line|Second line
            {125}{200}{c:${'$'}00FFFF}Goodbye
        """.trimIndent()

        val res = SrtAssParser.parseAutoDetailed(microDvd, "movie.sub", defaultFps = 29.97)
        assertTrue(res.isSuccess)
        assertEquals("MicroDVD", res.format)
        assertEquals(25.0, res.detectedFps ?: 0.0, 0.001)
        assertEquals("", res.warning)
        assertEquals(2, res.cues.size)
        assertEquals(1000L, res.cues[0].startMs)
        assertEquals(4000L, res.cues[0].endMs)
        assertEquals("First line\nSecond line", res.cues[0].text)
        assertEquals(5000L, res.cues[1].startMs)
        assertEquals("Goodbye", res.cues[1].text)
    }

    @Test
    fun `parses MicroDVD text dot sub falling back to title FPS with warning`() {
        val microDvd = "{30}{90}Three second clip"
        val res = SrtAssParser.parseAutoDetailed(microDvd, "clip.sub", defaultFps = 30.0)
        assertTrue(res.isSuccess)
        assertEquals("MicroDVD", res.format)
        assertTrue(res.warning.contains("30.000 fps"))
        assertEquals(1000L, res.cues[0].startMs)
        assertEquals(3000L, res.cues[0].endMs)
    }

    @Test
    fun `parses SubViewer 2_0 text dot sub format`() {
        val subViewer = """
            [INFORMATION]
            [TITLE]Demo Movie
            [END INFORMATION]

            00:00:01.00,00:00:04.50
            Hello world[br]Next line

            00:00:06.25,00:00:09.00
            Second subtitle
        """.trimIndent()

        val res = SrtAssParser.parseAutoDetailed(subViewer, "demo.sub")
        assertTrue(res.isSuccess)
        assertEquals("SubViewer", res.format)
        assertEquals(2, res.cues.size)
        assertEquals(1000L, res.cues[0].startMs)
        assertEquals(4500L, res.cues[0].endMs)
        assertEquals("Hello world\nNext line", res.cues[0].text)
    }

    @Test
    fun `rejects binary graphic VobSub dot sub and dot idx pairs with clear error`() {
        val mpegPsBytes = byteArrayOf(0x00, 0x00, 0x01, 0xBA.toByte(), 0x44, 0x00, 0x04, 0x00)
        assertTrue(SrtAssParser.isBinaryVobSub(mpegPsBytes, "movie.sub"))
        assertTrue(SrtAssParser.isBinaryVobSub("plain text".toByteArray(), "movie.idx"))

        val idxText = """
            # VobSub index file, v7 (do not modify this line!)
            size: 720x480
            palette: 000000, ffffff
            timestamp: 00:00:01:000, filepos: 000000000
        """.trimIndent()
        val idxRes = SrtAssParser.parseAutoDetailed(idxText, "movie.idx")
        assertFalse(idxRes.isSuccess)
        assertEquals("VobSub", idxRes.format)
        assertTrue(idxRes.error.contains("VobSub", ignoreCase = true))

        // Valid UTF-16LE text with BOM should NOT be rejected as binary
        val utf16Bytes = byteArrayOf(0xFF.toByte(), 0xFE.toByte()) +
            "1\n00:00:01,000 --> 00:00:02,000\nHi".toByteArray(Charsets.UTF_16LE)
        assertFalse(SrtAssParser.isBinaryVobSub(utf16Bytes, "utf16.srt"))
        val decoded = SrtAssParser.decodeSubtitleBytes(utf16Bytes)
        assertTrue(decoded.contains("Hi"))
    }

    @Test
    fun `parses AQTitle dot aqt scripts with frame timing`() {
        val aqt = """
            -->> 000025
            Welcome to AQTitle
            Line two<br>continued
            -->> 000100

            -->> 000125
            Closing line
            -->> 000200
        """.trimIndent()

        val res = SrtAssParser.parseAutoDetailed(aqt, "sample.aqt", defaultFps = 25.0)
        assertTrue(res.isSuccess)
        assertEquals("AQTitle", res.format)
        assertEquals(2, res.cues.size)
        assertEquals(1000L, res.cues[0].startMs)
        assertEquals(4000L, res.cues[0].endMs)
        assertEquals("Welcome to AQTitle\nLine two\ncontinued", res.cues[0].text)
        assertEquals(5000L, res.cues[1].startMs)
        assertEquals(8000L, res.cues[1].endMs)
    }

    @Test
    fun `parses JACOSub dot jss and dot js scripts with directives and comments`() {
        val jss = """
            # JACOSub sample script
            #T100
            0:00:01.50 0:00:04.25 D1 Hello~JACOSub\nLine two {inline comment}
            0:00:05.00 0:00:07.00 Second line|Split
        """.trimIndent()

        val resJss = SrtAssParser.parseAutoDetailed(jss, "movie.jss")
        assertTrue(resJss.isSuccess)
        assertEquals("JACOSub", resJss.format)
        assertEquals(2, resJss.cues.size)
        assertEquals(1500L, resJss.cues[0].startMs)
        assertEquals(4250L, resJss.cues[0].endMs)
        assertEquals("Hello JACOSub\nLine two", resJss.cues[0].text)
        assertEquals("Second line\nSplit", resJss.cues[1].text)

        val resJs = SrtAssParser.parseAutoDetailed(jss, "movie.js")
        assertTrue(resJs.isSuccess)
        assertEquals("JACOSub", resJs.format)
        assertEquals(2, resJs.cues.size)
    }

    @Test
    fun `auto-detects TXT scripts including TMPlayer, MPL2, and misnamed MicroDVD or SRT`() {
        val tmPlayer = """
            00:00:02:Hello from TXT|Line two
            00:00:05:Next dialogue line
        """.trimIndent()
        val tmRes = SrtAssParser.parseAutoDetailed(tmPlayer, "script.txt")
        assertTrue(tmRes.isSuccess)
        assertEquals(2, tmRes.cues.size)
        assertEquals(2000L, tmRes.cues[0].startMs)
        assertEquals(5000L, tmRes.cues[0].endMs)
        assertEquals("Hello from TXT\nLine two", tmRes.cues[0].text)

        val mpl2 = "[10][35]/Italic MPL2|Second line"
        val mpl2Res = SrtAssParser.parseAutoDetailed(mpl2, "mpl2.txt")
        assertTrue(mpl2Res.isSuccess)
        assertEquals("MPL2", mpl2Res.format)
        assertEquals(1000L, mpl2Res.cues[0].startMs)
        assertEquals(3500L, mpl2Res.cues[0].endMs)
        assertEquals("Italic MPL2\nSecond line", mpl2Res.cues[0].text)

        val misnamedSrt = "1\n00:00:01,000 --> 00:00:03,000\nSRT inside TXT"
        val srtInTxt = SrtAssParser.parseAutoDetailed(misnamedSrt, "notes.txt")
        assertTrue(srtInTxt.isSuccess)
        assertEquals("SRT", srtInTxt.format)
        assertEquals("SRT inside TXT", srtInTxt.cues[0].text)
    }

    @Test
    fun `decodeSubtitleBytes falls back to Windows-1252 for legacy non-UTF8 bytes`() {
        val win1252 = Charset.forName("windows-1252")
        val bytes = "Café — naïve".toByteArray(win1252)
        val decoded = SrtAssParser.decodeSubtitleBytes(bytes)
        assertEquals("Café — naïve", decoded)
    }

    @Test
    fun `all SrtAssParser regex patterns escape literal braces and brackets for Android ICU`() {
        val regexFields = SrtAssParser::class.java.declaredFields.filter {
            Regex::class.java.isAssignableFrom(it.type)
        }
        assertTrue(regexFields.size >= 10)
        regexFields.forEach { field ->
            field.isAccessible = true
            val pattern = (field.get(SrtAssParser) as Regex).pattern
            // Outside character classes, unescaped '}' or ']' (except valid {m,n} quantifiers) breaks Android ICU4C.
            var inClass = false
            var inQuantifier = false
            var i = 0
            while (i < pattern.length) {
                val c = pattern[i]
                if (c == '\\') {
                    i += 2
                    continue
                }
                if (inClass) {
                    if (c == ']') inClass = false
                } else {
                    when (c) {
                        '[' -> inClass = true
                        '{' -> inQuantifier = true
                        '}' -> {
                            assertTrue(
                                "Unescaped '}' in ${field.name}: $pattern",
                                inQuantifier
                            )
                            inQuantifier = false
                        }
                        ']' -> throw AssertionError("Unescaped ']' in ${field.name}: $pattern")
                    }
                }
                i++
            }
        }
    }
}
