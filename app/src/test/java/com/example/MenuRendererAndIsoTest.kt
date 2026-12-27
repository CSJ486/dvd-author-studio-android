package com.example

import android.graphics.Color
import com.example.data.MenuAndSubtitleRenderer
import com.example.domain.MenuButton
import com.example.domain.MenuConfig
import com.example.nativebridge.ToolRunner
import com.example.nativebridge.XmlMenuButtonInput
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.RandomAccessFile

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30])
class MenuRendererAndIsoTest {

    @Test
    fun `spu highlight mask has zero anti-aliasing and at most 4 unique colors`() {
        val buttons = listOf(
            XmlMenuButtonInput("btn_1", 1, 80, 180, 420, 224),
            XmlMenuButtonInput("btn_2", 2, 80, 240, 420, 284)
        )
        val bmp = MenuAndSubtitleRenderer.renderSpuMaskBitmap(720, 480, buttons, Color.YELLOW)
        val uniqueCount = MenuAndSubtitleRenderer.countUniqueColors(bmp, maxLimit = 16)
        bmp.recycle()
        assertTrue("SPU mask must use <= 4 colors (actual=$uniqueCount)", uniqueCount in 2..4)
    }

    @Test
    fun `computeMenuButtonRects keeps even non-overlapping rects inside frame bounds`() {
        val config = MenuConfig(
            buttons = listOf(
                MenuButton(label = "One", targetIndex = 1, xPercent = 12, yPercent = 40),
                MenuButton(label = "Two", targetIndex = 2, xPercent = 12, yPercent = 41),
                MenuButton(label = "Three", targetIndex = 1, xPercent = 12, yPercent = 42)
            )
        )
        val rects = MenuAndSubtitleRenderer.computeMenuButtonRects(config, 720, 480)
        assertEquals(3, rects.size)
        rects.forEachIndexed { idx, r ->
            assertEquals("btn_${idx + 1}", r.name)
            assertEquals(0, r.x0 % 2)
            assertEquals(0, r.y0 % 2)
            assertEquals(0, r.x1 % 2)
            assertEquals(0, r.y1 % 2)
            assertTrue(r.x0 in 0 until r.x1 && r.x1 <= 720)
            assertTrue(r.y0 in 0 until r.y1 && r.y1 <= 480)
            if (idx > 0) {
                assertTrue("Buttons must not overlap vertically", r.y0 >= rects[idx - 1].y1)
            }
        }
    }

    @Test
    fun `verifyIsoImage validates ISO-9660 PVD and UDF bridge descriptors`() {
        val tmpIso = File.createTempFile("test_dvd", ".iso")
        tmpIso.deleteOnExit()
        try {
            val totalSectors = 260L
            RandomAccessFile(tmpIso, "rw").use { raf ->
                raf.setLength(totalSectors * 2048L)
                // LBA 16: ISO-9660 PVD
                val pvd = ByteArray(2048)
                pvd[0] = 1
                "CD001".toByteArray(Charsets.US_ASCII).copyInto(pvd, 1)
                "DVD_TEST".padEnd(32, ' ').toByteArray(Charsets.US_ASCII).copyInto(pvd, 40)
                pvd[80] = (totalSectors and 0xFF).toByte()
                pvd[81] = ((totalSectors shr 8) and 0xFF).toByte()
                raf.seek(16L * 2048L)
                raf.write(pvd)

                // LBA 17 & 18: UDF BEA01 + NSR02
                val bea = ByteArray(2048).also { "BEA01".toByteArray(Charsets.US_ASCII).copyInto(it, 1) }
                val nsr = ByteArray(2048).also { "NSR02".toByteArray(Charsets.US_ASCII).copyInto(it, 1) }
                raf.seek(17L * 2048L); raf.write(bea)
                raf.seek(18L * 2048L); raf.write(nsr)

                // LBA 256: UDF AVDP (tagId = 2)
                val avdp = ByteArray(2048).also { it[0] = 2; it[1] = 0 }
                raf.seek(256L * 2048L); raf.write(avdp)
            }

            val res = ToolRunner.verifyIsoImage(tmpIso)
            assertTrue(res.hasIso9660Pvd)
            assertTrue(res.hasUdfBridge)
            assertTrue(res.valid)
            assertEquals("DVD_TEST", res.volumeId)
        } finally {
            tmpIso.delete()
        }
    }
}
