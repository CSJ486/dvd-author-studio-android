package com.example

import android.graphics.Paint
import android.graphics.Typeface
import com.example.data.MenuAndSubtitleRenderer
import com.example.data.SrtAssParser
import com.example.data.SubtitleFontManager
import com.example.domain.SubtitleAlign
import com.example.domain.SubtitleCue
import com.example.domain.SubtitlePosition
import com.example.domain.SubtitleStyle
import com.example.domain.SubtitleTrack
import com.example.domain.TvStandard
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.nio.ByteBuffer

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30])
class SubtitleWrappingAndFontTest {

    private fun makePaint(sizePx: Float = 26f, scaleX: Float = 1f): Paint = object : Paint() {
        override fun measureText(text: String?): Float {
            if (text.isNullOrEmpty()) return 0f
            return text.length * this.textSize * 0.55f * this.textScaleX
        }
        override fun measureText(text: String?, start: Int, end: Int): Float {
            if (text.isNullOrEmpty() || end <= start) return 0f
            return (end - start) * this.textSize * 0.55f * this.textScaleX
        }
    }.apply {
        isAntiAlias = false
        textSize = sizePx
        textScaleX = scaleX
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
    }

    @Test
    fun `short subtitle stays on one line without overflow`() {
        val res = MenuAndSubtitleRenderer.wrapSubtitleText(
            text = "Hello world.",
            paint = makePaint(),
            maxWidthPx = 600f,
            autoWrap = true,
            maxLines = 3
        )
        assertEquals(1, res.lines.size)
        assertFalse(res.overflowedMaxLines)
        assertFalse(res.overflowedWidth)
    }

    @Test
    fun `long subtitle wraps at word boundaries inside available width`() {
        val sentence = "This is a very long subtitle that should automatically continue onto another line instead of being cut off at the screen edges."
        val paint = makePaint(sizePx = 28f)
        val maxW = 420f
        val res = MenuAndSubtitleRenderer.wrapSubtitleText(sentence, paint, maxW, autoWrap = true, maxLines = 6)
        assertTrue("Expected multiple wrapped lines, got ${res.lines.size}", res.lines.size >= 2)
        assertFalse(res.overflowedMaxLines)
        res.lines.forEach { line ->
            assertTrue("Line exceeded maxW: '$line' (${paint.measureText(line)} > $maxW)", paint.measureText(line) <= maxW + 1f)
        }
        assertEquals(sentence.replace(Regex("\\s+"), " "), res.lines.joinToString(" "))
    }

    @Test
    fun `manual line breaks are preserved`() {
        val res = MenuAndSubtitleRenderer.wrapSubtitleText(
            text = "Line one\nLine two",
            paint = makePaint(),
            maxWidthPx = 600f,
            autoWrap = true,
            maxLines = 4
        )
        assertEquals(listOf("Line one", "Line two"), res.lines)
    }

    @Test
    fun `maxLines overflow sets flag and caps line count`() {
        val longText = "One two three four five six seven eight nine ten eleven twelve thirteen fourteen fifteen sixteen seventeen eighteen nineteen twenty"
        val res = MenuAndSubtitleRenderer.wrapSubtitleText(longText, makePaint(32f), maxWidthPx = 220f, autoWrap = true, maxLines = 2)
        assertEquals(2, res.lines.size)
        assertTrue(res.overflowedMaxLines)
    }

    @Test
    fun `overly long unbroken word splits safely without infinite loop`() {
        val token = "A".repeat(80)
        val paint = makePaint(26f)
        val res = MenuAndSubtitleRenderer.wrapSubtitleText(token, paint, maxWidthPx = 180f, autoWrap = true, maxLines = 10)
        assertTrue(res.lines.size >= 2)
        assertEquals(token, res.lines.joinToString(""))
    }

    @Test
    fun `unicode accented and cjk characters wrap safely`() {
        val text = "Café résumé naïve über日本語の字幕テストです"
        val res = MenuAndSubtitleRenderer.wrapSubtitleText(text, makePaint(26f), maxWidthPx = 220f, autoWrap = true, maxLines = 6)
        assertTrue(res.lines.isNotEmpty())
        assertTrue(res.lines.joinToString("").contains("Café"))
        assertTrue(res.lines.joinToString("").contains("日本語"))
    }

    @Test
    fun `rendered subtitle bitmaps respect strictly at most 4 unique colors for spumux`() {
        val text = "This is a very long subtitle that should automatically wrap across multiple lines cleanly."
        val styles = listOf(
            SubtitleStyle(fontSizeSp = 24f, outlineThicknessPx = 3f, shadowIntensity = 0, backgroundOpacity = 0, alignment = SubtitleAlign.LEFT, position = SubtitlePosition.BOTTOM),
            SubtitleStyle(fontSizeSp = 28f, outlineThicknessPx = 2f, shadowIntensity = 2, backgroundOpacity = 0, alignment = SubtitleAlign.CENTER, position = SubtitlePosition.MIDDLE),
            SubtitleStyle(fontSizeSp = 22f, outlineThicknessPx = 3f, shadowIntensity = 2, backgroundOpacity = 70, alignment = SubtitleAlign.RIGHT, position = SubtitlePosition.TOP)
        )
        styles.forEach { st ->
            val r169 = MenuAndSubtitleRenderer.renderSubtitleCueBitmap(text, TvStandard.NTSC, st, aspectRatio = "16:9")
            assertEquals(720, r169.bitmap.width)
            assertEquals(480, r169.bitmap.height)
            assertTrue("Expected <=4 colors, got ${r169.uniqueColors}", r169.uniqueColors <= 4)
            r169.bitmap.recycle()

            val r43 = MenuAndSubtitleRenderer.renderSubtitleCueBitmap(text, TvStandard.PAL, st, aspectRatio = "4:3")
            assertEquals(720, r43.bitmap.width)
            assertEquals(576, r43.bitmap.height)
            assertTrue("Expected <=4 colors, got ${r43.uniqueColors}", r43.uniqueColors <= 4)
            r43.bitmap.recycle()
        }
    }

