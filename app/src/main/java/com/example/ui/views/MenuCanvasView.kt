package com.example.ui.views

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import com.example.nativebridge.XmlMenuButtonInput

class MenuCanvasView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private var previewBitmap: Bitmap? = null
    private var spuOverlayBitmap: Bitmap? = null
    private var buttonRects: List<XmlMenuButtonInput> = emptyList()
    private var focusedIndex: Int = 0
    private var showSpu: Boolean = true
    private var tvWidth: Int = 720
    private var tvHeight: Int = 480

    private val safePaint = Paint().apply {
        color = Color.argb(140, 255, 255, 255)
        style = Paint.Style.STROKE
        strokeWidth = 2f
        pathEffect = DashPathEffect(floatArrayOf(8f, 6f), 0f)
    }

    private val focusPaint = Paint().apply {
        isAntiAlias = false
        color = Color.parseColor("#FFEB3B")
        style = Paint.Style.STROKE
        strokeWidth = 6f
    }

    fun updatePreview(
        bgBitmap: Bitmap?,
        spuBitmap: Bitmap?,
        rects: List<XmlMenuButtonInput>,
        frameW: Int,
        frameH: Int,
        focused: Int,
        showOverlay: Boolean
    ) {
        previewBitmap?.recycle()
        spuOverlayBitmap?.recycle()
        previewBitmap = bgBitmap
        spuOverlayBitmap = spuBitmap
        buttonRects = rects
        tvWidth = frameW.coerceAtLeast(1)
        tvHeight = frameH.coerceAtLeast(1)
        focusedIndex = if (rects.isEmpty()) 0 else focused.coerceIn(0, rects.lastIndex)
        showSpu = showOverlay
        invalidate()
    }

    override fun onDetachedFromWindow() {
        previewBitmap?.recycle()
        spuOverlayBitmap?.recycle()
        previewBitmap = null
        spuOverlayBitmap = null
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val dst = Rect(0, 0, width, height)
        val bg = previewBitmap
        if (bg != null && !bg.isRecycled) {
            canvas.drawBitmap(bg, null, dst, null)
        } else {
            canvas.drawColor(Color.rgb(26, 35, 126))
        }

        if (showSpu) {
            val spu = spuOverlayBitmap
            if (spu != null && !spu.isRecycled) {
                canvas.drawBitmap(spu, null, dst, null)
            }
        }

        // TV 8% title safe guide
        canvas.drawRect(w * 0.08f, h * 0.08f, w * 0.92f, h * 0.92f, safePaint)

        // Highlight focused button from remote simulator
        val focused = buttonRects.getOrNull(focusedIndex) ?: return
        val sx = w / tvWidth.toFloat()
        val sy = h / tvHeight.toFloat()
        val r = RectF(focused.x0 * sx, focused.y0 * sy, focused.x1 * sx, focused.y1 * sy)
        canvas.drawRect(r, focusPaint)
    }
}
