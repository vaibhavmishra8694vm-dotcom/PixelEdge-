package com.example.ui.editor

import android.os.SystemClock
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.core.graph.EditNode
import com.example.core.imaging.HealingEngine
import com.example.core.imaging.MaskEngine
import com.example.core.imaging.SelectiveControlPoint
import com.example.core.imaging.SelectivePointsNodeParams
import com.example.ui.theme.LocalStudioColors
import kotlin.math.hypot

private enum class SelectiveTouchAction {
    NONE,
    DRAG_RADIUS,
    DRAG_OR_TAP_PIN,
    PAN_VIEWPORT,
    CANDIDATE_TAP_OR_SWIPE
}

/**
 * Full-screen interactive Snapseed-style U-Point Selective overlay:
 * - Tap anywhere on the photo in [EditorInteractionMode.TUNE] to drop a numbered U-Point pin that
 *   automatically samples linear working RGB at that pixel (crop/rotation-aware).
 * - Tap an existing pin to select it, drag a pin center to reposition & re-sample, or drag the
 *   outer radius knob to resize its spatial falloff live on the 16-bit GPU canvas.
 * - Single-finger vertical/horizontal drag outside pin handles seamlessly performs Snapseed-style
 *   parameter selection (`Brightness`, `Contrast`, `Saturation`, `Structure`, `Warmth`, `Pin Radius`,
 *   `Color Affinity`, `Opacity`) and horizontal live tuning.
 * - Two-finger pinch/pan always zooms & pans seamlessly without disturbing pins.
 */
