package com.example.ui.editor

import android.os.SystemClock
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.RestartAlt
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.core.graph.EditNode
import com.example.core.imaging.CurveChannel
import com.example.core.imaging.ToneCurveEngine
import com.example.ui.theme.LocalStudioColors
import com.example.ui.theme.MonoBadgeStyle
import com.example.ui.theme.StudioSemanticColors
import kotlin.math.abs

/**
 * Compact, translucent floating Spline Curve mini-graph displayed over the corner of the canvas
 * only when the Curves & Levels node is active, leaving the image largely unobstructed.
 * Supports Master/R/G/B channel switching, direct touch knot dragging, knot insertion, and
 * double-tap knot removal while keeping full-canvas swipe gestures active everywhere else.
 */
@Composable
fun EditorCurveFloatingOverlay(
    node: EditNode,
    selectedChannel: CurveChannel,
    selectedParamIndex: Int,
    lumaHistogram: List<Float>,
    onSelectChannel: (CurveChannel) -> Unit,
    onUpsertPoint: (Float, Float) -> Unit,
    onRemovePoint: (Int) -> Unit,
    onResetChannel: () -> Unit,
    onCollapse: () -> Unit,
    modifier: Modifier = Modifier
) {
    val haptic = LocalHapticFeedback.current
    val studioColors = LocalStudioColors.current
    val onSurface = MaterialTheme.colorScheme.onSurface
    val onSurfaceVariant = MaterialTheme.colorScheme.onSurfaceVariant
    val points = remember(node, selectedChannel) {
        ToneCurveEngine.decodePoints(node.floatListParam(selectedChannel.paramKey))
    }
    val spline = remember(points) { ToneCurveEngine.buildSpline(points) }
    val channelColor = curveChannelColor(selectedChannel, onSurface, studioColors)
    val latestPoints = rememberUpdatedState(points)
    val latestUpsert = rememberUpdatedState(onUpsertPoint)
    val latestRemove = rememberUpdatedState(onRemovePoint)

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = studioColors.overlaySurface,
        border = BorderStroke(1.dp, studioColors.overlayBorder),
        modifier = modifier
            .widthIn(min = 248.dp, max = 280.dp)
            .testTag("editor_curve_floating_overlay")
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = stringResource(R.string.editor_curves_badge),
                    style = MonoBadgeStyle.copy(fontWeight = FontWeight.SemiBold),
                    color = channelColor,
                    modifier = Modifier.padding(start = 4.dp)
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(
                        onClick = onResetChannel,
                        modifier = Modifier.testTag("editor_curve_reset_channel_button")
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.RestartAlt,
                            contentDescription = stringResource(R.string.editor_curve_reset_channel),
                            tint = onSurfaceVariant,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                    IconButton(
                        onClick = onCollapse,
                        modifier = Modifier.testTag("editor_curve_collapse_button")
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.ExpandMore,
                            contentDescription = stringResource(R.string.editor_curve_toggle),
                            tint = onSurfaceVariant,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                CurveChannel.entries.forEach { ch ->
                    val active = ch == selectedChannel
                    val chTint = curveChannelColor(ch, onSurface, studioColors)
                    Surface(
                        onClick = { onSelectChannel(ch) },
                        shape = RoundedCornerShape(8.dp),
                        color = if (active) chTint.copy(alpha = 0.22f) else studioColors.overlaySurfaceElevated,
                        border = BorderStroke(
                            1.dp,
                            if (active) chTint.copy(alpha = 0.85f) else studioColors.overlayBorder
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .minimumInteractiveComponentSize()
                            .testTag("editor_curve_channel_${ch.name.lowercase()}")
                    ) {
                        Text(
                            text = ch.shortLabel,
                            style = MonoBadgeStyle.copy(
                                fontWeight = if (active) FontWeight.Bold else FontWeight.Medium
                            ),
                            color = if (active) chTint else onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 6.dp)
                        )
                    }
                }
            }

            // Interactive monotone cubic spline canvas + faint histogram silhouette
            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(140.dp)
                    .pointerInput(selectedChannel) {
                        var lastTapMs = 0L
                        var lastTapIndex = -1

                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            val w = size.width.coerceAtLeast(1).toFloat()
                            val h = size.height.coerceAtLeast(1).toFloat()
                            val normX = (down.position.x / w).coerceIn(0f, 1f)
                            val normY = (1f - down.position.y / h).coerceIn(0f, 1f)

                            val pts = latestPoints.value
                            val nearestIdx = pts.indices.minByOrNull { abs(pts[it].x - normX) } ?: -1
                            val nearExisting = nearestIdx in pts.indices && abs(pts[nearestIdx].x - normX) <= 0.06f

                            var moved = false
                            val downTime = SystemClock.uptimeMillis()

                            if (nearExisting && nearestIdx in 1 until pts.lastIndex &&
                                nearestIdx == lastTapIndex && downTime - lastTapMs in 40L..300L
                            ) {
                                lastTapMs = 0L
                                lastTapIndex = -1
                                latestRemove.value(nearestIdx)
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                down.consume()
                                return@awaitEachGesture
                            }

                            latestUpsert.value(normX, normY)
                            down.consume()

                            while (true) {
                                val event = awaitPointerEvent()
                                val active = event.changes.firstOrNull { it.pressed } ?: break
                                if (active.positionChanged()) {
                                    moved = true
                                    val dragX = (active.position.x / w).coerceIn(0f, 1f)
                                    val dragY = (1f - active.position.y / h).coerceIn(0f, 1f)
                                    latestUpsert.value(dragX, dragY)
                                    active.consume()
                                }
                            }

                            if (!moved && nearExisting) {
                                lastTapMs = downTime
                                lastTapIndex = nearestIdx
                            } else {
                                lastTapMs = 0L
                                lastTapIndex = -1
                            }
                        }
                    }
                    .testTag("editor_curve_canvas")
            ) {
                val w = size.width
                val h = size.height

                // Faint 64-bin luminance histogram silhouette
                if (lumaHistogram.isNotEmpty()) {
                    val histPath = Path().apply {
                        moveTo(0f, h)
                        val stepX = w / (lumaHistogram.size - 1).coerceAtLeast(1).toFloat()
                        lumaHistogram.forEachIndexed { i, amp ->
                            lineTo(i * stepX, h - amp.coerceIn(0f, 1f) * h * 0.72f)
                        }
                        lineTo(w, h)
                        close()
                    }
                    drawPath(path = histPath, color = studioColors.histogramL.copy(alpha = 0.14f))
                }

                // 4x4 studio reference grid
                val gridColor = studioColors.histogramGrid
                for (g in 1..3) {
                    val gx = w * (g / 4f)
                    val gy = h * (g / 4f)
                    drawLine(gridColor, Offset(gx, 0f), Offset(gx, h), strokeWidth = 1f)
                    drawLine(gridColor, Offset(0f, gy), Offset(w, gy), strokeWidth = 1f)
                }

                // Diagonal identity line
                drawLine(
                    color = onSurface.copy(alpha = 0.22f),
                    start = Offset(0f, h),
                    end = Offset(w, 0f),
                    strokeWidth = 1f
                )

                // Smooth monotone cubic spline curve
                val samples = 64
                val curvePath = Path()
                for (i in 0..samples) {
                    val t = i.toFloat() / samples.toFloat()
                    val yVal = spline.evaluate(t)
                    val px = t * w
                    val py = (1f - yVal) * h
                    if (i == 0) curvePath.moveTo(px, py) else curvePath.lineTo(px, py)
                }
                drawPath(
                    path = curvePath,
                    color = channelColor,
                    style = Stroke(width = 2.4.dp.toPx(), cap = StrokeCap.Round)
                )

                // Control point knots
                points.forEachIndexed { idx, pt ->
                    val center = Offset(pt.x * w, (1f - pt.y) * h)
                    val isSelected = idx == selectedParamIndex
                    drawCircle(
                        color = studioColors.overlaySurfaceElevated,
                        radius = if (isSelected) 5.5.dp.toPx() else 4.dp.toPx(),
                        center = center
                    )
                    drawCircle(
                        color = if (isSelected) onSurface else channelColor,
                        radius = if (isSelected) 5.5.dp.toPx() else 4.dp.toPx(),
                        center = center,
                        style = Stroke(width = if (isSelected) 2.2.dp.toPx() else 1.5.dp.toPx())
                    )
                }
            }
        }
    }
}

private fun curveChannelColor(
    channel: CurveChannel,
    masterColor: Color,
    studioColors: StudioSemanticColors
): Color = when (channel) {
    CurveChannel.MASTER -> masterColor
    CurveChannel.RED -> studioColors.histogramR
    CurveChannel.GREEN -> studioColors.histogramG
    CurveChannel.BLUE -> studioColors.histogramB
}
