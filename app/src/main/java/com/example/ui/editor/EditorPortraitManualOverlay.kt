package com.example.ui.editor

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import com.example.core.imaging.ManualPortraitRegion

/**
 * Interactive manual face-region ellipse overlay used when ML Kit finds no face
 * and the user opts to place a region manually.
 *
 * Drag to move, pinch to resize, twist to rotate.
 */
@Composable
fun EditorPortraitManualOverlay(
    region: ManualPortraitRegion,
    displayedImageAspect: Float,
    onUpdateRegion: (ManualPortraitRegion) -> Unit,
    modifier: Modifier = Modifier
) {
    val latestRegion by rememberUpdatedState(region)
    val latestAspect by rememberUpdatedState(displayedImageAspect.coerceAtLeast(0.1f))
    val latestOnUpdate by rememberUpdatedState(onUpdateRegion)
    val accent = MaterialTheme.colorScheme.primary
    val handleFill = MaterialTheme.colorScheme.surfaceContainerHigh

    Canvas(
        modifier = modifier
            .fillMaxSize()
            .testTag("portrait_manual_overlay")
            .pointerInput(Unit) {
                detectTransformGestures { _, pan, zoom, rotation ->
                    val cw = size.width.toFloat().coerceAtLeast(1f)
                    val ch = size.height.toFloat().coerceAtLeast(1f)
                    val viewAsp = cw / ch
                    val imgAsp = latestAspect
                    val imgW = if (imgAsp > viewAsp) cw else ch * imgAsp
                    val imgH = if (imgAsp > viewAsp) cw / imgAsp else ch
                    val cur = latestRegion.sanitized()
                    val next = cur.copy(
                        centerX = (cur.centerX + pan.x / imgW).coerceIn(0.05f, 0.95f),
                        centerY = (cur.centerY + pan.y / imgH).coerceIn(0.05f, 0.95f),
                        radiusX = (cur.radiusX * zoom).coerceIn(0.04f, 0.48f),
                        radiusY = (cur.radiusY * zoom).coerceIn(0.04f, 0.48f),
                        rotationDeg = cur.rotationDeg + rotation
                    ).sanitized()
                    latestOnUpdate(next)
                }
            }
    ) {
        val cw = size.width
        val ch = size.height
        if (cw <= 1f || ch <= 1f) return@Canvas
        val viewAsp = cw / ch
        val imgAsp = latestAspect
        val imgW = if (imgAsp > viewAsp) cw else ch * imgAsp
        val imgH = if (imgAsp > viewAsp) cw / imgAsp else ch
        val offsetX = (cw - imgW) * 0.5f
        val offsetY = (ch - imgH) * 0.5f

        val cx = offsetX + region.centerX * imgW
        val cy = offsetY + region.centerY * imgH
        val rx = region.radiusX * imgW
        val ry = region.radiusY * imgH

        rotate(degrees = region.rotationDeg, pivot = Offset(cx, cy)) {
            drawOval(
                color = accent,
                topLeft = Offset(cx - rx, cy - ry),
                size = Size(rx * 2f, ry * 2f),
                style = Stroke(
                    width = 2.5f,
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(12f, 8f), 0f)
                )
            )
            // Center pin
            drawCircle(color = handleFill, radius = 10f, center = Offset(cx, cy))
            drawCircle(color = accent, radius = 10f, center = Offset(cx, cy), style = Stroke(2.5f))
            // Outer rim indicator handles
            val rimPts = listOf(
                Offset(cx - rx, cy),
                Offset(cx + rx, cy),
                Offset(cx, cy - ry),
                Offset(cx, cy + ry)
            )
            rimPts.forEach { pt ->
                drawCircle(color = handleFill, radius = 7f, center = pt)
                drawCircle(color = accent, radius = 7f, center = pt, style = Stroke(2f))
            }
        }
    }
}
