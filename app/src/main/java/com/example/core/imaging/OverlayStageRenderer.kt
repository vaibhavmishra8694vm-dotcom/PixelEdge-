package com.example.core.imaging

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.os.Build
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Reusable overlay stage renderer for both live preview and tiled full-resolution export.
 *
 * Every drawing routine takes explicit `(fullCanvasWidth, fullCanvasHeight, tileLeft, tileTop)`
 * coordinates so drawing a frame (and, in Phase 3, text overlays) across tile boundaries produces
 * pixel-identical results without allocating a full-resolution intermediate overlay bitmap.
 */
object OverlayStageRenderer {

    /**
     * Composites a framed photo inside its final canvas onto [targetCanvas] using tile offsets.
     * For preview or single-pass compositing, pass `tileLeft = 0, tileTop = 0`.
     */
    fun drawFrameCanvas(
        targetCanvas: Canvas,
        photoBitmap: Bitmap?,
        layout: FrameLayout,
        params: FrameBorderParams,
        blurredBackground: Bitmap? = null,
        tileLeft: Int = 0,
        tileTop: Int = 0
    ) {
        val clean = params.sanitized()
        if (!layout.isActive) {
            if (photoBitmap != null && !photoBitmap.isRecycled) {
                targetCanvas.drawBitmap(
                    photoBitmap,
                    -tileLeft.toFloat(),
                    -tileTop.toFloat(),
                    null
                )
            }
            return
        }

        val saveCount = targetCanvas.save()
        targetCanvas.translate(-tileLeft.toFloat(), -tileTop.toFloat())

        val canvasW = layout.canvasWidth.toFloat()
        val canvasH = layout.canvasHeight.toFloat()
        val canvasRect = RectF(0f, 0f, canvasW, canvasH)
        val photoRect = RectF(
            layout.photoLeft.toFloat(),
            layout.photoTop.toFloat(),
            layout.photoRight.toFloat(),
            layout.photoBottom.toFloat()
        )
        val shortEdge = max(1f, min(canvasW, canvasH))
        val primaryColor = clean.primaryColorArgb.toInt()
        val secondaryColor = clean.secondaryColorArgb.toInt()

        // 1. Background fill (solid, gradient, or blurred photo backdrop)
        drawFrameBackground(
            canvas = targetCanvas,
            canvasRect = canvasRect,
            clean = clean,
            primaryColor = primaryColor,
            secondaryColor = secondaryColor,
            blurredBackground = blurredBackground
        )

        // 2. Vintage deckle outer edge accent
        if (clean.style.hasDeckleEdge) {
            drawDeckleEdge(targetCanvas, photoRect, secondaryColor, shortEdge)
        }

        // 3. Soft drop shadow beneath the photo frame
        if (clean.style.hasShadow && !clean.style.isLetterbox) {
            drawPhotoShadow(targetCanvas, photoRect, layout.cornerRadiusPx, shortEdge)
        }

        // 4. Photo clipped to rounded/deckled rect
        if (photoBitmap != null && !photoBitmap.isRecycled) {
            val clipSave = targetCanvas.save()
            val clipPath = Path().apply {
                addRoundRect(
                    photoRect,
                    layout.cornerRadiusPx,
                    layout.cornerRadiusPx,
                    Path.Direction.CW
                )
            }
            targetCanvas.clipPath(clipPath)
            val srcRect = Rect(0, 0, photoBitmap.width, photoBitmap.height)
            val photoPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
            targetCanvas.drawBitmap(photoBitmap, srcRect, photoRect, photoPaint)
            targetCanvas.restoreToCount(clipSave)
        }

        // 5. Cinema letterbox bars (overlay top & bottom)
        if (clean.style.isLetterbox) {
            val barH = max(1f, (shortEdge * clean.borderSizePct))
            val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.FILL
                color = primaryColor
            }
            targetCanvas.drawRect(0f, 0f, canvasW, barH, barPaint)
            targetCanvas.drawRect(0f, canvasH - barH, canvasW, canvasH, barPaint)
        }

