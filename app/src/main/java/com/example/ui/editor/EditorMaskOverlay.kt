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
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.example.core.imaging.HealingEngine
import com.example.core.imaging.MaskBrushPoint
import com.example.core.imaging.MaskBrushSettings
import com.example.core.imaging.MaskComponent
import com.example.core.imaging.MaskEngine
import com.example.core.imaging.MaskShapeKind
import com.example.core.imaging.MaskToolMode
import com.example.core.imaging.SelectionMaskEngine
import com.example.ui.theme.LocalStudioColors
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.sin

private enum class MaskHandleAction {
    NONE,
    RADIAL_CENTER,
    RADIAL_RADIUS_X,
    RADIAL_RADIUS_Y,
    RADIAL_ROTATE,
    LINEAR_START,
    LINEAR_END,
    LINEAR_MIDPOINT,
    BRUSH_PAINT,
    COLOR_PICK,
    LASSO_FREEHAND,
    LASSO_POLYGON_TAP,
    SHAPE_CENTER,
    SHAPE_HALF_W,
    SHAPE_HALF_H,
    SHAPE_ROTATE,
    WAND_TAP
}

/**
 * Full-screen interactive selective masking overlay supporting:
 * - Radial Gradient direct manipulation (center drag, independent X/Y axis resize, rotation knob,
 *   dashed inner feather ring).
 * - Linear Gradient direct manipulation (Start '+' handle, End '-' handle, midpoint translation grip,
 *   perpendicular transition band guides).
 * - Freehand Brush & Eraser painting with live stroke preview and zoom-accurate brush/feather reticle.
 * - Simultaneous 2-finger pinch-zoom & pan across all tools (100%–800% zoom), plus 1-finger pan
 *   when [interactionMode] is [EditorInteractionMode.INSPECT].
 */