    @Test
    fun `16_9 anamorphic scaleX differs from 4_3 and font size changes wrapping`() {
        val s169 = MenuAndSubtitleRenderer.subtitleTextScaleX(TvStandard.NTSC, "16:9")
        val s43 = MenuAndSubtitleRenderer.subtitleTextScaleX(TvStandard.NTSC, "4:3")
        assertTrue(s169 < s43)

        val text = "Subtitle wrapping depends on real font metrics and font size."
        val small = MenuAndSubtitleRenderer.wrapSubtitleText(text, makePaint(16f), 320f, autoWrap = true, maxLines = 5)
        val large = MenuAndSubtitleRenderer.wrapSubtitleText(text, makePaint(36f), 320f, autoWrap = true, maxLines = 5)
        assertTrue(large.lines.size >= small.lines.size)
    }

    @Test
    fun `font header detection validates ttf otf ttc and rejects garbage`() {
        assertTrue(SubtitleFontManager.isSupportedExtension("Roboto.TTF"))
        assertTrue(SubtitleFontManager.isSupportedExtension("MyFont.otf"))
        assertFalse(SubtitleFontManager.isSupportedExtension("script.exe"))

        assertEquals("TTF", SubtitleFontManager.detectFontFormatFromHeader(byteArrayOf(0x00, 0x01, 0x00, 0x00)))
        assertEquals("OTF", SubtitleFontManager.detectFontFormatFromHeader("OTTO".toByteArray(Charsets.US_ASCII)))
        assertEquals("TTF", SubtitleFontManager.detectFontFormatFromHeader("ttcf".toByteArray(Charsets.US_ASCII)))
        assertNull(SubtitleFontManager.detectFontFormatFromHeader("PNG!".toByteArray(Charsets.US_ASCII)))
    }

    @Test
    fun `parseSfntFamilyName extracts family name from minimal synthetic SFNT table`() {
        val nameStr = "StudioSans".toByteArray(Charsets.UTF_16BE)
        val numTables = 1
        val headerSize = 12 + numTables * 16
        val nameTableOffset = headerSize
        val nameRecordOffset = 6 + 12
        val totalSize = nameTableOffset + nameRecordOffset + nameStr.size
        val buf = ByteBuffer.allocate(totalSize)
        // SFNT header
        buf.putInt(0x00010000)
        buf.putShort(numTables.toShort())
        buf.putShort(16); buf.putShort(0); buf.putShort(0)
        // Table directory entry for 'name'
        buf.put("name".toByteArray(Charsets.US_ASCII))
        buf.putInt(0) // checksum
        buf.putInt(nameTableOffset)
        buf.putInt(nameRecordOffset + nameStr.size)
        // Name table header
        buf.putShort(0) // format
        buf.putShort(1) // count
        buf.putShort(nameRecordOffset.toShort()) // stringOffset
        // NameRecord: platformID=3 (Windows), encodingID=1 (UTF-16BE), lang=0x0409, nameID=1 (Family)
        buf.putShort(3); buf.putShort(1); buf.putShort(0x0409); buf.putShort(1)
        buf.putShort(nameStr.size.toShort())
        buf.putShort(0)
        buf.put(nameStr)

        assertEquals("StudioSans", SubtitleFontManager.parseSfntFamilyName(buf.array()))
    }

    @Test
    fun `srt parser strips UTF-8 BOM and applies sync offset in spumux preview`() {
        val srt = "\uFEFF1\r\n00:00:02,000 --> 00:00:05,000\r\nHello world\r\n"
        assertEquals("SRT", SrtAssParser.detectFormat(srt, "test.srt"))
        val cues = SrtAssParser.parseAuto(srt, "test.srt")
        assertEquals(1, cues.size)
        assertEquals(2000L, cues[0].startMs)

        val shifted = SrtAssParser.applySyncOffset(cues, -1500L)
        assertEquals(500L, shifted[0].startMs)
        assertEquals(3500L, shifted[0].endMs)

        val clamped = SrtAssParser.applySyncOffset(cues, -5000L)
        assertEquals(0L, clamped[0].startMs)

        val track = SubtitleTrack(
            titleId = "t1",
            fileName = "test.srt",
            sourceUri = "",
            language = "en",
            isForced = true,
            syncOffsetMs = 1000L,
            cues = cues
        )
        val xml = SrtAssParser.toSpumuxXmlPreview(track, 0)
        assertTrue(xml.contains("force=\"yes\""))
        assertTrue("Expected spumux centisecond timestamp 00:00:03.00, got:\n$xml", xml.contains("00:00:03.00"))
    }
}
