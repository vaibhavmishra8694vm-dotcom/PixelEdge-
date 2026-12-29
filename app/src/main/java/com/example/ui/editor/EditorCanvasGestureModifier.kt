package com.example.ui.editor

import android.os.SystemClock
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.runtime.State
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.unit.IntSize
import com.example.core.graph.EditNodeId
import com.example.core.imaging.MaskToolMode
import com.example.core.imaging.StudioLookCatalog
import com.example.core.imaging.StudioLookEngine
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Unified conflict-free pointer gesture modifier for the full-screen darkroom canvas:
 * - Two-finger pinch/pan always zooms & pans seamlessly without touching parameters.
 * - Single-finger drag in [EditorInteractionMode.TUNE] at 1x zoom locks dominant axis:
 *   vertical selects active tool parameters (with haptic ticks), horizontal tunes live value.
 * - Single-finger drag when zoomed or in [EditorInteractionMode.INSPECT] pans smoothly.
 * - Double-tap cleanly toggles 1x <-> 2.5x zoom without interfering with drag gestures.
 */
fun Modifier.studioCanvasGestures(
    gestureKey: Any,
    latestState: State<EditorUiState>,
    latestCanvasSize: State<IntSize>,
    axisSlopPx: Float,
    verticalStepPx: Float,
    doubleTapSlopPx: Float,
    haptic: HapticFeedback,
    maxHorizontalSweepWidthPx: Float = 0f,
    onViewportChanged: (CanvasViewportState) -> Unit,
    onGestureStarted: (GestureAxisLock) -> Unit,
    onGestureEnded: () -> Unit,
    onSelectParamIndex: (Int) -> Unit,
    onApplyParamValue: (Float) -> Unit,
    onSelectMaskRefinementParam: (Int) -> Unit = {},
    onApplyMaskRefinementValue: (Float) -> Unit = {},
    onStepLookIndex: (Int) -> Unit = {},
    onApplyLookStrength: (Float) -> Unit = {},
    onHoldCompareChanged: (Boolean) -> Unit = {}
): Modifier = pointerInput(gestureKey) {
    var lastTapTimeMs = 0L
    var lastTapPos = Offset.Zero

    coroutineScope {
        val gestureScope = this
        awaitEachGesture {
            val firstDown = awaitFirstDown(requireUnconsumed = false)
            if (firstDown.isConsumed) return@awaitEachGesture
            val downPos = firstDown.position
            var prevPos = downPos
            var totalDx = 0f
            var totalDy = 0f
            var axisLock = GestureAxisLock.NONE
            var isMultiTouch = false
            var didPan = false
            var liveParamIndex = 0
            var dragStartParamIndex = 0
            var dragStartValue = 0f
            var dragStartDx = 0f
            var dragStartDy = 0f
            var lastAppliedValue = 0f
            var lockedSpec: AdjustableParamSpec? = null
            var gestureActive = false

            val initialSnapshot = latestState.value
            val initialGraph = initialSnapshot.historyState.currentGraph
            val initialNodeKind = initialGraph.findNode(initialSnapshot.selectedNodeId ?: EditNodeId(""))?.kind
                ?: initialGraph.nodes.firstOrNull()?.kind
            val longPressAllowed = EditorGestureEngine.shouldAllowLongPressCompare(
                isMaskEditingMode = initialSnapshot.isMaskEditingMode,
                isComparingSnapshot = initialSnapshot.isComparingSnapshot,
                isGeneratingSmartMask = initialSnapshot.isGeneratingSmartMask,
                isAiRestoreRunning = initialSnapshot.aiRestoreState.isRunning,
                interactionMode = initialSnapshot.interactionMode,
                selectedNodeKind = initialNodeKind
            )
            val longPressTracker = EditorGestureEngine.LongPressCompareTracker(
                delayMs = EditorGestureEngine.LONG_PRESS_COMPARE_DELAY_MS,
                slopPx = axisSlopPx
            )
            val downTimeMs = SystemClock.uptimeMillis()
            longPressTracker.onDown(downPos.x, downPos.y, downTimeMs, longPressAllowed)
            var longPressTriggered = false
            val longPressJob: Job? = if (longPressAllowed) {
                gestureScope.launch {
                    delay(EditorGestureEngine.LONG_PRESS_COMPARE_DELAY_MS)
                    if (longPressTracker.onCheckTimer(SystemClock.uptimeMillis())) {
                        longPressTriggered = true
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onHoldCompareChanged(true)
                    }
                }
            } else {
                null
            }

            try {
                while (true) {
                    val event = awaitPointerEvent()
                    val pressed = event.changes.filter { it.pressed }
                    if (pressed.isEmpty()) break

                    val snapshot = latestState.value
                    val size = latestCanvasSize.value

                    if (pressed.size >= 2) {
                        longPressJob?.cancel()
                        if (longPressTracker.onMultiTouch()) {
                            onHoldCompareChanged(false)
                        }
                        if (!isMultiTouch) {
                            isMultiTouch = true
                            if (gestureActive) {
                                axisLock = GestureAxisLock.NONE
                                lockedSpec = null
                                gestureActive = false
                                onGestureEnded()
                            }
                        }
                        if (event.changes.none { it.isConsumed }) {
                            val zoom = event.calculateZoom()
                            val pan = event.calculatePan()
                            if (zoom != 1f || pan != Offset.Zero) {
                                val nextViewport = EditorGestureEngine.computeClampedViewport(
                                    current = snapshot.viewport,
                                    zoomFactor = zoom,
                                    panDeltaX = pan.x,
                                    panDeltaY = pan.y,
                                    canvasWidthPx = size.width.toFloat(),
                                    canvasHeightPx = size.height.toFloat()
                                )
                                onViewportChanged(nextViewport)
                            }
                            event.changes.forEach { if (it.positionChanged()) it.consume() }
                        }
                        continue
                    }

                    if (isMultiTouch) {
                        prevPos = pressed.first().position
                        event.changes.forEach { if (it.positionChanged()) it.consume() }
                        continue
                    }

                    val change = pressed.first()
                    val delta = change.position - prevPos
                    prevPos = change.position
                    if (delta == Offset.Zero) continue

                    totalDx += delta.x
                    totalDy += delta.y

                    if (longPressTracker.isHoldingOriginal) {
                        // Keep showing Original without accidentally dragging sliders or panning.
                        change.consume()
                        continue
                    }
                    if (totalDx * totalDx + totalDy * totalDy > axisSlopPx * axisSlopPx) {
                        longPressJob?.cancel()
                        longPressTracker.onMove(change.position.x, change.position.y)
                    }

                    val singleFingerPan = EditorGestureEngine.shouldSingleFingerPan(
                        interactionMode = snapshot.interactionMode,
                        viewport = snapshot.viewport
                    )

                    if (singleFingerPan) {
                        if (didPan || totalDx * totalDx + totalDy * totalDy > axisSlopPx * axisSlopPx) {
                            didPan = true
                            val nextViewport = EditorGestureEngine.computeClampedViewport(
                                current = snapshot.viewport,
                                zoomFactor = 1f,
                                panDeltaX = delta.x,
                                panDeltaY = delta.y,
                                canvasWidthPx = size.width.toFloat(),
                                canvasHeightPx = size.height.toFloat()
                            )
                            onViewportChanged(nextViewport)
                            change.consume()
                        }
                        continue
                    }

                    val isRefineSwipeMode = snapshot.isMaskEditingMode && snapshot.activeMaskTool == MaskToolMode.REFINE
                    val graph = snapshot.historyState.currentGraph
                    val node = graph.findNode(snapshot.selectedNodeId ?: EditNodeId(""))
                        ?: graph.nodes.firstOrNull()
                    val hasPortraitManual = node?.kind == com.example.core.graph.EditNodeKind.PORTRAIT_RETOUCH &&
                        com.example.core.imaging.PortraitRetouchParams.fromNode(node).useManualRegion
                    val swipeAllowed = EditorGestureEngine.canStartParameterSwipe(
                        isMaskEditingMode = snapshot.isMaskEditingMode,
                        activeMaskTool = snapshot.activeMaskTool,
                        isLooksMode = snapshot.isLooksMode,
                        interactionMode = snapshot.interactionMode,
                        selectedNodeKind = node?.kind,
                        activeToolId = snapshot.activeToolId,
                        showCropFrameOverlay = snapshot.showCropFrameOverlay,
                        hasPortraitManualRegion = hasPortraitManual
                    )
                    if (!swipeAllowed) continue

                    val isLooksSwipeMode = !snapshot.isMaskEditingMode && snapshot.isLooksMode
                    if (isLooksSwipeMode) {
                        val visibleLooks = StudioLookCatalog.filterLooks(
                            category = snapshot.selectedLookCategory,
                            customPresets = snapshot.customPresets,
                            favoriteIds = snapshot.favoriteLookIds,
                            recentIds = snapshot.recentLookIds
                        )
                        val totalLookOptions = visibleLooks.size + 1 // 0 = Original/Neutral, 1..N = Looks
                        val activeLook = graph.activeLook

                        if (axisLock == GestureAxisLock.NONE) {
                            val nextLock = EditorGestureEngine.determineAxisLock(
                                dx = totalDx,
                                dy = totalDy,
                                slopPx = axisSlopPx
                            )
                            if (nextLock != GestureAxisLock.NONE) {
                                axisLock = nextLock
                                dragStartParamIndex = if (activeLook == null) {
                                    0
                                } else {
                                    (visibleLooks.indexOfFirst { it.id == activeLook.lookId }.takeIf { it >= 0 }?.plus(1)) ?: 0
                                }
                                liveParamIndex = dragStartParamIndex
                                lockedSpec = EditorGestureEngine.LOOK_STRENGTH_SPEC
                                dragStartValue = activeLook?.strength ?: StudioLookEngine.DEFAULT_LOOK_STRENGTH
                                lastAppliedValue = dragStartValue
                                dragStartDx = totalDx
                                dragStartDy = totalDy
                                gestureActive = true
                                onGestureStarted(axisLock)
                                change.consume()
                            }
                            continue
                        }

                        when (axisLock) {
                            GestureAxisLock.VERTICAL_SELECT -> {
                                val nextIndex = EditorGestureEngine.selectIndexFromTotalDelta(
                                    startIndex = dragStartParamIndex,
                                    paramCount = totalLookOptions,
                                    totalDyPx = totalDy - dragStartDy,
                                    stepThresholdPx = verticalStepPx
                                )
                                if (nextIndex != liveParamIndex) {
                                    liveParamIndex = nextIndex
                                    onStepLookIndex(nextIndex)
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                }
                                change.consume()
                            }
                            GestureAxisLock.HORIZONTAL_ADJUST -> {
                                val spec = EditorGestureEngine.LOOK_STRENGTH_SPEC
                                val sweepWidth = EditorGestureEngine.effectiveHorizontalSweepCanvasWidth(
                                    canvasWidthPx = size.width.toFloat(),
                                    maxReferenceWidthPx = maxHorizontalSweepWidthPx
                                )
                                val nextVal = EditorGestureEngine.computeHorizontalValue(
                                    startValue = dragStartValue,
                                    totalDxPx = totalDx - dragStartDx,
                                    canvasWidthPx = sweepWidth,
                                    spec = spec,
                                    sweepFraction = EditorGestureEngine.HORIZONTAL_SWEEP_FACTOR
                                )
                                if (EditorGestureEngine.crossedDefaultValue(lastAppliedValue, nextVal, spec) ||
                                    (lastAppliedValue > 0.01f && nextVal <= 0.01f)
                                ) {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                }
                                lastAppliedValue = nextVal
                                onApplyLookStrength(nextVal)
                                change.consume()
                            }
                            GestureAxisLock.NONE -> Unit
                        }
                        continue
                    }

                    val params = if (isRefineSwipeMode) {
                        EditorGestureEngine.maskRefinementParams()
                    } else {
                        node?.let {
                            EditorGestureEngine.paramsForNode(
                                node = it,
                                curveChannel = snapshot.selectedCurveChannel,
                                wheelZone = snapshot.selectedColorWheelZone,
                                hslBand = snapshot.selectedHslBand,
                                selectivePointIndex = snapshot.selectedSelectivePointIndex,
                                activeToolId = snapshot.activeToolId
                            )
                        }.orEmpty()
                    }
                    if (node == null || params.isEmpty()) continue

                    if (axisLock == GestureAxisLock.NONE) {
                        val nextLock = EditorGestureEngine.determineAxisLock(
                            dx = totalDx,
                            dy = totalDy,
                            slopPx = axisSlopPx
                        )
                        if (nextLock != GestureAxisLock.NONE) {
                            axisLock = nextLock
                            val rawIdx = if (isRefineSwipeMode) snapshot.activeMaskRefinementParamIndex else snapshot.selectedParamIndex
                            dragStartParamIndex = rawIdx.coerceIn(0, params.lastIndex)
                            liveParamIndex = dragStartParamIndex
                            val spec = params[liveParamIndex]
                            lockedSpec = spec
                            dragStartValue = EditorGestureEngine.readParamValue(
                                node = node,
                                spec = spec,
                                curveChannel = snapshot.selectedCurveChannel,
                                selectivePointIndex = snapshot.selectedSelectivePointIndex
                            )
                            lastAppliedValue = dragStartValue
                            dragStartDx = totalDx
                            dragStartDy = totalDy
                            gestureActive = true
                            onGestureStarted(axisLock)
                            change.consume()
                        }
                        continue
                    }

                    when (axisLock) {
                        GestureAxisLock.VERTICAL_SELECT -> {
                            val nextIndex = EditorGestureEngine.selectIndexFromTotalDelta(
                                startIndex = dragStartParamIndex,
                                paramCount = params.size,
                                totalDyPx = totalDy - dragStartDy,
                                stepThresholdPx = verticalStepPx
                            )
                            if (nextIndex != liveParamIndex) {
                                liveParamIndex = nextIndex
                                if (isRefineSwipeMode) {
                                    onSelectMaskRefinementParam(nextIndex)
                                } else {
                                    onSelectParamIndex(nextIndex)
                                }
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            }
                            change.consume()
                        }
                        GestureAxisLock.HORIZONTAL_ADJUST -> {
                            val spec = lockedSpec ?: params[liveParamIndex.coerceIn(0, params.lastIndex)]
                            val sweepWidth = EditorGestureEngine.effectiveHorizontalSweepCanvasWidth(
                                canvasWidthPx = size.width.toFloat(),
                                maxReferenceWidthPx = maxHorizontalSweepWidthPx
                            )
                            val nextVal = EditorGestureEngine.computeHorizontalValue(
                                startValue = dragStartValue,
                                totalDxPx = totalDx - dragStartDx,
                                canvasWidthPx = sweepWidth,
                                spec = spec,
                                sweepFraction = EditorGestureEngine.HORIZONTAL_SWEEP_FACTOR
                            )
                            if (kotlin.math.abs(nextVal - lastAppliedValue) <= (spec.max - spec.min) * 0.0002f) {
                                change.consume()
                                continue
                            }
                            if (EditorGestureEngine.crossedDefaultValue(lastAppliedValue, nextVal, spec)) {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            }
                            lastAppliedValue = nextVal
                            if (isRefineSwipeMode) {
                                onApplyMaskRefinementValue(nextVal)
                            } else {
                                onApplyParamValue(nextVal)
                            }
                            change.consume()
                        }
                        GestureAxisLock.NONE -> Unit
                    }
                }

                if (gestureActive) {
                    gestureActive = false
                    axisLock = GestureAxisLock.NONE
                    lockedSpec = null
                    onGestureEnded()
                } else if (!isMultiTouch && !didPan && !longPressTriggered) {
                    val now = SystemClock.uptimeMillis()
                    val tapDist = (downPos - lastTapPos).getDistance()
                    if (now - lastTapTimeMs in 40L..290L && tapDist <= doubleTapSlopPx) {
                        lastTapTimeMs = 0L
                        val toggled = EditorGestureEngine.toggleDoubleTapZoom(latestState.value.viewport)
                        onViewportChanged(toggled)
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    } else {
                        lastTapTimeMs = now
                        lastTapPos = downPos
                    }
                }
            } finally {
                longPressJob?.cancel()
                if (gestureActive) {
                    gestureActive = false
                    axisLock = GestureAxisLock.NONE
                    lockedSpec = null
                    onGestureEnded()
                }
                if (longPressTracker.onRelease() || longPressTriggered) {
                    onHoldCompareChanged(false)
                }
            }
        }
    }
}
