package com.example.core.imaging

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.net.Uri
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import androidx.core.content.res.ResourcesCompat
import com.example.R
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Tile-safe export-time watermark renderer reusing Android `StaticLayout` + bundled
 * `Noto Sans Devanagari` typeface so Hindi and English watermarks render cleanly at any scale
 * and match across tile boundaries.
 */
object WatermarkOverlayRenderer {

    private const val WATERMARK_DIR = "watermarks"

    fun importLogoToPrivateStorage(context: Context, pickedUri: Uri): String? = runCatching {
        val dir = File(context.filesDir, WATERMARK_DIR).apply { mkdirs() }
        val outFile = File(dir, "wm_logo_${UUID.randomUUID().toString().take(8)}.png")
        val decoded = context.contentResolver.openInputStream(pickedUri)?.use { input ->
            BitmapFactory.decodeStream(input)
        } ?: return null
        val maxDim = 1024
        val scaled = if (max(decoded.width, decoded.height) > maxDim) {
            val scale = maxDim.toFloat() / max(decoded.width, decoded.height).toFloat()
            val nw = (decoded.width * scale).roundToInt().coerceAtLeast(1)
            val nh = (decoded.height * scale).roundToInt().coerceAtLeast(1)
            Bitmap.createScaledBitmap(decoded, nw, nh, true).also {
                if (it !== decoded) decoded.recycle()
            }
        } else {
            decoded
        }
        try {
            FileOutputStream(outFile).use { fos ->
                scaled.compress(Bitmap.CompressFormat.PNG, 100, fos)
            }
        } finally {
            if (!scaled.isRecycled) scaled.recycle()
        }
        outFile.absolutePath
    }.getOrNull()

    fun deleteLogoFile(logoPath: String?) {
        if (logoPath.isNullOrBlank()) return
        runCatching { File(logoPath).delete() }
    }

    fun resolveWatermarkTypeface(context: Context?, text: String): Typeface {
        val hasDevanagari = text.any { it in '\u0900'..'\u097F' }
        if (context != null && hasDevanagari) {
            runCatching {
                ResourcesCompat.getFont(context, R.font.noto_sans_devanagari)
            }.getOrNull()?.let { return it }
        }
        if (context != null) {
            runCatching {
                ResourcesCompat.getFont(context, R.font.inter)
            }.getOrNull()?.let { return it }
        }
        return Typeface.DEFAULT_BOLD
    }

    fun drawWatermarkOnCanvas(
        targetCanvas: Canvas,
        context: Context?,
        config: WatermarkConfig,
        fullCanvasWidth: Int,
        fullCanvasHeight: Int,
        tileLeft: Int = 0,
        tileTop: Int = 0
    ) {
        val clean = config.sanitized()
        if (!clean.isActive) return

        val cw = fullCanvasWidth.coerceAtLeast(1).toFloat()
        val ch = fullCanvasHeight.coerceAtLeast(1).toFloat()
        val shortEdge = max(1f, min(cw, ch))
        val logoBitmap = clean.logoPath?.let { path ->
            runCatching { BitmapFactory.decodeFile(path) }.getOrNull()
        }

        try {
            val stampSizePx = (shortEdge * clean.sizePct).coerceAtLeast(12f)
            val textPaint = if (clean.text.isNotBlank()) {
                val baseColor = clean.colorArgb.toInt()
                val alpha = (Color.alpha(baseColor) * clean.opacity).roundToInt().coerceIn(0, 255)
                val colorWithAlpha = Color.argb(alpha, Color.red(baseColor), Color.green(baseColor), Color.blue(baseColor))
                TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
                    typeface = resolveWatermarkTypeface(context, clean.text)
                    textSize = stampSizePx * 0.65f
                    color = colorWithAlpha
                    if (clean.shadowEnabled) {
                        val blur = max(1f, stampSizePx * 0.08f)
                        val shadowColor = Color.argb((alpha * 0.72f).roundToInt().coerceIn(0, 255), 0, 0, 0)
                        setShadowLayer(blur, 0f, blur * 0.35f, shadowColor)
                    }
                }
            } else {
                null
            }

            val logoPaint = if (logoBitmap != null) {
                Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
                    alpha = (clean.opacity * 255f).roundToInt().coerceIn(0, 255)
                }
            } else {
                null
            }