        // 6. Inner hairline / double keyline accents
        drawInnerKeylines(
            canvas = targetCanvas,
            photoRect = photoRect,
            cornerRadius = layout.cornerRadiusPx,
            style = clean.style,
            secondaryColor = secondaryColor,
            shortEdge = shortEdge
        )

        // 7. Film-strip sprocket holes (left & right rails)
        if (clean.style.hasSprocketHoles) {
            drawSprocketHoles(targetCanvas, layout, secondaryColor, shortEdge)
        }

        // 8. Postage stamp edge perforations
        if (clean.style.hasStampPerforation) {
            drawStampPerforations(targetCanvas, canvasRect, shortEdge)
        }

        targetCanvas.restoreToCount(saveCount)
    }

    /**
     * Renders non-destructive [TextOverlayItem]s on top of the post-frame canvas using
     * Android [StaticLayout] / [TextPaint] for accurate complex-script & Devanagari Hindi shaping.
     * Supports arbitrary tile offsets `(tileLeft, tileTop)` with zero full-res intermediate allocation.
     */
    fun drawTextOverlaysOnCanvas(
        targetCanvas: Canvas,
        context: Context?,
        items: List<TextOverlayItem>,
        fullCanvasWidth: Int,
        fullCanvasHeight: Int,
        tileLeft: Int = 0,
        tileTop: Int = 0
    ) {
        if (items.isEmpty()) return
        val cw = fullCanvasWidth.coerceAtLeast(1).toFloat()
        val ch = fullCanvasHeight.coerceAtLeast(1).toFloat()
        val shortEdge = max(1f, min(cw, ch))
        val maxLayoutWidth = (cw * 0.90f).roundToInt().coerceAtLeast(32)

        val saveOuter = targetCanvas.save()
        targetCanvas.translate(-tileLeft.toFloat(), -tileTop.toFloat())

        for (raw in items) {
            val item = raw.sanitized()
            if (item.text.isEmpty() || item.opacity <= 0.005f) continue

            val textSizePx = (shortEdge * item.sizePct).coerceAtLeast(8f)
            val typeface = item.font.resolveTypeface(context)
            val layoutAlign = when (item.align) {
                TextHorizontalAlign.LEFT -> Layout.Alignment.ALIGN_NORMAL
                TextHorizontalAlign.CENTER -> Layout.Alignment.ALIGN_CENTER
                TextHorizontalAlign.RIGHT -> Layout.Alignment.ALIGN_OPPOSITE
            }
            val textColorInt = applyOpacity(item.colorArgb.toInt(), item.opacity)

            val fillPaint = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
                this.typeface = typeface
                this.textSize = textSizePx
                this.color = textColorInt
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                    this.letterSpacing = item.letterSpacing
                }
                if (item.shadowEnabled && item.shadowBlurPct > 0f) {
                    val blurPx = max(1f, shortEdge * item.shadowBlurPct)
                    val shadowColor = applyOpacity(item.shadowColorArgb.toInt(), item.opacity)
                    setShadowLayer(blurPx, 0f, blurPx * 0.28f, shadowColor)
                }
            }

            // Compute tight width for single/multi-line wrapping
            val measuredW = item.text.split('\n').maxOfOrNull { line ->
                fillPaint.measureText(line.ifEmpty { " " })
            }?.roundToInt()?.plus(12) ?: maxLayoutWidth
            val layoutW = measuredW.coerceIn(16, maxLayoutWidth)

            val fillLayout = buildStaticLayout(item.text, fillPaint, layoutW, layoutAlign, item.lineHeightMult)
            val totalH = fillLayout.height.toFloat().coerceAtLeast(textSizePx)
            val cx = cw * item.posX
            val cy = ch * item.posY

            val itemSave = targetCanvas.save()
            targetCanvas.translate(cx, cy)
            if (item.rotationDeg != 0f) {
                targetCanvas.rotate(item.rotationDeg)
            }
            val left = -layoutW * 0.5f
            val top = -totalH * 0.5f

            // Optional rounded background box
            if (item.bgEnabled) {
                val pad = shortEdge * item.bgPadPct
                val radius = shortEdge * item.bgCornerPct
                val bgRect = RectF(left - pad, top - pad * 0.7f, left + layoutW + pad, top + totalH + pad * 0.7f)
                val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    style = Paint.Style.FILL
                    color = applyOpacity(item.bgColorArgb.toInt(), item.opacity)
                }
                targetCanvas.drawRoundRect(bgRect, radius, radius, bgPaint)
            }

            targetCanvas.translate(left, top)

            // Optional stroke outline rendered underneath fill
            if (item.outlineWidthPct > 0.0004f) {
                val strokePaint = TextPaint(fillPaint).apply {
                    clearShadowLayer()
                    style = Paint.Style.STROKE
                    strokeJoin = Paint.Join.ROUND
                    strokeCap = Paint.Cap.ROUND
                    strokeWidth = max(1f, shortEdge * item.outlineWidthPct * 2f)
                    color = applyOpacity(item.outlineColorArgb.toInt(), item.opacity)
                }
                val strokeLayout = buildStaticLayout(item.text, strokePaint, layoutW, layoutAlign, item.lineHeightMult)
                strokeLayout.draw(targetCanvas)
            }

            fillLayout.draw(targetCanvas)
            targetCanvas.restoreToCount(itemSave)
        }

        targetCanvas.restoreToCount(saveOuter)
    }

    private fun buildStaticLayout(
        text: CharSequence,
        paint: TextPaint,
        width: Int,
        alignment: Layout.Alignment,
        lineHeightMult: Float
    ): StaticLayout {
        val safeW = width.coerceAtLeast(1)
        return StaticLayout.Builder.obtain(text, 0, text.length, paint, safeW)
            .setAlignment(alignment)
            .setLineSpacing(0f, lineHeightMult.coerceIn(0.8f, 2.2f))
            .setIncludePad(false)
            .build()
    }

    private fun applyOpacity(argb: Int, opacity: Float): Int {
        val baseA = (argb ushr 24) and 0xFF
        val outA = (baseA * opacity.coerceIn(0f, 1f)).roundToInt().coerceIn(0, 255)
        return (outA shl 24) or (argb and 0x00FFFFFF)
    }

    /**
     * Pure-Kotlin pixel blender for frame background + rounded photo window, used for
     * streaming 16-bit TIFF strips and deterministic JVM tile-boundary unit tests.
     */
    fun sampleFrameBackgroundArgb(
        globalX: Int,
        globalY: Int,
        layout: FrameLayout,
        params: FrameBorderParams
    ): Int {
        val clean = params.sanitized()
        val cw = layout.canvasWidth.coerceAtLeast(1)
        val ch = layout.canvasHeight.coerceAtLeast(1)
        val primary = clean.primaryColorArgb.toInt()
        val secondary = clean.secondaryColorArgb.toInt()

        if (clean.style.isGradient) {
            val t = ((globalX.toFloat() / cw + globalY.toFloat() / ch) * 0.5f).coerceIn(0f, 1f)
            return lerpArgb(primary, secondary, t)
        }
        if (clean.style.hasSprocketHoles) {
            val railW = max(12f, min(cw, ch) * 0.045f)
            val holeW = railW * 0.52f
            val holeH = holeW * 1.35f
            val pitch = holeH * 1.9f
            val inLeftRail = globalX >= (railW - holeW) * 0.5f && globalX <= (railW + holeW) * 0.5f
            val inRightRail = globalX >= cw - (railW + holeW) * 0.5f && globalX <= cw - (railW - holeW) * 0.5f
            if (inLeftRail || inRightRail) {
                val modY = ((globalY % pitch) + pitch) % pitch
                if (modY in (pitch * 0.2f)..(pitch * 0.2f + holeH)) {
                    return secondary
                }
            }
        }
        if (clean.style.hasStampPerforation) {
            val r = max(4f, min(cw, ch) * 0.018f)
            val step = r * 2.8f
            val nearEdge = globalX < r || globalX > cw - r || globalY < r || globalY > ch - r
            if (nearEdge) {
                val ex = ((globalX % step) - step * 0.5f)
                val ey = ((globalY % step) - step * 0.5f)
                if ((globalY < r || globalY > ch - r) && (ex * ex + (min(globalY.toFloat(), ch - globalY.toFloat())).let { it * it }) < r * r) {
                    return 0xFF141416.toInt()
                }
                if ((globalX < r || globalX > cw - r) && (ey * ey + (min(globalX.toFloat(), cw - globalX.toFloat())).let { it * it }) < r * r) {
                    return 0xFF141416.toInt()
                }
            }
        }
        return primary
    }

    /**
     * Generates a lightweight downscaled blurred copy of [source] for the `BLURRED_BG` style
     * without allocating large GPU/CPU memory.
     */
    fun buildBlurredBackdrop(source: Bitmap?, maxEdgePx: Int = 96): Bitmap? {
        if (source == null || source.isRecycled || source.width <= 0 || source.height <= 0) return null
        val scale = (maxEdgePx.toFloat() / max(source.width, source.height).toFloat()).coerceAtMost(1f)
        val tw = (source.width * scale).roundToInt().coerceAtLeast(12)
        val th = (source.height * scale).roundToInt().coerceAtLeast(12)
        return runCatching {
            val small = Bitmap.createScaledBitmap(source, tw, th, true)
            val pixels = IntArray(tw * th)
            small.getPixels(pixels, 0, tw, 0, 0, tw, th)
            val blurred = boxBlurPixels(pixels, tw, th, radius = 3)
            val out = Bitmap.createBitmap(blurred, tw, th, Bitmap.Config.ARGB_8888)
            if (small !== source) small.recycle()
            out
        }.getOrNull()
    }

    private fun drawFrameBackground(
        canvas: Canvas,
        canvasRect: RectF,
        clean: FrameBorderParams,
        primaryColor: Int,
        secondaryColor: Int,
        blurredBackground: Bitmap?
    ) {
        if (clean.style.isBlurredBackground && blurredBackground != null && !blurredBackground.isRecycled) {
            val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
            canvas.drawBitmap(blurredBackground, null, canvasRect, bgPaint)
            val dimPaint = Paint().apply {
                color = Color.argb(68, 0, 0, 0)
            }
            canvas.drawRect(canvasRect, dimPaint)
            return
        }
        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        if (clean.style.isGradient) {
            bgPaint.shader = LinearGradient(
                0f, 0f, canvasRect.width(), canvasRect.height(),
                primaryColor, secondaryColor,
                Shader.TileMode.CLAMP
            )
        } else {
            bgPaint.color = primaryColor
        }
        canvas.drawRect(canvasRect, bgPaint)
    }

    private fun drawPhotoShadow(
        canvas: Canvas,
        photoRect: RectF,
        cornerRadius: Float,
        shortEdge: Float
    ) {
        val layers = 4
        val baseOffset = shortEdge * 0.008f
        val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        for (i in layers downTo 1) {
            val expand = (i / layers.toFloat()) * shortEdge * 0.018f
            val alpha = (24 - i * 4).coerceAtLeast(6)
            shadowPaint.color = Color.argb(alpha, 0, 0, 0)
            val r = RectF(
                photoRect.left - expand,
                photoRect.top - expand + baseOffset * (i * 0.5f),
                photoRect.right + expand,
                photoRect.bottom + expand + baseOffset * i
            )
            canvas.drawRoundRect(r, cornerRadius + expand * 0.6f, cornerRadius + expand * 0.6f, shadowPaint)
        }
    }

    private fun drawInnerKeylines(
        canvas: Canvas,
        photoRect: RectF,
        cornerRadius: Float,
        style: FrameStyle,
        secondaryColor: Int,
        shortEdge: Float
    ) {
        if (style.innerLineMode == InnerLineMode.NONE) return
        val strokeW = max(1f, shortEdge * 0.003f)
        val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.style = Paint.Style.STROKE
            this.color = secondaryColor
            strokeWidth = strokeW
        }
        val gap = max(2f, shortEdge * 0.012f)
        val r1 = RectF(photoRect.left - gap, photoRect.top - gap, photoRect.right + gap, photoRect.bottom + gap)
        canvas.drawRoundRect(r1, cornerRadius + gap * 0.4f, cornerRadius + gap * 0.4f, linePaint)

        if (style.innerLineMode == InnerLineMode.DOUBLE) {
            val gap2 = gap + max(3f, shortEdge * 0.011f)
            val r2 = RectF(photoRect.left - gap2, photoRect.top - gap2, photoRect.right + gap2, photoRect.bottom + gap2)
            linePaint.strokeWidth = max(1f, strokeW * 0.7f)
            canvas.drawRoundRect(r2, cornerRadius + gap2 * 0.4f, cornerRadius + gap2 * 0.4f, linePaint)
        }
    }

    private fun drawSprocketHoles(
        canvas: Canvas,
        layout: FrameLayout,
        holeColor: Int,
        shortEdge: Float
    ) {
        val cw = layout.canvasWidth.toFloat()
        val ch = layout.canvasHeight.toFloat()
        val railW = max(10f, layout.photoLeft.toFloat().coerceAtLeast(shortEdge * 0.05f))
        val holeW = railW * 0.46f
        val holeH = holeW * 1.38f
        val holeR = holeW * 0.22f
        val pitch = holeH * 1.95f
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = holeColor
        }
        val leftX = (railW - holeW) * 0.5f
        val rightX = cw - leftX - holeW
        var y = pitch * 0.3f
        while (y + holeH < ch) {
            canvas.drawRoundRect(RectF(leftX, y, leftX + holeW, y + holeH), holeR, holeR, paint)
            canvas.drawRoundRect(RectF(rightX, y, rightX + holeW, y + holeH), holeR, holeR, paint)
            y += pitch
        }
    }

    private fun drawStampPerforations(
        canvas: Canvas,
        canvasRect: RectF,
        shortEdge: Float
    ) {
        val radius = max(3f, shortEdge * 0.018f)
        val step = radius * 2.8f
        val notchPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.argb(255, 22, 22, 25)
            xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC_OVER)
        }
        var x = step * 0.5f
        while (x < canvasRect.width()) {
            canvas.drawCircle(x, 0f, radius, notchPaint)
            canvas.drawCircle(x, canvasRect.height(), radius, notchPaint)
            x += step
        }
        var y = step * 0.5f
        while (y < canvasRect.height()) {
            canvas.drawCircle(0f, y, radius, notchPaint)
            canvas.drawCircle(canvasRect.width(), y, radius, notchPaint)
            y += step
        }
    }

    private fun drawDeckleEdge(
        canvas: Canvas,
        photoRect: RectF,
        edgeColor: Int,
        shortEdge: Float
    ) {
        val pad = max(2f, shortEdge * 0.012f)
        val amp = max(1.2f, shortEdge * 0.0055f)
        val path = Path()
        val steps = 40
        for (i in 0..steps) {
            val t = i / steps.toFloat()
            val x = (photoRect.left - pad) + t * (photoRect.width() + pad * 2)
            val y = (photoRect.top - pad) + (sin(t * PI * 11.0) * amp).toFloat()
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        for (i in 0..steps) {
            val t = i / steps.toFloat()
            val x = (photoRect.right + pad) + (cos(t * PI * 9.0) * amp).toFloat()
            val y = (photoRect.top - pad) + t * (photoRect.height() + pad * 2)
            path.lineTo(x, y)
        }
        for (i in steps downTo 0) {
            val t = i / steps.toFloat()
            val x = (photoRect.left - pad) + t * (photoRect.width() + pad * 2)
            val y = (photoRect.bottom + pad) + (sin(t * PI * 13.0) * amp).toFloat()
            path.lineTo(x, y)
        }
        for (i in steps downTo 0) {
            val t = i / steps.toFloat()
            val x = (photoRect.left - pad) + (cos(t * PI * 10.0) * amp).toFloat()
            val y = (photoRect.top - pad) + t * (photoRect.height() + pad * 2)
            path.lineTo(x, y)
        }
        path.close()
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = max(1.5f, shortEdge * 0.004f)
            color = edgeColor
        }
        canvas.drawPath(path, paint)
    }

    private fun lerpArgb(a: Int, b: Int, t: Float): Int {
        val inv = 1f - t
        val aa = ((a ushr 24) and 0xFF) * inv + ((b ushr 24) and 0xFF) * t
        val ar = ((a ushr 16) and 0xFF) * inv + ((b ushr 16) and 0xFF) * t
        val ag = ((a ushr 8) and 0xFF) * inv + ((b ushr 8) and 0xFF) * t
        val ab = (a and 0xFF) * inv + (b and 0xFF) * t
        return ((aa.roundToInt() and 0xFF) shl 24) or
            ((ar.roundToInt() and 0xFF) shl 16) or
            ((ag.roundToInt() and 0xFF) shl 8) or
            (ab.roundToInt() and 0xFF)
    }

    private fun boxBlurPixels(src: IntArray, w: Int, h: Int, radius: Int): IntArray {
        val tmp = IntArray(src.size)
        val out = IntArray(src.size)
        val win = radius * 2 + 1
        // Horizontal pass
        for (y in 0 until h) {
            var sr = 0; var sg = 0; var sb = 0
            for (k in -radius..radius) {
                val px = src[y * w + k.coerceIn(0, w - 1)]
                sr += (px ushr 16) and 0xFF
                sg += (px ushr 8) and 0xFF
                sb += px and 0xFF
            }
            for (x in 0 until w) {
                tmp[y * w + x] = (0xFF shl 24) or ((sr / win) shl 16) or ((sg / win) shl 8) or (sb / win)
                val addPx = src[y * w + (x + radius + 1).coerceIn(0, w - 1)]
                val remPx = src[y * w + (x - radius).coerceIn(0, w - 1)]
                sr += ((addPx ushr 16) and 0xFF) - ((remPx ushr 16) and 0xFF)
                sg += ((addPx ushr 8) and 0xFF) - ((remPx ushr 8) and 0xFF)
                sb += (addPx and 0xFF) - (remPx and 0xFF)
            }
        }
        // Vertical pass
        for (x in 0 until w) {
            var sr = 0; var sg = 0; var sb = 0
            for (k in -radius..radius) {
                val px = tmp[k.coerceIn(0, h - 1) * w + x]
                sr += (px ushr 16) and 0xFF
                sg += (px ushr 8) and 0xFF
                sb += px and 0xFF
            }
            for (y in 0 until h) {
                out[y * w + x] = (0xFF shl 24) or ((sr / win) shl 16) or ((sg / win) shl 8) or (sb / win)
                val addPx = tmp[(y + radius + 1).coerceIn(0, h - 1) * w + x]
                val remPx = tmp[(y - radius).coerceIn(0, h - 1) * w + x]
                sr += ((addPx ushr 16) and 0xFF) - ((remPx ushr 16) and 0xFF)
                sg += ((addPx ushr 8) and 0xFF) - ((remPx ushr 8) and 0xFF)
                sb += (addPx and 0xFF) - (remPx and 0xFF)
            }
        }
        return out
    }
}
