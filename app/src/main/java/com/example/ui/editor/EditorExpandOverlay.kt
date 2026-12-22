package com.example.ui.editor

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.example.core.imaging.ExpandParams
import kotlin.math.abs

private enum class ExpandHandleEdge { LEFT, TOP, RIGHT, BOTTOM }

/**
 * Interactive 4-edge drag handle overlay for Canvas Expand.
 * Dragging any edge outward grows the canvas border preview up to +50% per side.
 */
@Composable
internal fun EditorExpandOverlay(
    params: ExpandParams,
    displayedImageAspect: Float,
    onUpdateParams: (ExpandParams) -> Unit,
    modifier: Modifier = Modifier
) {
    val latestParams by rememberUpdatedState(params)
    val latestUpdate by rememberUpdatedState(onUpdateParams)
    var boxSize by remember { mutableStateOf(IntSize.Zero) }
    var activeEdge by remember { mutableStateOf<ExpandHandleEdge?>(null) }
    val primary = MaterialTheme.colorScheme.primary
    val onPrimary = MaterialTheme.colorScheme.onPrimary

    fun computeRects(w: Float, h: Float, p: ExpandParams): Pair<Pair<Offset, Size>, Pair<Offset, Size>> {
        val pad = 28f
        val availW = (w - pad * 2f).coerceAtLeast(1f)
        val availH = (h - pad * 2f).coerceAtLeast(1f)
        val totalWFrac = 1f + p.leftPct + p.rightPct
        val totalHFrac = 1f + p.topPct + p.bottomPct
        val fullAspect = displayedImageAspect.coerceIn(0.05f, 20f) * (totalWFrac / totalHFrac)
        val availAspect = availW / availH
        val (outerW, outerH) = if (fullAspect >= availAspect) {
            availW to (availW / fullAspect)
        } else {
            (availH * fullAspect) to availH
        }
        val outerLeft = (w - outerW) * 0.5f
        val outerTop = (h - outerH) * 0.5f
        val innerW = outerW / totalWFrac
        val innerH = outerH / totalHFrac
        val innerLeft = outerLeft + innerW * p.leftPct
        val innerTop = outerTop + innerH * p.topPct
        return (Offset(innerLeft, innerTop) to Size(innerW, innerH)) to
            (Offset(outerLeft, outerTop) to Size(outerW, outerH))
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .onSizeChanged { boxSize = it }
            .testTag("expand_handle_overlay")
            .pointerInput(displayedImageAspect) {
                detectDragGestures(
                    onDragStart = { start ->
                        val w = boxSize.width.toFloat().coerceAtLeast(1f)
                        val h = boxSize.height.toFloat().coerceAtLeast(1f)
                        val (_, outer) = computeRects(w, h, latestParams)
                        val (ol, ot) = outer.first
                        val (ow, oh) = outer.second
                        val dL = abs(start.x - ol)
                        val dR = abs(start.x - (ol + ow))
                        val dT = abs(start.y - ot)
                        val dB = abs(start.y - (ot + oh))
                        val minD = minOf(dL, dR, dT, dB)
                        activeEdge = when (minD) {
                            dL -> ExpandHandleEdge.LEFT
                            dR -> ExpandHandleEdge.RIGHT
                            dT -> ExpandHandleEdge.TOP
                            else -> ExpandHandleEdge.BOTTOM
                        }
                    },
                    onDragEnd = { activeEdge = null },
                    onDragCancel = { activeEdge = null },
                    onDrag = { change, drag ->
                        val edge = activeEdge ?: return@detectDragGestures
                        change.consume()
                        val w = boxSize.width.toFloat().coerceAtLeast(1f)
                        val h = boxSize.height.toFloat().coerceAtLeast(1f)
                        val p = latestParams
                        val (inner, _) = computeRects(w, h, p)
                        val iw = inner.second.width.coerceAtLeast(1f)
                        val ih = inner.second.height.coerceAtLeast(1f)
                        val next = when (edge) {
                            ExpandHandleEdge.LEFT -> p.copy(leftPct = (p.leftPct - drag.x / iw).coerceIn(0f, ExpandParams.MAX_EDGE_PCT))
                            ExpandHandleEdge.RIGHT -> p.copy(rightPct = (p.rightPct + drag.x / iw).coerceIn(0f, ExpandParams.MAX_EDGE_PCT))
                            ExpandHandleEdge.TOP -> p.copy(topPct = (p.topPct - drag.y / ih).coerceIn(0f, ExpandParams.MAX_EDGE_PCT))
                            ExpandHandleEdge.BOTTOM -> p.copy(bottomPct = (p.bottomPct + drag.y / ih).coerceIn(0f, ExpandParams.MAX_EDGE_PCT))
                        }.sanitized()
                        latestUpdate(next)
                    }
                )
            }
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val (inner, outer) = computeRects(size.width, size.height, params)
            val outerStroke = Stroke(
                width = 2.dp.toPx(),
                pathEffect = PathEffect.dashPathEffect(floatArrayOf(12f, 8f), 0f)
            )
            // Expanded target boundary
            drawRect(
                color = primary.copy(alpha = 0.22f),
                topLeft = outer.first,
                size = outer.second
            )
            drawRect(
                color = primary,
                topLeft = outer.first,
                size = outer.second,
                style = outerStroke
            )
            // Original photo boundary
            drawRect(
                color = onPrimary.copy(alpha = 0.7f),
                topLeft = inner.first,
                size = inner.second,
                style = Stroke(width = 1.dp.toPx())
            )
            // Edge pill handles
            val barLong = 36.dp.toPx()
            val barThick = 6.dp.toPx()
            val corner = CornerRadius(barThick * 0.5f)
            val (ol, ot) = outer.first
            val (ow, oh) = outer.second
            // Top & Bottom
            drawRoundRect(
                color = primary,
                topLeft = Offset(ol + (ow - barLong) * 0.5f, ot - barThick * 0.5f),
                size = Size(barLong, barThick),
                cornerRadius = corner
            )
            drawRoundRect(
                color = primary,
                topLeft = Offset(ol + (ow - barLong) * 0.5f, ot + oh - barThick * 0.5f),
                size = Size(barLong, barThick),
                cornerRadius = corner
            )
            // Left & Right
            drawRoundRect(
                color = primary,
                topLeft = Offset(ol - barThick * 0.5f, ot + (oh - barLong) * 0.5f),
                size = Size(barThick, barLong),
                cornerRadius = corner
            )
            drawRoundRect(
                color = primary,
                topLeft = Offset(ol + ow - barThick * 0.5f, ot + (oh - barLong) * 0.5f),
                size = Size(barThick, barLong),
                cornerRadius = corner
            )
        }
    }
}
