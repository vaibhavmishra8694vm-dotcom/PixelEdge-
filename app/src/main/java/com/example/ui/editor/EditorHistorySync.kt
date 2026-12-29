package com.example.ui.editor

import com.example.core.graph.EditGraphHistoryManager
import com.example.core.graph.EditNodeKind
import com.example.core.imaging.HealingNodeParams
import com.example.core.imaging.SelectivePointsNodeParams
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

/**
 * Synchronizes [EditGraphHistoryManager] snapshots into [EditorUiState] while clamping dependent
 * node/parameter/heal/selective/mask/snapshot selections and persisting them via [EditorSavedStateStore].
 */
internal object EditorHistorySync {

    fun sync(
        historyManager: EditGraphHistoryManager,
        stateStore: EditorSavedStateStore,
        uiState: MutableStateFlow<EditorUiState>,
        scheduleAutoSave: Boolean,
        onScheduleAutoSave: () -> Unit
    ) {
        val hState = historyManager.state()
        val isDragging = uiState.value.gestureOverlay.isDragging
        if (!isDragging) {
            stateStore.saveGraphAndCompare(hState.currentGraph, hState.showBeforeOriginal)
        }
        uiState.update { state ->
            val updatedCanvas = when (val c = state.canvasState) {
                is EditorCanvasState.Ready -> c.copy(graph = hState.currentGraph)
                else -> c
            }
            val validSelected = state.selectedNodeId?.takeIf { hState.currentGraph.findNode(it) != null }
                ?: hState.currentGraph.nodes.firstOrNull()?.id
            val selectedKind = validSelected?.let { hState.currentGraph.findNode(it)?.kind }
            val validSelectiveIdx = if (isDragging && selectedKind != EditNodeKind.SELECTIVE_POINTS) {
                state.selectedSelectivePointIndex
            } else {
                val selectiveCount = hState.currentGraph.nodes
                    .firstOrNull { it.kind == EditNodeKind.SELECTIVE_POINTS }
                    ?.let { SelectivePointsNodeParams.fromNode(it).points.size }
                    ?: 0
                when {
                    selectiveCount <= 0 -> -1
                    state.selectedSelectivePointIndex in 0 until selectiveCount -> state.selectedSelectivePointIndex
                    else -> selectiveCount - 1
                }
            }
            val validParamIdx = if (isDragging &&
                validSelected == state.selectedNodeId &&
                state.selectedParamIndex >= 0
            ) {
                state.selectedParamIndex
            } else {
                stateStore.clampParamIndex(
                    graph = hState.currentGraph,
                    nodeId = validSelected,
                    curveChannel = state.selectedCurveChannel,
                    wheelZone = state.selectedColorWheelZone,
                    hslBand = state.selectedHslBand,
                    selectivePointIndex = validSelectiveIdx,
                    activeToolId = state.activeToolId,
                    requestedIndex = state.selectedParamIndex
                )
            }
            val validHealIdx = if (isDragging && selectedKind != EditNodeKind.HEAL_RETOUCH) {
                state.selectedHealStrokeIndex
            } else {
                val healStrokeCount = hState.currentGraph.nodes
                    .firstOrNull { it.kind == EditNodeKind.HEAL_RETOUCH }
                    ?.let { HealingNodeParams.fromNode(it).strokes.size }
                    ?: 0
                when {
                    healStrokeCount <= 0 -> -1
                    state.selectedHealStrokeIndex in 0 until healStrokeCount -> state.selectedHealStrokeIndex
                    else -> healStrokeCount - 1
                }
            }
            val validEditingLayer = state.editingLayerMaskId?.let { hState.currentGraph.findLayer(it) }
            val isEditingLayerMask = state.isMaskEditingMode && validEditingLayer != null
            val selectedNodeMaskStack = if (isEditingLayerMask) {
                validEditingLayer.effectiveMaskStack()
            } else {
                validSelected?.let { hState.currentGraph.findNode(it) }?.effectiveMaskStack()
            }
            val nextMaskMode = if (isEditingLayerMask) {
                true
            } else {
                state.isMaskEditingMode && selectedKind != EditNodeKind.CROP_TRANSFORM
            }
            if (state.isMaskEditingMode && !nextMaskMode) {
                stateStore.saveIsMaskEditingMode(false)
            }
            val validMaskCompId = when {
                selectedNodeMaskStack == null || selectedNodeMaskStack.isEmpty -> null
                selectedNodeMaskStack.findComponent(state.selectedMaskComponentId) != null -> state.selectedMaskComponentId
                else -> selectedNodeMaskStack.components.lastOrNull()?.id
            }
            val validActiveLayerId = state.activeLayerId?.takeIf { hState.currentGraph.findLayer(it) != null }
            val validComparingSnap = state.comparingSnapshotId?.let { targetId ->
                hState.snapshots.firstOrNull { it.id == targetId }
            }
            if (state.comparingSnapshotId != null && validComparingSnap == null) {
                stateStore.saveComparingSnapshotId(null)
            }
            if (validSelected != state.selectedNodeId || validParamIdx != state.selectedParamIndex) {
                stateStore.saveSelectedNode(validSelected, validParamIdx)
            }
            if (validHealIdx != state.selectedHealStrokeIndex) {
                stateStore.saveSelectedHealStrokeIndex(validHealIdx)
            }
            if (validSelectiveIdx != state.selectedSelectivePointIndex) {
                stateStore.saveSelectedSelectivePointIndex(validSelectiveIdx)
            }
            if (validMaskCompId != state.selectedMaskComponentId) {
                stateStore.saveSelectedMaskComponentId(validMaskCompId)
            }
            state.copy(
                canvasState = updatedCanvas,
                historyState = hState,
                selectedNodeId = validSelected,
                selectedParamIndex = validParamIdx,
                selectedHealStrokeIndex = validHealIdx,
                selectedSelectivePointIndex = validSelectiveIdx,
                isMaskEditingMode = nextMaskMode,
                selectedMaskComponentId = validMaskCompId,
                activeLayerId = validActiveLayerId,
                editingLayerMaskId = if (isEditingLayerMask) validEditingLayer?.id else null,
                showActiveLayerOverlay = if (validActiveLayerId == null) false else state.showActiveLayerOverlay,
                comparingSnapshotId = validComparingSnap?.id,
                comparingSnapshotName = validComparingSnap?.name
            )
        }
        if (scheduleAutoSave) {
            if (uiState.value.recoveryBanner.visible) {
                stateStore.saveRecoveryBannerDismissed(true)
                uiState.update { it.copy(recoveryBanner = it.recoveryBanner.copy(visible = false)) }
            }
            onScheduleAutoSave()
        }
    }
}
