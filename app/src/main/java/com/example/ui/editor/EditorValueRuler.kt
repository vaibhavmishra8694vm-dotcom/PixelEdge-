package com.example.ui.editor

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.RestartAlt
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.core.graph.EditGraph
import com.example.core.graph.EditNode
import com.example.core.graph.EditNodeKind
import com.example.core.imaging.CurveChannel
import com.example.ui.theme.LocalStudioColors
import com.example.ui.theme.MonoBadgeStyle
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Pure JVM-testable math and policy helpers for the editor value ruler and applied edits list.
 */
object EditorValueRulerMath {
    const val ZERO_SNAP_FRACTION = 0.018f
    const val MINOR_TICK_COUNT = 40
    const val MAJOR_TICK_INTERVAL = 5

    data class ZeroSnapResult(
        val value: Float,
        val crossedOrSnappedZero: Boolean
    )

    fun isBipolar(spec: AdjustableParamSpec): Boolean =
        spec.min < 0f && spec.max > 0f

    fun normalizedPosition(spec: AdjustableParamSpec, value: Float): Float {
        val span = (spec.max - spec.min).takeIf { it > 1e-6f } ?: return 0f
        return ((value - spec.min) / span).coerceIn(0f, 1f)
    }

    /**
     * Converts a horizontal drag delta on the ruler into a new parameter value.
     * Dragging the ruler left (negative deltaX) moves the scale left, revealing higher values
     * under the fixed center needle (matching physical dial/ruler inertia).
     */
    fun valueFromDragDelta(
        currentValue: Float,
        deltaXPx: Float,
        trackSpanPx: Float,
        spec: AdjustableParamSpec
    ): Float {
        val span = spec.max - spec.min
        if (span <= 1e-6f || trackSpanPx <= 1f) return currentValue.coerceIn(spec.min, spec.max)
        val raw = currentValue - (deltaXPx / trackSpanPx) * span
        return raw.coerceIn(spec.min, spec.max)
    }

    /**
     * Snaps bipolar parameters gently to exact zero when dragged across or very close to 0,
     * returning whether a light haptic tick should fire.
     */
    fun snapToZeroIfClose(
        previousValue: Float,
        nextValue: Float,
        spec: AdjustableParamSpec
    ): ZeroSnapResult {
        if (!isBipolar(spec)) return ZeroSnapResult(nextValue.coerceIn(spec.min, spec.max), false)
        val clamped = nextValue.coerceIn(spec.min, spec.max)
        val snapEpsilon = (spec.max - spec.min) * ZERO_SNAP_FRACTION
        val wasAtZero = abs(previousValue) <= 1e-4f
        val crossedZero = (previousValue < -1e-4f && clamped > 1e-4f) ||
            (previousValue > 1e-4f && clamped < -1e-4f)
        return when {
            abs(clamped) <= snapEpsilon -> {
                ZeroSnapResult(0f, crossedOrSnappedZero = !wasAtZero)
            }
            crossedZero -> {
                ZeroSnapResult(clamped, crossedOrSnappedZero = true)
            }
            else -> {
                ZeroSnapResult(clamped, crossedOrSnappedZero = false)
            }
        }
    }

    /**
     * Value ruler applies only to normal numeric adjustment tools. Special interactive or
     * style tools (Curves, Selective, Healing, Brush, Crop, Optics, Blur, Film/Styles, etc.)
     * retain their existing dedicated controls.
     */
    fun supportsValueRuler(node: EditNode): Boolean = when (node.kind) {
        EditNodeKind.EXPOSURE_TONE,
        EditNodeKind.WHITE_BALANCE,
        EditNodeKind.COLOR_GRADE_LUT,
        EditNodeKind.HSL_MIXER,
        EditNodeKind.SHARPEN_DETAIL,
        EditNodeKind.NOISE_REDUCTION,
        EditNodeKind.DEHAZE,
        EditNodeKind.VIGNETTE_OPTICS,
        EditNodeKind.BLOOM_GLOW,
        EditNodeKind.HALATION,
        EditNodeKind.TONAL_CONTRAST,
        EditNodeKind.COLOUR -> true
        else -> false
    }
}

