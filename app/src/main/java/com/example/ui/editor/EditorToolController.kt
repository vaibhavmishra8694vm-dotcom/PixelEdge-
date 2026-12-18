package com.example.ui.editor

import android.graphics.Bitmap
import com.example.core.common.MonotonicGeneration
import com.example.core.common.ResourceLeaseManager
import com.example.core.graph.EditGraph
import com.example.core.graph.EditGraphHistoryManager
import com.example.core.graph.EditNodeId
import com.example.core.graph.EditNodeKind
import com.example.core.imaging.AutoToneAnalyzer
import com.example.core.imaging.AutoWhiteBalanceSuggestion
import com.example.core.imaging.ColorGradingEngine
import com.example.core.imaging.CropAspectRatio
import com.example.core.imaging.GeometryTransformEngine
import com.example.core.imaging.GeometryTransformParams
import com.example.core.imaging.HealMode
import com.example.core.imaging.HealStroke
import com.example.core.imaging.HealingEngine
import com.example.core.imaging.HealingNodeParams
import com.example.core.imaging.LuminanceHistogram
import com.example.core.imaging.MaskEngine
import com.example.core.imaging.NormalizedCropRect
import com.example.core.imaging.SelectiveControlPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Coordinates interactive canvas tools for curves, geometry/crop, spot healing,
 * selective U-Points, and hardware-accelerated auto analysis caches.
 */