@Composable
fun EditorMaskOverlay(
    activeTool: MaskToolMode,
    activeComponent: MaskComponent?,
    brushSettings: MaskBrushSettings,
    displayedImageAspect: Float,
    viewport: CanvasViewportState,
    interactionMode: EditorInteractionMode,
    onViewportChanged: (CanvasViewportState) -> Unit,
    onUpdateRadial: ((MaskComponent.RadialGradient) -> MaskComponent.RadialGradient) -> Unit,
    onUpdateLinear: ((MaskComponent.LinearGradient) -> MaskComponent.LinearGradient) -> Unit,
    onAddBrushStroke: (List<MaskBrushPoint>) -> Unit,
    onPickColorRange: (u: Float, v: Float) -> Unit = { _, _ -> },
    lassoDraftPoints: List<MaskBrushPoint> = emptyList(),
    onLassoDraftChanged: (List<MaskBrushPoint>) -> Unit = {},
    onCommitLassoPoints: (points: List<MaskBrushPoint>, isPolygonMode: Boolean) -> Unit = { _, _ -> },
    onUpdateShape: ((MaskComponent.Shape) -> MaskComponent.Shape) -> Unit = {},
    onPickMagicWand: (u: Float, v: Float) -> Unit = { _, _ -> },
    modifier: Modifier = Modifier
) {
    val density = LocalDensity.current
    val haptic = LocalHapticFeedback.current
    val accent = MaterialTheme.colorScheme.primary
    val studioColors = LocalStudioColors.current
    val rubyColor = studioColors.maskRuby
    val eraserColor = studioColors.maskCyan
    val warningColor = studioColors.warning
    val photoScrim = studioColors.photoScrim
    val photoOnScrim = studioColors.photoOnScrim

    var liveBrushPoints by remember { mutableStateOf<List<MaskBrushPoint>>(emptyList()) }
    var liveLassoPoints by remember { mutableStateOf<List<MaskBrushPoint>>(emptyList()) }
    var activeHandle by remember { mutableStateOf(MaskHandleAction.NONE) }

    val latestTool = rememberUpdatedState(activeTool)
    val latestComponent = rememberUpdatedState(activeComponent)
    val latestBrush = rememberUpdatedState(brushSettings)
    val latestAspect = rememberUpdatedState(displayedImageAspect)
    val latestViewport = rememberUpdatedState(viewport)
    val latestOnViewportChanged = rememberUpdatedState(onViewportChanged)
    val latestOnUpdateRadial = rememberUpdatedState(onUpdateRadial)
    val latestOnUpdateLinear = rememberUpdatedState(onUpdateLinear)
    val latestOnAddBrushStroke = rememberUpdatedState(onAddBrushStroke)
    val latestOnPickColorRange = rememberUpdatedState(onPickColorRange)
    val latestLassoDraft = rememberUpdatedState(lassoDraftPoints)
    val latestOnLassoDraftChanged = rememberUpdatedState(onLassoDraftChanged)
    val latestOnCommitLassoPoints = rememberUpdatedState(onCommitLassoPoints)
    val latestOnUpdateShape = rememberUpdatedState(onUpdateShape)
    val latestOnPickMagicWand = rememberUpdatedState(onPickMagicWand)
    var isPickingColor by remember { mutableStateOf(false) }

    val handleHitPx = with(density) { 28.dp.toPx() }
    val rotateStemPx = with(density) { 28.dp.toPx() }

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .testTag("editor_mask_overlay")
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
                    val tool = latestTool.value
                    val comp = latestComponent.value
                    val unitPx = HealingEngine.imageRadiusToScreenPx(1f, cw, ch, asp, vp.scale)
                        .coerceAtLeast(1f)

                    var action = MaskHandleAction.NONE
                    var isMultiTouch = false
                    var linearAnchorStart: Offset? = null
                    var linearAnchorEnd: Offset? = null
                    var linearDownUv: Pair<Float, Float>? = null
                    var polygonMovedTooFar = false
                    val strokeBuffer = mutableListOf<MaskBrushPoint>()

                    when {
                        tool == MaskToolMode.RADIAL && comp is MaskComponent.RadialGradient -> {
                            val c = comp.sanitized()
                            val (cx, cy) = HealingEngine.imageUvToScreen(
                                c.centerX, c.centerY, cw, ch, asp, vp.scale, vp.panX, vp.panY
                            )
                            val center = Offset(cx, cy)
                            val rad = c.rotationDeg * (PI.toFloat() / 180f)
                            val cosR = cos(rad)
                            val sinR = sin(rad)
                            val rxPx = c.radiusX * unitPx
                            val ryPx = c.radiusY * unitPx
                            val xHandlePos = Offset(cx + rxPx * cosR, cy + rxPx * sinR)
                            val xHandleNeg = Offset(cx - rxPx * cosR, cy - rxPx * sinR)
                            val yHandlePos = Offset(cx - ryPx * sinR, cy + ryPx * cosR)
                            val yHandleNeg = Offset(cx + ryPx * sinR, cy - ryPx * cosR)
                            val rotHandle = Offset(
                                cx + (ryPx + rotateStemPx) * sinR,
                                cy - (ryPx + rotateStemPx) * cosR
                            )

                            action = when {
                                (downPos - rotHandle).getDistance() <= handleHitPx -> MaskHandleAction.RADIAL_ROTATE
                                (downPos - xHandlePos).getDistance() <= handleHitPx ||
                                    (downPos - xHandleNeg).getDistance() <= handleHitPx -> MaskHandleAction.RADIAL_RADIUS_X
                                (downPos - yHandlePos).getDistance() <= handleHitPx ||
                                    (downPos - yHandleNeg).getDistance() <= handleHitPx -> MaskHandleAction.RADIAL_RADIUS_Y
                                (downPos - center).getDistance() <= handleHitPx * 1.4f -> MaskHandleAction.RADIAL_CENTER
                                else -> {
                                    // Allow dragging anywhere inside the ellipse to reposition smoothly
                                    val dx = (downPos.x - cx) / unitPx
                                    val dy = (downPos.y - cy) / unitPx
                                    val lx = dx * cosR + dy * sinR
                                    val ly = -dx * sinR + dy * cosR
                                    val norm = hypot(lx / max(c.radiusX, 0.01f), ly / max(c.radiusY, 0.01f))
                                    if (norm <= 1.25f) MaskHandleAction.RADIAL_CENTER else MaskHandleAction.RADIAL_CENTER
                                }
                            }
                            activeHandle = action
                            firstDown.consume()
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        }

                        tool == MaskToolMode.LINEAR && comp is MaskComponent.LinearGradient -> {
                            val c = comp.sanitized()
                            val (sx, sy) = HealingEngine.imageUvToScreen(
                                c.startX, c.startY, cw, ch, asp, vp.scale, vp.panX, vp.panY
                            )
                            val (ex, ey) = HealingEngine.imageUvToScreen(
                                c.endX, c.endY, cw, ch, asp, vp.scale, vp.panX, vp.panY
                            )
                            val startPt = Offset(sx, sy)
                            val endPt = Offset(ex, ey)
                            val midPt = Offset((sx + ex) * 0.5f, (sy + ey) * 0.5f)
                            linearAnchorStart = Offset(c.startX, c.startY)
                            linearAnchorEnd = Offset(c.endX, c.endY)
                            linearDownUv = HealingEngine.screenToImageUv(
                                downPos.x, downPos.y, cw, ch, asp, vp.scale, vp.panX, vp.panY, clampToImage = true
                            )
                            action = when {
                                (downPos - startPt).getDistance() <= handleHitPx * 1.2f -> MaskHandleAction.LINEAR_START
                                (downPos - endPt).getDistance() <= handleHitPx * 1.2f -> MaskHandleAction.LINEAR_END
                                (downPos - midPt).getDistance() <= handleHitPx * 1.3f -> MaskHandleAction.LINEAR_MIDPOINT
                                else -> MaskHandleAction.LINEAR_MIDPOINT
                            }
                            activeHandle = action
                            firstDown.consume()
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        }

                        tool == MaskToolMode.BRUSH || tool == MaskToolMode.ERASER -> {
                            val downUv = HealingEngine.screenToImageUv(
                                downPos.x, downPos.y, cw, ch, asp, vp.scale, vp.panX, vp.panY, clampToImage = false
                            )
                            if (downUv != null) {
                                val pt = MaskBrushPoint(downUv.first, downUv.second)
                                strokeBuffer.add(pt)
                                liveBrushPoints = listOf(pt)
                                action = MaskHandleAction.BRUSH_PAINT
                                activeHandle = action
                                firstDown.consume()
                            }
                        }

                        tool == MaskToolMode.COLOR_RANGE -> {
                            val downUv = HealingEngine.screenToImageUv(
                                downPos.x, downPos.y, cw, ch, asp, vp.scale, vp.panX, vp.panY, clampToImage = true
                            )
                            if (downUv != null) {
                                latestOnPickColorRange.value(downUv.first, downUv.second)
                                action = MaskHandleAction.COLOR_PICK
                                activeHandle = action
                                isPickingColor = true
                                firstDown.consume()
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            }
                        }

                        tool == MaskToolMode.LASSO -> {
                            val isPoly = (comp as? MaskComponent.Lasso)?.isPolygonMode == true
                            val downUv = HealingEngine.screenToImageUv(
                                downPos.x, downPos.y, cw, ch, asp, vp.scale, vp.panX, vp.panY, clampToImage = true
                            )
                            if (downUv != null) {
                                if (isPoly) {
                                    action = MaskHandleAction.LASSO_POLYGON_TAP
                                } else {
                                    val pt = MaskBrushPoint(downUv.first, downUv.second)
                                    strokeBuffer.add(pt)
                                    liveLassoPoints = listOf(pt)
                                    action = MaskHandleAction.LASSO_FREEHAND
                                }
                                activeHandle = action
                                firstDown.consume()
                            }
                        }

                        tool == MaskToolMode.SHAPE && comp is MaskComponent.Shape -> {
                            val s = comp.sanitized()
                            val (cx, cy) = HealingEngine.imageUvToScreen(
                                s.centerX, s.centerY, cw, ch, asp, vp.scale, vp.panX, vp.panY
                            )
                            val center = Offset(cx, cy)
                            val rad = s.rotationDeg * (PI.toFloat() / 180f)
                            val cosR = cos(rad)
                            val sinR = sin(rad)
                            val hwPx = s.halfWidth * unitPx
                            val hhPx = s.halfHeight * unitPx
                            val wHandlePos = Offset(cx + hwPx * cosR, cy + hwPx * sinR)
                            val wHandleNeg = Offset(cx - hwPx * cosR, cy - hwPx * sinR)
                            val hHandlePos = Offset(cx - hhPx * sinR, cy + hhPx * cosR)
                            val hHandleNeg = Offset(cx + hhPx * sinR, cy - hhPx * cosR)
                            val rotHandle = Offset(
                                cx + (hhPx + rotateStemPx) * sinR,
                                cy - (hhPx + rotateStemPx) * cosR
                            )
                            action = when {
                                (downPos - rotHandle).getDistance() <= handleHitPx -> MaskHandleAction.SHAPE_ROTATE
                                (downPos - wHandlePos).getDistance() <= handleHitPx ||
                                    (downPos - wHandleNeg).getDistance() <= handleHitPx -> MaskHandleAction.SHAPE_HALF_W
                                (downPos - hHandlePos).getDistance() <= handleHitPx ||
                                    (downPos - hHandleNeg).getDistance() <= handleHitPx -> MaskHandleAction.SHAPE_HALF_H
                                (downPos - center).getDistance() <= handleHitPx * 1.4f -> MaskHandleAction.SHAPE_CENTER
                                else -> MaskHandleAction.SHAPE_CENTER
                            }
                            activeHandle = action
                            firstDown.consume()
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        }

                        tool == MaskToolMode.MAGIC_WAND -> {
                            val downUv = HealingEngine.screenToImageUv(
                                downPos.x, downPos.y, cw, ch, asp, vp.scale, vp.panX, vp.panY, clampToImage = true
                            )
                            if (downUv != null) {
                                action = MaskHandleAction.WAND_TAP
                                activeHandle = action
                                firstDown.consume()
                            }
                        }
                    }

                    while (true) {
                        val event = awaitPointerEvent()
                        val pressed = event.changes.filter { it.pressed }
                        if (pressed.isEmpty()) break

                        val curW = latestCanvasW.value
                        val curH = latestCanvasH.value
                        val curAsp = latestAspect.value
                        val curVp = latestViewport.value

                        // Two-finger pinch-zoom & pan always take priority without corrupting masks
                        if (pressed.size >= 2) {
                            if (!isMultiTouch) {
                                isMultiTouch = true
                                action = MaskHandleAction.NONE
                                activeHandle = MaskHandleAction.NONE
                                strokeBuffer.clear()
                                liveBrushPoints = emptyList()
                                liveLassoPoints = emptyList()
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
                        val curUnitPx = HealingEngine.imageRadiusToScreenPx(1f, curW, curH, curAsp, curVp.scale)
                            .coerceAtLeast(1f)

                        when (action) {
                            MaskHandleAction.RADIAL_CENTER -> {
                                val uv = HealingEngine.screenToImageUv(
                                    pos.x, pos.y, curW, curH, curAsp, curVp.scale, curVp.panX, curVp.panY,
                                    clampToImage = true
                                )
                                if (uv != null) {
                                    latestOnUpdateRadial.value { r ->
                                        r.copy(centerX = uv.first, centerY = uv.second)
                                    }
                                }
                                change.consume()
                            }

                            MaskHandleAction.RADIAL_RADIUS_X -> {
                                val curComp = latestComponent.value as? MaskComponent.RadialGradient
                                if (curComp != null) {
                                    val (cx, cy) = HealingEngine.imageUvToScreen(
                                        curComp.centerX, curComp.centerY, curW, curH, curAsp,
                                        curVp.scale, curVp.panX, curVp.panY
                                    )
                                    val rad = curComp.rotationDeg * (PI.toFloat() / 180f)
                                    val dx = (pos.x - cx) / curUnitPx
                                    val dy = (pos.y - cy) / curUnitPx
                                    val lx = kotlin.math.abs(dx * cos(rad) + dy * sin(rad))
                                    latestOnUpdateRadial.value { r ->
                                        r.copy(radiusX = lx.coerceIn(MaskComponent.MIN_RADIAL_RADIUS, MaskComponent.MAX_RADIAL_RADIUS))
                                    }
                                }
                                change.consume()
                            }

                            MaskHandleAction.RADIAL_RADIUS_Y -> {
                                val curComp = latestComponent.value as? MaskComponent.RadialGradient
                                if (curComp != null) {
                                    val (cx, cy) = HealingEngine.imageUvToScreen(
                                        curComp.centerX, curComp.centerY, curW, curH, curAsp,
                                        curVp.scale, curVp.panX, curVp.panY
                                    )
                                    val rad = curComp.rotationDeg * (PI.toFloat() / 180f)
                                    val dx = (pos.x - cx) / curUnitPx
                                    val dy = (pos.y - cy) / curUnitPx
                                    val ly = kotlin.math.abs(-dx * sin(rad) + dy * cos(rad))
                                    latestOnUpdateRadial.value { r ->
                                        r.copy(radiusY = ly.coerceIn(MaskComponent.MIN_RADIAL_RADIUS, MaskComponent.MAX_RADIAL_RADIUS))
                                    }
                                }
                                change.consume()
                            }

                            MaskHandleAction.RADIAL_ROTATE -> {
                                val curComp = latestComponent.value as? MaskComponent.RadialGradient
                                if (curComp != null) {
                                    val (cx, cy) = HealingEngine.imageUvToScreen(
                                        curComp.centerX, curComp.centerY, curW, curH, curAsp,
                                        curVp.scale, curVp.panX, curVp.panY
                                    )
                                    val angleRad = atan2(pos.y - cy, pos.x - cx) + (PI.toFloat() / 2f)
                                    val deg = MaskComponent.normalizeAngleDeg(angleRad * (180f / PI.toFloat()))
                                    latestOnUpdateRadial.value { r -> r.copy(rotationDeg = deg) }
                                }
                                change.consume()
                            }

                            MaskHandleAction.LINEAR_START -> {
                                val uv = HealingEngine.screenToImageUv(
                                    pos.x, pos.y, curW, curH, curAsp, curVp.scale, curVp.panX, curVp.panY,
                                    clampToImage = true
                                )
                                if (uv != null) {
                                    latestOnUpdateLinear.value { l -> l.copy(startX = uv.first, startY = uv.second) }
                                }
                                change.consume()
                            }

                            MaskHandleAction.LINEAR_END -> {
                                val uv = HealingEngine.screenToImageUv(
                                    pos.x, pos.y, curW, curH, curAsp, curVp.scale, curVp.panX, curVp.panY,
                                    clampToImage = true
                                )
                                if (uv != null) {
                                    latestOnUpdateLinear.value { l -> l.copy(endX = uv.first, endY = uv.second) }
                                }
                                change.consume()
                            }

                            MaskHandleAction.LINEAR_MIDPOINT -> {
                                val uv = HealingEngine.screenToImageUv(
                                    pos.x, pos.y, curW, curH, curAsp, curVp.scale, curVp.panX, curVp.panY,
                                    clampToImage = true
                                )
                                val anchorS = linearAnchorStart
                                val anchorE = linearAnchorEnd
                                val downUv = linearDownUv
                                if (uv != null && anchorS != null && anchorE != null && downUv != null) {
                                    val du = uv.first - downUv.first
                                    val dv = uv.second - downUv.second
                                    latestOnUpdateLinear.value { l ->
                                        l.copy(
                                            startX = (anchorS.x + du).coerceIn(0f, 1f),
                                            startY = (anchorS.y + dv).coerceIn(0f, 1f),
                                            endX = (anchorE.x + du).coerceIn(0f, 1f),
                                            endY = (anchorE.y + dv).coerceIn(0f, 1f)
                                        )
                                    }
                                }
                                change.consume()
                            }

                            MaskHandleAction.BRUSH_PAINT -> {
                                val uv = HealingEngine.screenToImageUv(
                                    pos.x, pos.y, curW, curH, curAsp, curVp.scale, curVp.panX, curVp.panY,
                                    clampToImage = true
                                )
                                if (uv != null) {
                                    val nextPt = MaskBrushPoint(uv.first, uv.second)
                                    val last = strokeBuffer.lastOrNull()
                                    val minStep = (latestBrush.value.size * 0.14f).coerceIn(0.002f, 0.012f)
                                    if (last == null || hypot(nextPt.x - last.x, nextPt.y - last.y) >= minStep) {
                                        strokeBuffer.add(nextPt)
                                        liveBrushPoints = strokeBuffer.toList()
                                    }
                                }
                                change.consume()
                            }

                            MaskHandleAction.COLOR_PICK -> {
                                val uv = HealingEngine.screenToImageUv(
                                    pos.x, pos.y, curW, curH, curAsp, curVp.scale, curVp.panX, curVp.panY,
                                    clampToImage = true
                                )
                                if (uv != null) {
                                    latestOnPickColorRange.value(uv.first, uv.second)
                                }
                                change.consume()
                            }

                            MaskHandleAction.LASSO_FREEHAND -> {
                                val uv = HealingEngine.screenToImageUv(
                                    pos.x, pos.y, curW, curH, curAsp, curVp.scale, curVp.panX, curVp.panY,
                                    clampToImage = true
                                )
                                if (uv != null) {
                                    val nextPt = MaskBrushPoint(uv.first, uv.second)
                                    val last = strokeBuffer.lastOrNull()
                                    if (last == null || hypot(nextPt.x - last.x, nextPt.y - last.y) >= 0.008f) {
                                        strokeBuffer.add(nextPt)
                                        liveLassoPoints = strokeBuffer.toList()
                                    }
                                }
                                change.consume()
                            }

                            MaskHandleAction.LASSO_POLYGON_TAP -> {
                                if ((pos - downPos).getDistance() > 28f) {
                                    polygonMovedTooFar = true
                                }
                                change.consume()
                            }

                            MaskHandleAction.SHAPE_CENTER -> {
                                val uv = HealingEngine.screenToImageUv(
                                    pos.x, pos.y, curW, curH, curAsp, curVp.scale, curVp.panX, curVp.panY,
                                    clampToImage = true
                                )
                                if (uv != null) {
                                    latestOnUpdateShape.value { s ->
                                        s.copy(centerX = uv.first, centerY = uv.second)
                                    }
                                }
                                change.consume()
                            }

                            MaskHandleAction.SHAPE_HALF_W -> {
                                val curComp = latestComponent.value as? MaskComponent.Shape
                                if (curComp != null) {
                                    val (cx, cy) = HealingEngine.imageUvToScreen(
                                        curComp.centerX, curComp.centerY, curW, curH, curAsp,
                                        curVp.scale, curVp.panX, curVp.panY
                                    )
                                    val rad = curComp.rotationDeg * (PI.toFloat() / 180f)
                                    val dx = (pos.x - cx) / curUnitPx
                                    val dy = (pos.y - cy) / curUnitPx
                                    val lx = abs(dx * cos(rad) + dy * sin(rad))
                                    latestOnUpdateShape.value { s ->
                                        s.copy(halfWidth = lx.coerceIn(MaskComponent.MIN_SHAPE_HALF_SIZE, MaskComponent.MAX_SHAPE_HALF_SIZE))
                                    }
                                }
                                change.consume()
                            }

                            MaskHandleAction.SHAPE_HALF_H -> {
                                val curComp = latestComponent.value as? MaskComponent.Shape
                                if (curComp != null) {
                                    val (cx, cy) = HealingEngine.imageUvToScreen(
                                        curComp.centerX, curComp.centerY, curW, curH, curAsp,
                                        curVp.scale, curVp.panX, curVp.panY
                                    )
                                    val rad = curComp.rotationDeg * (PI.toFloat() / 180f)
                                    val dx = (pos.x - cx) / curUnitPx
                                    val dy = (pos.y - cy) / curUnitPx
                                    val ly = abs(-dx * sin(rad) + dy * cos(rad))
                                    latestOnUpdateShape.value { s ->
                                        s.copy(halfHeight = ly.coerceIn(MaskComponent.MIN_SHAPE_HALF_SIZE, MaskComponent.MAX_SHAPE_HALF_SIZE))
                                    }
                                }
                                change.consume()
                            }

                            MaskHandleAction.SHAPE_ROTATE -> {
                                val curComp = latestComponent.value as? MaskComponent.Shape
                                if (curComp != null) {
                                    val (cx, cy) = HealingEngine.imageUvToScreen(
                                        curComp.centerX, curComp.centerY, curW, curH, curAsp,
                                        curVp.scale, curVp.panX, curVp.panY
                                    )
                                    val angleRad = atan2(pos.y - cy, pos.x - cx) + (PI.toFloat() / 2f)
                                    val deg = MaskComponent.normalizeAngleDeg(angleRad * (180f / PI.toFloat()))
                                    latestOnUpdateShape.value { s -> s.copy(rotationDeg = deg) }
                                }
                                change.consume()
                            }

                            MaskHandleAction.WAND_TAP -> {
                                change.consume()
                            }

                            MaskHandleAction.NONE -> Unit
                        }
                    }

                    if (!isMultiTouch) {
                        when (action) {
                            MaskHandleAction.BRUSH_PAINT -> {
                                if (strokeBuffer.isNotEmpty()) {
                                    latestOnAddBrushStroke.value(strokeBuffer.toList())
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                }
                            }
                            MaskHandleAction.LASSO_FREEHAND -> {
                                val simplified = SelectionMaskEngine.simplifyLassoPoints(strokeBuffer)
                                if (simplified.size >= SelectionMaskEngine.MIN_LASSO_POINTS) {
                                    latestOnCommitLassoPoints.value(simplified, false)
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                }
                            }
                            MaskHandleAction.LASSO_POLYGON_TAP -> {
                                if (!polygonMovedTooFar) {
                                    val downUv = HealingEngine.screenToImageUv(
                                        downPos.x, downPos.y, cw, ch, asp, vp.scale, vp.panX, vp.panY,
                                        clampToImage = true
                                    )
                                    if (downUv != null) {
                                        val draft = latestLassoDraft.value
                                        val first = draft.firstOrNull()
                                        val hitFirst = if (first != null && draft.size >= SelectionMaskEngine.MIN_LASSO_POINTS) {
                                            val (fx, fy) = HealingEngine.imageUvToScreen(
                                                first.x, first.y, cw, ch, asp, vp.scale, vp.panX, vp.panY
                                            )
                                            (downPos - Offset(fx, fy)).getDistance() <= handleHitPx
                                        } else {
                                            false
                                        }
                                        if (hitFirst) {
                                            latestOnCommitLassoPoints.value(draft, true)
                                            latestOnLassoDraftChanged.value(emptyList())
                                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        } else if (draft.size < SelectionMaskEngine.MAX_LASSO_POINTS) {
                                            latestOnLassoDraftChanged.value(draft + MaskBrushPoint(downUv.first, downUv.second))
                                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        }
                                    }
                                }
                            }
                            MaskHandleAction.WAND_TAP -> {
                                val downUv = HealingEngine.screenToImageUv(
                                    downPos.x, downPos.y, cw, ch, asp, vp.scale, vp.panX, vp.panY,
                                    clampToImage = true
                                )
                                if (downUv != null) {
                                    latestOnPickMagicWand.value(downUv.first, downUv.second)
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                }
                            }
                            else -> Unit
                        }
                    }
                    strokeBuffer.clear()
                    liveBrushPoints = emptyList()
                    liveLassoPoints = emptyList()
                    activeHandle = MaskHandleAction.NONE
                    isPickingColor = false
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
            val thinStroke = with(density) { 1.3.dp.toPx() }
            val activeStroke = with(density) { 2.0.dp.toPx() }
            val knobRadius = with(density) { 7.dp.toPx() }
            val centerRadius = with(density) { 9.dp.toPx() }
            val dashEffect = PathEffect.dashPathEffect(floatArrayOf(12f, 8f), 0f)
            val unitPx = HealingEngine.imageRadiusToScreenPx(
                1f, canvasW, canvasH, displayedImageAspect, viewport.scale
            ).coerceAtLeast(1f)

            when {
                activeTool == MaskToolMode.RADIAL && activeComponent is MaskComponent.RadialGradient -> {
                    val c = activeComponent.sanitized()
                    val (cx, cy) = HealingEngine.imageUvToScreen(
                        c.centerX, c.centerY, canvasW, canvasH, displayedImageAspect,
                        viewport.scale, viewport.panX, viewport.panY
                    )
                    val center = Offset(cx, cy)
                    val rxPx = c.radiusX * unitPx
                    val ryPx = c.radiusY * unitPx
                    val innerScale = (1f - c.feather).coerceIn(0.04f, 0.96f)
                    val primaryLine = if (c.inverted) rubyColor else accent

                    rotate(degrees = c.rotationDeg, pivot = center) {
                        // Outer ellipse boundary (0% falloff end)
                        drawOval(
                            color = photoScrim.copy(alpha = 0.65f),
                            topLeft = Offset(cx - rxPx, cy - ryPx),
                            size = Size(rxPx * 2f, ryPx * 2f),
                            style = Stroke(width = activeStroke + 1.5f)
                        )
                        drawOval(
                            color = primaryLine,
                            topLeft = Offset(cx - rxPx, cy - ryPx),
                            size = Size(rxPx * 2f, ryPx * 2f),
                            style = Stroke(width = activeStroke)
                        )
                        // Inner feather ellipse (100% plateau boundary)
                        if (innerScale > 0.05f) {
                            val irx = rxPx * innerScale
                            val iry = ryPx * innerScale
                            drawOval(
                                color = photoOnScrim.copy(alpha = 0.72f),
                                topLeft = Offset(cx - irx, cy - iry),
                                size = Size(irx * 2f, iry * 2f),
                                style = Stroke(width = thinStroke, pathEffect = dashEffect)
                            )
                        }
                        // Rotation stem & knob above top Y handle
                        val topY = Offset(cx, cy - ryPx)
                        val rotKnob = Offset(cx, cy - ryPx - rotateStemPx)
                        drawLine(
                            color = photoOnScrim.copy(alpha = 0.85f),
                            start = topY,
                            end = rotKnob,
                            strokeWidth = thinStroke
                        )
                        drawCircle(
                            color = photoScrim.copy(alpha = 0.88f),
                            radius = knobRadius,
                            center = rotKnob
                        )
                        drawCircle(
                            color = warningColor,
                            radius = knobRadius,
                            center = rotKnob,
                            style = Stroke(width = activeStroke)
                        )

                        // X-axis and Y-axis resize handles
                        val xHandles = listOf(Offset(cx + rxPx, cy), Offset(cx - rxPx, cy))
                        val yHandles = listOf(Offset(cx, cy + ryPx), Offset(cx, cy - ryPx))
                        xHandles.forEach { pt ->
                            drawCircle(color = photoScrim.copy(alpha = 0.9f), radius = knobRadius, center = pt)
                            drawCircle(
                                color = if (activeHandle == MaskHandleAction.RADIAL_RADIUS_X) photoOnScrim else primaryLine,
                                radius = knobRadius,
                                center = pt,
                                style = Stroke(width = activeStroke)
                            )
                        }
                        yHandles.forEach { pt ->
                            drawCircle(color = photoScrim.copy(alpha = 0.9f), radius = knobRadius, center = pt)
                            drawCircle(
                                color = if (activeHandle == MaskHandleAction.RADIAL_RADIUS_Y) photoOnScrim else primaryLine,
                                radius = knobRadius,
                                center = pt,
                                style = Stroke(width = activeStroke)
                            )
                        }
                    }

                    // Center translation handle
                    drawCircle(color = photoScrim.copy(alpha = 0.88f), radius = centerRadius, center = center)
                    drawCircle(
                        color = primaryLine,
                        radius = centerRadius,
                        center = center,
                        style = Stroke(width = activeStroke)
                    )
                    drawCircle(
                        color = photoOnScrim,
                        radius = with(density) { 2.5.dp.toPx() },
                        center = center
                    )
                }

                activeTool == MaskToolMode.LINEAR && activeComponent is MaskComponent.LinearGradient -> {
                    val c = activeComponent.sanitized()
                    val (sx, sy) = HealingEngine.imageUvToScreen(
                        c.startX, c.startY, canvasW, canvasH, displayedImageAspect,
                        viewport.scale, viewport.panX, viewport.panY
                    )
                    val (ex, ey) = HealingEngine.imageUvToScreen(
                        c.endX, c.endY, canvasW, canvasH, displayedImageAspect,
                        viewport.scale, viewport.panX, viewport.panY
                    )
                    val startPt = Offset(sx, sy)
                    val endPt = Offset(ex, ey)
                    val midPt = Offset((sx + ex) * 0.5f, (sy + ey) * 0.5f)
                    val dx = ex - sx
                    val dy = ey - sy
                    val len = hypot(dx, dy).coerceAtLeast(1f)
                    val perpX = -dy / len
                    val perpY = dx / len
                    val guideHalfLen = max(canvasW, canvasH) * 0.65f
                    val halfBand = 0.5f * c.feather.coerceIn(MaskComponent.MIN_FEATHER, 1f)
                    val loPt = Offset(sx + dx * (0.5f - halfBand), sy + dy * (0.5f - halfBand))
                    val hiPt = Offset(sx + dx * (0.5f + halfBand), sy + dy * (0.5f + halfBand))
                    val primaryLine = if (c.inverted) rubyColor else accent

                    // Perpendicular transition band lines (100% / 50% / 0%)
                    listOf(loPt to true, midPt to false, hiPt to true).forEach { (pt, dashed) ->
                        val p1 = Offset(pt.x - perpX * guideHalfLen, pt.y - perpY * guideHalfLen)
                        val p2 = Offset(pt.x + perpX * guideHalfLen, pt.y + perpY * guideHalfLen)
                        drawLine(
                            color = if (dashed) photoOnScrim.copy(alpha = 0.55f) else primaryLine.copy(alpha = 0.85f),
                            start = p1,
                            end = p2,
                            strokeWidth = if (dashed) thinStroke else activeStroke,
                            pathEffect = if (dashed) dashEffect else null
                        )
                    }

                    // Axis connector line
                    drawLine(
                        color = primaryLine,
                        start = startPt,
                        end = endPt,
                        strokeWidth = activeStroke
                    )

                    // Start (+) handle
                    drawCircle(color = photoScrim.copy(alpha = 0.9f), radius = centerRadius, center = startPt)
                    drawCircle(color = primaryLine, radius = centerRadius, center = startPt, style = Stroke(width = activeStroke))
                    val cross = with(density) { 4.dp.toPx() }
                    drawLine(photoOnScrim, Offset(startPt.x - cross, startPt.y), Offset(startPt.x + cross, startPt.y), activeStroke, StrokeCap.Round)
                    drawLine(photoOnScrim, Offset(startPt.x, startPt.y - cross), Offset(startPt.x, startPt.y + cross), activeStroke, StrokeCap.Round)

                    // Midpoint grip
                    drawCircle(color = photoScrim.copy(alpha = 0.9f), radius = knobRadius, center = midPt)
                    drawCircle(color = photoOnScrim, radius = knobRadius, center = midPt, style = Stroke(width = thinStroke))

                    // End (-) handle
                    drawCircle(color = photoScrim.copy(alpha = 0.9f), radius = centerRadius, center = endPt)
                    drawCircle(color = rubyColor, radius = centerRadius, center = endPt, style = Stroke(width = activeStroke))
                    drawLine(photoOnScrim, Offset(endPt.x - cross, endPt.y), Offset(endPt.x + cross, endPt.y), activeStroke, StrokeCap.Round)
                }

                (activeTool == MaskToolMode.BRUSH || activeTool == MaskToolMode.ERASER) &&
                    liveBrushPoints.isNotEmpty() -> {
                    val brushRadiusPx = (brushSettings.size * unitPx)
                        .coerceAtLeast(with(density) { 8.dp.toPx() })
                    val innerFeatherPx = brushRadiusPx * (1f - brushSettings.feather * 0.90f).coerceIn(0.08f, 0.95f)
                    val isEraser = activeTool == MaskToolMode.ERASER
                    val strokeColor = if (isEraser) eraserColor else rubyColor

                    val screenPts = liveBrushPoints.map { pt ->
                        val (px, py) = HealingEngine.imageUvToScreen(
                            pt.x, pt.y, canvasW, canvasH, displayedImageAspect,
                            viewport.scale, viewport.panX, viewport.panY
                        )
                        Offset(px, py)
                    }
                    if (screenPts.size >= 2) {
                        val path = Path().apply {
                            moveTo(screenPts.first().x, screenPts.first().y)
                            for (i in 1 until screenPts.size) {
                                lineTo(screenPts[i].x, screenPts[i].y)
                            }
                        }
                        drawPath(
                            path = path,
                            color = strokeColor.copy(alpha = (0.34f * brushSettings.opacity).coerceIn(0.14f, 0.48f)),
                            style = Stroke(
                                width = brushRadiusPx * 2f,
                                cap = StrokeCap.Round,
                                join = StrokeJoin.Round
                            )
                        )
                    } else {
                        drawCircle(
                            color = strokeColor.copy(alpha = (0.34f * brushSettings.opacity).coerceIn(0.14f, 0.48f)),
                            radius = brushRadiusPx,
                            center = screenPts.first()
                        )
                    }

                    // Live brush cursor reticle at latest touch point
                    val tip = screenPts.last()
                    drawCircle(
                        color = photoScrim.copy(alpha = 0.6f),
                        radius = brushRadiusPx + 1.5f,
                        center = tip,
                        style = Stroke(width = activeStroke + 1.5f)
                    )
                    drawCircle(
                        color = if (isEraser) eraserColor else photoOnScrim,
                        radius = brushRadiusPx,
                        center = tip,
                        style = Stroke(width = activeStroke)
                    )
                    drawCircle(
                        color = strokeColor.copy(alpha = 0.85f),
                        radius = innerFeatherPx,
                        center = tip,
                        style = Stroke(width = thinStroke, pathEffect = dashEffect)
                    )
                }

                activeTool == MaskToolMode.COLOR_RANGE && activeComponent is MaskComponent.ColorRange -> {
                    val cr = activeComponent.sanitized()
                    val (sx, sy) = HealingEngine.imageUvToScreen(
                        cr.sampleX, cr.sampleY, canvasW, canvasH, displayedImageAspect,
                        viewport.scale, viewport.panX, viewport.panY
                    )
                    val samplePos = Offset(sx, sy)
                    val swatch = Color(
                        red = MaskEngine.linearChannelToSrgb(cr.targetR).coerceIn(0f, 1f),
                        green = MaskEngine.linearChannelToSrgb(cr.targetG).coerceIn(0f, 1f),
                        blue = MaskEngine.linearChannelToSrgb(cr.targetB).coerceIn(0f, 1f),
                        alpha = 1f
                    )
                    val ringColor = if (cr.inverted) rubyColor else accent
                    val reticleRadius = with(density) { if (isPickingColor) 16.dp.toPx() else 12.dp.toPx() }
                    val crossArm = with(density) { 6.dp.toPx() }

                    // Sample target crosshair
                    drawCircle(color = photoScrim.copy(alpha = 0.88f), radius = reticleRadius + 2f, center = samplePos)
                    drawCircle(
                        color = swatch,
                        radius = reticleRadius,
                        center = samplePos,
                        style = Stroke(width = with(density) { 4.dp.toPx() })
                    )
                    drawCircle(
                        color = ringColor,
                        radius = reticleRadius + 2f,
                        center = samplePos,
                        style = Stroke(width = activeStroke)
                    )
                    drawLine(
                        color = photoOnScrim,
                        start = Offset(samplePos.x - crossArm, samplePos.y),
                        end = Offset(samplePos.x + crossArm, samplePos.y),
                        strokeWidth = thinStroke
                    )
                    drawLine(
                        color = photoOnScrim,
                        start = Offset(samplePos.x, samplePos.y - crossArm),
                        end = Offset(samplePos.x, samplePos.y + crossArm),
                        strokeWidth = thinStroke
                    )

                    // Elevated color swatch loupe above finger while actively sampling
                    if (isPickingColor) {
                        val loupeOffsetY = with(density) { 54.dp.toPx() }
                        val loupeCenter = Offset(
                            x = samplePos.x.coerceIn(48f, canvasW - 48f),
                            y = (samplePos.y - loupeOffsetY).coerceAtLeast(48f)
                        )
                        val loupeRadius = with(density) { 22.dp.toPx() }
                        drawCircle(color = photoScrim.copy(alpha = 0.94f), radius = loupeRadius + 4f, center = loupeCenter)
                        drawCircle(color = swatch, radius = loupeRadius, center = loupeCenter)
                        drawCircle(
                            color = photoOnScrim,
                            radius = loupeRadius,
                            center = loupeCenter,
                            style = Stroke(width = activeStroke)
                        )
                    }
                }

                activeTool == MaskToolMode.LASSO -> {
                    val lassoComp = activeComponent as? MaskComponent.Lasso
                    val primaryLine = if (lassoComp?.inverted == true) rubyColor else accent
                    val isDraggingFreehand = liveLassoPoints.isNotEmpty()
                    val isPolyDraft = lassoDraftPoints.isNotEmpty()
                    val displayPts = when {
                        isDraggingFreehand -> liveLassoPoints
                        isPolyDraft -> lassoDraftPoints
                        lassoComp != null && lassoComp.points.isNotEmpty() -> lassoComp.points
                        else -> emptyList()
                    }
                    val shouldClose = !isDraggingFreehand && !isPolyDraft && displayPts.size >= 3

                    if (displayPts.isNotEmpty()) {
                        val screenPts = displayPts.map { pt ->
                            val (px, py) = HealingEngine.imageUvToScreen(
                                pt.x, pt.y, canvasW, canvasH, displayedImageAspect,
                                viewport.scale, viewport.panX, viewport.panY
                            )
                            Offset(px, py)
                        }
                        if (screenPts.size >= 2) {
                            val path = Path().apply {
                                moveTo(screenPts.first().x, screenPts.first().y)
                                for (i in 1 until screenPts.size) {
                                    lineTo(screenPts[i].x, screenPts[i].y)
                                }
                                if (shouldClose || (isDraggingFreehand && screenPts.size >= 3)) {
                                    close()
                                }
                            }
                            if (shouldClose || (isDraggingFreehand && screenPts.size >= 3)) {
                                drawPath(
                                    path = path,
                                    color = primaryLine.copy(alpha = 0.14f)
                                )
                            }
                            drawPath(
                                path = path,
                                color = photoScrim.copy(alpha = 0.65f),
                                style = Stroke(width = activeStroke + 1.5f, cap = StrokeCap.Round, join = StrokeJoin.Round)
                            )
                            drawPath(
                                path = path,
                                color = primaryLine,
                                style = Stroke(
                                    width = activeStroke,
                                    cap = StrokeCap.Round,
                                    join = StrokeJoin.Round,
                                    pathEffect = if (isDraggingFreehand || isPolyDraft) dashEffect else null
                                )
                            )
                        }
                        if (isPolyDraft) {
                            screenPts.forEachIndexed { idx, pt ->
                                val isCloseTarget = idx == 0 && screenPts.size >= SelectionMaskEngine.MIN_LASSO_POINTS
                                val r = if (isCloseTarget) centerRadius else knobRadius * 0.85f
                                drawCircle(color = photoScrim.copy(alpha = 0.9f), radius = r, center = pt)
                                drawCircle(
                                    color = if (isCloseTarget) warningColor else primaryLine,
                                    radius = r,
                                    center = pt,
                                    style = Stroke(width = activeStroke)
                                )
                            }
                        }
                    }
                }

                activeTool == MaskToolMode.SHAPE && activeComponent is MaskComponent.Shape -> {
                    val s = activeComponent.sanitized()
                    val (cx, cy) = HealingEngine.imageUvToScreen(
                        s.centerX, s.centerY, canvasW, canvasH, displayedImageAspect,
                        viewport.scale, viewport.panX, viewport.panY
                    )
                    val center = Offset(cx, cy)
                    val hwPx = s.halfWidth * unitPx
                    val hhPx = s.halfHeight * unitPx
                    val innerScale = (1f - s.feather * 0.85f).coerceIn(0.08f, 0.98f)
                    val primaryLine = if (s.inverted) rubyColor else accent

                    rotate(degrees = s.rotationDeg, pivot = center) {
                        if (s.shapeKind == MaskShapeKind.ELLIPSE) {
                            drawOval(
                                color = photoScrim.copy(alpha = 0.65f),
                                topLeft = Offset(cx - hwPx, cy - hhPx),
                                size = Size(hwPx * 2f, hhPx * 2f),
                                style = Stroke(width = activeStroke + 1.5f)
                            )
                            drawOval(
                                color = primaryLine,
                                topLeft = Offset(cx - hwPx, cy - hhPx),
                                size = Size(hwPx * 2f, hhPx * 2f),
                                style = Stroke(width = activeStroke)
                            )
                            if (s.feather > 0.02f) {
                                val ihw = hwPx * innerScale
                                val ihh = hhPx * innerScale
                                drawOval(
                                    color = photoOnScrim.copy(alpha = 0.72f),
                                    topLeft = Offset(cx - ihw, cy - ihh),
                                    size = Size(ihw * 2f, ihh * 2f),
                                    style = Stroke(width = thinStroke, pathEffect = dashEffect)
                                )
                            }
                        } else {
                            drawRect(
                                color = photoScrim.copy(alpha = 0.65f),
                                topLeft = Offset(cx - hwPx, cy - hhPx),
                                size = Size(hwPx * 2f, hhPx * 2f),
                                style = Stroke(width = activeStroke + 1.5f)
                            )
                            drawRect(
                                color = primaryLine,
                                topLeft = Offset(cx - hwPx, cy - hhPx),
                                size = Size(hwPx * 2f, hhPx * 2f),
                                style = Stroke(width = activeStroke)
                            )
                            if (s.feather > 0.02f) {
                                val ihw = hwPx * innerScale
                                val ihh = hhPx * innerScale
                                drawRect(
                                    color = photoOnScrim.copy(alpha = 0.72f),
                                    topLeft = Offset(cx - ihw, cy - ihh),
                                    size = Size(ihw * 2f, ihh * 2f),
                                    style = Stroke(width = thinStroke, pathEffect = dashEffect)
                                )
                            }
                        }

                        val topH = Offset(cx, cy - hhPx)
                        val rotKnob = Offset(cx, cy - hhPx - rotateStemPx)
                        drawLine(
                            color = photoOnScrim.copy(alpha = 0.85f),
                            start = topH,
                            end = rotKnob,
                            strokeWidth = thinStroke
                        )
                        drawCircle(color = photoScrim.copy(alpha = 0.88f), radius = knobRadius, center = rotKnob)
                        drawCircle(color = warningColor, radius = knobRadius, center = rotKnob, style = Stroke(width = activeStroke))

                        listOf(Offset(cx + hwPx, cy), Offset(cx - hwPx, cy)).forEach { pt ->
                            drawCircle(color = photoScrim.copy(alpha = 0.9f), radius = knobRadius, center = pt)
                            drawCircle(
                                color = if (activeHandle == MaskHandleAction.SHAPE_HALF_W) photoOnScrim else primaryLine,
                                radius = knobRadius,
                                center = pt,
                                style = Stroke(width = activeStroke)
                            )
                        }
                        listOf(Offset(cx, cy + hhPx), Offset(cx, cy - hhPx)).forEach { pt ->
                            drawCircle(color = photoScrim.copy(alpha = 0.9f), radius = knobRadius, center = pt)
                            drawCircle(
                                color = if (activeHandle == MaskHandleAction.SHAPE_HALF_H) photoOnScrim else primaryLine,
                                radius = knobRadius,
                                center = pt,
                                style = Stroke(width = activeStroke)
                            )
                        }
                    }

                    drawCircle(color = photoScrim.copy(alpha = 0.88f), radius = centerRadius, center = center)
                    drawCircle(color = primaryLine, radius = centerRadius, center = center, style = Stroke(width = activeStroke))
                    drawCircle(color = photoOnScrim, radius = with(density) { 2.5.dp.toPx() }, center = center)
                }

                activeTool == MaskToolMode.MAGIC_WAND && activeComponent is MaskComponent.MagicWand &&
                    !activeComponent.needsGeneration -> {
                    val w = activeComponent.sanitized()
                    val (sx, sy) = HealingEngine.imageUvToScreen(
                        w.seedX, w.seedY, canvasW, canvasH, displayedImageAspect,
                        viewport.scale, viewport.panX, viewport.panY
                    )
                    val seedPos = Offset(sx, sy)
                    val ringColor = if (w.inverted) rubyColor else studioColors.maskCyan
                    val reticleRadius = with(density) { 12.dp.toPx() }
                    val crossArm = with(density) { 6.dp.toPx() }
                    drawCircle(color = photoScrim.copy(alpha = 0.88f), radius = reticleRadius + 2f, center = seedPos)
                    drawCircle(
                        color = ringColor,
                        radius = reticleRadius,
                        center = seedPos,
                        style = Stroke(width = activeStroke)
                    )
                    drawLine(
                        color = photoOnScrim,
                        start = Offset(seedPos.x - crossArm, seedPos.y),
                        end = Offset(seedPos.x + crossArm, seedPos.y),
                        strokeWidth = thinStroke
                    )
                    drawLine(
                        color = photoOnScrim,
                        start = Offset(seedPos.x, seedPos.y - crossArm),
                        end = Offset(seedPos.x, seedPos.y + crossArm),
                        strokeWidth = thinStroke
                    )
                }
            }
        }
    }
}
