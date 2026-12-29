package com.example.ui.editor

import com.example.core.graph.BlendMode
import com.example.core.graph.EditGraph
import com.example.core.graph.EditGraphHistoryManager
import com.example.core.graph.EditLayer
import com.example.core.graph.EditNodeId
import com.example.core.graph.EditNodeKind
import com.example.core.imaging.ColorWheelZone
import com.example.core.imaging.CurveChannel
import com.example.core.imaging.HslBand
import com.example.ui.gallery.ExifInspectorState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Coordinates node/parameter selection, gesture/HUD/viewport toggles, sheet navigation,
 * layer stack mutations, and undo/redo/before-after state transitions for [EditorViewModel].
 */
internal class EditorLayerSelectionController(
    private val scope: CoroutineScope,
    private val uiState: MutableStateFlow<EditorUiState>,
    private val effects: MutableSharedFlow<EditorEffect>,
    private val stateStore: EditorSavedStateStore,
    private val historyManager: EditGraphHistoryManager,
    private val aiRestoreController: EditorAiRestoreController,
    private val exitLooksMode: () -> Unit,
    private val exitMaskMode: () -> Unit,
    private val syncHistoryToUiState: (scheduleAutoSave: Boolean) -> Unit,
    private val onGestureUsed: () -> Unit = {},
    private val onResetOptics: () -> Unit = {}
) {
    private var preToolSessionGraph: EditGraph? = null
    private var preToolSessionLabel: String? = null

    fun beginToolSession(label: String? = null) {
        val currentGraph = historyManager.state().currentGraph
        preToolSessionGraph = currentGraph
        preToolSessionLabel = label
    }

    fun applyToolSession() {
        preToolSessionGraph = null
        preToolSessionLabel = null
    }

    fun cancelToolSession() {
        val snapshot = preToolSessionGraph ?: return
        val label = preToolSessionLabel ?: "Tool"
        preToolSessionGraph = null
        preToolSessionLabel = null
        val currentGraph = historyManager.state().currentGraph
        if (currentGraph != snapshot) {
            historyManager.commit(snapshot, actionLabel = "Cancel $label")
            syncHistoryToUiState(true)
        }
    }

    fun selectNode(nodeId: EditNodeId) {
        historyManager.endCoalesceSession()
        val currentState = uiState.value
        val nextParamIndex = if (currentState.selectedNodeId == nodeId) {
            stateStore.clampParamIndex(
                graph = currentState.historyState.currentGraph,
                nodeId = nodeId,
                curveChannel = currentState.selectedCurveChannel,
                wheelZone = currentState.selectedColorWheelZone,
                hslBand = currentState.selectedHslBand,
                selectivePointIndex = currentState.selectedSelectivePointIndex,
                activeToolId = currentState.activeToolId,
                requestedIndex = currentState.selectedParamIndex
            )
        } else {
            0
        }
        stateStore.saveSelectedNode(nodeId, nextParamIndex)
        stateStore.saveInteractionMode(EditorInteractionMode.TUNE)
        val node = currentState.historyState.currentGraph.findNode(nodeId)
        val exitMask = node?.kind == EditNodeKind.CROP_TRANSFORM ||
            node?.kind == EditNodeKind.CHROMATIC_ABERRATION
        val nextMaskCompId = if (exitMask) null else node?.effectiveMaskStack()?.components?.lastOrNull()?.id
        if (exitMask) stateStore.saveIsMaskEditingMode(false)
        stateStore.saveSelectedMaskComponentId(nextMaskCompId)
        val prevNodeKind = currentState.selectedNodeId?.let { currentState.historyState.currentGraph.findNode(it)?.kind }
        val nextNodeKind = node?.kind
        if (nextNodeKind == EditNodeKind.AI_RESTORE && prevNodeKind != EditNodeKind.AI_RESTORE) {
            aiRestoreController.onAiRestoreToolEntered()
        } else if (prevNodeKind == EditNodeKind.AI_RESTORE && nextNodeKind != EditNodeKind.AI_RESTORE) {
            aiRestoreController.onAiRestoreToolExited()
        }
        val inferredToolId = if (currentState.activeToolId?.defaultNodeKind == node?.kind) {
            currentState.activeToolId
        } else {
            node?.kind?.let { StudioToolCatalog.defaultToolIdForKind(it) }
        }
        stateStore.saveActiveToolId(inferredToolId)
        uiState.update { state ->
            state.copy(
                selectedNodeId = nodeId,
                activeToolId = inferredToolId,
                selectedParamIndex = nextParamIndex,
                interactionMode = EditorInteractionMode.TUNE,
                isMaskEditingMode = if (exitMask) false else state.isMaskEditingMode,
                selectedMaskComponentId = nextMaskCompId,
                gestureOverlay = state.gestureOverlay.copy(showParamHud = true)
            )
        }
    }

    fun selectToolById(toolId: StudioToolId) {
        historyManager.endCoalesceSession()
        val kind = toolId.defaultNodeKind
        val activeLayerId = uiState.value.activeLayerId
        if (activeLayerId != null && EditLayer.isGlobalOnly(kind)) {
            scope.launch {
                effects.emit(EditorEffect.ShowMessage("Works on the whole photo only; select Photo layer"))
            }
            return
        }
        val currentGraph = historyManager.state().currentGraph
        preToolSessionGraph = currentGraph
        preToolSessionLabel = kind.displayName
        val (nextGraph, targetId) = EditorGraphMutations.selectOrInsertToolNode(
            graph = currentGraph,
            kind = kind,
            layerId = activeLayerId
        )
        if (nextGraph != currentGraph) {
            historyManager.commit(nextGraph, actionLabel = "Add ${kind.displayName}")
            syncHistoryToUiState(true)
        }
        exitLooksMode()
        exitMaskMode()
        stateStore.saveActiveToolId(toolId)
        uiState.update { it.copy(activeToolId = toolId) }
        selectNode(targetId)
        openSheet(EditorActiveSheet.NONE)
    }

    fun selectToolFromHub(kind: EditNodeKind) {
        selectToolById(StudioToolCatalog.defaultToolIdForKind(kind))
    }

    fun selectParameterIndex(index: Int) {
        historyManager.endCoalesceSession()
        val state = uiState.value
        val clamped = stateStore.clampParamIndex(
            graph = state.historyState.currentGraph,
            nodeId = state.selectedNodeId,
            curveChannel = state.selectedCurveChannel,
            wheelZone = state.selectedColorWheelZone,
            hslBand = state.selectedHslBand,
            selectivePointIndex = state.selectedSelectivePointIndex,
            activeToolId = state.activeToolId,
            requestedIndex = index
        )
        stateStore.saveSelectedParamIndex(clamped)
        uiState.update { current ->
            current.copy(
                selectedParamIndex = clamped,
                gestureOverlay = current.gestureOverlay.copy(showParamHud = true)
            )
        }
    }

    fun selectCurveChannel(channel: CurveChannel) {
        historyManager.endCoalesceSession()
        stateStore.saveCurveChannel(channel)
        val state = uiState.value
        val clamped = stateStore.clampParamIndex(
            graph = state.historyState.currentGraph,
            nodeId = state.selectedNodeId,
            curveChannel = channel,
            wheelZone = state.selectedColorWheelZone,
            hslBand = state.selectedHslBand,
            selectivePointIndex = state.selectedSelectivePointIndex,
            requestedIndex = state.selectedParamIndex
        )
        stateStore.saveSelectedParamIndex(clamped)
        uiState.update { current ->
            current.copy(
                selectedCurveChannel = channel,
                selectedParamIndex = clamped,
                gestureOverlay = current.gestureOverlay.copy(showParamHud = true)
            )
        }
    }

    fun selectColorWheelZone(zone: ColorWheelZone) {
        historyManager.endCoalesceSession()
        stateStore.saveColorWheelZone(zone)
        val state = uiState.value
        val clamped = stateStore.clampParamIndex(
            graph = state.historyState.currentGraph,
            nodeId = state.selectedNodeId,
            curveChannel = state.selectedCurveChannel,
            wheelZone = zone,
            hslBand = state.selectedHslBand,
            selectivePointIndex = state.selectedSelectivePointIndex,
            requestedIndex = state.selectedParamIndex
        )
        stateStore.saveSelectedParamIndex(clamped)
        uiState.update { current ->
            current.copy(
                selectedColorWheelZone = zone,
                selectedParamIndex = clamped,
                gestureOverlay = current.gestureOverlay.copy(showParamHud = true)
            )
        }
    }

    fun selectHslBand(band: HslBand) {
        historyManager.endCoalesceSession()
        stateStore.saveHslBand(band)
        val state = uiState.value
        val clamped = stateStore.clampParamIndex(
            graph = state.historyState.currentGraph,
            nodeId = state.selectedNodeId,
            curveChannel = state.selectedCurveChannel,
            wheelZone = state.selectedColorWheelZone,
            hslBand = band,
            selectivePointIndex = state.selectedSelectivePointIndex,
            requestedIndex = state.selectedParamIndex
        )
        stateStore.saveSelectedParamIndex(clamped)
        uiState.update { current ->
            current.copy(
                selectedHslBand = band,
                selectedParamIndex = clamped,
                gestureOverlay = current.gestureOverlay.copy(showParamHud = true)
            )
        }
    }

    fun toggleCurveMiniGraph() {
        val next = !uiState.value.showCurveMiniGraph
        stateStore.saveShowCurveMiniGraph(next)
        uiState.update { it.copy(showCurveMiniGraph = next) }
    }

    private data class ParamCacheKey(
        val nodeId: EditNodeId,
        val nodeKind: EditNodeKind,
        val activeToolId: StudioToolId?,
        val curveChannel: CurveChannel,
        val wheelZone: ColorWheelZone,
        val hslBand: HslBand,
        val selectivePointIndex: Int
    )

    private var cachedParamKey: ParamCacheKey? = null
    private var cachedParams: List<AdjustableParamSpec> = emptyList()

    private fun resolveParamsCached(state: EditorUiState, node: com.example.core.graph.EditNode): List<AdjustableParamSpec> {
        if (node.kind == EditNodeKind.CURVE || node.kind == EditNodeKind.SELECTIVE_POINTS) {
            return EditorGestureEngine.paramsForNode(
                node = node,
                curveChannel = state.selectedCurveChannel,
                wheelZone = state.selectedColorWheelZone,
                hslBand = state.selectedHslBand,
                selectivePointIndex = state.selectedSelectivePointIndex,
                activeToolId = state.activeToolId
            )
        }
        val key = ParamCacheKey(
            nodeId = node.id,
            nodeKind = node.kind,
            activeToolId = state.activeToolId,
            curveChannel = state.selectedCurveChannel,
            wheelZone = state.selectedColorWheelZone,
            hslBand = state.selectedHslBand,
            selectivePointIndex = state.selectedSelectivePointIndex
        )
        if (cachedParamKey == key && cachedParams.isNotEmpty()) {
            return cachedParams
        }
        return EditorGestureEngine.paramsForNode(
            node = node,
            curveChannel = state.selectedCurveChannel,
            wheelZone = state.selectedColorWheelZone,
            hslBand = state.selectedHslBand,
            selectivePointIndex = state.selectedSelectivePointIndex,
            activeToolId = state.activeToolId
        ).also {
            cachedParamKey = key
            cachedParams = it
        }
    }

    fun applyActiveParameterValue(value: Float) {
        val state = uiState.value
        val graph = state.historyState.currentGraph
        val node = graph.findNode(state.selectedNodeId ?: EditNodeId("")) ?: graph.nodes.firstOrNull() ?: return
        val params = resolveParamsCached(state, node)
        val spec = params.getOrNull(state.selectedParamIndex.coerceIn(0, params.lastIndex)) ?: return
        val nextGraph = EditorGraphMutations.applyParamValue(
            graph = graph,
            node = node,
            spec = spec,
            curveChannel = state.selectedCurveChannel,
            value = value,
            selectivePointIndex = state.selectedSelectivePointIndex
        )
        if (nextGraph === graph || nextGraph == graph) return
        historyManager.commit(nextGraph, actionLabel = "${node.label}: ${spec.label}", coalesceSameAction = true)
        syncHistoryToUiState(true)
    }

    fun resetActiveParameter() {
        val state = uiState.value
        val graph = state.historyState.currentGraph
        val node = graph.findNode(state.selectedNodeId ?: EditNodeId("")) ?: graph.nodes.firstOrNull() ?: return
        val params = resolveParamsCached(state, node)
        val spec = params.getOrNull(state.selectedParamIndex.coerceIn(0, params.lastIndex)) ?: return
        val nextGraph = EditorGraphMutations.applyParamValue(
            graph = graph,
            node = node,
            spec = spec,
            curveChannel = state.selectedCurveChannel,
            value = spec.defaultValue,
            selectivePointIndex = state.selectedSelectivePointIndex
        )
        historyManager.commit(nextGraph, actionLabel = "Reset ${spec.label}")
        syncHistoryToUiState(true)
        uiState.update { it.copy(gestureOverlay = it.gestureOverlay.copy(showParamHud = true)) }
    }

    fun beginParameterDragSession() {
        historyManager.endCoalesceSession()
        if (!uiState.value.gestureOverlay.isDragging) {
            uiState.update {
                it.copy(gestureOverlay = it.gestureOverlay.copy(isDragging = true))
            }
        }
    }

    fun endParameterDragSession() {
        historyManager.endCoalesceSession()
        if (uiState.value.gestureOverlay.isDragging) {
            uiState.update {
                it.copy(gestureOverlay = it.gestureOverlay.copy(isDragging = false))
            }
        }
        val hState = historyManager.state()
        stateStore.saveGraphAndCompare(hState.currentGraph, hState.showBeforeOriginal)
    }

    fun onGestureStarted(axisLock: GestureAxisLock) {
        historyManager.endCoalesceSession()
        uiState.update { state ->
            state.copy(
                gestureOverlay = state.gestureOverlay.copy(
                    isDragging = true,
                    axisLock = axisLock,
                    showParamHud = true,
                    hasInteractedWithGesture = true
                )
            )
        }
    }

    fun onGestureEnded() {
        historyManager.endCoalesceSession()
        val wasDragging = uiState.value.gestureOverlay.isDragging
        uiState.update {
            it.copy(gestureOverlay = it.gestureOverlay.copy(isDragging = false, axisLock = GestureAxisLock.NONE))
        }
        if (wasDragging) {
            val hState = historyManager.state()
            stateStore.saveGraphAndCompare(hState.currentGraph, hState.showBeforeOriginal)
            onGestureUsed()
        }
    }

    fun hideParamHud() = uiState.update { state ->
        if (state.gestureOverlay.isDragging) state
        else state.copy(gestureOverlay = state.gestureOverlay.copy(showParamHud = false))
    }

    fun toggleInteractionMode() {
        historyManager.endCoalesceSession()
        val nextMode = if (uiState.value.interactionMode == EditorInteractionMode.TUNE) {
            EditorInteractionMode.INSPECT
        } else {
            EditorInteractionMode.TUNE
        }
        stateStore.saveInteractionMode(nextMode)
        uiState.update { state ->
            state.copy(
                interactionMode = nextMode,
                gestureOverlay = state.gestureOverlay.copy(
                    isDragging = false,
                    axisLock = GestureAxisLock.NONE,
                    showParamHud = nextMode == EditorInteractionMode.TUNE
                )
            )
        }
    }

    fun updateViewport(viewport: CanvasViewportState) {
        stateStore.saveViewport(viewport)
        uiState.update { it.copy(viewport = viewport) }
    }

    fun resetViewport() = updateViewport(CanvasViewportState())

    fun toggleNodeEnabled(nodeId: EditNodeId) {
        val current = historyManager.state().currentGraph
        val label = current.findNode(nodeId)?.label ?: "Node"
        historyManager.commit(current.toggleNodeEnabled(nodeId), "Toggle $label")
        syncHistoryToUiState(true)
    }

    fun adjustNodeOpacity(nodeId: EditNodeId, delta: Float) {
        val current = historyManager.state().currentGraph
        val node = current.findNode(nodeId) ?: return
        val nextOpacity = (node.clampedOpacity + delta).coerceIn(0f, 1f)
        val nextGraph = current.setNodeOpacity(nodeId, nextOpacity)
        if (nextGraph != current) {
            historyManager.commit(nextGraph, "${node.label} Opacity", coalesceSameAction = true)
            syncHistoryToUiState(true)
        }
    }

    fun removeLayerNode(nodeId: EditNodeId) {
        val current = historyManager.state().currentGraph
        if (current.nodes.size <= 1) return
        val idx = current.indexOfNode(nodeId)
        if (idx < 0) return
        val label = current.nodes[idx].label
        val nextGraph = current.removeNode(nodeId)
        if (nextGraph == current || nextGraph.nodes.isEmpty()) return
        val nextSelected = nextGraph.nodes.getOrNull((idx - 1).coerceAtLeast(0))?.id
            ?: nextGraph.nodes.first().id
        val nextSelectedNode = nextGraph.findNode(nextSelected)
        val nextExitMask = nextSelectedNode?.kind == EditNodeKind.CROP_TRANSFORM
        val nextActiveToolId = nextSelectedNode?.kind?.let { StudioToolCatalog.defaultToolIdForKind(it) }
        stateStore.saveSelectedNode(nextSelected, 0)
        stateStore.saveActiveToolId(nextActiveToolId)
        if (nextExitMask || uiState.value.selectedNodeId == nodeId) {
            stateStore.saveIsMaskEditingMode(false)
        }
        uiState.update { state ->
            state.copy(
                selectedNodeId = nextSelected,
                activeToolId = nextActiveToolId,
                selectedParamIndex = 0,
                isMaskEditingMode = if (nextExitMask || state.selectedNodeId == nodeId) false else state.isMaskEditingMode
            )
        }
        historyManager.commit(nextGraph, "Remove $label")
        syncHistoryToUiState(true)
    }

    fun setNodeBlendMode(nodeId: EditNodeId, blendMode: BlendMode) {
        val current = historyManager.state().currentGraph
        val label = current.findNode(nodeId)?.label ?: "Node"
        historyManager.commit(current.setNodeBlendMode(nodeId, blendMode), "$label Blend: ${blendMode.displayName}")
        syncHistoryToUiState(true)
    }

    fun moveNode(nodeId: EditNodeId, delta: Int) {
        val current = historyManager.state().currentGraph
        val idx = current.indexOfNode(nodeId)
        val target = idx + delta
        if (idx < 0 || target !in current.nodes.indices) return
        historyManager.commit(current.reorderNode(idx, target), "Reorder ${current.nodes[idx].label}")
        syncHistoryToUiState(true)
    }

    fun resetNode(nodeId: EditNodeId) {
        val node = historyManager.state().currentGraph.findNode(nodeId)
        if (node?.kind == EditNodeKind.CHROMATIC_ABERRATION) {
            onResetOptics()
            uiState.update { it.copy(gestureOverlay = it.gestureOverlay.copy(showParamHud = true)) }
            return
        }
        historyManager.resetNode(nodeId)
        syncHistoryToUiState(true)
        uiState.update { it.copy(gestureOverlay = it.gestureOverlay.copy(showParamHud = true)) }
    }

    fun resetAllNodes() {
        historyManager.resetAll()
        syncHistoryToUiState(true)
        scope.launch { effects.emit(EditorEffect.ShowMessage("All edits reset")) }
    }

    fun undo() {
        historyManager.undo()
        syncHistoryToUiState(true)
    }

    fun redo() {
        historyManager.redo()
        syncHistoryToUiState(true)
    }

    fun toggleBeforeAfter() {
        historyManager.toggleBeforeAfter()
        syncHistoryToUiState(false)
    }

    fun setHoldBeforeAfter(holding: Boolean) {
        if (historyManager.state().showBeforeOriginal == holding) return
        historyManager.setBeforeAfter(holding)
        syncHistoryToUiState(false)
    }

    fun openSheet(sheet: EditorActiveSheet) {
        stateStore.saveActiveSheet(sheet)
        uiState.update { it.copy(activeSheet = sheet) }
    }

    fun dismissSheet() = openSheet(EditorActiveSheet.NONE)

    fun toggleGridOverlay() {
        val next = !uiState.value.showGridOverlay
        stateStore.saveShowGridOverlay(next)
        uiState.update { it.copy(showGridOverlay = next) }
    }

    fun toggleTelemetryHud() {
        val next = !uiState.value.showTelemetryHud
        stateStore.saveShowTelemetryHud(next)
        uiState.update { it.copy(showTelemetryHud = next) }
    }

    fun dismissExifInspector() = uiState.update { it.copy(exifInspector = ExifInspectorState.Hidden) }
}