internal class EditorToolController(
    private val scope: CoroutineScope,
    private val uiState: MutableStateFlow<EditorUiState>,
    private val effects: MutableSharedFlow<EditorEffect>,
    private val stateStore: EditorSavedStateStore,
    private val historyManager: EditGraphHistoryManager,
    private val proxyBitmapLeases: ResourceLeaseManager<Bitmap>,
    private val syncHistoryToUiState: (scheduleAutoSave: Boolean) -> Unit
) {
    var cachedHistogram: LuminanceHistogram? = null
        private set
    var cachedAutoWb: AutoWhiteBalanceSuggestion? = null
        private set
    private var cachedAutoStraightenDeg: Float? = null

    private val autoAnalyzeGen = MonotonicGeneration()
    private var autoAnalyzeJob: Job? = null

    private val healGen = MonotonicGeneration()
    private var healJob: Job? = null

    fun clearAllCaches() {
        cachedHistogram = null
        cachedAutoWb = null
        cachedAutoStraightenDeg = null
    }

    fun clearLowMemoryCaches(includeCritical: Boolean) {
        cachedAutoStraightenDeg = null
        if (includeCritical) {
            cachedHistogram = null
            cachedAutoWb = null
        }
    }

    fun cancelJobs() {
        autoAnalyzeGen.advance()
        healGen.advance()
        autoAnalyzeJob?.cancel()
        healJob?.cancel()
        autoAnalyzeJob = null
        healJob = null
    }

    fun updateBaselineAnalysis(
        histogram: LuminanceHistogram,
        wbSuggestion: AutoWhiteBalanceSuggestion
    ) {
        cachedHistogram = histogram
        cachedAutoWb = wbSuggestion
    }

    fun upsertActiveCurvePoint(x: Float, y: Float) {
        val state = uiState.value
        val graph = state.historyState.currentGraph
        val node = graph.findNode(state.selectedNodeId ?: EditNodeId(""))
            ?.takeIf { it.kind == EditNodeKind.CURVE }
            ?: graph.nodes.firstOrNull { it.kind == EditNodeKind.CURVE }
            ?: return
        val (nextGraph, activeIdx) = EditorGraphMutations.upsertCurvePoint(
            graph = graph,
            node = node,
            channel = state.selectedCurveChannel,
            x = x,
            y = y
        )
        stateStore.saveSelectedParamIndex(activeIdx)
        historyManager.commit(
            nextGraph,
            actionLabel = "Curve ${state.selectedCurveChannel.displayName}",
            coalesceSameAction = true
        )
        uiState.update {
            it.copy(
                selectedParamIndex = activeIdx,
                gestureOverlay = it.gestureOverlay.copy(showParamHud = true, hasInteractedWithGesture = true)
            )
        }
        syncHistoryToUiState(true)
    }

    fun removeActiveCurvePoint(index: Int) {
        val state = uiState.value
        val graph = state.historyState.currentGraph
        val node = graph.findNode(state.selectedNodeId ?: EditNodeId(""))
            ?.takeIf { it.kind == EditNodeKind.CURVE }
            ?: return
        val nextGraph = EditorGraphMutations.removeCurvePoint(graph, node, state.selectedCurveChannel, index)
        historyManager.commit(nextGraph, actionLabel = "Remove Curve Knot")
        syncHistoryToUiState(true)
    }

    fun resetActiveCurveChannel() {
        val state = uiState.value
        val graph = state.historyState.currentGraph
        val node = graph.findNode(state.selectedNodeId ?: EditNodeId(""))
            ?.takeIf { it.kind == EditNodeKind.CURVE }
            ?: return
        val nextGraph = EditorGraphMutations.resetCurveChannel(graph, node.id, state.selectedCurveChannel)
        historyManager.commit(nextGraph, actionLabel = "Reset ${state.selectedCurveChannel.displayName} Curve")
        syncHistoryToUiState(true)
        uiState.update { it.copy(gestureOverlay = it.gestureOverlay.copy(showParamHud = true)) }
    }

    fun updateCropRect(rect: NormalizedCropRect) {
        mutateActiveGeometry(actionLabel = "Crop Frame", coalesce = true) { current ->
            current.copy(cropRect = rect.sanitized())
        }
    }

    fun selectCropAspectRatio(ratio: CropAspectRatio) {
        val (srcW, srcH) = currentSourceDimensions()
        mutateActiveGeometry(actionLabel = "Aspect ${ratio.displayName}", coalesce = false) { current ->
            val orientedAsp = GeometryTransformEngine.computeOrientedAspect(srcW, srcH, current.rotationQuarterTurns)
            val nextSwapped = if (ratio == CropAspectRatio.FREE || ratio == CropAspectRatio.SQUARE_1_1) {
                false
            } else {
                current.aspectSwapped
            }
            val fitted = GeometryTransformEngine.fitCropToAspectRatio(
                current = current.cropRect,
                aspectRatio = ratio,
                swapped = nextSwapped,
                orientedAspect = orientedAsp
            )
            current.copy(cropRect = fitted, aspectRatio = ratio, aspectSwapped = nextSwapped)
        }
    }

    fun swapCropAspectOrientation() {
        val (srcW, srcH) = currentSourceDimensions()
        mutateActiveGeometry(actionLabel = "Swap Crop Orientation", coalesce = false) { current ->
            if (current.aspectRatio == CropAspectRatio.FREE || current.aspectRatio == CropAspectRatio.SQUARE_1_1) {
                current
            } else {
                val nextSwapped = !current.aspectSwapped
                val orientedAsp = GeometryTransformEngine.computeOrientedAspect(srcW, srcH, current.rotationQuarterTurns)
                val fitted = GeometryTransformEngine.fitCropToAspectRatio(
                    current = current.cropRect,
                    aspectRatio = current.aspectRatio,
                    swapped = nextSwapped,
                    orientedAspect = orientedAsp
                )
                current.copy(cropRect = fitted, aspectSwapped = nextSwapped)
            }
        }
    }

    fun rotateGeometry90() {
        val (srcW, srcH) = currentSourceDimensions()
        mutateActiveGeometry(actionLabel = "Rotate 90°", coalesce = false) { current ->
            val nextTurns = (current.rotationQuarterTurns + 1) % 4
            val orientedAsp = GeometryTransformEngine.computeOrientedAspect(srcW, srcH, nextTurns)
            val nextRect = if (current.aspectRatio == CropAspectRatio.FREE) {
                current.cropRect
            } else {
                GeometryTransformEngine.fitCropToAspectRatio(
                    current = current.cropRect,
                    aspectRatio = current.aspectRatio,
                    swapped = current.aspectSwapped,
                    orientedAspect = orientedAsp
                )
            }
            current.copy(rotationQuarterTurns = nextTurns, cropRect = nextRect)
        }
    }

    fun toggleFlipHorizontal() = mutateActiveGeometry("Flip Horizontal", coalesce = false) {
        it.copy(flipHorizontal = !it.flipHorizontal)
    }

    fun toggleFlipVertical() = mutateActiveGeometry("Flip Vertical", coalesce = false) {
        it.copy(flipVertical = !it.flipVertical)
    }

    fun toggleAutoCropFraming() = mutateActiveGeometry("Toggle Auto-Fit", coalesce = false) {
        it.copy(autoCropFraming = !it.autoCropFraming)
    }

    fun toggleCropFrameOverlay() {
        val next = !uiState.value.showCropFrameOverlay
        stateStore.saveShowCropFrameOverlay(next)
        uiState.update { it.copy(showCropFrameOverlay = next) }
    }

    private fun currentSourceDimensions(): Pair<Int, Int> {
        val ready = uiState.value.canvasState as? EditorCanvasState.Ready
        val w = ready?.descriptor?.width?.takeIf { it > 0 } ?: ready?.bitmap?.width ?: 1000
        val h = ready?.descriptor?.height?.takeIf { it > 0 } ?: ready?.bitmap?.height ?: 1000
        return w to h
    }

    private fun mutateActiveGeometry(
        actionLabel: String,
        coalesce: Boolean,
        transform: (GeometryTransformParams) -> GeometryTransformParams
    ) {
        val state = uiState.value
        val graph = state.historyState.currentGraph
        val node = graph.findNode(state.selectedNodeId ?: EditNodeId(""))
            ?.takeIf { it.kind == EditNodeKind.CROP_TRANSFORM }
            ?: graph.nodes.firstOrNull { it.kind == EditNodeKind.CROP_TRANSFORM }
            ?: return
        val nextGraph = EditorGraphMutations.updateGeometryParams(graph, node.id, transform)
        if (nextGraph != graph) {
            historyManager.commit(nextGraph, actionLabel = actionLabel, coalesceSameAction = coalesce)
            syncHistoryToUiState(true)
        }
    }

    fun addHealStroke(startU: Float, startV: Float, endU: Float, endV: Float) {
        val currentGraph = historyManager.state().currentGraph
        val healNode = activeHealNode(currentGraph) ?: return
        val brush = HealingNodeParams.fromNode(healNode).brush
        val healToken = healGen.advance()
        healJob?.cancel()
        healJob = scope.launch {
            val (ox, oy) = withContext(Dispatchers.Default) {
                proxyBitmapLeases.withLease { bmp, _ ->
                    HealingEngine.findBestSourceOffset(
                        targetX = startU,
                        targetY = startV,
                        endX = endU,
                        endY = endV,
                        radius = brush.radius,
                        bitmap = bmp
                    )
                } ?: HealingEngine.findBestSourceOffset(
                    targetX = startU,
                    targetY = startV,
                    endX = endU,
                    endY = endV,
                    radius = brush.radius,
                    bitmap = null
                )
            }
            if (!healGen.isCurrent(healToken)) return@launch
            val latestGraph = historyManager.state().currentGraph
            val latestHealNode = activeHealNode(latestGraph) ?: return@launch
            val stroke = HealStroke(
                targetX = startU,
                targetY = startV,
                endX = endU,
                endY = endV,
                sourceOffsetX = ox,
                sourceOffsetY = oy,
                radius = brush.radius,
                feather = brush.feather,
                opacity = brush.opacity,
                mode = brush.mode,
                isManualSource = false
            ).sanitized()
            val (nextGraph, newIdx) = EditorGraphMutations.addHealStroke(latestGraph, latestHealNode.id, stroke)
            historyManager.commit(nextGraph, actionLabel = "${brush.mode.displayName} Spot")
            stateStore.saveSelectedHealStrokeIndex(newIdx)
            uiState.update {
                it.copy(
                    selectedHealStrokeIndex = newIdx,
                    gestureOverlay = it.gestureOverlay.copy(hasInteractedWithGesture = true)
                )
            }
            syncHistoryToUiState(true)
        }
    }

    fun updateHealStrokeSource(strokeIndex: Int, sourceU: Float, sourceV: Float) {
        val currentGraph = historyManager.state().currentGraph
        val healNode = activeHealNode(currentGraph) ?: return
        val nextGraph = EditorGraphMutations.updateHealStroke(currentGraph, healNode.id, strokeIndex) { stroke ->
            stroke.withSourceCenter(sourceU, sourceV)
        }
        if (nextGraph != currentGraph) {
            historyManager.commit(nextGraph, actionLabel = "Adjust Heal Source", coalesceSameAction = true)
            syncHistoryToUiState(true)
        }
    }

    fun selectHealStroke(index: Int) {
        stateStore.saveSelectedHealStrokeIndex(index)
        uiState.update { it.copy(selectedHealStrokeIndex = index) }
    }

    fun deleteSelectedHealStroke() {
        val currentGraph = historyManager.state().currentGraph
        val healNode = activeHealNode(currentGraph) ?: return
        val targetIndex = uiState.value.selectedHealStrokeIndex.takeIf { it >= 0 }
        val (nextGraph, nextSelected) = EditorGraphMutations.removeHealStroke(currentGraph, healNode.id, targetIndex)
        if (nextGraph != currentGraph) {
            historyManager.commit(nextGraph, actionLabel = "Remove Heal Spot")
            stateStore.saveSelectedHealStrokeIndex(nextSelected)
            uiState.update { it.copy(selectedHealStrokeIndex = nextSelected) }
            syncHistoryToUiState(true)
        }
    }

    fun setHealMode(mode: HealMode) {
        val currentGraph = historyManager.state().currentGraph
        val healNode = activeHealNode(currentGraph) ?: return
        val nextGraph = EditorGraphMutations.updateHealBrushSettings(currentGraph, healNode.id) {
            it.copy(mode = mode)
        }
        if (nextGraph != currentGraph) {
            historyManager.commit(nextGraph, actionLabel = "Retouch Mode: ${mode.displayName}")
            syncHistoryToUiState(true)
        }
    }

    fun adjustHealBrush(radiusDelta: Float, featherDelta: Float, opacityDelta: Float) {
        val currentGraph = historyManager.state().currentGraph
        val healNode = activeHealNode(currentGraph) ?: return
        val nextGraph = EditorGraphMutations.updateHealBrushSettings(currentGraph, healNode.id) { brush ->
            brush.copy(
                radius = brush.radius + radiusDelta,
                feather = brush.feather + featherDelta,
                opacity = brush.opacity + opacityDelta
            )
        }
        if (nextGraph != currentGraph) {
            historyManager.commit(nextGraph, actionLabel = "Heal Brush", coalesceSameAction = true)
            syncHistoryToUiState(true)
        }
    }

    fun toggleHealPinsOverlay() {
        val next = !uiState.value.showHealPinsOverlay
        stateStore.saveShowHealPinsOverlay(next)
        uiState.update { it.copy(showHealPinsOverlay = next) }
    }

    private fun activeHealNode(graph: EditGraph) =
        graph.findNode(uiState.value.selectedNodeId ?: EditNodeId(""))
            ?.takeIf { it.kind == EditNodeKind.HEAL_RETOUCH }
            ?: graph.nodes.firstOrNull { it.kind == EditNodeKind.HEAL_RETOUCH }

    private fun activeSelectiveNode(graph: EditGraph) =
        graph.findNode(uiState.value.selectedNodeId ?: EditNodeId(""))
            ?.takeIf { it.kind == EditNodeKind.SELECTIVE_POINTS }
            ?: graph.nodes.firstOrNull { it.kind == EditNodeKind.SELECTIVE_POINTS }

    /**
     * Samples the average linear working-space RGB at displayed canvas UV `(u, v)`, automatically
     * inverting any active enabled CROP_TRANSFORM geometry (crop window, rotation, flip, straighten,
     * lens distortion) so eyedropper and U-Point color affinity match the GPU scene shader 1:1.
     */
    fun sampleLinearColorAtCanvasUv(u: Float, v: Float): Triple<Float, Float, Float> {
        return proxyBitmapLeases.withLease { bitmap, _ ->
            val graph = historyManager.state().currentGraph
            val cropNode = graph.nodes.firstOrNull { it.kind == EditNodeKind.CROP_TRANSFORM && it.isEnabled }
            val (srcU, srcV) = if (cropNode != null) {
                val g = GeometryTransformParams.fromNode(cropNode)
                if (g.isNeutral(ignoreCropWindow = false)) {
                    u.coerceIn(0f, 1f) to v.coerceIn(0f, 1f)
                } else {
                    val payload = GeometryTransformEngine.compileForGpu(
                        params = g,
                        inputWidth = bitmap.width,
                        inputHeight = bitmap.height,
                        applyCropWindow = true
                    )
                    GeometryTransformEngine.mapOutputUvToInputUv(u.coerceIn(0f, 1f), v.coerceIn(0f, 1f), payload)
                        ?: (u.coerceIn(0f, 1f) to v.coerceIn(0f, 1f))
                }
            } else {
                u.coerceIn(0f, 1f) to v.coerceIn(0f, 1f)
            }
            val (lr, lg, lb) = MaskEngine.sampleAverageLinearRgbFromBitmap(bitmap, srcU, srcV)
            val mat = (uiState.value.canvasState as? EditorCanvasState.Ready)
                ?.colorTransform
                ?.inputToWorkingMatrix3x3
            if (mat != null && mat.size == 9) {
                val wr = (mat[0] * lr + mat[3] * lg + mat[6] * lb).coerceAtLeast(0f)
                val wg = (mat[1] * lr + mat[4] * lg + mat[7] * lb).coerceAtLeast(0f)
                val wb = (mat[2] * lr + mat[5] * lg + mat[8] * lb).coerceAtLeast(0f)
                Triple(wr, wg, wb)
            } else {
                Triple(lr, lg, lb)
            }
        } ?: Triple(0.18f, 0.18f, 0.18f)
    }

    fun addSelectivePointAt(u: Float, v: Float) {
        val currentGraph = historyManager.state().currentGraph
        val selNode = activeSelectiveNode(currentGraph) ?: return
        val (sr, sg, sb) = sampleLinearColorAtCanvasUv(u, v)
        val point = SelectiveControlPoint(
            centerX = u.coerceIn(0f, 1f),
            centerY = v.coerceIn(0f, 1f),
            sampleR = sr,
            sampleG = sg,
            sampleB = sb
        )
        val (nextGraph, newIdx) = EditorGraphMutations.addSelectivePoint(currentGraph, selNode.id, point)
        if (newIdx >= 0) {
            historyManager.commit(nextGraph, actionLabel = "Add U-Point P${newIdx + 1}")
            stateStore.saveSelectedSelectivePointIndex(newIdx)
            uiState.update {
                it.copy(
                    selectedSelectivePointIndex = newIdx,
                    gestureOverlay = it.gestureOverlay.copy(
                        showParamHud = true,
                        hasInteractedWithGesture = true
                    )
                )
            }
            syncHistoryToUiState(true)
        }
    }

    fun moveSelectivePoint(index: Int, u: Float, v: Float, resampleColor: Boolean) {
        val currentGraph = historyManager.state().currentGraph
        val selNode = activeSelectiveNode(currentGraph) ?: return
        val sampled = if (resampleColor) sampleLinearColorAtCanvasUv(u, v) else null
        val nextGraph = EditorGraphMutations.updateSelectivePoint(currentGraph, selNode.id, index) { pt ->
            if (sampled != null) {
                pt.copy(
                    centerX = u.coerceIn(0f, 1f),
                    centerY = v.coerceIn(0f, 1f),
                    sampleR = sampled.first,
                    sampleG = sampled.second,
                    sampleB = sampled.third
                )
            } else {
                pt.copy(centerX = u.coerceIn(0f, 1f), centerY = v.coerceIn(0f, 1f))
            }
        }
        if (nextGraph != currentGraph) {
            historyManager.commit(nextGraph, actionLabel = "Move U-Point P${index + 1}", coalesceSameAction = true)
            stateStore.saveSelectedSelectivePointIndex(index)
            uiState.update { it.copy(selectedSelectivePointIndex = index) }
            syncHistoryToUiState(true)
        }
    }

    fun resizeSelectivePoint(index: Int, radius: Float) {
        val currentGraph = historyManager.state().currentGraph
        val selNode = activeSelectiveNode(currentGraph) ?: return
        val nextGraph = EditorGraphMutations.updateSelectivePoint(currentGraph, selNode.id, index) { pt ->
            pt.copy(radius = radius.coerceIn(SelectiveControlPoint.MIN_RADIUS, SelectiveControlPoint.MAX_RADIUS))
        }
        if (nextGraph != currentGraph) {
            historyManager.commit(nextGraph, actionLabel = "Resize U-Point P${index + 1}", coalesceSameAction = true)
            stateStore.saveSelectedSelectivePointIndex(index)
            uiState.update { it.copy(selectedSelectivePointIndex = index) }
            syncHistoryToUiState(true)
        }
    }

    fun selectSelectivePoint(index: Int) {
        stateStore.saveSelectedSelectivePointIndex(index)
        uiState.update {
            it.copy(
                selectedSelectivePointIndex = index,
                gestureOverlay = it.gestureOverlay.copy(showParamHud = true)
            )
        }
    }

    fun toggleSelectivePointEnabled(index: Int) {
        val currentGraph = historyManager.state().currentGraph
        val selNode = activeSelectiveNode(currentGraph) ?: return
        val nextGraph = EditorGraphMutations.toggleSelectivePointEnabled(currentGraph, selNode.id, index)
        if (nextGraph != currentGraph) {
            historyManager.commit(nextGraph, actionLabel = "Toggle U-Point P${index + 1}")
            syncHistoryToUiState(true)
        }
    }

    fun duplicateSelectedSelectivePoint() {
        val currentGraph = historyManager.state().currentGraph
        val selNode = activeSelectiveNode(currentGraph) ?: return
        val targetIdx = uiState.value.selectedSelectivePointIndex
        if (targetIdx < 0) return
        val (nextGraph, dupIdx) = EditorGraphMutations.duplicateSelectivePoint(currentGraph, selNode.id, targetIdx)
        if (nextGraph != currentGraph) {
            historyManager.commit(nextGraph, actionLabel = "Duplicate U-Point")
            stateStore.saveSelectedSelectivePointIndex(dupIdx)
            uiState.update { it.copy(selectedSelectivePointIndex = dupIdx) }
            syncHistoryToUiState(true)
        }
    }

    fun removeSelectedSelectivePoint() {
        val currentGraph = historyManager.state().currentGraph
        val selNode = activeSelectiveNode(currentGraph) ?: return
        val targetIdx = uiState.value.selectedSelectivePointIndex.takeIf { it >= 0 }
        val (nextGraph, nextSelected) = EditorGraphMutations.removeSelectivePoint(currentGraph, selNode.id, targetIdx)
        if (nextGraph != currentGraph) {
            historyManager.commit(nextGraph, actionLabel = "Delete U-Point")
            stateStore.saveSelectedSelectivePointIndex(nextSelected)
            uiState.update { it.copy(selectedSelectivePointIndex = nextSelected) }
            syncHistoryToUiState(true)
        }
    }

    fun toggleSelectivePinsOverlay() {
        val next = !uiState.value.showSelectivePinsOverlay
        stateStore.saveShowSelectivePinsOverlay(next)
        uiState.update { it.copy(showSelectivePinsOverlay = next) }
    }

    fun applyAutoToActiveNode() {
        val autoToken = autoAnalyzeGen.advance()
        autoAnalyzeJob?.cancel()
        autoAnalyzeJob = scope.launch {
            val analysisResult = withContext(Dispatchers.Default) {
                proxyBitmapLeases.withLease { bitmap, leaseGen ->
                    val hist = cachedHistogram ?: AutoToneAnalyzer.computeHistogramFromBitmap(bitmap)
                    val wb = cachedAutoWb ?: ColorGradingEngine.analyzeAutoWhiteBalance(bitmap)
                    val nodeKind = historyManager.state().currentGraph
                        .findNode(uiState.value.selectedNodeId ?: EditNodeId(""))
                        ?.kind
                    val straightenDeg = if (nodeKind == EditNodeKind.CROP_TRANSFORM) {
                        cachedAutoStraightenDeg ?: GeometryTransformEngine.estimateAutoStraightenDegrees(bitmap)
                    } else {
                        null
                    }
                    val autoHealSpots = if (nodeKind == EditNodeKind.HEAL_RETOUCH) {
                        HealingEngine.detectAutoDustSpots(bitmap)
                    } else {
                        emptyList()
                    }
                    Triple(leaseGen, Triple(hist, wb, straightenDeg), autoHealSpots)
                }
            }
            if (!autoAnalyzeGen.isCurrent(autoToken)) return@launch

            val currentBmpGen = proxyBitmapLeases.currentGeneration()
            val hist = if (analysisResult != null && analysisResult.first == currentBmpGen) {
                analysisResult.second.first.also { cachedHistogram = it }
            } else {
                cachedHistogram
            }
            val wb = if (analysisResult != null && analysisResult.first == currentBmpGen) {
                analysisResult.second.second.also { cachedAutoWb = it }
            } else {
                cachedAutoWb
            }
            val straightenDeg = if (analysisResult != null && analysisResult.first == currentBmpGen) {
                analysisResult.second.third?.also { cachedAutoStraightenDeg = it } ?: 0f
            } else {
                0f
            }
            val autoHealSpots = if (analysisResult != null && analysisResult.first == currentBmpGen) {
                analysisResult.third
            } else {
                emptyList()
            }

            val state = uiState.value
            val currentGraph = historyManager.state().currentGraph
            val activeNode = currentGraph.findNode(state.selectedNodeId ?: EditNodeId(""))
                ?: currentGraph.nodes.firstOrNull()
                ?: return@launch
            val selectiveRgb = if (activeNode.kind == EditNodeKind.SELECTIVE_POINTS) {
                sampleLinearColorAtCanvasUv(0.5f, 0.5f)
            } else {
                Triple(0.18f, 0.18f, 0.18f)
            }
            val (nextGraph, message) = EditorGraphMutations.applyAutoForNode(
                graph = currentGraph,
                node = activeNode,
                histogram = hist,
                wbSuggestion = wb,
                autoStraightenDeg = straightenDeg,
                autoHealSpots = autoHealSpots,
                defaultSelectiveCenterRgb = selectiveRgb
            )
            if (nextGraph != currentGraph) {
                historyManager.commit(nextGraph, actionLabel = "Auto ${activeNode.label}")
                syncHistoryToUiState(true)
                uiState.update { it.copy(gestureOverlay = it.gestureOverlay.copy(showParamHud = true)) }
            }
            effects.emit(EditorEffect.ShowMessage(message))
        }
    }
}