@Composable
fun EditorSelectiveOverlay(
    node: EditNode,
    params: SelectivePointsNodeParams,
    uiState: EditorUiState,
    displayedImageAspect: Float,
    axisSlopPx: Float,
    verticalStepPx: Float,
    onViewportChanged: (CanvasViewportState) -> Unit,
    onAddPoint: (u: Float, v: Float) -> Unit,
    onSelectPoint: (Int) -> Unit,
    onMovePoint: (index: Int, u: Float, v: Float) -> Unit,
    onResizePoint: (index: Int, radius: Float) -> Unit,
    onGestureStarted: (GestureAxisLock) -> Unit,
    onGestureEnded: () -> Unit,
    onSelectParamIndex: (Int) -> Unit,
    onApplyParamValue: (Float) -> Unit,
    modifier: Modifier = Modifier
) {
    val density = LocalDensity.current
    val haptic = LocalHapticFeedback.current
    val textMeasurer = rememberTextMeasurer()
    val accent = MaterialTheme.colorScheme.primary
    val studioColors = LocalStudioColors.current
    val photoScrim = studioColors.photoScrim
    val photoOnScrim = studioColors.photoOnScrim

    var isResizingRadius by remember { mutableStateOf(false) }

    val latestNode = rememberUpdatedState(node)
    val latestParams = rememberUpdatedState(params)
    val latestState = rememberUpdatedState(uiState)
    val latestAspect = rememberUpdatedState(displayedImageAspect)
    val latestOnViewport = rememberUpdatedState(onViewportChanged)
    val latestOnAddPoint = rememberUpdatedState(onAddPoint)
    val latestOnSelectPoint = rememberUpdatedState(onSelectPoint)
    val latestOnMovePoint = rememberUpdatedState(onMovePoint)
    val latestOnResizePoint = rememberUpdatedState(onResizePoint)
    val latestOnGestureStarted = rememberUpdatedState(onGestureStarted)
    val latestOnGestureEnded = rememberUpdatedState(onGestureEnded)
    val latestOnSelectParamIndex = rememberUpdatedState(onSelectParamIndex)
    val latestOnApplyParamValue = rememberUpdatedState(onApplyParamValue)

    val pinHitRadiusPx = with(density) { 24.dp.toPx() }
    val handleHitRadiusPx = with(density) { 28.dp.toPx() }
    val tapSlopPx = with(density) { 10.dp.toPx() }

    val safeSelectedIdx = if (uiState.selectedSelectivePointIndex in params.points.indices) {
        uiState.selectedSelectivePointIndex
    } else {
        params.points.lastIndex
    }

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .testTag("editor_selective_overlay")
    ) {
        val canvasW = constraints.maxWidth.toFloat().coerceAtLeast(1f)
        val canvasH = constraints.maxHeight.toFloat().coerceAtLeast(1f)
        val latestCanvasW = rememberUpdatedState(canvasW)
        val latestCanvasH = rememberUpdatedState(canvasH)

        val touchModifier = if (uiState.interactionMode == EditorInteractionMode.TUNE) {
            Modifier.pointerInput(Unit) {
                awaitEachGesture {
                    val firstDown = awaitFirstDown(requireUnconsumed = false)
                    val downPos = firstDown.position
                    val cw = latestCanvasW.value
                    val ch = latestCanvasH.value
                    val asp = latestAspect.value
                    val state = latestState.value
                    val vp = state.viewport
                    val curParams = latestParams.value
                    val pinsVisible = state.showSelectivePinsOverlay
                    val curSelectedIdx = if (state.selectedSelectivePointIndex in curParams.points.indices) {
                        state.selectedSelectivePointIndex
                    } else {
                        curParams.points.lastIndex
                    }
                    val unitPx = HealingEngine.imageRadiusToScreenPx(1f, cw, ch, asp, vp.scale)
                        .coerceAtLeast(1f)

                    var action = SelectiveTouchAction.NONE
                    var activePinIndex = -1
                    var isMultiTouch = false
                    var prevPos = downPos
                    var totalDx = 0f
                    var totalDy = 0f
                    var axisLock = GestureAxisLock.NONE
                    var dragStartParamIndex = 0
                    var liveParamIndex = 0
                    var dragStartValue = 0f
                    var dragStartDx = 0f
                    var dragStartDy = 0f
                    var lastAppliedValue = 0f
                    var lockedSpec: AdjustableParamSpec? = null
                    var pinDragged = false
                    var gestureActive = false
                    var lastDragTimeMs = SystemClock.uptimeMillis()

                    // 1) Resize handle on currently selected pin
                    if (pinsVisible && curSelectedIdx in curParams.points.indices) {
                        val sel = curParams.points[curSelectedIdx]
                        val (cx, cy) = HealingEngine.imageUvToScreen(
                            sel.centerX, sel.centerY, cw, ch, asp, vp.scale, vp.panX, vp.panY
                        )
                        val rPx = sel.radius * unitPx
                        val handlePos = Offset(cx + rPx, cy)
                        if ((downPos - handlePos).getDistance() <= handleHitRadiusPx) {
                            action = SelectiveTouchAction.DRAG_RADIUS
                            activePinIndex = curSelectedIdx
                            isResizingRadius = true
                            firstDown.consume()
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        }
                    }

                    // 2) Tap or drag an existing pin center
                    if (action == SelectiveTouchAction.NONE && pinsVisible) {
                        val hitIdx = curParams.points.indices.reversed().firstOrNull { idx ->
                            val pt = curParams.points[idx]
                            val (px, py) = HealingEngine.imageUvToScreen(
                                pt.centerX, pt.centerY, cw, ch, asp, vp.scale, vp.panX, vp.panY
                            )
                            (downPos - Offset(px, py)).getDistance() <= pinHitRadiusPx
                        }
                        if (hitIdx != null) {
                            action = SelectiveTouchAction.DRAG_OR_TAP_PIN
                            activePinIndex = hitIdx
                            latestOnSelectPoint.value(hitIdx)
                            firstDown.consume()
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        }
                    }

                    // 3) Zoomed pan OR canvas tap/Snapseed tune swipe
                    if (action == SelectiveTouchAction.NONE) {
                        action = if (EditorGestureEngine.shouldSingleFingerPan(state.interactionMode, vp)) {
                            SelectiveTouchAction.PAN_VIEWPORT
                        } else {
                            SelectiveTouchAction.CANDIDATE_TAP_OR_SWIPE
                        }
                        firstDown.consume()
                    }

                    try {
                    while (true) {
                        val event = awaitPointerEvent()
                        val pressed = event.changes.filter { it.pressed }
                        if (pressed.isEmpty()) break

                        val curW = latestCanvasW.value
                        val curH = latestCanvasH.value
                        val curAsp = latestAspect.value
                        val curState = latestState.value
                        val curVp = curState.viewport

                        if (pressed.size >= 2) {
                            if (!isMultiTouch) {
                                isMultiTouch = true
                                isResizingRadius = false
                                if (gestureActive) {
                                    axisLock = GestureAxisLock.NONE
                                    lockedSpec = null
                                    gestureActive = false
                                    latestOnGestureEnded.value()
                                }
                                action = SelectiveTouchAction.NONE
                            }
                            val zoom = event.calculateZoom()
                            val pan = event.calculatePan()
                            if (zoom != 1f || pan != Offset.Zero) {
                                val nextVp = EditorGestureEngine.computeClampedViewport(
                                    current = curVp,
                                    zoomFactor = zoom,
                                    panDeltaX = pan.x,
                                    panDeltaY = pan.y,
                                    canvasWidthPx = curW,
                                    canvasHeightPx = curH
                                )
                                latestOnViewport.value(nextVp)
                            }
                            event.changes.forEach { if (it.positionChanged()) it.consume() }
                            continue
                        }

                        if (isMultiTouch) {
                            prevPos = pressed.first().position
                            event.changes.forEach { if (it.positionChanged()) it.consume() }
                            continue
                        }

                        val change = pressed.first()
                        val pos = change.position
                        val delta = pos - prevPos
                        prevPos = pos
                        totalDx += delta.x
                        totalDy += delta.y

                        when (action) {
                            SelectiveTouchAction.DRAG_RADIUS -> {
                                val pt = latestParams.value.points.getOrNull(activePinIndex)
                                if (pt != null) {
                                    val (cx, cy) = HealingEngine.imageUvToScreen(
                                        pt.centerX, pt.centerY, curW, curH, curAsp,
                                        curVp.scale, curVp.panX, curVp.panY
                                    )
                                    val curUnit = HealingEngine.imageRadiusToScreenPx(
                                        1f, curW, curH, curAsp, curVp.scale
                                    ).coerceAtLeast(1f)
                                    val newRadius = (hypot(pos.x - cx, pos.y - cy) / curUnit)
                                        .coerceIn(SelectiveControlPoint.MIN_RADIUS, SelectiveControlPoint.MAX_RADIUS)
                                    latestOnResizePoint.value(activePinIndex, newRadius)
                                }
                                change.consume()
                            }

                            SelectiveTouchAction.DRAG_OR_TAP_PIN -> {
                                if (pinDragged || (pos - downPos).getDistance() > tapSlopPx) {
                                    pinDragged = true
                                    val uv = HealingEngine.screenToImageUv(
                                        pos.x, pos.y, curW, curH, curAsp,
                                        curVp.scale, curVp.panX, curVp.panY, clampToImage = true
                                    )
                                    if (uv != null && activePinIndex >= 0) {
                                        latestOnMovePoint.value(activePinIndex, uv.first, uv.second)
                                    }
                                }
                                change.consume()
                            }

                            SelectiveTouchAction.PAN_VIEWPORT -> {
                                if (delta != Offset.Zero) {
                                    val nextVp = EditorGestureEngine.computeClampedViewport(
                                        current = curVp,
                                        zoomFactor = 1f,
                                        panDeltaX = delta.x,
                                        panDeltaY = delta.y,
                                        canvasWidthPx = curW,
                                        canvasHeightPx = curH
                                    )
                                    latestOnViewport.value(nextVp)
                                }
                                change.consume()
                            }

                            SelectiveTouchAction.CANDIDATE_TAP_OR_SWIPE -> {
                                val curNode = latestNode.value
                                val paramSpecs = EditorGestureEngine.paramsForNode(
                                    node = curNode,
                                    curveChannel = curState.selectedCurveChannel,
                                    wheelZone = curState.selectedColorWheelZone,
                                    hslBand = curState.selectedHslBand,
                                    selectivePointIndex = curState.selectedSelectivePointIndex
                                )
                                if (axisLock == GestureAxisLock.NONE) {
                                    val nextLock = EditorGestureEngine.determineAxisLock(
                                        dx = totalDx,
                                        dy = totalDy,
                                        slopPx = axisSlopPx
                                    )
                                    if (nextLock != GestureAxisLock.NONE && paramSpecs.isNotEmpty()) {
                                        axisLock = nextLock
                                        dragStartParamIndex = curState.selectedParamIndex.coerceIn(0, paramSpecs.lastIndex)
                                        liveParamIndex = dragStartParamIndex
                                        val spec = paramSpecs[liveParamIndex]
                                        lockedSpec = spec
                                        dragStartValue = EditorGestureEngine.readParamValue(
                                            node = curNode,
                                            spec = spec,
                                            curveChannel = curState.selectedCurveChannel,
                                            selectivePointIndex = curState.selectedSelectivePointIndex
                                        )
                                        lastAppliedValue = dragStartValue
                                        dragStartDx = totalDx
                                        dragStartDy = totalDy
                                        gestureActive = true
                                        latestOnGestureStarted.value(axisLock)
                                    }
                                    change.consume()
                                } else {
                                    when (axisLock) {
                                        GestureAxisLock.VERTICAL_SELECT -> {
                                            val nextIndex = EditorGestureEngine.selectIndexFromTotalDelta(
                                                startIndex = dragStartParamIndex,
                                                paramCount = paramSpecs.size,
                                                totalDyPx = totalDy - dragStartDy,
                                                stepThresholdPx = verticalStepPx
                                            )
                                            if (nextIndex != liveParamIndex) {
                                                liveParamIndex = nextIndex
                                                latestOnSelectParamIndex.value(nextIndex)
                                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                            }
                                            change.consume()
                                        }
                                        GestureAxisLock.HORIZONTAL_ADJUST -> {
                                            val spec = lockedSpec ?: paramSpecs[liveParamIndex.coerceIn(0, paramSpecs.lastIndex)]
                                            val nextVal = EditorGestureEngine.computeHorizontalValue(
                                                startValue = dragStartValue,
                                                totalDxPx = totalDx - dragStartDx,
                                                canvasWidthPx = curW,
                                                spec = spec,
                                                sweepFraction = EditorGestureEngine.HORIZONTAL_SWEEP_FACTOR
                                            )
                                            if (EditorGestureEngine.crossedDefaultValue(lastAppliedValue, nextVal, spec)) {
                                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                            }
                                            lastAppliedValue = nextVal
                                            latestOnApplyParamValue.value(nextVal)
                                            change.consume()
                                        }
                                        GestureAxisLock.NONE -> Unit
                                    }
                                }
                            }

                            SelectiveTouchAction.NONE -> Unit
                        }
                        lastDragTimeMs = SystemClock.uptimeMillis()
                    }

                    isResizingRadius = false
                    if (gestureActive) {
                        gestureActive = false
                        axisLock = GestureAxisLock.NONE
                        lockedSpec = null
                        latestOnGestureEnded.value()
                    } else if (!isMultiTouch &&
                        action == SelectiveTouchAction.CANDIDATE_TAP_OR_SWIPE &&
                        hypot(totalDx, totalDy) <= tapSlopPx &&
                        lastDragTimeMs >= 0L
                    ) {
                        // Clean single tap on photo -> drop new U-Point pin sampling linear RGB at tap
                        val tapUv = HealingEngine.screenToImageUv(
                            downPos.x, downPos.y,
                            latestCanvasW.value, latestCanvasH.value,
                            latestAspect.value,
                            latestState.value.viewport.scale,
                            latestState.value.viewport.panX,
                            latestState.value.viewport.panY,
                            clampToImage = false
                        )
                        if (tapUv != null) {
                            latestOnAddPoint.value(tapUv.first, tapUv.second)
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        }
                    }
                    } finally {
                        isResizingRadius = false
                        if (gestureActive) {
                            gestureActive = false
                            axisLock = GestureAxisLock.NONE
                            lockedSpec = null
                            latestOnGestureEnded.value()
                        }
                    }
                }
            }
        } else {
            Modifier
        }

        Canvas(
            modifier = Modifier
                .fillMaxSize()
                .then(touchModifier)
        ) {
            if (!uiState.showSelectivePinsOverlay) return@Canvas

            val thinStroke = with(density) { 1.3.dp.toPx() }
            val activeStroke = with(density) { 2.0.dp.toPx() }
            val dashEffect = PathEffect.dashPathEffect(floatArrayOf(12f, 8f), 0f)
            val pinRadiusPx = with(density) { 13.dp.toPx() }
            val smallPinRadiusPx = with(density) { 10.dp.toPx() }
            val knobRadiusPx = with(density) { 7.dp.toPx() }
            val unitPx = HealingEngine.imageRadiusToScreenPx(
                1f, canvasW, canvasH, displayedImageAspect, uiState.viewport.scale
            ).coerceAtLeast(1f)

            params.points.forEachIndexed { idx, pt ->
                val isSelected = idx == safeSelectedIdx
                val (cx, cy) = HealingEngine.imageUvToScreen(
                    pt.centerX, pt.centerY, canvasW, canvasH, displayedImageAspect,
                    uiState.viewport.scale, uiState.viewport.panX, uiState.viewport.panY
                )
                val center = Offset(cx, cy)
                val swatchColor = Color(
                    red = MaskEngine.linearChannelToSrgb(pt.sampleR).coerceIn(0f, 1f),
                    green = MaskEngine.linearChannelToSrgb(pt.sampleG).coerceIn(0f, 1f),
                    blue = MaskEngine.linearChannelToSrgb(pt.sampleB).coerceIn(0f, 1f),
                    alpha = 1f
                )
                val ringAlpha = if (pt.isEnabled) 1f else 0.35f

                if (isSelected) {
                    val spatialRadiusPx = (pt.radius * unitPx)
                        .coerceAtLeast(with(density) { 24.dp.toPx() })
                    val ringColor = if (pt.isEnabled) accent else photoOnScrim.copy(alpha = 0.6f)

                    // Spatial extent circle
                    drawCircle(
                        color = photoScrim.copy(alpha = 0.5f),
                        radius = spatialRadiusPx,
                        center = center,
                        style = Stroke(width = thinStroke + 1.5f, pathEffect = dashEffect)
                    )
                    drawCircle(
                        color = ringColor.copy(alpha = 0.85f * ringAlpha),
                        radius = spatialRadiusPx,
                        center = center,
                        style = Stroke(width = thinStroke, pathEffect = dashEffect)
                    )

                    // Resize knob on right edge of radius ring
                    val handlePos = Offset(cx + spatialRadiusPx, cy)
                    drawCircle(
                        color = photoScrim.copy(alpha = 0.9f),
                        radius = knobRadiusPx,
                        center = handlePos
                    )
                    drawCircle(
                        color = if (isResizingRadius) photoOnScrim else ringColor,
                        radius = knobRadiusPx,
                        center = handlePos,
                        style = Stroke(width = activeStroke)
                    )
                }

                val r = if (isSelected) pinRadiusPx else smallPinRadiusPx
                // Outer dark contrast halo
                drawCircle(
                    color = photoScrim.copy(alpha = 0.85f),
                    radius = r + 2f,
                    center = center
                )
                // Sampled pixel chromatic ring
                drawCircle(
                    color = swatchColor.copy(alpha = ringAlpha),
                    radius = r,
                    center = center,
                    style = Stroke(width = with(density) { if (isSelected) 3.dp.toPx() else 2.2.dp.toPx() })
                )
                // Active accent border
                if (isSelected) {
                    drawCircle(
                        color = accent.copy(alpha = ringAlpha),
                        radius = r + 2.5f,
                        center = center,
                        style = Stroke(width = thinStroke)
                    )
                }
                // Inner dark pill background + numbered pin index
                drawCircle(
                    color = photoScrim.copy(alpha = 0.92f),
                    radius = r - with(density) { 2.dp.toPx() },
                    center = center
                )
                val badge = "${idx + 1}"
                val measured = textMeasurer.measure(
                    text = badge,
                    style = TextStyle(
                        fontSize = if (isSelected) 11.sp else 9.sp,
                        fontWeight = FontWeight.Bold,
                        color = if (pt.isEnabled) photoOnScrim else photoOnScrim.copy(alpha = 0.6f)
                    )
                )
                drawText(
                    textLayoutResult = measured,
                    topLeft = Offset(
                        cx - measured.size.width / 2f,
                        cy - measured.size.height / 2f
                    )
                )
            }
        }
    }
}
