package com.example.ui.editor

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
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.example.core.imaging.HealMode
import com.example.core.imaging.HealingEngine
import com.example.core.imaging.HealingNodeParams
import com.example.ui.theme.LocalStudioColors
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

private enum class HealTouchAction {
    NONE,
    PAINT_STROKE,
    DRAG_SOURCE_HANDLE,
    CANDIDATE_PIN_TAP
}

/**
 * Full-screen on-canvas Healing & Clone interactive overlay:
 * - Single-finger tap or drag paints non-destructive spot dabs / capsule strokes with a live
 *   zoom-accurate brush reticle and inner feather preview ring.
 * - Selected stroke displays a clean target circle, a dashed source-patch ring, and a directional
 *   connector vector; dragging the source ring updates the clone/heal source offset live on GPU.
 * - Two-finger pinch-zoom and pan ALWAYS work seamlessly at 100%–600% zoom while retouching.
 * - Switching to [EditorInteractionMode.INSPECT] lets single-finger drag pan without painting.
 */
@Composable
fun EditorHealingOverlay(
    params: HealingNodeParams,
    displayedImageAspect: Float,
    viewport: CanvasViewportState,
    interactionMode: EditorInteractionMode,
    selectedStrokeIndex: Int,
    showPins: Boolean,
    onViewportChanged: (CanvasViewportState) -> Unit,
    onAddStroke: (startU: Float, startV: Float, endU: Float, endV: Float) -> Unit,
    onSelectStroke: (Int) -> Unit,
    onUpdateStrokeSource: (strokeIndex: Int, sourceU: Float, sourceV: Float) -> Unit,
    modifier: Modifier = Modifier
) {
    val density = LocalDensity.current
    val haptic = LocalHapticFeedback.current
    val accent = MaterialTheme.colorScheme.primary
    val studioColors = LocalStudioColors.current
    val sourceColor = studioColors.warning
    val cloneColor = studioColors.maskCyan
    val photoScrim = studioColors.photoScrim
    val photoOnScrim = studioColors.photoOnScrim

    var liveStartUv by remember { mutableStateOf<Pair<Float, Float>?>(null) }
    var liveEndUv by remember { mutableStateOf<Pair<Float, Float>?>(null) }
    var isDraggingSource by remember { mutableStateOf(false) }

    val latestParams = rememberUpdatedState(params)
    val latestAspect = rememberUpdatedState(displayedImageAspect)
    val latestViewport = rememberUpdatedState(viewport)
    val latestSelectedIdx = rememberUpdatedState(selectedStrokeIndex)
    val latestShowPins = rememberUpdatedState(showPins)
    val latestOnViewportChanged = rememberUpdatedState(onViewportChanged)
    val latestOnAddStroke = rememberUpdatedState(onAddStroke)
    val latestOnSelectStroke = rememberUpdatedState(onSelectStroke)
    val latestOnUpdateSource = rememberUpdatedState(onUpdateStrokeSource)

    val sourceHitRadiusPx = with(density) { 28.dp.toPx() }
    val pinHitRadiusPx = with(density) { 22.dp.toPx() }
    val tapSlopPx = with(density) { 10.dp.toPx() }

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .testTag("editor_healing_overlay")
    ) {
        val canvasW = constraints.maxWidth.toFloat().coerceAtLeast(1f)
        val canvasH = constraints.maxHeight.toFloat().coerceAtLeast(1f)
        val latestCanvasW = rememberUpdatedState(canvasW)
        val latestCanvasH = rememberUpdatedState(canvasH)

        val touchModifier = if (interactionMode == EditorInteractionMode.TUNE) {
            Modifier.pointerInput(Unit) {
                awaitEachGesture {
                    val firstDown = awaitFirstDown(requireUnconsumed = false)
                    val downPos = firstDown.position
                    val cw = latestCanvasW.value
                    val ch = latestCanvasH.value
                    val asp = latestAspect.value
                    val vp = latestViewport.value
                    val curParams = latestParams.value
                    val curSelected = latestSelectedIdx.value
                    val pinsVisible = latestShowPins.value

                    var action = HealTouchAction.NONE
                    var tappedPinIndex = -1
                    var isMultiTouch = false
                    var startUv: Pair<Float, Float>? = null
                    var lastUv: Pair<Float, Float>? = null

                    // 1) Check draggable source handle of currently selected stroke first
                    if (pinsVisible && curSelected in curParams.strokes.indices) {
                        val sel = curParams.strokes[curSelected]
                        val (sx, sy) = HealingEngine.imageUvToScreen(
                            sel.sourceCenterX, sel.sourceCenterY, cw, ch, asp, vp.scale, vp.panX, vp.panY
                        )
                        if ((downPos - Offset(sx, sy)).getDistance() <= sourceHitRadiusPx) {
                            action = HealTouchAction.DRAG_SOURCE_HANDLE
                            isDraggingSource = true
                            firstDown.consume()
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        }
                    }

                    // 2) Check tapping an existing spot pin to select it
                    if (action == HealTouchAction.NONE && pinsVisible) {
                        val hitIdx = curParams.strokes.indices.reversed().firstOrNull { idx ->
                            val st = curParams.strokes[idx]
                            val (tx, ty) = HealingEngine.imageUvToScreen(
                                st.centerX, st.centerY, cw, ch, asp, vp.scale, vp.panX, vp.panY
                            )
                            (downPos - Offset(tx, ty)).getDistance() <= pinHitRadiusPx
                        }
                        if (hitIdx != null) {
                            action = HealTouchAction.CANDIDATE_PIN_TAP
                            tappedPinIndex = hitIdx
                            startUv = HealingEngine.screenToImageUv(
                                downPos.x, downPos.y, cw, ch, asp, vp.scale, vp.panX, vp.panY, clampToImage = true
                            )
                            lastUv = startUv
                            firstDown.consume()
                        }
                    }

                    // 3) Otherwise start painting a new Heal/Clone stroke if inside the photo frame
                    if (action == HealTouchAction.NONE) {
                        val downUv = HealingEngine.screenToImageUv(
                            downPos.x, downPos.y, cw, ch, asp, vp.scale, vp.panX, vp.panY, clampToImage = false
                        )
                        if (downUv != null) {
                            action = HealTouchAction.PAINT_STROKE
                            startUv = downUv
                            lastUv = downUv
                            liveStartUv = downUv
                            liveEndUv = downUv
                            firstDown.consume()
                        }
                    }

                    while (true) {
                        val event = awaitPointerEvent()
                        val pressed = event.changes.filter { it.pressed }
                        if (pressed.isEmpty()) break

                        val curW = latestCanvasW.value
                        val curH = latestCanvasH.value
                        val curVp = latestViewport.value

                        // Two-finger pinch-zoom & pan always take priority without accidental dabs
                        if (pressed.size >= 2) {
                            if (!isMultiTouch) {
                                isMultiTouch = true
                                action = HealTouchAction.NONE
                                liveStartUv = null
                                liveEndUv = null
                                isDraggingSource = false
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
                                latestOnViewportChanged.value(nextVp)
                            }
                            event.changes.forEach { if (it.positionChanged()) it.consume() }
                            continue
                        }

                        if (isMultiTouch) {
                            event.changes.forEach { if (it.positionChanged()) it.consume() }
                            continue
                        }

                        val change = pressed.first()
                        val pos = change.position
                        when (action) {
                            HealTouchAction.DRAG_SOURCE_HANDLE -> {
                                val srcUv = HealingEngine.screenToImageUv(
                                    pos.x, pos.y, curW, curH, latestAspect.value, curVp.scale, curVp.panX, curVp.panY,
                                    clampToImage = true
                                )
                                if (srcUv != null && latestSelectedIdx.value >= 0) {
                                    latestOnUpdateSource.value(latestSelectedIdx.value, srcUv.first, srcUv.second)
                                }
                                change.consume()
                            }
                            HealTouchAction.CANDIDATE_PIN_TAP -> {
                                if ((pos - downPos).getDistance() > tapSlopPx) {
                                    // User dragged instead of tapping pin -> transition smoothly into paint stroke
                                    action = HealTouchAction.PAINT_STROKE
                                    liveStartUv = startUv
                                    val uv = HealingEngine.screenToImageUv(
                                        pos.x, pos.y, curW, curH, latestAspect.value, curVp.scale, curVp.panX, curVp.panY,
                                        clampToImage = true
                                    )
                                    lastUv = uv
                                    liveEndUv = uv
                                }
                                change.consume()
                            }
                            HealTouchAction.PAINT_STROKE -> {
                                val uv = HealingEngine.screenToImageUv(
                                    pos.x, pos.y, curW, curH, latestAspect.value, curVp.scale, curVp.panX, curVp.panY,
                                    clampToImage = true
                                )
                                if (uv != null) {
                                    lastUv = uv
                                    liveEndUv = uv
                                }
                                change.consume()
                            }
                            HealTouchAction.NONE -> Unit
                        }
                    }

                    // Pointer lifted: finalize stroke or pin selection
                    if (!isMultiTouch) {
                        when (action) {
                            HealTouchAction.PAINT_STROKE -> {
                                val s = startUv
                                val e = lastUv ?: s
                                if (s != null && e != null) {
                                    latestOnAddStroke.value(s.first, s.second, e.first, e.second)
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                }
                            }
                            HealTouchAction.CANDIDATE_PIN_TAP -> {
                                if (tappedPinIndex >= 0) {
                                    latestOnSelectStroke.value(tappedPinIndex)
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                }
                            }
                            else -> Unit
                        }
                    }
                    liveStartUv = null
                    liveEndUv = null
                    isDraggingSource = false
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
            val thinStroke = with(density) { 1.4.dp.toPx() }
            val activeStroke = with(density) { 2.0.dp.toPx() }
            val dashEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 8f), 0f)

            // 1) Draw existing stroke pins & selected stroke source-offset connector
            if (showPins) {
                params.strokes.forEachIndexed { idx, stroke ->
                    val isSelected = idx == selectedStrokeIndex
                    val (tx, ty) = HealingEngine.imageUvToScreen(
                        stroke.targetX, stroke.targetY, canvasW, canvasH, displayedImageAspect,
                        viewport.scale, viewport.panX, viewport.panY
                    )
                    val (ex, ey) = HealingEngine.imageUvToScreen(
                        stroke.endX, stroke.endY, canvasW, canvasH, displayedImageAspect,
                        viewport.scale, viewport.panX, viewport.panY
                    )
                    val (cx, cy) = HealingEngine.imageUvToScreen(
                        stroke.centerX, stroke.centerY, canvasW, canvasH, displayedImageAspect,
                        viewport.scale, viewport.panX, viewport.panY
                    )
                    val rPx = HealingEngine.imageRadiusToScreenPx(
                        stroke.radius, canvasW, canvasH, displayedImageAspect, viewport.scale
                    ).coerceAtLeast(with(density) { 8.dp.toPx() })

                    val ringColor = when {
                        isSelected && stroke.mode == HealMode.CLONE -> cloneColor
                        isSelected -> accent
                        else -> photoOnScrim.copy(alpha = 0.65f)
                    }

                    if (!isSelected) {
                        // Subtle compact pin dot for non-selected strokes so canvas stays clean
                        drawCircle(
                            color = photoScrim.copy(alpha = 0.65f),
                            radius = with(density) { 6.dp.toPx() },
                            center = Offset(cx, cy)
                        )
                        drawCircle(
                            color = ringColor,
                            radius = with(density) { 6.dp.toPx() },
                            center = Offset(cx, cy),
                            style = Stroke(width = thinStroke)
                        )
                    } else {
                        // Selected stroke: target capsule/circle + connector arrow + draggable source ring
                        val (sx, sy) = HealingEngine.imageUvToScreen(
                            stroke.sourceCenterX, stroke.sourceCenterY, canvasW, canvasH, displayedImageAspect,
                            viewport.scale, viewport.panX, viewport.panY
                        )
                        val srcCenter = Offset(sx, sy)
                        val dstCenter = Offset(cx, cy)

                        // Connector line from source -> target
                        val dx = dstCenter.x - srcCenter.x
                        val dy = dstCenter.y - srcCenter.y
                        val dist = kotlin.math.hypot(dx, dy)
                        if (dist > rPx * 0.6f) {
                            val ux = dx / dist
                            val uy = dy / dist
                            val lineStart = Offset(srcCenter.x + ux * (rPx * 0.45f), srcCenter.y + uy * (rPx * 0.45f))
                            val lineEnd = Offset(dstCenter.x - ux * (rPx * 0.45f), dstCenter.y - uy * (rPx * 0.45f))
                            drawLine(
                                color = sourceColor.copy(alpha = 0.85f),
                                start = lineStart,
                                end = lineEnd,
                                strokeWidth = thinStroke,
                                pathEffect = dashEffect
                            )
                            // Crisp directional arrowhead pointing toward target
                            val angle = atan2(dy, dx)
                            val arrowLen = with(density) { 8.dp.toPx() }
                            val a1 = angle + 2.55f
                            val a2 = angle - 2.55f
                            drawLine(
                                color = sourceColor,
                                start = lineEnd,
                                end = Offset(lineEnd.x + cos(a1) * arrowLen, lineEnd.y + sin(a1) * arrowLen),
                                strokeWidth = activeStroke,
                                cap = StrokeCap.Round
                            )
                            drawLine(
                                color = sourceColor,
                                start = lineEnd,
                                end = Offset(lineEnd.x + cos(a2) * arrowLen, lineEnd.y + sin(a2) * arrowLen),
                                strokeWidth = activeStroke,
                                cap = StrokeCap.Round
                            )
                        }

                        // Target outline (capsule or circle)
                        if ((Offset(tx, ty) - Offset(ex, ey)).getDistance() > 3f) {
                            drawLine(
                                color = ringColor.copy(alpha = 0.28f),
                                start = Offset(tx, ty),
                                end = Offset(ex, ey),
                                strokeWidth = rPx * 2f,
                                cap = StrokeCap.Round
                            )
                        }
                        drawCircle(
                            color = ringColor,
                            radius = rPx,
                            center = dstCenter,
                            style = Stroke(width = activeStroke)
                        )
                        drawCircle(
                            color = photoOnScrim,
                            radius = with(density) { 2.5.dp.toPx() },
                            center = dstCenter
                        )

                        // Draggable Source Patch Handle (dashed amber ring + center grip)
                        drawCircle(
                            color = sourceColor.copy(alpha = if (isDraggingSource) 0.22f else 0.10f),
                            radius = rPx,
                            center = srcCenter
                        )
                        drawCircle(
                            color = sourceColor,
                            radius = rPx,
                            center = srcCenter,
                            style = Stroke(width = activeStroke, pathEffect = dashEffect)
                        )
                        drawCircle(
                            color = sourceColor,
                            radius = with(density) { 4.5.dp.toPx() },
                            center = srcCenter
                        )
                    }
                }
            }

            // 2) Live brush reticle while actively painting a spot or short stroke
            val sUv = liveStartUv
            val eUv = liveEndUv
            if (sUv != null && eUv != null) {
                val (sx, sy) = HealingEngine.imageUvToScreen(
                    sUv.first, sUv.second, canvasW, canvasH, displayedImageAspect,
                    viewport.scale, viewport.panX, viewport.panY
                )
                val (ex, ey) = HealingEngine.imageUvToScreen(
                    eUv.first, eUv.second, canvasW, canvasH, displayedImageAspect,
                    viewport.scale, viewport.panX, viewport.panY
                )
                val rPx = HealingEngine.imageRadiusToScreenPx(
                    params.brush.radius, canvasW, canvasH, displayedImageAspect, viewport.scale
                ).coerceAtLeast(with(density) { 10.dp.toPx() })
                val innerRPx = rPx * (1f - params.brush.feather * 0.88f).coerceIn(0.10f, 0.94f)
                val brushColor = if (params.brush.mode == HealMode.CLONE) cloneColor else accent

                if ((Offset(sx, sy) - Offset(ex, ey)).getDistance() > 3f) {
                    drawLine(
                        color = brushColor.copy(alpha = 0.24f),
                        start = Offset(sx, sy),
                        end = Offset(ex, ey),
                        strokeWidth = rPx * 2f,
                        cap = StrokeCap.Round
                    )
                }
                // Outer brush boundary
                drawCircle(
                    color = photoScrim.copy(alpha = 0.5f),
                    radius = rPx + 1.5f,
                    center = Offset(ex, ey),
                    style = Stroke(width = activeStroke + 1.5f)
                )
                drawCircle(
                    color = brushColor,
                    radius = rPx,
                    center = Offset(ex, ey),
                    style = Stroke(width = activeStroke)
                )
                // Inner feather hardness ring
                drawCircle(
                    color = photoOnScrim.copy(alpha = 0.72f),
                    radius = innerRPx,
                    center = Offset(ex, ey),
                    style = Stroke(width = thinStroke, pathEffect = dashEffect)
                )
            }
        }
    }
}
