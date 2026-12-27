package com.example.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Shader
import android.graphics.Typeface
import android.net.Uri
import com.example.domain.MenuButton
import com.example.domain.MenuConfig
import com.example.domain.SubtitleCue
import com.example.domain.SubtitleStyle
import com.example.domain.TvStandard
import com.example.nativebridge.XmlMenuButtonInput
import com.example.nativebridge.XmlSubtitleFrameInput
import java.io.File
import java.io.FileOutputStream
import java.util.Locale

data class RenderedMenuAssets(
    val backgroundPng: File,
    val highlightPng: File,
    val selectPng: File,
    val spumuxButtons: List<XmlMenuButtonInput>
)

object MenuAndSubtitleRenderer {

    fun frameWidth(standard: TvStandard): Int = 720
    fun frameHeight(standard: TvStandard): Int = if (standard == TvStandard.PAL) 576 else 480

    fun computeMenuButtonRects(config: MenuConfig, width: Int, height: Int): List<XmlMenuButtonInput> {
        val safeLeft = (width * 0.08f).toInt() and 0xFFFE
        val maxRight = (width * 0.92f).toInt() and 0xFFFE
        val btnW = ((width * 0.48f).toInt().coerceAtLeast(240)).coerceAtMost((maxRight - safeLeft).coerceAtLeast(24)) and 0xFFFE
        val btnH = 44
        val minY = 72
        val maxY = (height - btnH - 28).coerceAtLeast(minY) and 0xFFFE
        val minGap = 4

        val result = ArrayList<XmlMenuButtonInput>(config.buttons.size.coerceAtMost(36))
        config.buttons.take(36).forEachIndexed { idx, btn ->
            val x0 = ((btn.xPercent / 100f) * width).toInt()
                .coerceIn(safeLeft, (maxRight - btnW).coerceAtLeast(safeLeft)) and 0xFFFE
            val defaultY = ((height * 0.36f) + idx * 54f).toInt()
            var y0 = (if (btn.yPercent > 0) ((btn.yPercent / 100f) * height).toInt() else defaultY)
                .coerceIn(minY, maxY) and 0xFFFE
            val x1 = (x0 + btnW).coerceAtMost(width - 16) and 0xFFFE

            // Keep buttons in the same horizontal band from overlapping vertically
            val overlapping = result.filter { prev -> x0 < prev.x1 && x1 > prev.x0 && y0 < prev.y1 + minGap && y0 + btnH > prev.y0 - minGap }
            if (overlapping.isNotEmpty()) {
                val nextY = (overlapping.maxOf { it.y1 } + minGap) and 0xFFFE
                y0 = nextY.coerceAtMost(maxY)
                // If already near bottom, compact upward only as needed while keeping even coords
                if (y0 < nextY) {
                    y0 = ((height - btnH - 16).coerceAtLeast(minY)) and 0xFFFE
                }
            }
            val y1 = (y0 + btnH).coerceIn(y0 + 8, (height - 16) and 0xFFFE) and 0xFFFE

            result.add(
                XmlMenuButtonInput(
                    name = "btn_${idx + 1}",
                    targetTitle = btn.targetIndex.coerceAtLeast(1),
                    x0 = x0,
                    y0 = y0,
                    x1 = x1.coerceAtLeast(x0 + 8),
                    y1 = y1.coerceAtLeast(y0 + 8)
                )
            )
        }
        return result
    }

    fun renderMenuAssets(
        context: Context,
        config: MenuConfig,
        standard: TvStandard,
        outDir: File,
        thumbnailFiles: List<File> = emptyList()
    ): RenderedMenuAssets {
        outDir.mkdirs()
        val w = frameWidth(standard)
        val h = frameHeight(standard)
        val buttonSpecs = computeMenuButtonRects(config, w, h)

        val bgBmp = renderMenuBackgroundBitmap(context, config, w, h, buttonSpecs, thumbnailFiles)
        val hlColor = parseColorSafe(config.highlightColorHex, Color.parseColor("#FFEB3B"))
        val selColor = parseColorSafe(config.selectColorHex, Color.parseColor("#FF4081"))
        val hlBmp = renderSpuMaskBitmap(w, h, buttonSpecs, hlColor)
        val selBmp = renderSpuMaskBitmap(w, h, buttonSpecs, selColor)

        val bgFile = File(outDir, "menu_bg.png")
        val hlFile = File(outDir, "menu_highlight.png")
        val selFile = File(outDir, "menu_select.png")
        writePng(bgBmp, bgFile)
        writePng(hlBmp, hlFile)
        writePng(selBmp, selFile)
        bgBmp.recycle()
        hlBmp.recycle()
        selBmp.recycle()

        return RenderedMenuAssets(bgFile, hlFile, selFile, buttonSpecs)
    }

