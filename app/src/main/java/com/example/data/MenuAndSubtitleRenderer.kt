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
import com.example.domain.SubtitleAlign
import com.example.domain.SubtitleCue
import com.example.domain.SubtitlePosition
import com.example.domain.SubtitleStyle
import com.example.domain.TvStandard
import com.example.nativebridge.XmlMenuButtonInput
import com.example.nativebridge.XmlSubtitleFrameInput
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

data class SubtitleWrapResult(
    val lines: List<String>,
    val overflowedMaxLines: Boolean,
    val overflowedWidth: Boolean
)

data class SubtitleRenderResult(
    val bitmap: Bitmap,
    val lines: List<String>,
    val overflowedMaxLines: Boolean,
    val overflowedWidth: Boolean,
    val uniqueColors: Int
)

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
     * Computes pixel aspect compensation so subtitle glyphs render at natural proportions
     * when stretched by DVD players to 16:9 or 4:3 DAR.
     */
    fun subtitleTextScaleX(standard: TvStandard, aspectRatio: String): Float {
        val isPal = (standard == TvStandard.PAL)
        val is169 = !aspectRatio.startsWith("4:3")
        val targetSar = when {
            isPal && is169 -> 64f / 45f
            isPal -> 16f / 15f
            is169 -> 32f / 27f
            else -> 8f / 9f
        }
        return (1f / targetSar).coerceIn(0.65f, 1.2f)
    }

    /**
     * Font-metric pixel-width subtitle line wrapper.
     * Preserves manual line breaks, prefers word boundaries, safely hard-breaks very long words
     * without splitting Unicode surrogate pairs, and tracks max-line / width overflow flags.
     */
    fun wrapSubtitleText(
        text: String,
        paint: Paint,
        maxWidthPx: Float,
        autoWrap: Boolean,
        maxLines: Int
    ): SubtitleWrapResult {
        val safeMaxWidth = max(40f, maxWidthPx)
        val safeMaxLines = maxLines.coerceIn(1, 8)
        val rawParagraphs = text.replace("\r\n", "\n").replace('\r', '\n').split('\n')

        val wrapped = mutableListOf<String>()
        var widthOverflow = false

        for (para in rawParagraphs) {
            val trimmed = para.trimEnd()
            if (trimmed.isEmpty()) {
                wrapped.add("")
                continue
            }
            if (!autoWrap) {
                if (paint.measureText(trimmed) > safeMaxWidth) widthOverflow = true
                wrapped.add(trimmed)
                continue
            }

            if (paint.measureText(trimmed) <= safeMaxWidth) {
                wrapped.add(trimmed)
                continue
            }

            val words = trimmed.split(Regex("\\s+")).filter { it.isNotEmpty() }
            var currentLine = StringBuilder()

            fun flushCurrent() {
                if (currentLine.isNotEmpty()) {
                    wrapped.add(currentLine.toString())
                    currentLine = StringBuilder()
                }
            }

            for (word in words) {
                val candidate = if (currentLine.isEmpty()) word else "$currentLine $word"
                if (paint.measureText(candidate) <= safeMaxWidth) {
                    currentLine = StringBuilder(candidate)
                    continue
                }
                if (currentLine.isNotEmpty()) {
                    flushCurrent()
                }
                if (paint.measureText(word) <= safeMaxWidth) {
                    currentLine.append(word)
                } else {
                    // Hard-break overly long unbroken word safely on Unicode code point boundaries
                    var chunk = StringBuilder()
                    var offset = 0
                    while (offset < word.length) {
                        val cp = word.codePointAt(offset)
                        val charCount = Character.charCount(cp)
                        val piece = word.substring(offset, offset + charCount)
                        val test = chunk.toString() + piece
                        if (chunk.isNotEmpty() && paint.measureText(test) > safeMaxWidth) {
                            wrapped.add(chunk.toString())
                            chunk = StringBuilder(piece)
                        } else {
                            chunk.append(piece)
                        }
                        offset += charCount
                    }
                    if (chunk.isNotEmpty()) {
                        currentLine = chunk
                    }
                }
            }
            flushCurrent()
        }

        // Remove trailing empty lines only if we added them unnecessarily
        while (wrapped.size > 1 && wrapped.last().isEmpty()) {
            wrapped.removeAt(wrapped.lastIndex)
        }

        val maxLinesOverflow = wrapped.size > safeMaxLines
        val finalLines = if (maxLinesOverflow) {
            wrapped.take(safeMaxLines)
        } else {
            wrapped
        }
        if (finalLines.any { paint.measureText(it) > safeMaxWidth + 1f }) {
            widthOverflow = true
        }
        return SubtitleWrapResult(
            lines = finalLines,
            overflowedMaxLines = maxLinesOverflow,
            overflowedWidth = widthOverflow
        )
    }

    /**
     * Renders a single DVD-compliant subtitle frame (strictly <= 4 unique ARGB colors, no AA)
     * with real font metrics, custom TTF/OTF typeface, alignment, position, safe-area margins,
     * outline thickness, optional shadow, and optional background box.
     */
    fun renderSubtitleCueBitmap(
        text: String,
        standard: TvStandard,
        style: SubtitleStyle,
        aspectRatio: String = "16:9"
    ): SubtitleRenderResult {
        val w = frameWidth(standard)
        val h = frameHeight(standard)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(Color.TRANSPARENT)
        val canvas = Canvas(bmp)

        val tf = SubtitleFontManager.loadTypeface(style.customFontPath, style.bold, style.italic)
        val fillColor = style.textColorArgb or (0xFF shl 24)
        val outlineColor = style.outlineColorArgb or (0xFF shl 24)
        val outlineWidth = style.outlineThicknessPx.coerceIn(0f, 8f)
        val useBgBox = style.backgroundOpacity > 0
        val useShadow = style.shadowIntensity > 0
        val scaleX = subtitleTextScaleX(standard, aspectRatio)

        // Preserve strict DVD SPU <= 4 unique ARGB colors:
        // Color 0: transparent, Color 1: fill, Color 2: outline, Color 3: bg box OR shadow
        val bgAlpha = ((style.backgroundOpacity.coerceIn(0, 100) * 255) / 100).coerceIn(32, 255)
        val bgColor = Color.argb(bgAlpha, 0, 0, 0)
        val rawShadowColor = style.shadowColorArgb or (0xFF shl 24)
        val shadowColor = if (useBgBox) outlineColor else rawShadowColor

        val textSizePx = style.fontSizeSp.coerceIn(14f, 44f)
        val fillPaint = Paint().apply {
            isAntiAlias = false
            isDither = false
            isFilterBitmap = false
            color = fillColor
            textSize = textSizePx
            typeface = tf
            this.textScaleX = scaleX
            textAlign = when (style.alignment) {
                SubtitleAlign.LEFT -> Paint.Align.LEFT
                SubtitleAlign.RIGHT -> Paint.Align.RIGHT
                SubtitleAlign.CENTER -> Paint.Align.CENTER
            }
        }
        val outlinePaint = Paint(fillPaint).apply {
            color = outlineColor
            this.style = Paint.Style.STROKE
            strokeWidth = outlineWidth
            strokeJoin = Paint.Join.ROUND
        }
        val shadowPaint = Paint(fillPaint).apply {
            color = shadowColor
            this.style = Paint.Style.FILL
        }

        // DVD title/subtitle safe area + user horizontal margin (clamped safely inside frame)
        val minSafeH = (w * 0.05f).toInt()
        val hMargin = style.horizontalMarginPx.coerceIn(minSafeH, w / 3)
        val extraPad = (outlineWidth.toInt() + style.shadowIntensity.coerceIn(0, 4) + if (useBgBox) 8 else 2)
        val maxTextWidth = (w - (hMargin * 2) - (extraPad * 2)).toFloat().coerceAtLeast(120f)

        val wrap = wrapSubtitleText(text, fillPaint, maxTextWidth, style.autoWrap, style.maxLines)
        val lines = wrap.lines.ifEmpty { listOf("") }

        val fm = fillPaint.fontMetrics
        val baseLineHeight = max(textSizePx * 1.05f, fm.descent - fm.ascent)
        val lineStep = baseLineHeight * style.lineSpacingMultiplier.coerceIn(0.9f, 2.0f)
        val totalBlockHeight = baseLineHeight + (lines.size - 1) * lineStep

        val minSafeV = (h * 0.05f).toInt()
        val vMargin = style.bottomMarginPx.coerceIn(minSafeV, (h * 0.40f).toInt())

        val blockTopY = when (style.position) {
            SubtitlePosition.TOP -> (vMargin + extraPad).toFloat()
            SubtitlePosition.MIDDLE -> ((h - totalBlockHeight) / 2f)
            SubtitlePosition.BOTTOM -> (h - vMargin - extraPad - totalBlockHeight)
        }.coerceIn(minSafeV.toFloat(), max(minSafeV.toFloat(), h - minSafeV - totalBlockHeight))

        val firstBaselineY = blockTopY - fm.ascent

        val anchorX = when (style.alignment) {
            SubtitleAlign.LEFT -> (hMargin + extraPad).toFloat()
            SubtitleAlign.RIGHT -> (w - hMargin - extraPad).toFloat()
            SubtitleAlign.CENTER -> w / 2f
        }

        if (useBgBox) {
            val bgPaint = Paint().apply {
                isAntiAlias = false
                isDither = false
                color = bgColor
                this.style = Paint.Style.FILL
            }
            val boxPadX = 10f
            val boxPadY = 6f
            val maxLineW = lines.maxOfOrNull { fillPaint.measureText(it) } ?: 0f
            val boxLeft = when (style.alignment) {
                SubtitleAlign.LEFT -> anchorX - boxPadX
                SubtitleAlign.RIGHT -> anchorX - maxLineW - boxPadX
                SubtitleAlign.CENTER -> anchorX - (maxLineW / 2f) - boxPadX
            }.coerceAtLeast(2f)
            val boxRight = (boxLeft + maxLineW + boxPadX * 2f).coerceAtMost((w - 2).toFloat())
            val boxTop = (blockTopY - boxPadY).coerceAtLeast(2f)
            val boxBottom = (blockTopY + totalBlockHeight + boxPadY).coerceAtMost((h - 2).toFloat())
            canvas.drawRect(boxLeft, boxTop, boxRight, boxBottom, bgPaint)
        }

        val shadowOff = style.shadowIntensity.coerceIn(0, 4).toFloat()
        lines.forEachIndexed { lineIdx, line ->
            if (line.isEmpty()) return@forEachIndexed
            val y = firstBaselineY + lineIdx * lineStep
            if (useShadow) {
                canvas.drawText(line, anchorX + shadowOff, y + shadowOff, shadowPaint)
            }
            if (outlineWidth > 0f) {
                canvas.drawText(line, anchorX, y, outlinePaint)
            }
            canvas.drawText(line, anchorX, y, fillPaint)
        }

        val colors = countUniqueColors(bmp, 6)
        return SubtitleRenderResult(
            bitmap = bmp,
            lines = wrap.lines,
            overflowedMaxLines = wrap.overflowedMaxLines,
            overflowedWidth = wrap.overflowedWidth,
            uniqueColors = colors
        )
    }

    /**
     * Renders a DAR-accurate live preview bitmap matching final DVD playback (16:9 or 4:3)
     * with optional safe-area guide lines.
     */
    fun renderSubtitlePreviewBitmap(
        text: String,
        standard: TvStandard,
        style: SubtitleStyle,
        aspectRatio: String = "16:9",
        showSafeArea: Boolean = true
    ): SubtitleRenderResult {
        val raw = renderSubtitleCueBitmap(text, standard, style, aspectRatio)
        val previewW = if (aspectRatio.startsWith("4:3")) 640 else 854
        val previewH = 480
        val out = Bitmap.createBitmap(previewW, previewH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        canvas.drawColor(Color.rgb(24, 28, 38))

        // Subtle mock cinema band so subtitle position & contrast are immediately visible
        val bandPaint = Paint().apply {
            shader = LinearGradient(
                0f, 0f, 0f, previewH.toFloat(),
                Color.rgb(36, 44, 62), Color.rgb(16, 20, 28),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawRect(0f, 0f, previewW.toFloat(), previewH.toFloat(), bandPaint)

        if (showSafeArea) {
            val safeX = previewW * 0.05f
            val safeY = previewH * 0.05f
            val guidePaint = Paint().apply {
                color = Color.argb(90, 144, 202, 249)
                this.style = Paint.Style.STROKE
                strokeWidth = 1.5f
            }
            canvas.drawRect(safeX, safeY, previewW - safeX, previewH - safeY, guidePaint)
        }

        val scalePaint = Paint(Paint.FILTER_BITMAP_FLAG)
        canvas.drawBitmap(raw.bitmap, null, Rect(0, 0, previewW, previewH), scalePaint)
        raw.bitmap.recycle()
        return raw.copy(bitmap = out)
    }

    /**
     * Renders timed subtitle PNG bitmaps with zero anti-aliasing (<= 4 colors)
     * so spumux can multiplex them directly into DVD MPEG-2 streams.
     */
    fun renderSubtitlePngs(
        cues: List<SubtitleCue>,
        standard: TvStandard,
        style: SubtitleStyle,
        outDir: File,
        aspectRatio: String = "16:9",
        forceDisplay: Boolean = false
    ): List<XmlSubtitleFrameInput> {
        outDir.mkdirs()
        val frames = ArrayList<XmlSubtitleFrameInput>(cues.size)
        cues.forEachIndexed { idx, cue ->
            val rendered = renderSubtitleCueBitmap(cue.text, standard, style, aspectRatio)
            val pngFile = File(outDir, String.format(Locale.US, "sub_%04d.png", idx + 1))
            writePng(rendered.bitmap, pngFile)
            rendered.bitmap.recycle()
            frames.add(XmlSubtitleFrameInput(cue.startMs, cue.endMs, pngFile.absolutePath, force = forceDisplay))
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
