package com.example.ui.editor

import com.example.core.graph.EditGraph
import com.example.core.graph.EditGraphHistoryManager
import com.example.core.graph.EditLayer
import com.example.core.graph.EditNode
import com.example.core.graph.EditNodeId
import com.example.core.graph.EditNodeKind
import com.example.core.imaging.MaskToolMode
import com.example.core.imaging.NodeMaskStack
import com.example.core.imaging.SubjectMaskTarget
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Coordinates graph-level common layers: creation (reusing the existing mask editor UI),
 * active layer selection, rename/invert/hide/opacity/duplicate/delete/reorder, and the
 * active-layer overlay toggle.
 */
internal class EditorCommonLayerController(
    private val scope: CoroutineScope,
    private val uiState: MutableStateFlow<EditorUiState>,
    private val effects: MutableSharedFlow<EditorEffect>,
    private val stateStore: EditorSavedStateStore,
    private val historyManager: EditGraphHistoryManager,
    private val maskController: EditorMaskController,
    private val syncHistoryToUiState: (scheduleAutoSave: Boolean) -> Unit
) {

    fun selectActiveLayer(layerId: String?) {
        val currentGraph = historyManager.state().currentGraph
        val validId = layerId?.takeIf { currentGraph.findLayer(it) != null }
        val currentSelectedNode = uiState.value.selectedNodeId?.let { currentGraph.findNode(it) }
        val nextSelectedNodeId = when {
            validId == null -> currentSelectedNode?.takeIf { it.layerId == null }?.id
                ?: currentGraph.nodes.firstOrNull { it.layerId == null }?.id
                ?: currentGraph.nodes.firstOrNull()?.id
            currentSelectedNode != null && currentSelectedNode.layerId == validId -> currentSelectedNode.id
            else -> currentGraph.nodesForLayer(validId).firstOrNull()?.id ?: uiState.value.selectedNodeId
        }
        uiState.update { state ->
            state.copy(
                activeLayerId = validId,
                selectedNodeId = nextSelectedNodeId,
                showActiveLayerOverlay = if (validId == null) false else state.showActiveLayerOverlay
            )
        }
    }

    fun showNewLayerMenu() {
        val currentGraph = historyManager.state().currentGraph
        if (!currentGraph.canAddLayer()) {
            scope.launch {
                effects.emit(EditorEffect.ShowMessage("Maximum of ${EditLayer.MAX_LAYERS} layers reached"))
            }
            return
        }
        uiState.update { it.copy(isNewLayerMenuVisible = true) }
    }

    fun dismissNewLayerMenu() {
        uiState.update { it.copy(isNewLayerMenuVisible = false) }
    }

    fun createLayerWithSubjectMask(target: SubjectMaskTarget) {
        val layer = createAndActivateLayer(defaultNameForSmartTarget(target)) ?: return
        uiState.update {
            it.copy(
                isNewLayerMenuVisible = false,
                activeLayerId = layer.id,
                editingLayerMaskId = layer.id,
                showActiveLayerOverlay = true
            )
        }
        maskController.generateOrSelectSmartMask(
            nodeId = null,
            target = target,
            forceNewLayer = false,
            forceRecompute = false,
            targetLayerId = layer.id
        )
    }

    fun createLayerWithToolMask(toolMode: MaskToolMode) {
        val layer = createAndActivateLayer(defaultNameForToolMode(toolMode)) ?: return
        uiState.update {
            it.copy(
                isNewLayerMenuVisible = false,
                activeLayerId = layer.id,
                editingLayerMaskId = layer.id,
                showActiveLayerOverlay = true
            )
        }
        maskController.enterLayerMaskMode(layerId = layer.id, initialTool = toolMode)
    }

    fun editLayerMask(layerId: String) {
        val currentGraph = historyManager.state().currentGraph
        if (currentGraph.findLayer(layerId) == null) return
        uiState.update {
            it.copy(
                activeLayerId = layerId,
                editingLayerMaskId = layerId,
                showActiveLayerOverlay = true
            )
        }
        maskController.enterLayerMaskMode(layerId = layerId, initialTool = null)
    }

    fun toggleActiveLayerOverlay() {
        if (uiState.value.activeLayerId == null) return
        uiState.update { it.copy(showActiveLayerOverlay = !it.showActiveLayerOverlay) }
    }

    fun toggleLayerVisibility(layerId: String) {
        val current = historyManager.state().currentGraph
        val layer = current.findLayer(layerId) ?: return
        val next = current.toggleLayerVisibility(layerId)
        historyManager.commit(next, actionLabel = if (layer.isVisible) "Hide ${layer.name}" else "Show ${layer.name}")
        syncHistoryToUiState(true)
    }

    fun toggleLayerInverted(layerId: String) {
        val current = historyManager.state().currentGraph
        val layer = current.findLayer(layerId) ?: return
        val next = current.toggleLayerInverted(layerId)
        historyManager.commit(next, actionLabel = "Invert ${layer.name}")
        syncHistoryToUiState(true)
    }

    fun setLayerOpacity(layerId: String, opacity: Float) {
        val current = historyManager.state().currentGraph
        val layer = current.findLayer(layerId) ?: return
        val next = current.setLayerOpacity(layerId, opacity)
        if (next != current) {
            historyManager.commit(next, actionLabel = "${layer.name} Opacity", coalesceSameAction = true)
            syncHistoryToUiState(true)
        }
    }

    fun requestRenameLayer(layerId: String) {
        uiState.update { it.copy(pendingRenameLayerId = layerId) }
    }

    fun dismissRenameLayer() {
        uiState.update { it.copy(pendingRenameLayerId = null) }
    }

    fun confirmRenameLayer(layerId: String, newName: String) {
        val trimmed = newName.trim()
        uiState.update { it.copy(pendingRenameLayerId = null) }
        if (trimmed.isEmpty()) return
        val current = historyManager.state().currentGraph
        val next = current.renameLayer(layerId, trimmed)
        if (next != current) {
            historyManager.commit(next, actionLabel = "Rename Layer")
            syncHistoryToUiState(true)
        }
    }

    fun requestOpacityDialog(layerId: String) {
        uiState.update { it.copy(pendingOpacityLayerId = layerId) }
    }

    fun dismissOpacityDialog() {
        uiState.update { it.copy(pendingOpacityLayerId = null) }
    }

    fun duplicateLayer(layerId: String) {
        val current = historyManager.state().currentGraph
        if (!current.canAddLayer()) {
            scope.launch {
                effects.emit(EditorEffect.ShowMessage("Maximum of ${EditLayer.MAX_LAYERS} layers reached"))
            }
            return
        }
        val source = current.findLayer(layerId) ?: return
        val newId = "layer_${java.util.UUID.randomUUID().toString().take(8)}"
        val next = current.duplicateLayer(layerId, newLayerId = newId)
        if (next != current) {
            historyManager.commit(next, actionLabel = "Duplicate ${source.name}")
            uiState.update { it.copy(activeLayerId = newId) }
            syncHistoryToUiState(true)
        }
    }

    fun requestDeleteLayer(layerId: String) {
        uiState.update { it.copy(pendingDeleteLayerId = layerId) }
    }

    fun dismissDeleteLayer() {
        uiState.update { it.copy(pendingDeleteLayerId = null) }
    }

    fun confirmDeleteLayer(layerId: String) {
        val current = historyManager.state().currentGraph
        val layer = current.findLayer(layerId)
        val next = current.removeLayer(layerId)
        uiState.update { state ->
            val clearActive = state.activeLayerId == layerId
            val clearEditMask = state.editingLayerMaskId == layerId
            state.copy(
                pendingDeleteLayerId = null,
                activeLayerId = if (clearActive) null else state.activeLayerId,
                editingLayerMaskId = if (clearEditMask) null else state.editingLayerMaskId,
                isMaskEditingMode = if (clearEditMask) false else state.isMaskEditingMode,
                showActiveLayerOverlay = if (clearActive) false else state.showActiveLayerOverlay,
                selectedNodeId = state.selectedNodeId?.takeIf { next.findNode(it) != null }
                    ?: next.nodes.firstOrNull { it.layerId == null }?.id
                    ?: next.nodes.firstOrNull()?.id
            )
        }
        if (next != current) {
            historyManager.commit(next, actionLabel = "Delete ${layer?.name ?: "Layer"}")
            syncHistoryToUiState(true)
        }
    }

    fun reorderLayers(fromIndex: Int, toIndex: Int) {
        val current = historyManager.state().currentGraph
        val next = current.reorderLayers(fromIndex, toIndex)
        if (next != current) {
            historyManager.commit(next, actionLabel = "Reorder Layers")
            syncHistoryToUiState(true)
        }
    }

    fun notifyGlobalOnlyBlocked() {
        scope.launch {
            effects.emit(EditorEffect.ShowMessage("Works on the whole photo only; select Photo layer"))
        }
    }

    fun reconcileAfterHistoryChange(graph: EditGraph) {
        val state = uiState.value
        val activeMissing = state.activeLayerId != null && graph.findLayer(state.activeLayerId) == null
        val editingMissing = state.editingLayerMaskId != null && graph.findLayer(state.editingLayerMaskId) == null
        if (activeMissing || editingMissing) {
            if (editingMissing) stateStore.saveIsMaskEditingMode(false)
            uiState.update {
                it.copy(
                    activeLayerId = if (activeMissing) null else it.activeLayerId,
                    editingLayerMaskId = if (editingMissing) null else it.editingLayerMaskId,
                    isMaskEditingMode = if (editingMissing) false else it.isMaskEditingMode,
                    showActiveLayerOverlay = if (activeMissing) false else it.showActiveLayerOverlay
                )
            }
        }
    }

    private fun createAndActivateLayer(baseName: String): EditLayer? {
        val current = historyManager.state().currentGraph
        if (!current.canAddLayer()) {
            scope.launch {
                effects.emit(EditorEffect.ShowMessage("Maximum of ${EditLayer.MAX_LAYERS} layers reached"))
            }
            return null
        }
        val existingNames = current.layers.map { it.name }.toSet()
        var uniqueName = baseName
        var idx = 2
        while (uniqueName in existingNames) {
            uniqueName = "$baseName $idx"
            idx++
        }
        val layer = EditLayer(
            name = uniqueName,
            maskStack = NodeMaskStack(),
            isVisible = true,
            opacity = 1f,
            inverted = false,
            order = current.layers.size
        )
        val next = current.addLayer(layer)
        val inserted = next.layers.lastOrNull { it.name == uniqueName } ?: return null
        historyManager.commit(next, actionLabel = "Add Layer: ${inserted.name}")
        syncHistoryToUiState(true)
        return inserted
    }

    private fun defaultNameForSmartTarget(target: SubjectMaskTarget): String = when (target) {
        SubjectMaskTarget.SUBJECT -> "Subject"
        SubjectMaskTarget.BACKGROUND -> "Background"
        SubjectMaskTarget.SKY -> "Sky"
    }

    private fun defaultNameForToolMode(mode: MaskToolMode): String = when (mode) {
        MaskToolMode.SUBJECT -> "Subject"
        MaskToolMode.BACKGROUND -> "Background"
        MaskToolMode.SKY -> "Sky"
        MaskToolMode.RADIAL -> "Radial"
        MaskToolMode.LINEAR -> "Linear"
        MaskToolMode.BRUSH, MaskToolMode.ERASER -> "Brush"
        MaskToolMode.LASSO -> "Lasso"
        MaskToolMode.SHAPE -> "Shape"
        MaskToolMode.MAGIC_WAND -> "Wand"
        MaskToolMode.LUMA_RANGE -> "Luminance"
        MaskToolMode.COLOR_RANGE -> "Color"
        MaskToolMode.REFINE -> "Layer"
    }
}