    fun renderMenuBackgroundBitmap(
        context: Context,
        config: MenuConfig,
        w: Int,
        h: Int,
        buttons: List<XmlMenuButtonInput>,
        thumbnailFiles: List<File> = emptyList()
    ): Bitmap {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)

        val topColor: Int
        val botColor: Int
        when {
            config.templateName.contains("Cinema", ignoreCase = true) -> {
                topColor = Color.rgb(18, 22, 34)
                botColor = Color.rgb(42, 46, 62)
            }
            config.templateName.contains("Minimalist", ignoreCase = true) -> {
                topColor = Color.rgb(33, 33, 33)
                botColor = Color.rgb(55, 71, 79)
            }
            config.templateName.contains("Audio", ignoreCase = true) -> {
                topColor = Color.rgb(49, 27, 146)
                botColor = Color.rgb(26, 35, 126)
            }
            else -> {
                topColor = Color.rgb(48, 63, 159)
                botColor = Color.rgb(26, 35, 126)
            }
        }

        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(0f, 0f, 0f, h.toFloat(), topColor, botColor, Shader.TileMode.CLAMP)
        }
        canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), bgPaint)

        // Optional custom background photo
        if (config.backgroundImageUri.isNotBlank()) {
            loadBitmapFromUri(context, config.backgroundImageUri)?.let { userImg ->
                canvas.drawBitmap(userImg, null, Rect(0, 0, w, h), Paint(Paint.FILTER_BITMAP_FLAG))
                val scrim = Paint().apply { color = Color.argb(135, 16, 20, 32) }
                canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), scrim)
                userImg.recycle()
            }
        }

        // Title & subtitle inside television action/title safe area (8% margin)
        val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 32f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            setShadowLayer(4f, 2f, 2f, Color.argb(180, 0, 0, 0))
        }
        val subPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(220, 224, 232, 255)
            textSize = 18f
            typeface = Typeface.SANS_SERIF
        }
        canvas.drawText(config.backgroundTitle.take(36), (w * 0.08f), 78f, titlePaint)
        canvas.drawText(config.backgroundSubtitle.take(52), (w * 0.08f), 108f, subPaint)

        val rulePaint = Paint().apply {
            color = Color.argb(180, 255, 64, 129)
            strokeWidth = 3f
        }
        canvas.drawLine(w * 0.08f, 124f, w * 0.92f, 124f, rulePaint)

        // Optional thumbnail preview pane on the right side
        if (config.includeThumbnails && thumbnailFiles.isNotEmpty()) {
            val thumbW = 180
            val thumbH = 108
            val thumbX = w - thumbW - (w * 0.08f).toInt()
            thumbnailFiles.take(2).forEachIndexed { idx, f ->
                if (f.exists()) {
                    BitmapFactory.decodeFile(f.absolutePath)?.let { tb ->
                        val top = 160 + idx * (thumbH + 22)
                        val framePaint = Paint().apply {
                            color = Color.argb(220, 255, 255, 255)
                            style = Paint.Style.STROKE
                            strokeWidth = 3f
                        }
                        canvas.drawBitmap(tb, null, Rect(thumbX, top, thumbX + thumbW, top + thumbH), null)
                        canvas.drawRect(thumbX.toFloat(), top.toFloat(), (thumbX + thumbW).toFloat(), (top + thumbH).toFloat(), framePaint)
                        tb.recycle()
                    }
                }
            }
        }

        // Draw crisp button labels aligned to SPU rects
        val cardFill = Paint().apply {
            color = Color.argb(145, 20, 26, 48)
            style = Paint.Style.FILL
        }
        val cardBorder = Paint().apply {
            color = Color.argb(120, 197, 202, 233)
            style = Paint.Style.STROKE
            strokeWidth = 2f
        }
        val btnTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 20f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        }
        config.buttons.zip(buttons).forEach { (btn, rect) ->
            val r = Rect(rect.x0, rect.y0, rect.x1, rect.y1)
            canvas.drawRect(r, cardFill)
            canvas.drawRect(r, cardBorder)
            canvas.drawText(btn.label.take(28), (rect.x0 + 16).toFloat(), (rect.y0 + 29).toFloat(), btnTextPaint)
        }

        return bmp
    }

    /**
     * Generates a strict <= 4-color, non-anti-aliased DVD SPU overlay bitmap:
     * Color 0: Transparent (0x00000000)
     * Color 1: Crisp opaque border / fill matching highlight or select state
     */
    fun renderSpuMaskBitmap(
        width: Int,
        height: Int,
        buttons: List<XmlMenuButtonInput>,
        accentColor: Int
    ): Bitmap {
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(Color.TRANSPARENT)
        val canvas = Canvas(bmp)
        val solidColor = Color.argb(255, Color.red(accentColor), Color.green(accentColor), Color.blue(accentColor))
        val innerColor = Color.argb(180, Color.red(accentColor), Color.green(accentColor), Color.blue(accentColor))

        val strokePaint = Paint().apply {
            isAntiAlias = false
            isDither = false
            isFilterBitmap = false
            color = solidColor
            style = Paint.Style.STROKE
            strokeWidth = 4f
        }
        val markerPaint = Paint().apply {
            isAntiAlias = false
            isDither = false
            isFilterBitmap = false
            color = innerColor
            style = Paint.Style.FILL
        }

        for (b in buttons) {
            val safeX0 = b.x0.coerceIn(0, (width - 8).coerceAtLeast(0))
            val safeY0 = b.y0.coerceIn(0, (height - 8).coerceAtLeast(0))
            val safeX1 = b.x1.coerceIn(safeX0 + 8, width)
            val safeY1 = b.y1.coerceIn(safeY0 + 8, height)
            // Draw inner indicator bar flush against the left stroke, then draw the opaque stroke on top
            // so each button forms a single connected shape with <= 3 unique colors and no alpha blending.
            val markerRight = (safeX0 + 12).coerceAtMost(safeX1 - 4)
            if (markerRight > safeX0 + 4 && safeY1 - 4 > safeY0 + 4) {
                canvas.drawRect(Rect(safeX0 + 4, safeY0 + 4, markerRight, safeY1 - 4), markerPaint)
            }
            val borderRect = Rect(safeX0 + 2, safeY0 + 2, safeX1 - 2, safeY1 - 2)
            canvas.drawRect(borderRect, strokePaint)
        }
        return bmp
    }

    /**
     * Verifies strict DVD SPU color constraint (<= 4 unique ARGB colors including transparency).
     */
    fun countUniqueColors(bitmap: Bitmap, maxLimit: Int = 8): Int {
        val set = HashSet<Int>(8)
        val row = IntArray(bitmap.width)
        for (y in 0 until bitmap.height) {
            bitmap.getPixels(row, 0, bitmap.width, 0, y, bitmap.width, 1)
            for (c in row) {
                set.add(c)
                if (set.size > maxLimit) return set.size
            }
        }
        return set.size
    }

    /**
     * Renders timed subtitle PNG bitmaps with zero anti-aliasing (3 colors: transparent, black outline, white fill)
     * so spumux can multiplex them directly into DVD MPEG-2 streams.
     */
    fun renderSubtitlePngs(
        cues: List<SubtitleCue>,
        standard: TvStandard,
        style: SubtitleStyle,
        outDir: File
    ): List<XmlSubtitleFrameInput> {
        outDir.mkdirs()
        val w = frameWidth(standard)
        val h = frameHeight(standard)

        val fillPaint = Paint().apply {
            isAntiAlias = false
            isDither = false
            color = (style.textColorArgb or (0xFF shl 24))
            textSize = style.fontSizeSp.coerceIn(18f, 36f)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            textAlign = Paint.Align.CENTER
        }
        val outlinePaint = Paint().apply {
            isAntiAlias = false
            isDither = false
            color = (style.outlineColorArgb or (0xFF shl 24))
            textSize = fillPaint.textSize
            typeface = fillPaint.typeface
            textAlign = Paint.Align.CENTER
            this.style = Paint.Style.STROKE
            strokeWidth = 3f
        }

        val frames = ArrayList<XmlSubtitleFrameInput>(cues.size)
        cues.forEachIndexed { idx, cue ->
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            bmp.eraseColor(Color.TRANSPARENT)
            val canvas = Canvas(bmp)
            val lines = cue.text.lines().take(3)
            val lineHeight = (fillPaint.textSize * 1.25f)
            val baseY = (h - style.bottomMarginPx.coerceIn(20, 120)).toFloat() - (lines.size - 1) * lineHeight

            lines.forEachIndexed { lineIdx, line ->
                val y = baseY + lineIdx * lineHeight
                val x = w / 2f
                canvas.drawText(line, x, y, outlinePaint)
                canvas.drawText(line, x, y, fillPaint)
            }

            val pngFile = File(outDir, String.format(Locale.US, "sub_%04d.png", idx + 1))
            writePng(bmp, pngFile)
            bmp.recycle()
            frames.add(XmlSubtitleFrameInput(cue.startMs, cue.endMs, pngFile.absolutePath))
        }
        return frames
    }

    private fun writePng(bitmap: Bitmap, file: File) {
        FileOutputStream(file).use { out ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
            out.flush()
        }
    }

    private fun parseColorSafe(hex: String, fallback: Int): Int {
        return runCatching { Color.parseColor(hex) }.getOrDefault(fallback)
    }

    private fun loadBitmapFromUri(context: Context, uriStr: String): Bitmap? {
        return runCatching {
            val uri = Uri.parse(uriStr)
            if (uri.scheme == "file" || !uriStr.contains("://")) {
                BitmapFactory.decodeFile(uri.path ?: uriStr)
            } else {
                context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it) }
            }
        }.getOrNull()
    }
}
