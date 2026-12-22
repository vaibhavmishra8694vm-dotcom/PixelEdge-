package com.example.ui.editor

import android.graphics.Canvas as AndroidCanvas
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import com.example.core.imaging.FrameBorderLayoutEngine
import com.example.core.imaging.FrameBorderParams
import com.example.core.imaging.OverlayStageRenderer
import com.example.core.imaging.TextOverlayItem
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Interactive live Text Overlay preview rendered directly over the post-frame canvas.
 * Supports tap-to-select, drag-to-move, 2-finger pinch scale & rotate, double-tap to edit,
 * and shows a subtle selection bounding box when the Text tool is active.
 */
@Composable
fun EditorTextPreviewOverlay(
    items: List<TextOverlayItem>,
    selectedItemId: String?,
    isTextToolActive: Boolean,
    frameParams: FrameBorderParams,
    displayedPhotoAspect: Float,
    onSelectItem: (String?) -> Unit,
    onUpdateItem: (TextOverlayItem) -> Unit,
    onDoubleTapEdit: (TextOverlayItem) -> Unit,
    modifier: Modifier = Modifier
) {
    if (items.isEmpty()) return
    val context = LocalContext.current
    val latestItems by rememberUpdatedState(items)
    val latestSelectedId by rememberUpdatedState(selectedItemId)
    val latestOnUpdate by rememberUpdatedState(onUpdateItem)
    val latestOnSelect by rememberUpdatedState(onSelectItem)
    val latestOnEdit by rememberUpdatedState(onDoubleTapEdit)

    BoxWithConstraints(modifier = modifier) {
        val availW = constraints.maxWidth.coerceAtLeast(1)
        val availH = constraints.maxHeight.coerceAtLeast(1)
        val safeAspect = if (displayedPhotoAspect.isFinite() && displayedPhotoAspect > 0.05f) {
            displayedPhotoAspect
        } else {
            1f
        }
        val virtualW = 1000
        val virtualH = (1000f / safeAspect).roundToInt().coerceAtLeast(100)
        val layout = FrameBorderLayoutEngine.computeLayout(virtualW, virtualH, frameParams)
        val fitScale = min(
            availW.toFloat() / layout.canvasWidth.toFloat(),
            availH.toFloat() / layout.canvasHeight.toFloat()
        )
        val drawW = (layout.canvasWidth * fitScale).roundToInt().coerceAtLeast(1)
        val drawH = (layout.canvasHeight * fitScale).roundToInt().coerceAtLeast(1)
        val offsetX = (availW - drawW) * 0.5f
        val offsetY = (availH - drawH) * 0.5f

        val gestureModifier = if (isTextToolActive) {
            Modifier
                .pointerInput(Unit) {
                    detectTapGestures(
                        onTap = { tap ->
                            val lx = tap.x - offsetX
                            val ly = tap.y - offsetY
                            val hit = latestItems.asReversed().firstOrNull { item ->
                                val ix = item.posX * drawW
                                val iy = item.posY * drawH
                                hypot(lx - ix, ly - iy) < min(drawW, drawH) * 0.16f
                            }
                            latestOnSelect(hit?.id)
                        },
                        onDoubleTap = { tap ->
                            val lx = tap.x - offsetX
                            val ly = tap.y - offsetY
                            val hit = latestItems.asReversed().firstOrNull { item ->
                                val ix = item.posX * drawW
                                val iy = item.posY * drawH
                                hypot(lx - ix, ly - iy) < min(drawW, drawH) * 0.16f
                            } ?: latestItems.firstOrNull { it.id == latestSelectedId }
                            if (hit != null) {
                                latestOnSelect(hit.id)
                                latestOnEdit(hit)
                            }
                        }
                    )
                }
                .pointerInput(drawW, drawH) {
                    detectTransformGestures { _, pan, zoom, rotation ->
                        val active = latestItems.firstOrNull { it.id == latestSelectedId }
                            ?: return@detectTransformGestures
                        val next = active.copy(
                            posX = (active.posX + pan.x / drawW).coerceIn(0.02f, 0.98f),
                            posY = (active.posY + pan.y / drawH).coerceIn(0.02f, 0.98f),
                            sizePct = (active.sizePct * zoom).coerceIn(0.015f, 0.35f),
                            rotationDeg = ((active.rotationDeg + rotation) % 360f + 360f) % 360f
                        ).sanitized()
                        latestOnUpdate(next)
                    }
                }
        } else {
            Modifier
        }

        Canvas(
            modifier = Modifier
                .fillMaxSize()
                .then(gestureModifier)
        ) {
            val nc: AndroidCanvas = drawContext.canvas.nativeCanvas
            val saveOuter = nc.save()
            nc.translate(offsetX, offsetY)
            OverlayStageRenderer.drawTextOverlaysOnCanvas(
                targetCanvas = nc,
                context = context,
                items = items,
                fullCanvasWidth = drawW,
                fullCanvasHeight = drawH,
                tileLeft = 0,
                tileTop = 0
            )
            nc.restoreToCount(saveOuter)

            if (isTextToolActive && selectedItemId != null) {
                val active = items.firstOrNull { it.id == selectedItemId }
                if (active != null) {
                    val shortEdge = min(drawW, drawH).toFloat()
                    val cx = offsetX + active.posX * drawW
                    val cy = offsetY + active.posY * drawH
                    val boxW = (shortEdge * active.sizePct * active.text.length.coerceIn(3, 18) * 0.56f)
                        .coerceIn(64f, drawW * 0.92f)
                    val boxH = (shortEdge * active.sizePct * 1.45f).coerceAtLeast(36f)
                    rotate(degrees = active.rotationDeg, pivot = Offset(cx, cy)) {
                        drawRect(
                            color = Color.White.copy(alpha = 0.9f),
                            topLeft = Offset(cx - boxW * 0.5f, cy - boxH * 0.5f),
                            size = androidx.compose.ui.geometry.Size(boxW, boxH),
                            style = Stroke(
                                width = 2f,
                                pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 8f))
                            )
                        )
                        // Corner handles
                        val corners = listOf(
                            Offset(cx - boxW * 0.5f, cy - boxH * 0.5f),
                            Offset(cx + boxW * 0.5f, cy - boxH * 0.5f),
                            Offset(cx - boxW * 0.5f, cy + boxH * 0.5f),
                            Offset(cx + boxW * 0.5f, cy + boxH * 0.5f)
                        )
                        corners.forEach { corner ->
                            drawCircle(color = Color.White, radius = 7f, center = corner)
                            drawCircle(color = Color(0xFF0A0A0C), radius = 4f, center = corner)
                        }
                    }
                }
            }
        }
    }
}
