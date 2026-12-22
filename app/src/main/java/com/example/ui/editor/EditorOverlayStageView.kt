package com.example.ui.editor

import android.graphics.Bitmap
import android.graphics.Canvas as AndroidCanvas
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.nativeCanvas
import com.example.core.imaging.FrameBorderLayoutEngine
import com.example.core.imaging.FrameBorderParams
import com.example.core.imaging.OverlayStageRenderer
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Live preview overlay for global post-crop / post-layer overlay stage nodes
 * (`FRAME_BORDER` in Phase 2, and `TEXT_OVERLAY` in Phase 3).
 *
 * Uses the exact same [FrameBorderLayoutEngine] and [OverlayStageRenderer] as full-res
 * export so preview and export match pixel-for-pixel. Hidden automatically during
 * Before/After original comparison.
 */
@Composable
fun EditorFramePreviewOverlay(
    frameParams: FrameBorderParams,
    displayedPhotoAspect: Float,
    sourceBitmap: Bitmap?,
    modifier: Modifier = Modifier
) {
    if (frameParams.isNeutral()) return
    val blurredBackdrop = remember(sourceBitmap, frameParams.style.isBlurredBackground) {
        if (frameParams.style.isBlurredBackground) {
            OverlayStageRenderer.buildBlurredBackdrop(sourceBitmap, maxEdgePx = 96)
        } else {
            null
        }
    }

    BoxWithConstraints(modifier = modifier) {
        val availW = constraints.maxWidth.coerceAtLeast(1)
        val availH = constraints.maxHeight.coerceAtLeast(1)
        val safeAspect = if (displayedPhotoAspect.isFinite() && displayedPhotoAspect > 0.05f) {
            displayedPhotoAspect
        } else {
            1f
        }

        // Compute virtual photo dimensions preserving aspect ratio
        val virtualW = 1000
        val virtualH = (1000f / safeAspect).roundToInt().coerceAtLeast(100)
        val virtualLayout = FrameBorderLayoutEngine.computeLayout(virtualW, virtualH, frameParams)

        // Fit the framed canvas cleanly inside the viewport
        val fitScale = min(
            availW.toFloat() / virtualLayout.canvasWidth.toFloat(),
            availH.toFloat() / virtualLayout.canvasHeight.toFloat()
        )
        val drawCanvasW = (virtualLayout.canvasWidth * fitScale).roundToInt().coerceAtLeast(1)
        val drawCanvasH = (virtualLayout.canvasHeight * fitScale).roundToInt().coerceAtLeast(1)
        val offsetX = (availW - drawCanvasW) * 0.5f
        val offsetY = (availH - drawCanvasH) * 0.5f

        val scaledPhotoW = (virtualLayout.photoWidth * fitScale).roundToInt().coerceAtLeast(1)
        val scaledPhotoH = (virtualLayout.photoHeight * fitScale).roundToInt().coerceAtLeast(1)
        val drawLayout = virtualLayout.copy(
            canvasWidth = drawCanvasW,
            canvasHeight = drawCanvasH,
            photoLeft = (virtualLayout.photoLeft * fitScale).roundToInt(),
            photoTop = (virtualLayout.photoTop * fitScale).roundToInt(),
            photoWidth = scaledPhotoW,
            photoHeight = scaledPhotoH,
            cornerRadiusPx = virtualLayout.cornerRadiusPx * fitScale,
            borderPx = virtualLayout.borderPx * fitScale,
            bottomExtraPx = virtualLayout.bottomExtraPx * fitScale
        )

        Canvas(modifier = Modifier.fillMaxSize()) {
            val nc: AndroidCanvas = drawContext.canvas.nativeCanvas
            val saveOuter = nc.save()
            nc.translate(offsetX, offsetY)

            // Draw only the frame chrome around the transparent photo window so the live GL
            // edited photo shines through accurately underneath!
            val photoRect = android.graphics.RectF(
                drawLayout.photoLeft.toFloat(),
                drawLayout.photoTop.toFloat(),
                drawLayout.photoRight.toFloat(),
                drawLayout.photoBottom.toFloat()
            )
            val canvasRect = android.graphics.RectF(0f, 0f, drawCanvasW.toFloat(), drawCanvasH.toFloat())
            val layerSave = nc.saveLayer(canvasRect, null)

            OverlayStageRenderer.drawFrameCanvas(
                targetCanvas = nc,
                photoBitmap = null,
                layout = drawLayout,
                params = frameParams,
                blurredBackground = blurredBackdrop,
                tileLeft = 0,
                tileTop = 0
            )

            // Punch out the rounded photo window cleanly when not letterbox so the live GL photo shows through
            if (!frameParams.style.isLetterbox) {
                val clearPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                    xfermode = android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.DST_OUT)
                    color = android.graphics.Color.BLACK
                }
                nc.drawRoundRect(
                    photoRect,
                    drawLayout.cornerRadiusPx,
                    drawLayout.cornerRadiusPx,
                    clearPaint
                )
            }
            nc.restoreToCount(layerSave)
            nc.restoreToCount(saveOuter)
        }
    }
}
