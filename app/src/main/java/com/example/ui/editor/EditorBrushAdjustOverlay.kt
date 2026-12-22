package com.example.ui.editor

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import com.example.core.imaging.BrushAdjustMode
import com.example.core.imaging.BrushAdjustParams
import com.example.core.imaging.BrushAdjustPoint
import com.example.core.imaging.BrushAdjustStroke
import java.util.UUID

/**
 * Interactive vector stroke overlay for the Brush adjustment tool.
 * Captures finger drags as normalized `[0..1]` coordinates and commits each stroke atomically
 * so undo removes exactly one stroke at a time.
 */
@Composable
internal fun EditorBrushAdjustOverlay(
    params: BrushAdjustParams,
    displayedImageAspect: Float,
    onAddStroke: (BrushAdjustStroke) -> Unit,
    modifier: Modifier = Modifier
) {
    val latestParams by rememberUpdatedState(params)
    val latestOnAdd by rememberUpdatedState(onAddStroke)
    val draftPoints = remember { mutableStateListOf<BrushAdjustPoint>() }

    Canvas(
        modifier = modifier
            .fillMaxSize()
            .pointerInput(Unit) {
                detectDragGestures(
                    onDragStart = { offset ->
                        val w = size.width.toFloat().coerceAtLeast(1f)
                        val h = size.height.toFloat().coerceAtLeast(1f)
                        draftPoints.clear()
                        draftPoints.add(BrushAdjustPoint((offset.x / w).coerceIn(0f, 1f), (offset.y / h).coerceIn(0f, 1f)))
                    },
                    onDrag = { change, _ ->
                        change.consume()
                        val w = size.width.toFloat().coerceAtLeast(1f)
                        val h = size.height.toFloat().coerceAtLeast(1f)
                        val u = (change.position.x / w).coerceIn(0f, 1f)
                        val v = (change.position.y / h).coerceIn(0f, 1f)
                        val last = draftPoints.lastOrNull()
                        if (last == null || kotlin.math.hypot(u - last.u, v - last.v) > 0.008f) {
                            draftPoints.add(BrushAdjustPoint(u, v))
                        }
                    },
                    onDragEnd = {
                        if (draftPoints.isNotEmpty()) {
                            val p = latestParams
                            val stroke = BrushAdjustStroke(
                                id = UUID.randomUUID().toString(),
                                mode = p.activeMode,
                                strength = p.strengthStep / 10f,
                                radius = p.radius,
                                softness = p.softness,
                                flow = p.flow,
                                points = draftPoints.toList()
                            ).sanitized()
                            draftPoints.clear()
                            latestOnAdd(stroke)
                        }
                    },
                    onDragCancel = { draftPoints.clear() }
                )
            }
    ) {
        val minDim = size.minDimension
        val overlayAlpha = if (params.showOverlay) 0.42f else 0.14f

        fun drawStrokePath(points: List<BrushAdjustPoint>, radius: Float, color: Color, alpha: Float) {
            if (points.isEmpty()) return
            val strokePx = (radius * 2f * minDim).coerceAtLeast(6f)
            if (points.size == 1) {
                val p = points[0]
                drawCircle(
                    color = color.copy(alpha = alpha),
                    radius = strokePx * 0.5f,
                    center = Offset(p.u * size.width, p.v * size.height)
                )
            } else {
                val path = Path().apply {
                    moveTo(points[0].u * size.width, points[0].v * size.height)
                    for (i in 1 until points.size) {
                        lineTo(points[i].u * size.width, points[i].v * size.height)
                    }
                }
                drawPath(
                    path = path,
                    color = color.copy(alpha = alpha),
                    style = Stroke(width = strokePx, cap = StrokeCap.Round, join = StrokeJoin.Round)
                )
            }
        }

        if (params.showOverlay) {
            params.strokes.forEach { s ->
                val col = when (s.mode) {
                    BrushAdjustMode.ERASER -> Color(0xFF42A5F5)
                    else -> if (s.strength >= 0f) Color(0xFFE53935) else Color(0xFF5C6BC0)
                }
                drawStrokePath(s.points, s.radius, col, overlayAlpha)
            }
        }
        if (draftPoints.isNotEmpty()) {
            drawStrokePath(draftPoints, params.radius, Color(0xFFE53935), 0.35f)
        }
        // Suppress unused param warning while keeping signature aligned with other overlays
        @Suppress("UNUSED_EXPRESSION")
        displayedImageAspect
    }
}