            val layoutWidth = if (textPaint != null) {
                (clean.text.split('\n').maxOfOrNull { textPaint.measureText(it) } ?: stampSizePx)
                    .roundToInt()
                    .coerceIn(16, (cw * 0.9f).roundToInt().coerceAtLeast(16))
            } else {
                0
            }
            val staticLayout = if (textPaint != null) {
                StaticLayout.Builder
                    .obtain(clean.text, 0, clean.text.length, textPaint, layoutWidth)
                    .setAlignment(Layout.Alignment.ALIGN_CENTER)
                    .setIncludePad(false)
                    .build()
            } else {
                null
            }

            val logoH = if (logoBitmap != null) stampSizePx else 0f
            val logoW = if (logoBitmap != null && logoBitmap.height > 0) {
                stampSizePx * (logoBitmap.width.toFloat() / logoBitmap.height.toFloat())
            } else {
                0f
            }
            val gapPx = if (logoBitmap != null && staticLayout != null) stampSizePx * 0.18f else 0f
            val stampW = max(logoW, staticLayout?.width?.toFloat() ?: 0f).coerceAtLeast(1f)
            val stampH = (logoH + gapPx + (staticLayout?.height?.toFloat() ?: 0f)).coerceAtLeast(1f)

            val outerSave = targetCanvas.save()
            targetCanvas.translate(-tileLeft.toFloat(), -tileTop.toFloat())

            if (clean.repeatDiagonal) {
                val stepX = max(stampW * 1.45f, shortEdge * 0.28f)
                val stepY = max(stampH * 2.15f, shortEdge * 0.24f)
                val angle = if (kotlin.math.abs(clean.rotationDeg) > 0.5f) clean.rotationDeg else -28f
                var row = 0
                var y = -stepY
                while (y < ch + stepY) {
                    val xOffset = if (row % 2 == 0) 0f else stepX * 0.5f
                    var x = -stepX + xOffset
                    while (x < cw + stepX) {
                        drawStamp(targetCanvas, x, y, stampW, stampH, angle, logoBitmap, logoW, logoH, gapPx, logoPaint, staticLayout)
                        x += stepX
                    }
                    y += stepY
                    row++
                }
            } else {
                val margin = shortEdge * clean.marginPct
                val cx = when (clean.anchor.col) {
                    0 -> margin + stampW * 0.5f
                    1 -> cw * 0.5f
                    else -> cw - margin - stampW * 0.5f
                }
                val cy = when (clean.anchor.row) {
                    0 -> margin + stampH * 0.5f
                    1 -> ch * 0.5f
                    else -> ch - margin - stampH * 0.5f
                }
                drawStamp(targetCanvas, cx, cy, stampW, stampH, clean.rotationDeg, logoBitmap, logoW, logoH, gapPx, logoPaint, staticLayout)
            }

            targetCanvas.restoreToCount(outerSave)
        } finally {
            if (logoBitmap != null && !logoBitmap.isRecycled) logoBitmap.recycle()
        }
    }

    private fun drawStamp(
        canvas: Canvas,
        centerX: Float,
        centerY: Float,
        stampW: Float,
        stampH: Float,
        rotationDeg: Float,
        logoBitmap: Bitmap?,
        logoW: Float,
        logoH: Float,
        gapPx: Float,
        logoPaint: Paint?,
        staticLayout: StaticLayout?
    ) {
        val save = canvas.save()
        canvas.translate(centerX, centerY)
        if (kotlin.math.abs(rotationDeg) > 0.01f) {
            canvas.rotate(rotationDeg)
        }
        var top = -stampH * 0.5f
        if (logoBitmap != null && logoPaint != null) {
            val left = -logoW * 0.5f
            canvas.drawBitmap(
                logoBitmap,
                Rect(0, 0, logoBitmap.width, logoBitmap.height),
                RectF(left, top, left + logoW, top + logoH),
                logoPaint
            )
            top += logoH + gapPx
        }
        if (staticLayout != null) {
            val textSave = canvas.save()
            canvas.translate(-staticLayout.width * 0.5f, top)
            staticLayout.draw(canvas)
            canvas.restoreToCount(textSave)
        }
        canvas.restoreToCount(save)
    }
}