/**
 * Pure policy for the Applied Edits list shown in [EditorLayersSheet].
 * Keeps real processing order, includes hidden tools so they can be re-enabled,
 * and omits untouched enabled default nodes.
 */
object EditorAppliedEditsPolicy {
    fun appliedNodes(graph: EditGraph): List<EditNode> =
        graph.nodes.filter { node ->
            EditorGestureEngine.isNodeEdited(node) || !node.isEnabled
        }
}

/**
 * Fixed-height horizontally scrollable parameter selector strip shown above the value ruler.
 * Highlights the selected parameter, auto-scrolls it into view when changed by vertical canvas
 * swipe, and renders a small indicator dot on parameters modified from their default value.
 */
@Composable
fun EditorParameterRow(
    selectedNode: EditNode,
    params: List<AdjustableParamSpec>,
    selectedIndex: Int,
    selectedCurveChannel: CurveChannel,
    selectedSelectivePointIndex: Int,
    onSelectParamIndex: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    val colorScheme = MaterialTheme.colorScheme
    val listState = rememberLazyListState()
    val safeIndex = selectedIndex.coerceIn(0, (params.size - 1).coerceAtLeast(0))

    LaunchedEffect(selectedNode.id, safeIndex, params.size) {
        if (params.isNotEmpty() && safeIndex in params.indices) {
            listState.animateScrollToItem(safeIndex)
        }
    }

    val changedLabel = stringResource(R.string.editor_param_changed_desc)
    val changedFlags = remember(selectedNode, params, selectedCurveChannel, selectedSelectivePointIndex) {
        BooleanArray(params.size) { index ->
            val spec = params[index]
            val value = EditorGestureEngine.readParamValue(
                node = selectedNode,
                spec = spec,
                curveChannel = selectedCurveChannel,
                selectivePointIndex = selectedSelectivePointIndex
            )
            !EditorGestureEngine.isNearDefault(spec, value)
        }
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(48.dp)
            .testTag("editor_parameter_row"),
        contentAlignment = Alignment.CenterStart
    ) {
        LazyRow(
            state = listState,
            contentPadding = PaddingValues(horizontal = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth()
        ) {
            itemsIndexed(params, key = { idx, spec -> "${selectedNode.id.value}_${idx}_${spec.key}" }) { index, spec ->
                val isSelected = index == safeIndex
                val isChanged = changedFlags.getOrElse(index) { false }
                val chipDesc = if (isChanged) {
                    "${spec.label}, $changedLabel"
                } else {
                    spec.label
                }

                Box(
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .height(48.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .clickable(
                            role = Role.Button,
                            onClick = { onSelectParamIndex(index) }
                        )
                        .semantics { contentDescription = chipDesc }
                        .testTag("editor_param_chip_$index"),
                    contentAlignment = Alignment.Center
                ) {
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = if (isSelected) {
                            colorScheme.primaryContainer
                        } else {
                            colorScheme.surfaceContainerHigh.copy(alpha = 0.7f)
                        },
                        border = BorderStroke(
                            width = 1.dp,
                            color = if (isSelected) {
                                colorScheme.primary
                            } else {
                                colorScheme.outlineVariant.copy(alpha = 0.7f)
                            }
                        )
                    ) {
                        Column(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center
                        ) {
                            Text(
                                text = spec.label,
                                style = MaterialTheme.typography.labelMedium.copy(
                                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium
                                ),
                                color = if (isSelected) {
                                    colorScheme.onPrimaryContainer
                                } else {
                                    colorScheme.onSurfaceVariant
                                },
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            // Fixed slot so showing/hiding the changed dot never shifts height.
                            Box(
                                modifier = Modifier
                                    .padding(top = 2.dp)
                                    .size(5.dp)
                                    .clip(CircleShape)
                                    .background(
                                        if (isChanged) {
                                            if (isSelected) colorScheme.primary else colorScheme.primary.copy(alpha = 0.85f)
                                        } else {
                                            Color.Transparent
                                        }
                                    )
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * Fixed-height fine-tick value ruler synchronized bidirectionally with canvas swipe gestures.
 * Includes a center needle, zero marker on bipolar parameters with light haptic tick at 0,
 * system back-gesture exclusion along its edges, and TalkBack value adjustment support.
 */
@Composable
fun EditorValueRuler(
    spec: AdjustableParamSpec,
    currentValue: Float,
    formattedValue: String,
    paramIndex: Int,
    paramCount: Int,
    onValueChange: (Float) -> Unit,
    onResetParam: () -> Unit,
    onDragStart: () -> Unit,
    onDragEnd: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colorScheme = MaterialTheme.colorScheme
    val studioColors = LocalStudioColors.current
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current

    val clampedValue = currentValue.coerceIn(spec.min, spec.max)
    val isBipolar = remember(spec.min, spec.max) { EditorValueRulerMath.isBipolar(spec) }
    val isChanged = !EditorGestureEngine.isNearDefault(spec, clampedValue)

    val latestValue by rememberUpdatedState(clampedValue)
    val latestSpec by rememberUpdatedState(spec)
    val latestOnValueChange by rememberUpdatedState(onValueChange)
    val latestOnDragStart by rememberUpdatedState(onDragStart)
    val latestOnDragEnd by rememberUpdatedState(onDragEnd)

    var trackWidthPx by remember { mutableFloatStateOf(1f) }
    var dragAccumulator by remember(spec.key) { mutableFloatStateOf(clampedValue) }
    var liveDragValue by remember(spec.key) { mutableFloatStateOf(clampedValue) }
    var isDraggingRuler by remember { mutableStateOf(false) }
    val pendingDispatch = remember(spec.key) { floatArrayOf(Float.NaN) }
    val lastDispatched = remember(spec.key) { floatArrayOf(clampedValue) }

    val displayValue = if (isDraggingRuler) liveDragValue else clampedValue
    val displayFormatted = if (isDraggingRuler) {
        EditorGestureEngine.formatParamValue(spec, liveDragValue)
    } else {
        formattedValue
    }

    LaunchedEffect(isDraggingRuler) {
        if (!isDraggingRuler) return@LaunchedEffect
        while (isDraggingRuler) {
            withFrameNanos {
                val pending = pendingDispatch[0]
                if (!pending.isNaN()) {
                    pendingDispatch[0] = Float.NaN
                    lastDispatched[0] = pending
                    latestOnValueChange(pending)
                }
            }
        }
    }

    val resetDesc = stringResource(R.string.editor_tool_reset_param, spec.label)
    val rulerDesc = stringResource(R.string.editor_value_ruler_desc, spec.label)

    // Keep track span proportional to width so dragging feels crisp and predictable on any screen.
    val trackSpanPx = remember(trackWidthPx, density) {
        val minSpan = with(density) { 240.dp.toPx() }
        maxOf(trackWidthPx * 0.78f, minSpan)
    }

    // Pre-compute tick geometry in pixels so Canvas draw never runs dp.toPx() inside the 41-tick loop.
    val rulerMetrics = remember(density) {
        with(density) {
            object {
                val fillOffsetY = 8.dp.toPx()
                val fillStroke = 3.dp.toPx()
                val zeroTickHeight = 22.dp.toPx()
                val majorTickHeight = 15.dp.toPx()
                val minorTickHeight = 8.dp.toPx()
                val zeroTickStroke = 2.4.dp.toPx()
                val majorTickStroke = 1.5.dp.toPx()
                val minorTickStroke = 1.dp.toPx()
                val zeroDotRadius = 2.6.dp.toPx()
                val zeroDotOffset = 5.dp.toPx()
                val needleTop = 6.dp.toPx()
                val needleBottomOffset = 10.dp.toPx()
                val needleStroke = 2.5.dp.toPx()
            }
        }
    }

    Column(
        modifier = modifier
            .widthIn(max = 560.dp)
            .fillMaxWidth()
            .height(92.dp)
            .testTag("editor_tool_param_slider_row")
    ) {
        // Header row: fixed 40.dp height, reset button slot always mounted via alpha/enabled.
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(40.dp)
                .padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.weight(1f)
            ) {
                Text(
                    text = spec.label,
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Medium),
                    color = colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (paramCount > 1) {
                    Text(
                        text = "${paramIndex + 1}/$paramCount",
                        style = MonoBadgeStyle,
                        color = colorScheme.onSurfaceVariant,
                        maxLines = 1
                    )
                }
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = colorScheme.surfaceContainerHigh,
                    border = BorderStroke(1.dp, studioColors.overlayBorder.copy(alpha = 0.6f)),
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(
                            role = Role.Button,
                            onClick = onResetParam
                        )
                        .semantics { contentDescription = resetDesc }
                        .testTag("editor_tool_param_value_reset")
                ) {
                    Text(
                        text = displayFormatted,
                        style = MonoBadgeStyle,
                        color = if (isChanged || isDraggingRuler && !EditorGestureEngine.isNearDefault(spec, liveDragValue)) {
                            colorScheme.primary
                        } else {
                            colorScheme.onSurfaceVariant
                        },
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                    )
                }
                IconButton(
                    onClick = onResetParam,
                    enabled = isChanged,
                    modifier = Modifier
                        .alpha(if (isChanged) 1f else 0.35f)
                        .testTag("editor_tool_param_reset_button")
                ) {
                    Icon(
                        imageVector = Icons.Outlined.RestartAlt,
                        contentDescription = resetDesc,
                        tint = colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }

        // Ruler strip: fixed 52.dp height (>= 48.dp touch target), excludes system back gesture.
        val majorTickColor = colorScheme.onSurfaceVariant.copy(alpha = 0.72f)
        val minorTickColor = colorScheme.outlineVariant.copy(alpha = 0.75f)
        val activeNeedleColor = colorScheme.primary
        val zeroMarkerColor = colorScheme.onSurface
        val zeroFillColor = colorScheme.primary.copy(alpha = 0.55f)

        fun flushPendingDispatch() {
            val pending = pendingDispatch[0]
            if (!pending.isNaN()) {
                pendingDispatch[0] = Float.NaN
                lastDispatched[0] = pending
                latestOnValueChange(pending)
            }
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(52.dp)
                .systemGestureExclusion()
                .onSizeChanged { trackWidthPx = it.width.toFloat().coerceAtLeast(1f) }
                .semantics {
                    contentDescription = rulerDesc
                    stateDescription = displayFormatted
                    progressBarRangeInfo = ProgressBarRangeInfo(
                        current = displayValue,
                        range = spec.min..spec.max
                    )
                    setProgress(label = rulerDesc) { target ->
                        val next = target.coerceIn(spec.min, spec.max)
                        latestOnDragStart()
                        latestOnValueChange(next)
                        latestOnDragEnd()
                        true
                    }
                }
                .pointerInput(spec.key, trackSpanPx) {
                    detectHorizontalDragGestures(
                        onDragStart = {
                            val startVal = latestValue
                            dragAccumulator = startVal
                            liveDragValue = startVal
                            lastDispatched[0] = startVal
                            pendingDispatch[0] = Float.NaN
                            isDraggingRuler = true
                            latestOnDragStart()
                        },
                        onDragEnd = {
                            if (isDraggingRuler) {
                                flushPendingDispatch()
                                isDraggingRuler = false
                                latestOnDragEnd()
                            }
                        },
                        onDragCancel = {
                            if (isDraggingRuler) {
                                flushPendingDispatch()
                                isDraggingRuler = false
                                latestOnDragEnd()
                            }
                        },
                        onHorizontalDrag = { change, dragAmount ->
                            change.consume()
                            val activeSpec = latestSpec
                            val previous = dragAccumulator
                            val rawNext = EditorValueRulerMath.valueFromDragDelta(
                                currentValue = previous,
                                deltaXPx = dragAmount,
                                trackSpanPx = trackSpanPx,
                                spec = activeSpec
                            )
                            dragAccumulator = rawNext
                            val snapped = EditorValueRulerMath.snapToZeroIfClose(
                                previousValue = liveDragValue,
                                nextValue = rawNext,
                                spec = activeSpec
                            )
                            if (snapped.crossedOrSnappedZero) {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            }
                            liveDragValue = snapped.value
                            val eps = (activeSpec.max - activeSpec.min) * 0.0002f
                            if (abs(snapped.value - lastDispatched[0]) > eps || snapped.crossedOrSnappedZero) {
                                pendingDispatch[0] = snapped.value
                            }
                        }
                    )
                }
                .testTag("editor_value_ruler"),
            contentAlignment = Alignment.Center
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val width = size.width
                val height = size.height
                val centerX = width * 0.5f
                val baselineY = height * 0.72f
                val normalized = EditorValueRulerMath.normalizedPosition(spec, displayValue)
                val zeroNormalized = if (isBipolar) {
                    EditorValueRulerMath.normalizedPosition(spec, 0f)
                } else {
                    0f
                }

                // Active span bar from zero (or min) to current value along the baseline.
                val startOffsetX = centerX + (zeroNormalized - normalized) * trackSpanPx
                if (abs(startOffsetX - centerX) > 1f) {
                    drawLine(
                        color = zeroFillColor,
                        start = Offset(startOffsetX.coerceIn(0f, width), baselineY + rulerMetrics.fillOffsetY),
                        end = Offset(centerX, baselineY + rulerMetrics.fillOffsetY),
                        strokeWidth = rulerMetrics.fillStroke,
                        cap = StrokeCap.Round
                    )
                }

                // Fine tick marks scrolling under the fixed center needle.
                val tickCount = EditorValueRulerMath.MINOR_TICK_COUNT
                val zeroTickIndex = (zeroNormalized * tickCount).roundToInt()
                val invHalfWidth = 1f / (width * 0.52f).coerceAtLeast(1f)
                for (i in 0..tickCount) {
                    val t = i.toFloat() / tickCount.toFloat()
                    val x = centerX + (t - normalized) * trackSpanPx
                    if (x < -4f || x > width + 4f) continue

                    val distanceFade = (1f - (abs(x - centerX) * invHalfWidth)).coerceIn(0.18f, 1f)
                    val isZeroTick = isBipolar && i == zeroTickIndex
                    val isMajorTick = i % EditorValueRulerMath.MAJOR_TICK_INTERVAL == 0

                    val tickHeight = when {
                        isZeroTick -> rulerMetrics.zeroTickHeight
                        isMajorTick -> rulerMetrics.majorTickHeight
                        else -> rulerMetrics.minorTickHeight
                    }
                    val tickStroke = when {
                        isZeroTick -> rulerMetrics.zeroTickStroke
                        isMajorTick -> rulerMetrics.majorTickStroke
                        else -> rulerMetrics.minorTickStroke
                    }
                    val tickColor = when {
                        isZeroTick -> zeroMarkerColor
                        isMajorTick -> majorTickColor
                        else -> minorTickColor
                    }

                    drawLine(
                        color = tickColor,
                        start = Offset(x, baselineY - tickHeight),
                        end = Offset(x, baselineY),
                        strokeWidth = tickStroke,
                        alpha = distanceFade,
                        cap = StrokeCap.Round
                    )
                    if (isZeroTick) {
                        drawCircle(
                            color = zeroMarkerColor,
                            radius = rulerMetrics.zeroDotRadius,
                            center = Offset(x, baselineY - tickHeight - rulerMetrics.zeroDotOffset),
                            alpha = distanceFade
                        )
                    }
                }

                // Fixed center indicator needle.
                drawLine(
                    color = activeNeedleColor,
                    start = Offset(centerX, rulerMetrics.needleTop),
                    end = Offset(centerX, baselineY + rulerMetrics.needleBottomOffset),
                    strokeWidth = rulerMetrics.needleStroke,
                    cap = StrokeCap.Round
                )
            }
        }
    }
}
