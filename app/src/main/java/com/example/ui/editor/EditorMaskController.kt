package com.example.ui.editor

import android.graphics.Bitmap
import com.example.core.ai.FloatRgbImage
import com.example.core.ai.MlSubjectSegmentationRunner
import com.example.core.common.MonotonicGeneration
import com.example.core.common.ResourceLeaseManager
import com.example.core.graph.EditGraph
import com.example.core.graph.EditGraphHistoryManager
import com.example.core.graph.EditNode
import com.example.core.graph.EditNodeId
import com.example.core.graph.EditNodeKind
import com.example.core.imaging.MaskBrushPoint
import com.example.core.imaging.MaskBrushStroke
import com.example.core.imaging.MaskCombineMode
import com.example.core.imaging.MaskComponent
import com.example.core.imaging.MaskEngine
import com.example.core.imaging.MaskRefinementEngine
import com.example.core.imaging.MaskRefinementParams
import com.example.core.imaging.MaskToolMode
import com.example.core.imaging.NodeMaskStack
import com.example.core.imaging.SelectionMaskEngine
import com.example.core.imaging.SkyZoneSegmentationEngine
import com.example.core.imaging.StudioMaskPreset
import com.example.core.imaging.SubjectMaskTarget
import com.example.core.imaging.SubjectSegmentationEngine
import com.example.core.imaging.SubjectSegmentationResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Coordinates node masking workflows: brush/eraser painting, radial/linear gradients,
 * luminance/color range masks, edge-aware refinement, and subject/background/sky smart masks.
 */
internal class EditorMaskController(
    private val scope: CoroutineScope,
    private val uiState: MutableStateFlow<EditorUiState>,
    private val effects: MutableSharedFlow<EditorEffect>,
    private val stateStore: EditorSavedStateStore,
    private val historyManager: EditGraphHistoryManager,
    private val proxyBitmapLeases: ResourceLeaseManager<Bitmap>,
    private val sampleLinearColorAtCanvasUv: (Float, Float) -> Triple<Float, Float, Float>,
    private val syncHistoryToUiState: (scheduleAutoSave: Boolean) -> Unit,
    private val mlSubjectSegmentationRunner: MlSubjectSegmentationRunner? = null
) {
    private var cachedSubjectSegmentation: SubjectSegmentationResult? = null
    private var cachedSkySegmentation: SubjectSegmentationResult? = null
    private var cachedWandRgb: FloatRgbImage? = null
    private var cachedWandBitmapGen: Long = -1L

    private val smartMaskGen = MonotonicGeneration()
    private val hydrateMaskGen = MonotonicGeneration()
    private val wandMaskGen = MonotonicGeneration()
    private var smartMaskJob: Job? = null
    private var hydrateMaskJob: Job? = null
    private var wandMaskJob: Job? = null

    fun clearSegmentationCaches() {
        cachedSubjectSegmentation = null
        cachedSkySegmentation = null
        cachedWandRgb = null
        cachedWandBitmapGen = -1L
    }

    fun cancelJobs() {
        smartMaskGen.advance()
        hydrateMaskGen.advance()
        wandMaskGen.advance()
        smartMaskJob?.cancel()
        hydrateMaskJob?.cancel()
        wandMaskJob?.cancel()
        smartMaskJob = null
        hydrateMaskJob = null
        wandMaskJob = null
    }

    fun updateNodeMask(
        nodeId: EditNodeId,
        preset: StudioMaskPreset,
        inverted: Boolean,
        feather: Float
    ) {
        val current = historyManager.state().currentGraph
        val next = EditorGraphMutations.setNodeMask(current, nodeId, preset, inverted, feather)
        val label = current.findNode(nodeId)?.label ?: "Node"
        historyManager.commit(next, actionLabel = "$label Mask: ${preset.displayName}", coalesceSameAction = true)
        syncHistoryToUiState(true)
    }

    fun enterMaskMode(nodeId: EditNodeId? = null, initialComponentId: String? = null) {
        val currentGraph = historyManager.state().currentGraph
        val targetNode = (nodeId?.let { currentGraph.findNode(it) })
            ?: currentGraph.findNode(uiState.value.selectedNodeId ?: EditNodeId(""))
            ?: currentGraph.nodes.firstOrNull()
            ?: return
        if (targetNode.kind == EditNodeKind.CROP_TRANSFORM) {
            scope.launch {
                effects.emit(EditorEffect.ShowMessage("Select a tone, color, detail, or effect layer to mask"))
            }
            return
        }

        val existingStack = targetNode.effectiveMaskStack()
        val targetComp = existingStack?.findComponent(initialComponentId)
            ?: existingStack?.components?.lastOrNull()

        var nextGraph = currentGraph
        val chosenCompId: String?
        val chosenTool: MaskToolMode

        if (targetComp != null) {
            if (targetNode.maskStack == null && targetNode.maskRef != null) {
                nextGraph = currentGraph.setNodeMaskStack(targetNode.id, existingStack)
            }
            chosenCompId = targetComp.id
            chosenTool = EditorMaskMutations.toolModeForComponent(targetComp)
        } else {
            val defaultTool = uiState.value.activeMaskTool.let {
                when (it) {
                    MaskToolMode.ERASER, MaskToolMode.REFINE -> MaskToolMode.BRUSH
                    else -> it
                }
            }
            val smartDefaultTarget = smartTargetForTool(defaultTool)
            if (smartDefaultTarget != null) {
                generateOrSelectSmartMask(nodeId = targetNode.id, target = smartDefaultTarget)
                return
            }
            val (addedGraph, newId) = EditorMaskMutations.addMaskComponent(currentGraph, targetNode.id, defaultTool)
            nextGraph = addedGraph
            chosenCompId = newId
            chosenTool = defaultTool
        }

        if (nextGraph != currentGraph) {
            historyManager.commit(nextGraph, actionLabel = "${targetNode.label}: Add ${chosenTool.displayName} Mask")
            syncHistoryToUiState(true)
        }

        stateStore.saveSelectedNode(targetNode.id, uiState.value.selectedParamIndex)
        stateStore.saveIsMaskEditingMode(true)
        stateStore.saveIsLooksMode(false)
        stateStore.saveActiveMaskTool(chosenTool)
        stateStore.saveSelectedMaskComponentId(chosenCompId)
        stateStore.saveActiveSheet(EditorActiveSheet.NONE)
        stateStore.saveInteractionMode(EditorInteractionMode.TUNE)
        val smartTarget = (targetComp as? MaskComponent.SubjectSegmentation)?.target
        if (smartTarget != null) {
            stateStore.saveActiveSmartMaskTarget(smartTarget)
        }
        uiState.update { state ->
            state.copy(
                selectedNodeId = targetNode.id,
                isMaskEditingMode = true,
                isLooksMode = false,
                activeMaskTool = chosenTool,
                selectedMaskComponentId = chosenCompId,
                activeSmartMaskTarget = smartTarget ?: state.activeSmartMaskTarget,
                activeSheet = EditorActiveSheet.NONE,
                interactionMode = EditorInteractionMode.TUNE
            )
        }
    }

    fun enterMaskRefineMode(nodeId: EditNodeId? = null) {
        enterMaskMode(nodeId = nodeId, initialComponentId = null)
        selectMaskTool(MaskToolMode.REFINE)
    }

    private fun activeEditingLayerId(currentGraph: EditGraph): String? {
        val state = uiState.value
        if (!state.isMaskEditingMode) return null
        val layerId = state.editingLayerMaskId ?: return null
        return layerId.takeIf { currentGraph.findLayer(it) != null }
    }

    private fun proxyGraphForLayer(currentGraph: EditGraph, layerId: String): Pair<EditGraph, EditNode>? {
        val layer = currentGraph.findLayer(layerId) ?: return null
        val hostNode = EditNode(
            id = EditorUiState.COMMON_LAYER_MASK_HOST_NODE_ID,
            kind = EditNodeKind.EXPOSURE_TONE,
            label = layer.name,
            maskStack = layer.maskStack
        )
        return currentGraph.copy(nodes = listOf(hostNode)) to hostNode
    }

    private fun applyProxyStackBack(
        currentGraph: EditGraph,
        layerId: String,
        mutatedProxyGraph: EditGraph
    ): EditGraph {
        val updatedNode = mutatedProxyGraph.findNode(EditorUiState.COMMON_LAYER_MASK_HOST_NODE_ID)
            ?: return currentGraph
        return currentGraph.setLayerMaskStack(layerId, updatedNode.maskStack ?: NodeMaskStack())
    }

    private fun mutateActiveTarget(
        currentGraph: EditGraph,
        fallbackNodeId: EditNodeId,
        mutate: (graph: EditGraph, targetId: EditNodeId) -> EditGraph
    ): EditGraph {
        val layerId = activeEditingLayerId(currentGraph)
        if (layerId != null) {
            val (proxyGraph, hostNode) = proxyGraphForLayer(currentGraph, layerId) ?: return currentGraph
            val mutatedProxy = mutate(proxyGraph, hostNode.id)
            return if (mutatedProxy == proxyGraph) currentGraph else applyProxyStackBack(currentGraph, layerId, mutatedProxy)
        }
        return mutate(currentGraph, fallbackNodeId)
    }

    fun enterLayerMaskMode(layerId: String, initialTool: MaskToolMode? = null) {
        val currentGraph = historyManager.state().currentGraph
        val layer = currentGraph.findLayer(layerId) ?: return
        val existingStack = layer.maskStack
        val chosenCompId: String?
        val chosenTool: MaskToolMode
        var nextGraph = currentGraph

        if (initialTool != null) {
            val smartTarget = smartTargetForTool(initialTool)
            if (smartTarget != null) {
                generateOrSelectSmartMask(
                    nodeId = null,
                    target = smartTarget,
                    targetLayerId = layerId
                )
                return
            }
            val (proxyGraph, hostNode) = proxyGraphForLayer(currentGraph, layerId) ?: return
            val (addedProxy, newId) = EditorMaskMutations.addMaskComponent(proxyGraph, hostNode.id, initialTool)
            nextGraph = applyProxyStackBack(currentGraph, layerId, addedProxy)
            chosenCompId = newId
            chosenTool = initialTool
        } else {
            val existingComp = existingStack.components.lastOrNull()
            if (existingComp != null) {
                chosenCompId = existingComp.id
                chosenTool = EditorMaskMutations.toolModeForComponent(existingComp)
            } else {
                val defaultTool = MaskToolMode.RADIAL
                val (proxyGraph, hostNode) = proxyGraphForLayer(currentGraph, layerId) ?: return
                val (addedProxy, newId) = EditorMaskMutations.addMaskComponent(proxyGraph, hostNode.id, defaultTool)
                nextGraph = applyProxyStackBack(currentGraph, layerId, addedProxy)
                chosenCompId = newId
                chosenTool = defaultTool
            }
        }

        if (nextGraph != currentGraph) {
            historyManager.commit(nextGraph, actionLabel = "${layer.name}: Add ${chosenTool.displayName} Mask")
            syncHistoryToUiState(true)
        }

        stateStore.saveIsMaskEditingMode(true)
        stateStore.saveIsLooksMode(false)
        stateStore.saveActiveMaskTool(chosenTool)
        stateStore.saveSelectedMaskComponentId(chosenCompId)
        stateStore.saveShowMaskOverlay(true)
        stateStore.saveActiveSheet(EditorActiveSheet.NONE)
        stateStore.saveInteractionMode(EditorInteractionMode.TUNE)
        val smartTarget = existingStack.findComponent(chosenCompId)
            ?.let { (it as? MaskComponent.SubjectSegmentation)?.target }
        if (smartTarget != null) {
            stateStore.saveActiveSmartMaskTarget(smartTarget)
        }
        uiState.update { state ->
            state.copy(
                activeLayerId = layerId,
                editingLayerMaskId = layerId,
                isMaskEditingMode = true,
                isLooksMode = false,
                activeMaskTool = chosenTool,
                selectedMaskComponentId = chosenCompId,
                showMaskOverlay = true,
                showActiveLayerOverlay = true,
                activeSmartMaskTarget = smartTarget ?: state.activeSmartMaskTarget,
                activeSheet = EditorActiveSheet.NONE,
                interactionMode = EditorInteractionMode.TUNE
            )
        }
    }

    fun exitMaskMode() {
        if (!uiState.value.isMaskEditingMode && uiState.value.editingLayerMaskId == null) return
        stateStore.saveIsMaskEditingMode(false)
        uiState.update { it.copy(isMaskEditingMode = false, editingLayerMaskId = null) }
    }

    fun selectMaskTool(tool: MaskToolMode) {
        val currentGraph = historyManager.state().currentGraph
        val layerId = activeEditingLayerId(currentGraph)
        if (layerId != null) {
            val (proxyGraph, hostNode) = proxyGraphForLayer(currentGraph, layerId) ?: return
            val smartTarget = smartTargetForTool(tool)
            if (smartTarget != null) {
                generateOrSelectSmartMask(nodeId = null, target = smartTarget, targetLayerId = layerId)
                return
            }
            val (mutatedProxy, compId) = EditorMaskMutations.ensureOrSelectToolComponent(
                graph = proxyGraph,
                nodeId = hostNode.id,
                toolMode = tool,
                preferredComponentId = uiState.value.selectedMaskComponentId
            )
            val nextGraph = if (mutatedProxy == proxyGraph) currentGraph else applyProxyStackBack(currentGraph, layerId, mutatedProxy)
            if (nextGraph != currentGraph) {
                historyManager.commit(nextGraph, actionLabel = "${hostNode.label}: Add ${tool.displayName} Mask")
                syncHistoryToUiState(true)
            }
            stateStore.saveActiveMaskTool(tool)
            stateStore.saveSelectedMaskComponentId(compId)
            stateStore.saveInteractionMode(EditorInteractionMode.TUNE)
            uiState.update {
                it.copy(
                    activeMaskTool = tool,
                    selectedMaskComponentId = compId,
                    interactionMode = EditorInteractionMode.TUNE
                )
            }
            return
        }
        val node = currentGraph.findNode(uiState.value.selectedNodeId ?: EditNodeId("")) ?: return
        val smartTarget = smartTargetForTool(tool)
        if (smartTarget != null) {
            generateOrSelectSmartMask(nodeId = node.id, target = smartTarget)
            return
        }
        val (nextGraph, compId) = EditorMaskMutations.ensureOrSelectToolComponent(
            graph = currentGraph,
            nodeId = node.id,
            toolMode = tool,
            preferredComponentId = uiState.value.selectedMaskComponentId
        )
        if (nextGraph != currentGraph) {
            historyManager.commit(nextGraph, actionLabel = "${node.label}: Add ${tool.displayName} Mask")
            syncHistoryToUiState(true)
        }
        stateStore.saveActiveMaskTool(tool)
        stateStore.saveSelectedMaskComponentId(compId)
        stateStore.saveInteractionMode(EditorInteractionMode.TUNE)
        uiState.update {
            it.copy(
                activeMaskTool = tool,
                selectedMaskComponentId = compId,
                interactionMode = EditorInteractionMode.TUNE
            )
        }
    }

    fun addMaskComponentForActiveTool(combineMode: MaskCombineMode) {
        val currentGraph = historyManager.state().currentGraph
        val tool = uiState.value.activeMaskTool.let {
            if (it == MaskToolMode.ERASER || it == MaskToolMode.REFINE) MaskToolMode.BRUSH else it
        }
        val layerId = activeEditingLayerId(currentGraph)
        if (layerId != null) {
            val smartTarget = smartTargetForTool(tool)
            if (smartTarget != null) {
                generateOrSelectSmartMask(
                    nodeId = null,
                    target = smartTarget,
                    combineMode = combineMode,
                    forceNewLayer = true,
                    targetLayerId = layerId
                )
                return
            }
            val (proxyGraph, hostNode) = proxyGraphForLayer(currentGraph, layerId) ?: return
            val (mutatedProxy, newId) = EditorMaskMutations.addMaskComponent(proxyGraph, hostNode.id, tool, combineMode)
            val nextGraph = if (mutatedProxy == proxyGraph) currentGraph else applyProxyStackBack(currentGraph, layerId, mutatedProxy)
            if (nextGraph != currentGraph) {
                historyManager.commit(nextGraph, actionLabel = "${hostNode.label}: Add ${tool.displayName} Mask")
                stateStore.saveSelectedMaskComponentId(newId)
                uiState.update { it.copy(selectedMaskComponentId = newId) }
                syncHistoryToUiState(true)
            }
            return
        }
        val node = currentGraph.findNode(uiState.value.selectedNodeId ?: EditNodeId("")) ?: return
        val smartTarget = smartTargetForTool(tool)
        if (smartTarget != null) {
            generateOrSelectSmartMask(
                nodeId = node.id,
                target = smartTarget,
                combineMode = combineMode,
                forceNewLayer = true
            )
            return
        }
        val (nextGraph, newId) = EditorMaskMutations.addMaskComponent(currentGraph, node.id, tool, combineMode)
        if (nextGraph != currentGraph) {
            historyManager.commit(nextGraph, actionLabel = "${node.label}: Add ${tool.displayName} Mask")
            stateStore.saveSelectedMaskComponentId(newId)
            uiState.update { it.copy(selectedMaskComponentId = newId) }
            syncHistoryToUiState(true)
        }
    }

    fun generateOrSelectSmartMask(
        nodeId: EditNodeId? = null,
        target: SubjectMaskTarget,
        combineMode: MaskCombineMode = MaskCombineMode.ADD,
        forceNewLayer: Boolean = false,
        forceRecompute: Boolean = false,
        targetLayerId: String? = null
    ) {
        val currentGraph = historyManager.state().currentGraph
        val resolvedLayerId = targetLayerId ?: if (nodeId == null) activeEditingLayerId(currentGraph) else null
        val targetNode = if (resolvedLayerId != null) {
            proxyGraphForLayer(currentGraph, resolvedLayerId)?.second ?: return
        } else {
            (nodeId?.let { currentGraph.findNode(it) })
                ?: currentGraph.findNode(uiState.value.selectedNodeId ?: EditNodeId(""))
                ?: currentGraph.nodes.firstOrNull()
                ?: return
        }
        if (resolvedLayerId == null && targetNode.kind == EditNodeKind.CROP_TRANSFORM) {
            scope.launch {
                effects.emit(EditorEffect.ShowMessage("Select a tone, color, detail, or effect layer to mask"))
            }
            return
        }

        val toolForTarget = maskToolForSmartTarget(target)
        stateStore.saveActiveSmartMaskTarget(target)

        if (!forceNewLayer && !forceRecompute) {
            val stack = targetNode.effectiveMaskStack()
            val preferredSameFamily = (stack?.findComponent(uiState.value.selectedMaskComponentId) as? MaskComponent.SubjectSegmentation)
                ?.takeIf { it.target.usesForegroundSubjectMatte() == target.usesForegroundSubjectMatte() }
            val sameFamilyMatch = stack?.components?.filterIsInstance<MaskComponent.SubjectSegmentation>()
                ?.lastOrNull { it.target.usesForegroundSubjectMatte() == target.usesForegroundSubjectMatte() }
            val existing = preferredSameFamily ?: sameFamilyMatch
            if (existing != null &&
                !existing.needsGeneration &&
                existing.target.usesForegroundSubjectMatte() == target.usesForegroundSubjectMatte()
            ) {
                val updatedGraph = if (existing.target != target) {
                    if (resolvedLayerId != null) {
                        val (proxyGraph, hostNode) = proxyGraphForLayer(currentGraph, resolvedLayerId) ?: return
                        val mutatedProxy = EditorMaskMutations.setSubjectMaskTarget(proxyGraph, hostNode.id, existing.id, target)
                        applyProxyStackBack(currentGraph, resolvedLayerId, mutatedProxy)
                    } else {
                        EditorMaskMutations.setSubjectMaskTarget(currentGraph, targetNode.id, existing.id, target)
                    }
                } else {
                    currentGraph
                }
                if (updatedGraph != currentGraph) {
                    historyManager.commit(updatedGraph, actionLabel = "${targetNode.label}: ${target.displayName} Mask")
                    syncHistoryToUiState(true)
                }
                activateSmartMaskUiState(
                    nodeId = targetNode.id,
                    compId = existing.id,
                    tool = toolForTarget,
                    target = target,
                    targetLayerId = resolvedLayerId
                )
                return
            }
        }

        val cached = if (!forceRecompute) {
            if (target.usesForegroundSubjectMatte()) cachedSubjectSegmentation else cachedSkySegmentation
        } else {
            null
        }
        if (cached != null) {
            commitSmartSegmentationResult(
                nodeId = targetNode.id,
                target = target,
                result = cached,
                combineMode = combineMode,
                forceNewLayer = forceNewLayer,
                targetLayerId = resolvedLayerId
            )
            return
        }

        val maskToken = smartMaskGen.advance()
        smartMaskJob?.cancel()
        if (!proxyBitmapLeases.hasActiveResource()) {
            if (target == SubjectMaskTarget.SKY) {
                scope.launch {
                    effects.emit(EditorEffect.ShowMessage(NO_SKY_FOUND_MESSAGE))
                }
                return
            }
            val fallback = SubjectSegmentationEngine.buildFallbackResult()
            commitSmartSegmentationResult(
                nodeId = targetNode.id,
                target = target,
                result = fallback,
                combineMode = combineMode,
                forceNewLayer = forceNewLayer,
                targetLayerId = resolvedLayerId
            )
            scope.launch {
                effects.emit(EditorEffect.ShowMessage("Using soft center fallback mask"))
            }
            return
        }

        val prevUi = uiState.value
        val prevNodeId = prevUi.selectedNodeId
        val prevEditingLayerId = prevUi.editingLayerMaskId
        val prevMaskEditingMode = prevUi.isMaskEditingMode
        val prevActiveMaskTool = prevUi.activeMaskTool
        val prevActiveSmartTarget = prevUi.activeSmartMaskTarget
        val prevShowMaskOverlay = prevUi.showMaskOverlay
        val prevActiveSheet = prevUi.activeSheet

        uiState.update {
            it.copy(
                selectedNodeId = if (resolvedLayerId != null) it.selectedNodeId else targetNode.id,
                editingLayerMaskId = resolvedLayerId,
                activeLayerId = resolvedLayerId ?: it.activeLayerId,
                isMaskEditingMode = true,
                activeMaskTool = toolForTarget,
                activeSmartMaskTarget = target,
                showMaskOverlay = true,
                showActiveLayerOverlay = if (resolvedLayerId != null) true else it.showActiveLayerOverlay,
                activeSheet = EditorActiveSheet.NONE,
                isGeneratingSmartMask = true
            )
        }

        smartMaskJob = scope.launch {
            val segmented = withContext(Dispatchers.Default) {
                val lease = proxyBitmapLeases.acquireLease() ?: return@withContext null
                val leaseGen = proxyBitmapLeases.currentGeneration()
                val segResult = try {
                    val bmp = lease.value
                    if (target == SubjectMaskTarget.SKY) {
                        SkyZoneSegmentationEngine.segmentSkyBitmap(bmp).copy(
                            engineLabel = "Classic detection",
                            usedMlModel = false
                        )
                    } else {
                        segmentSubjectWithMlFallback(bmp)
                    }
                } finally {
                    proxyBitmapLeases.releaseLease(lease)
                }
                leaseGen to segResult
            }
            if (!smartMaskGen.isCurrent(maskToken)) return@launch
            val (leaseGen, result) = segmented ?: run {
                uiState.update { it.copy(isGeneratingSmartMask = false) }
                return@launch
            }
            if (leaseGen != proxyBitmapLeases.currentGeneration()) {
                uiState.update { it.copy(isGeneratingSmartMask = false) }
                return@launch
            }
            if (target == SubjectMaskTarget.SKY && result.isFallback) {
                cachedSkySegmentation = null
                uiState.update {
                    it.copy(
                        selectedNodeId = prevNodeId,
                        editingLayerMaskId = prevEditingLayerId,
                        isMaskEditingMode = prevMaskEditingMode,
                        activeMaskTool = prevActiveMaskTool,
                        activeSmartMaskTarget = prevActiveSmartTarget,
                        showMaskOverlay = prevShowMaskOverlay,
                        activeSheet = prevActiveSheet,
                        isGeneratingSmartMask = false
                    )
                }
                effects.emit(EditorEffect.ShowMessage(NO_SKY_FOUND_MESSAGE))
                return@launch
            }
            if (!forceRecompute) {
                if (target.usesForegroundSubjectMatte()) {
                    cachedSubjectSegmentation = result
                } else {
                    cachedSkySegmentation = result
                }
            }
            uiState.update { it.copy(isGeneratingSmartMask = false) }
            commitSmartSegmentationResult(
                nodeId = targetNode.id,
                target = target,
                result = result,
                combineMode = combineMode,
                forceNewLayer = forceNewLayer,
                targetLayerId = resolvedLayerId
            )
            if (result.isFallback) {
                effects.emit(EditorEffect.ShowMessage("Low contrast scene: applied soft center fallback mask"))
            }
        }
    }

    fun setActiveSubjectMaskTarget(target: SubjectMaskTarget) {
        val state = uiState.value
        val layerId = activeEditingLayerId(historyManager.state().currentGraph)
        if (layerId != null) {
            generateOrSelectSmartMask(nodeId = null, target = target, forceNewLayer = false, forceRecompute = false, targetLayerId = layerId)
            return
        }
        val nodeId = state.selectedNodeId ?: return
        generateOrSelectSmartMask(nodeId = nodeId, target = target, forceNewLayer = false, forceRecompute = false)
    }

    fun regenerateActiveSmartMask() {
        val state = uiState.value
        val layerId = activeEditingLayerId(historyManager.state().currentGraph)
        if (layerId != null) {
            generateOrSelectSmartMask(
                nodeId = null,
                target = state.activeSmartMaskTarget,
                forceNewLayer = false,
                forceRecompute = true,
                targetLayerId = layerId
            )
            return
        }
        val nodeId = state.selectedNodeId ?: return
        generateOrSelectSmartMask(
            nodeId = nodeId,
            target = state.activeSmartMaskTarget,
            forceNewLayer = false,
            forceRecompute = true
        )
    }

    private fun commitSmartSegmentationResult(
        nodeId: EditNodeId,
        target: SubjectMaskTarget,
        result: SubjectSegmentationResult,
        combineMode: MaskCombineMode,
        forceNewLayer: Boolean,
        targetLayerId: String? = null
    ) {
        val currentGraph = historyManager.state().currentGraph
        val (nextGraph, compId, hostLabel) = if (targetLayerId != null) {
            val (proxyGraph, hostNode) = proxyGraphForLayer(currentGraph, targetLayerId) ?: return
            val (mutatedProxy, cid) = EditorMaskMutations.upsertSubjectSegmentationMask(
                graph = proxyGraph,
                nodeId = hostNode.id,
                target = target,
                result = result,
                preferredComponentId = if (forceNewLayer) null else uiState.value.selectedMaskComponentId,
                combineMode = combineMode,
                forceNewLayer = forceNewLayer
            )
            Triple(applyProxyStackBack(currentGraph, targetLayerId, mutatedProxy), cid, hostNode.label)
        } else {
            val node = currentGraph.findNode(nodeId) ?: return
            val (updated, cid) = EditorMaskMutations.upsertSubjectSegmentationMask(
                graph = currentGraph,
                nodeId = nodeId,
                target = target,
                result = result,
                preferredComponentId = if (forceNewLayer) null else uiState.value.selectedMaskComponentId,
                combineMode = combineMode,
                forceNewLayer = forceNewLayer
            )
            Triple(updated, cid, node.label)
        }
        if (nextGraph != currentGraph) {
            historyManager.commit(nextGraph, actionLabel = "$hostLabel: ${target.displayName} Mask")
            syncHistoryToUiState(true)
        }
        activateSmartMaskUiState(nodeId, compId, maskToolForSmartTarget(target), target, targetLayerId = targetLayerId)
    }

    private fun activateSmartMaskUiState(
        nodeId: EditNodeId,
        compId: String?,
        tool: MaskToolMode,
        target: SubjectMaskTarget,
        targetLayerId: String? = null
    ) {
        if (targetLayerId == null) {
            stateStore.saveSelectedNode(nodeId, uiState.value.selectedParamIndex)
        }
        stateStore.saveIsMaskEditingMode(true)
        stateStore.saveActiveMaskTool(tool)
        stateStore.saveSelectedMaskComponentId(compId)
        stateStore.saveShowMaskOverlay(true)
        stateStore.saveActiveSmartMaskTarget(target)
        stateStore.saveActiveSheet(EditorActiveSheet.NONE)
        stateStore.saveInteractionMode(EditorInteractionMode.TUNE)
        uiState.update { state ->
            state.copy(
                selectedNodeId = if (targetLayerId != null) state.selectedNodeId else nodeId,
                editingLayerMaskId = targetLayerId,
                activeLayerId = targetLayerId ?: state.activeLayerId,
                isMaskEditingMode = true,
                activeMaskTool = tool,
                selectedMaskComponentId = compId,
                showMaskOverlay = true,
                showActiveLayerOverlay = if (targetLayerId != null) true else state.showActiveLayerOverlay,
                activeSmartMaskTarget = target,
                activeSheet = EditorActiveSheet.NONE,
                interactionMode = EditorInteractionMode.TUNE,
                isGeneratingSmartMask = false
            )
        }
    }

    fun hydratePendingSubjectMasksIfNeeded() {
        val graph = historyManager.state().currentGraph
        var needSubject = false
        var needSky = false
        for (node in graph.nodes) {
            node.effectiveMaskStack()?.components?.forEach { comp ->
                if (comp is MaskComponent.SubjectSegmentation && comp.needsGeneration) {
                    if (comp.target.usesForegroundSubjectMatte()) needSubject = true else needSky = true
                }
            }
        }
        for (layer in graph.layers) {
            layer.maskStack.components.forEach { comp ->
                if (comp is MaskComponent.SubjectSegmentation && comp.needsGeneration) {
                    if (comp.target.usesForegroundSubjectMatte()) needSubject = true else needSky = true
                }
            }
        }
        if (!needSubject && !needSky) return

        val hydrateToken = hydrateMaskGen.advance()
        hydrateMaskJob?.cancel()
        hydrateMaskJob = scope.launch {
            val computed = withContext(Dispatchers.Default) {
                val lease = proxyBitmapLeases.acquireLease() ?: return@withContext null
                val leaseGen = proxyBitmapLeases.currentGeneration()
                val resTriple = try {
                    val bmp = lease.value
                    val subjRes = if (needSubject) {
                        cachedSubjectSegmentation ?: segmentSubjectWithMlFallback(bmp)
                    } else null
                    val skyRes = if (needSky) {
                        cachedSkySegmentation ?: SkyZoneSegmentationEngine.segmentSkyBitmap(bmp).copy(
                            engineLabel = "Classic detection",
                            usedMlModel = false
                        )
                    } else null
                    Triple(leaseGen, subjRes, skyRes)
                } finally {
                    proxyBitmapLeases.releaseLease(lease)
                }
                resTriple
            } ?: return@launch
            if (!hydrateMaskGen.isCurrent(hydrateToken)) return@launch
            val (leaseGen, subjRes, skyRes) = computed
            if (leaseGen != proxyBitmapLeases.currentGeneration()) return@launch
            if (subjRes != null) cachedSubjectSegmentation = subjRes
            cachedSkySegmentation = skyRes?.takeIf { !it.isFallback }
            var droppedFallbackSky = false

            val latest = historyManager.state().currentGraph
            var updated = latest
            for (node in latest.nodes) {
                val stack = node.effectiveMaskStack() ?: continue
                if (stack.components.none { it is MaskComponent.SubjectSegmentation && it.needsGeneration }) continue
                val nextComponents = stack.components.mapNotNull { comp ->
                    if (comp is MaskComponent.SubjectSegmentation && comp.needsGeneration) {
                        val isSky = !comp.target.usesForegroundSubjectMatte()
                        val res = if (isSky) skyRes else subjRes
                        when {
                            res != null && isSky && res.isFallback -> {
                                droppedFallbackSky = true
                                null
                            }
                            res != null -> {
                                comp.copy(
                                    maskWidth = res.width,
                                    maskHeight = res.height,
                                    alphaB64 = res.alphaB64,
                                    confidence = res.confidence,
                                    isFallback = res.isFallback,
                                    engineLabel = res.engineLabel,
                                    usedMlModel = res.usedMlModel
                                ).sanitized()
                            }
                            else -> comp
                        }
                    } else {
                        comp
                    }
                }
                val nextStack = stack.copy(components = nextComponents)
                updated = updated.setNodeMaskStack(node.id, nextStack)
            }
            for (layer in latest.layers) {
                val stack = layer.maskStack
                if (stack.components.none { it is MaskComponent.SubjectSegmentation && it.needsGeneration }) continue
                val nextComponents = stack.components.mapNotNull { comp ->
                    if (comp is MaskComponent.SubjectSegmentation && comp.needsGeneration) {
                        val isSky = !comp.target.usesForegroundSubjectMatte()
                        val res = if (isSky) skyRes else subjRes
                        when {
                            res != null && isSky && res.isFallback -> {
                                droppedFallbackSky = true
                                null
                            }
                            res != null -> {
                                comp.copy(
                                    maskWidth = res.width,
                                    maskHeight = res.height,
                                    alphaB64 = res.alphaB64,
                                    confidence = res.confidence,
                                    isFallback = res.isFallback,
                                    engineLabel = res.engineLabel,
                                    usedMlModel = res.usedMlModel
                                ).sanitized()
                            }
                            else -> comp
                        }
                    } else {
                        comp
                    }
                }
                updated = updated.setLayerMaskStack(layer.id, stack.copy(components = nextComponents))
            }
            if (updated != latest) {
                historyManager.commit(updated, actionLabel = "Re-evaluate Smart Mask")
                syncHistoryToUiState(true)
            }
            if (droppedFallbackSky) {
                effects.emit(EditorEffect.ShowMessage(NO_SKY_FOUND_MESSAGE))
            }
        }
    }

    fun selectMaskComponent(componentId: String) {
        val currentGraph = historyManager.state().currentGraph
        val layerId = activeEditingLayerId(currentGraph)
        val comp = if (layerId != null) {
            currentGraph.findLayer(layerId)?.maskStack?.findComponent(componentId)
        } else {
            currentGraph.findNode(uiState.value.selectedNodeId ?: EditNodeId(""))
                ?.effectiveMaskStack()?.findComponent(componentId)
        } ?: return
        val tool = EditorMaskMutations.toolModeForComponent(comp)
        val target = (comp as? MaskComponent.SubjectSegmentation)?.target
        stateStore.saveSelectedMaskComponentId(componentId)
        stateStore.saveActiveMaskTool(tool)
        if (target != null) {
            stateStore.saveActiveSmartMaskTarget(target)
        }
        uiState.update {
            it.copy(
                selectedMaskComponentId = componentId,
                activeMaskTool = tool,
                activeSmartMaskTarget = target ?: it.activeSmartMaskTarget
            )
        }
    }

    private fun smartTargetForTool(tool: MaskToolMode): SubjectMaskTarget? = when (tool) {
        MaskToolMode.SUBJECT -> SubjectMaskTarget.SUBJECT
        MaskToolMode.BACKGROUND -> SubjectMaskTarget.BACKGROUND
        MaskToolMode.SKY -> SubjectMaskTarget.SKY
        else -> null
    }

    private fun maskToolForSmartTarget(target: SubjectMaskTarget): MaskToolMode = when (target) {
        SubjectMaskTarget.SUBJECT -> MaskToolMode.SUBJECT
        SubjectMaskTarget.BACKGROUND -> MaskToolMode.BACKGROUND
        SubjectMaskTarget.SKY -> MaskToolMode.SKY
    }

    fun selectMaskRefinementParam(index: Int) {
        val clamped = index.coerceIn(0, MaskRefinementParams.PARAM_COUNT - 1)
        stateStore.saveMaskRefinementParamIndex(clamped)
        uiState.update {
            it.copy(
                activeMaskRefinementParamIndex = clamped,
                gestureOverlay = it.gestureOverlay.copy(showParamHud = true)
            )
        }
    }

    fun applyActiveMaskRefinementValue(value: Float) {
        val idx = uiState.value.activeMaskRefinementParamIndex.coerceIn(0, MaskRefinementParams.PARAM_COUNT - 1)
        updateActiveMaskRefinement { cur ->
            MaskRefinementEngine.withParamValue(cur, idx, value)
        }
    }

    private fun mutateActiveTargetPair(
        currentGraph: EditGraph,
        fallbackNodeId: EditNodeId,
        mutate: (graph: EditGraph, targetId: EditNodeId) -> Pair<EditGraph, String?>
    ): Pair<EditGraph, String?> {
        val layerId = activeEditingLayerId(currentGraph)
        if (layerId != null) {
            val (proxyGraph, hostNode) = proxyGraphForLayer(currentGraph, layerId) ?: return currentGraph to null
            val (mutatedProxy, compId) = mutate(proxyGraph, hostNode.id)
            val nextGraph = if (mutatedProxy == proxyGraph) currentGraph else applyProxyStackBack(currentGraph, layerId, mutatedProxy)
            return nextGraph to compId
        }
        return mutate(currentGraph, fallbackNodeId)
    }

    private fun activeMaskLabel(currentGraph: EditGraph): String? {
        val layerId = activeEditingLayerId(currentGraph)
        if (layerId != null) return currentGraph.findLayer(layerId)?.name
        return currentGraph.findNode(uiState.value.selectedNodeId ?: EditNodeId(""))?.label
    }

    private fun activeMaskStack(currentGraph: EditGraph): NodeMaskStack? {
        val layerId = activeEditingLayerId(currentGraph)
        if (layerId != null) return currentGraph.findLayer(layerId)?.maskStack
        return currentGraph.findNode(uiState.value.selectedNodeId ?: EditNodeId(""))?.effectiveMaskStack()
    }

    private fun fallbackNodeId(): EditNodeId = uiState.value.selectedNodeId ?: EditNodeId("")

    private fun hasActiveMaskTarget(currentGraph: EditGraph): Boolean =
        activeEditingLayerId(currentGraph) != null ||
            (uiState.value.selectedNodeId?.let { currentGraph.findNode(it) != null } == true)

    fun updateActiveMaskRefinement(transform: (MaskRefinementParams) -> MaskRefinementParams) {
        val currentGraph = historyManager.state().currentGraph
        if (!hasActiveMaskTarget(currentGraph)) return
        val nextGraph = mutateActiveTarget(currentGraph, fallbackNodeId()) { g, id ->
            EditorMaskMutations.updateMaskRefinement(g, id, transform)
        }
        if (nextGraph != currentGraph) {
            val label = MaskRefinementEngine.paramLabel(uiState.value.activeMaskRefinementParamIndex)
            historyManager.commit(nextGraph, actionLabel = "Mask Refine: $label", coalesceSameAction = true)
            syncHistoryToUiState(true)
        }
    }

    fun resetActiveMaskRefinement() {
        val currentGraph = historyManager.state().currentGraph
        if (!hasActiveMaskTarget(currentGraph)) return
        val nextGraph = mutateActiveTarget(currentGraph, fallbackNodeId()) { g, id ->
            EditorMaskMutations.resetMaskRefinement(g, id)
        }
        if (nextGraph != currentGraph) {
            historyManager.commit(nextGraph, actionLabel = "Reset Mask Refine")
            syncHistoryToUiState(true)
            uiState.update { it.copy(gestureOverlay = it.gestureOverlay.copy(showParamHud = true)) }
        }
    }

    fun updateActiveRadialMask(transform: (MaskComponent.RadialGradient) -> MaskComponent.RadialGradient) {
        val state = uiState.value
        val currentGraph = historyManager.state().currentGraph
        if (!hasActiveMaskTarget(currentGraph)) return
        val compId = state.selectedMaskComponentId ?: return
        val nextGraph = mutateActiveTarget(currentGraph, fallbackNodeId()) { g, id ->
            EditorMaskMutations.updateRadialComponent(g, id, compId, transform)
        }
        if (nextGraph != currentGraph) {
            historyManager.commit(nextGraph, actionLabel = "Adjust Radial Mask", coalesceSameAction = true)
            syncHistoryToUiState(true)
        }
    }

    fun updateActiveLinearMask(transform: (MaskComponent.LinearGradient) -> MaskComponent.LinearGradient) {
        val state = uiState.value
        val currentGraph = historyManager.state().currentGraph
        if (!hasActiveMaskTarget(currentGraph)) return
        val compId = state.selectedMaskComponentId ?: return
        val nextGraph = mutateActiveTarget(currentGraph, fallbackNodeId()) { g, id ->
            EditorMaskMutations.updateLinearComponent(g, id, compId, transform)
        }
        if (nextGraph != currentGraph) {
            historyManager.commit(nextGraph, actionLabel = "Adjust Linear Mask", coalesceSameAction = true)
            syncHistoryToUiState(true)
        }
    }

    fun updateActiveLuminanceRange(transform: (MaskComponent.LuminanceRange) -> MaskComponent.LuminanceRange) {
        val state = uiState.value
        val currentGraph = historyManager.state().currentGraph
        if (!hasActiveMaskTarget(currentGraph)) return
        val compId = state.selectedMaskComponentId ?: return
        val nextGraph = mutateActiveTarget(currentGraph, fallbackNodeId()) { g, id ->
            EditorMaskMutations.updateLuminanceRangeComponent(g, id, compId, transform)
        }
        if (nextGraph != currentGraph) {
            historyManager.commit(nextGraph, actionLabel = "Adjust Luminance Range", coalesceSameAction = true)
            syncHistoryToUiState(true)
        }
    }

    fun applyLuminanceRangePreset(preset: MaskComponent.LuminanceRange) {
        val state = uiState.value
        val currentGraph = historyManager.state().currentGraph
        if (!hasActiveMaskTarget(currentGraph)) return
        val compId = state.selectedMaskComponentId ?: return
        val nextGraph = mutateActiveTarget(currentGraph, fallbackNodeId()) { g, id ->
            EditorMaskMutations.updateLuminanceRangeComponent(g, id, compId) { cur ->
                preset.copy(
                    id = cur.id,
                    isEnabled = true,
                    combineMode = cur.combineMode,
                    inverted = cur.inverted,
                    opacity = cur.opacity
                ).sanitized()
            }
        }
        if (nextGraph != currentGraph) {
            historyManager.commit(nextGraph, actionLabel = "Luminance Preset: ${preset.label}")
            syncHistoryToUiState(true)
        }
    }

    fun updateActiveColorRange(transform: (MaskComponent.ColorRange) -> MaskComponent.ColorRange) {
        val state = uiState.value
        val currentGraph = historyManager.state().currentGraph
        if (!hasActiveMaskTarget(currentGraph)) return
        val compId = state.selectedMaskComponentId ?: return
        val nextGraph = mutateActiveTarget(currentGraph, fallbackNodeId()) { g, id ->
            EditorMaskMutations.updateColorRangeComponent(g, id, compId, transform)
        }
        if (nextGraph != currentGraph) {
            historyManager.commit(nextGraph, actionLabel = "Adjust Color Range", coalesceSameAction = true)
            syncHistoryToUiState(true)
        }
    }

    fun pickColorRangeSample(u: Float, v: Float) {
        val state = uiState.value
        val currentGraph = historyManager.state().currentGraph
        if (!hasActiveMaskTarget(currentGraph)) return
        val (sr, sg, sb) = sampleLinearColorAtCanvasUv(u, v)
        val (nextGraph, compId) = mutateActiveTargetPair(currentGraph, fallbackNodeId()) { g, id ->
            EditorMaskMutations.upsertColorRangeSample(
                graph = g,
                nodeId = id,
                preferredComponentId = state.selectedMaskComponentId,
                sampleX = u.coerceIn(0f, 1f),
                sampleY = v.coerceIn(0f, 1f),
                targetR = sr,
                targetG = sg,
                targetB = sb
            )
        }
        if (nextGraph != currentGraph) {
            historyManager.commit(nextGraph, actionLabel = "Sample Color Range", coalesceSameAction = true)
            stateStore.saveSelectedMaskComponentId(compId)
            uiState.update {
                it.copy(
                    selectedMaskComponentId = compId,
                    gestureOverlay = it.gestureOverlay.copy(hasInteractedWithGesture = true)
                )
            }
            syncHistoryToUiState(true)
        }
    }

    fun addMaskBrushStroke(rawPoints: List<MaskBrushPoint>) {
        if (rawPoints.isEmpty()) return
        val state = uiState.value
        val currentGraph = historyManager.state().currentGraph
        val hostLabel = activeMaskLabel(currentGraph) ?: return
        val brush = state.maskBrushSettings.sanitized()
        val simplified = MaskEngine.simplifyStrokePoints(
            rawPoints = rawPoints,
            minSpacingUv = (brush.size * 0.16f).coerceIn(0.0025f, 0.014f)
        )
        if (simplified.isEmpty()) return
        val isEraser = state.activeMaskTool == MaskToolMode.ERASER
        val stroke = MaskBrushStroke(
            points = simplified,
            size = brush.size,
            feather = brush.feather,
            flow = brush.flow,
            opacity = brush.opacity,
            isEraser = isEraser
        ).sanitized()
        val (nextGraph, compId) = mutateActiveTargetPair(currentGraph, fallbackNodeId()) { g, id ->
            EditorMaskMutations.appendBrushStroke(
                graph = g,
                nodeId = id,
                preferredComponentId = state.selectedMaskComponentId,
                stroke = stroke
            )
        }
        if (nextGraph != currentGraph) {
            val action = if (isEraser) "$hostLabel: Erase Mask" else "$hostLabel: Paint Mask"
            historyManager.commit(nextGraph, actionLabel = action)
            stateStore.saveSelectedMaskComponentId(compId)
            uiState.update {
                it.copy(
                    selectedMaskComponentId = compId,
                    gestureOverlay = it.gestureOverlay.copy(hasInteractedWithGesture = true)
                )
            }
            syncHistoryToUiState(true)
        }
    }

    fun undoLastMaskBrushStroke() {
        val state = uiState.value
        val currentGraph = historyManager.state().currentGraph
        if (!hasActiveMaskTarget(currentGraph)) return
        val nextGraph = mutateActiveTarget(currentGraph, fallbackNodeId()) { g, id ->
            EditorMaskMutations.undoLastBrushStroke(g, id, state.selectedMaskComponentId)
        }
        if (nextGraph != currentGraph) {
            historyManager.commit(nextGraph, actionLabel = "Undo Mask Stroke")
            syncHistoryToUiState(true)
        }
    }

    fun setLassoPoints(points: List<MaskBrushPoint>, isPolygonMode: Boolean) {
        val state = uiState.value
        val currentGraph = historyManager.state().currentGraph
        if (!hasActiveMaskTarget(currentGraph)) return
        val (nextGraph, compId) = mutateActiveTargetPair(currentGraph, fallbackNodeId()) { g, id ->
            EditorMaskMutations.setLassoPoints(
                graph = g,
                nodeId = id,
                preferredComponentId = state.selectedMaskComponentId,
                points = points,
                isPolygonMode = isPolygonMode
            )
        }
        if (nextGraph != currentGraph) {
            historyManager.commit(nextGraph, actionLabel = "Lasso Mask")
            stateStore.saveSelectedMaskComponentId(compId)
            uiState.update {
                it.copy(
                    selectedMaskComponentId = compId,
                    gestureOverlay = it.gestureOverlay.copy(hasInteractedWithGesture = true)
                )
            }
            syncHistoryToUiState(true)
        }
    }

    fun setLassoPolygonMode(isPolygonMode: Boolean) {
        val state = uiState.value
        val currentGraph = historyManager.state().currentGraph
        if (!hasActiveMaskTarget(currentGraph)) return
        val nextGraph = mutateActiveTarget(currentGraph, fallbackNodeId()) { g, id ->
            EditorMaskMutations.setLassoPolygonMode(
                graph = g,
                nodeId = id,
                componentId = state.selectedMaskComponentId,
                isPolygonMode = isPolygonMode
            )
        }
        if (nextGraph != currentGraph) {
            historyManager.commit(nextGraph, actionLabel = "Lasso Mode", coalesceSameAction = true)
            syncHistoryToUiState(true)
        }
    }

    fun updateActiveShapeMask(transform: (MaskComponent.Shape) -> MaskComponent.Shape) {
        val state = uiState.value
        val currentGraph = historyManager.state().currentGraph
        if (!hasActiveMaskTarget(currentGraph)) return
        val compId = state.selectedMaskComponentId ?: return
        val nextGraph = mutateActiveTarget(currentGraph, fallbackNodeId()) { g, id ->
            EditorMaskMutations.updateShapeComponent(g, id, compId, transform)
        }
        if (nextGraph != currentGraph) {
            historyManager.commit(nextGraph, actionLabel = "Adjust Shape Mask", coalesceSameAction = true)
            syncHistoryToUiState(true)
        }
    }

    fun pickMagicWandSeed(u: Float, v: Float) {
        val state = uiState.value
        val currentGraph = historyManager.state().currentGraph
        val stack = activeMaskStack(currentGraph) ?: return
        val layerId = activeEditingLayerId(currentGraph)
        val nodeId = fallbackNodeId()
        val existing = (stack.findComponent(state.selectedMaskComponentId) as? MaskComponent.MagicWand)
            ?: stack.components.filterIsInstance<MaskComponent.MagicWand>().lastOrNull()
        val tol = existing?.tolerance ?: MaskComponent.DEFAULT_WAND_TOLERANCE
        val contiguous = existing?.contiguous ?: true
        val feather = existing?.feather ?: 0f
        runMagicWandSelection(
            nodeId = nodeId,
            targetLayerId = layerId,
            preferredComponentId = existing?.id ?: state.selectedMaskComponentId,
            seedX = u.coerceIn(0f, 1f),
            seedY = v.coerceIn(0f, 1f),
            tolerance = tol,
            contiguous = contiguous,
            feather = feather,
            coalesce = false
        )
    }

    fun updateMagicWandParams(
        tolerance: Float? = null,
        contiguous: Boolean? = null,
        feather: Float? = null
    ) {
        val state = uiState.value
        val currentGraph = historyManager.state().currentGraph
        val stack = activeMaskStack(currentGraph) ?: return
        val layerId = activeEditingLayerId(currentGraph)
        val nodeId = fallbackNodeId()
        val existing = (stack.findComponent(state.selectedMaskComponentId) as? MaskComponent.MagicWand)
            ?: stack.components.filterIsInstance<MaskComponent.MagicWand>().lastOrNull()
            ?: return
        runMagicWandSelection(
            nodeId = nodeId,
            targetLayerId = layerId,
            preferredComponentId = existing.id,
            seedX = existing.seedX,
            seedY = existing.seedY,
            tolerance = (tolerance ?: existing.tolerance).coerceIn(MaskComponent.MIN_WAND_TOLERANCE, 1f),
            contiguous = contiguous ?: existing.contiguous,
            feather = (feather ?: existing.feather).coerceIn(0f, 1f),
            coalesce = true
        )
    }

    private fun runMagicWandSelection(
        nodeId: EditNodeId,
        targetLayerId: String?,
        preferredComponentId: String?,
        seedX: Float,
        seedY: Float,
        tolerance: Float,
        contiguous: Boolean,
        feather: Float,
        coalesce: Boolean
    ) {
        val token = wandMaskGen.advance()
        wandMaskJob?.cancel()
        wandMaskJob = scope.launch {
            val result = withContext(Dispatchers.Default) {
                val rgbImg = acquireWandRgbImage() ?: return@withContext null
                currentCoroutineContext().ensureActive()
                SelectionMaskEngine.computeMagicWandMask(
                    rgb = rgbImg.rgb,
                    width = rgbImg.width,
                    height = rgbImg.height,
                    seedU = seedX,
                    seedV = seedY,
                    tolerance = tolerance,
                    contiguous = contiguous,
                    feather = feather
                )
            } ?: return@launch
            if (!wandMaskGen.isCurrent(token)) return@launch
            val latest = historyManager.state().currentGraph
            val (nextGraph, compId) = if (targetLayerId != null) {
                val (proxyGraph, hostNode) = proxyGraphForLayer(latest, targetLayerId) ?: return@launch
                val (mutatedProxy, cid) = EditorMaskMutations.upsertMagicWandMask(
                    graph = proxyGraph,
                    nodeId = hostNode.id,
                    preferredComponentId = preferredComponentId,
                    seedX = seedX,
                    seedY = seedY,
                    tolerance = tolerance,
                    contiguous = contiguous,
                    feather = feather,
                    result = result
                )
                applyProxyStackBack(latest, targetLayerId, mutatedProxy) to cid
            } else {
                EditorMaskMutations.upsertMagicWandMask(
                    graph = latest,
                    nodeId = nodeId,
                    preferredComponentId = preferredComponentId,
                    seedX = seedX,
                    seedY = seedY,
                    tolerance = tolerance,
                    contiguous = contiguous,
                    feather = feather,
                    result = result
                )
            }
            if (nextGraph != latest) {
                historyManager.commit(
                    nextGraph,
                    actionLabel = "Magic Wand",
                    coalesceSameAction = coalesce
                )
                stateStore.saveSelectedMaskComponentId(compId)
                uiState.update {
                    it.copy(
                        selectedMaskComponentId = compId,
                        gestureOverlay = it.gestureOverlay.copy(hasInteractedWithGesture = true)
                    )
                }
                syncHistoryToUiState(true)
            }
        }
    }

    private fun acquireWandRgbImage(): FloatRgbImage? {
        val leaseGen = proxyBitmapLeases.currentGeneration()
        val cached = cachedWandRgb
        if (cached != null && cachedWandBitmapGen == leaseGen) {
            return cached
        }
        val lease = proxyBitmapLeases.acquireLease() ?: return null
        return try {
            val bmp = lease.value
            if (bmp.isRecycled || bmp.width <= 0 || bmp.height <= 0) return null
            val rgb = downsampleBitmapToFloatRgb(bmp, SelectionMaskEngine.MAX_WAND_LONG_EDGE)
            cachedWandRgb = rgb
            cachedWandBitmapGen = leaseGen
            rgb
        } finally {
            proxyBitmapLeases.releaseLease(lease)
        }
    }

    fun toggleMaskOverlay() {
        val next = !uiState.value.showMaskOverlay
        stateStore.saveShowMaskOverlay(next)
        uiState.update { it.copy(showMaskOverlay = next) }
    }

    fun toggleActiveMaskInvert() {
        val state = uiState.value
        val currentGraph = historyManager.state().currentGraph
        if (!hasActiveMaskTarget(currentGraph)) return
        val compId = state.selectedMaskComponentId
        val nextGraph = mutateActiveTarget(currentGraph, fallbackNodeId()) { g, id ->
            if (compId != null) {
                EditorMaskMutations.toggleComponentInverted(g, id, compId)
            } else {
                EditorMaskMutations.toggleGlobalMaskInverted(g, id)
            }
        }
        if (nextGraph != currentGraph) {
            historyManager.commit(nextGraph, actionLabel = "Invert Mask")
            syncHistoryToUiState(true)
        }
    }

    fun setActiveMaskCombineMode(mode: MaskCombineMode) {
        val state = uiState.value
        val currentGraph = historyManager.state().currentGraph
        if (!hasActiveMaskTarget(currentGraph)) return
        val compId = state.selectedMaskComponentId ?: return
        val nextGraph = mutateActiveTarget(currentGraph, fallbackNodeId()) { g, id ->
            EditorMaskMutations.setComponentCombineMode(g, id, compId, mode)
        }
        if (nextGraph != currentGraph) {
            historyManager.commit(nextGraph, actionLabel = "Mask Combine: ${mode.displayName}")
            syncHistoryToUiState(true)
        }
    }

    fun adjustActiveMaskFeather(delta: Float) {
        val state = uiState.value
        val currentGraph = historyManager.state().currentGraph
        if (!hasActiveMaskTarget(currentGraph)) return
        val compId = state.selectedMaskComponentId ?: return
        val nextGraph = mutateActiveTarget(currentGraph, fallbackNodeId()) { g, id ->
            EditorMaskMutations.adjustComponentFeather(g, id, compId, delta)
        }
        if (nextGraph != currentGraph) {
            historyManager.commit(nextGraph, actionLabel = "Mask Feather", coalesceSameAction = true)
            syncHistoryToUiState(true)
        }
    }

    fun adjustActiveMaskOpacity(delta: Float) {
        val state = uiState.value
        val currentGraph = historyManager.state().currentGraph
        if (!hasActiveMaskTarget(currentGraph)) return
        val compId = state.selectedMaskComponentId
        val nextGraph = mutateActiveTarget(currentGraph, fallbackNodeId()) { g, id ->
            if (compId != null) {
                EditorMaskMutations.adjustComponentOpacity(g, id, compId, delta)
            } else {
                EditorMaskMutations.adjustGlobalMaskOpacity(g, id, delta)
            }
        }
        if (nextGraph != currentGraph) {
            historyManager.commit(nextGraph, actionLabel = "Mask Opacity", coalesceSameAction = true)
            syncHistoryToUiState(true)
        }
    }

    fun adjustMaskBrushSettings(
        sizeDelta: Float,
        featherDelta: Float,
        flowDelta: Float,
        opacityDelta: Float
    ) {
        val cur = uiState.value.maskBrushSettings
        val next = cur.copy(
            size = cur.size + sizeDelta,
            feather = cur.feather + featherDelta,
            flow = cur.flow + flowDelta,
            opacity = cur.opacity + opacityDelta
        ).sanitized()
        stateStore.saveMaskBrushSettings(next)
        uiState.update { it.copy(maskBrushSettings = next) }
    }

    fun toggleMaskComponentEnabled(nodeId: EditNodeId, componentId: String) {
        val currentGraph = historyManager.state().currentGraph
        val nextGraph = EditorMaskMutations.toggleComponentEnabled(currentGraph, nodeId, componentId)
        if (nextGraph != currentGraph) {
            historyManager.commit(nextGraph, actionLabel = "Toggle Mask Component")
            syncHistoryToUiState(true)
        }
    }

    fun toggleMaskComponentInverted(nodeId: EditNodeId, componentId: String) {
        val currentGraph = historyManager.state().currentGraph
        val nextGraph = EditorMaskMutations.toggleComponentInverted(currentGraph, nodeId, componentId)
        if (nextGraph != currentGraph) {
            historyManager.commit(nextGraph, actionLabel = "Invert Mask Component")
            syncHistoryToUiState(true)
        }
    }

    fun renameMaskComponent(nodeId: EditNodeId, componentId: String, newLabel: String) {
        val currentGraph = historyManager.state().currentGraph
        val nextGraph = EditorMaskMutations.renameComponent(currentGraph, nodeId, componentId, newLabel)
        if (nextGraph != currentGraph) {
            historyManager.commit(nextGraph, actionLabel = "Rename Mask")
            syncHistoryToUiState(true)
        }
    }

    fun setMaskComponentCombineMode(nodeId: EditNodeId, componentId: String, mode: MaskCombineMode) {
        val currentGraph = historyManager.state().currentGraph
        val nextGraph = EditorMaskMutations.setComponentCombineMode(currentGraph, nodeId, componentId, mode)
        if (nextGraph != currentGraph) {
            historyManager.commit(nextGraph, actionLabel = "Mask Mode: ${mode.displayName}")
            syncHistoryToUiState(true)
        }
    }

    fun duplicateMaskComponent(nodeId: EditNodeId, componentId: String) {
        val currentGraph = historyManager.state().currentGraph
        val (nextGraph, dupId) = EditorMaskMutations.duplicateComponent(currentGraph, nodeId, componentId)
        if (nextGraph != currentGraph) {
            historyManager.commit(nextGraph, actionLabel = "Duplicate Mask Component")
            if (dupId != null) {
                stateStore.saveSelectedMaskComponentId(dupId)
                uiState.update { it.copy(selectedMaskComponentId = dupId) }
            }
            syncHistoryToUiState(true)
        }
    }

    fun removeMaskComponent(nodeId: EditNodeId, componentId: String) {
        val currentGraph = historyManager.state().currentGraph
        val (nextGraph, nextSelected) = EditorMaskMutations.removeComponent(currentGraph, nodeId, componentId)
        if (nextGraph != currentGraph) {
            historyManager.commit(nextGraph, actionLabel = "Remove Mask Component")
            stateStore.saveSelectedMaskComponentId(nextSelected)
            uiState.update { it.copy(selectedMaskComponentId = nextSelected) }
            syncHistoryToUiState(true)
        }
    }

    fun toggleGlobalMaskInverted(nodeId: EditNodeId) {
        val currentGraph = historyManager.state().currentGraph
        val nextGraph = EditorMaskMutations.toggleGlobalMaskInverted(currentGraph, nodeId)
        if (nextGraph != currentGraph) {
            historyManager.commit(nextGraph, actionLabel = "Invert Node Mask")
            syncHistoryToUiState(true)
        }
    }

    fun adjustGlobalMaskOpacity(nodeId: EditNodeId, delta: Float) {
        val currentGraph = historyManager.state().currentGraph
        val nextGraph = EditorMaskMutations.adjustGlobalMaskOpacity(currentGraph, nodeId, delta)
        if (nextGraph != currentGraph) {
            historyManager.commit(nextGraph, actionLabel = "Node Mask Opacity", coalesceSameAction = true)
            syncHistoryToUiState(true)
        }
    }

    fun clearNodeMask(nodeId: EditNodeId) {
        val currentGraph = historyManager.state().currentGraph
        val nextGraph = EditorMaskMutations.clearNodeMask(currentGraph, nodeId)
        if (nextGraph != currentGraph) {
            historyManager.commit(nextGraph, actionLabel = "Clear Mask")
            stateStore.saveSelectedMaskComponentId(null)
            uiState.update { it.copy(selectedMaskComponentId = null) }
            syncHistoryToUiState(true)
        }
    }

    fun clearActiveNodeMask() {
        val currentGraph = historyManager.state().currentGraph
        val layerId = activeEditingLayerId(currentGraph)
        if (layerId != null) {
            val nextGraph = currentGraph.setLayerMaskStack(layerId, NodeMaskStack())
            if (nextGraph != currentGraph) {
                historyManager.commit(nextGraph, actionLabel = "Clear Layer Mask")
                stateStore.saveSelectedMaskComponentId(null)
                uiState.update { it.copy(selectedMaskComponentId = null) }
                syncHistoryToUiState(true)
            }
            return
        }
        val nodeId = uiState.value.selectedNodeId ?: return
        clearNodeMask(nodeId)
    }

    private suspend fun segmentSubjectWithMlFallback(bitmap: Bitmap): SubjectSegmentationResult {
        val runner = mlSubjectSegmentationRunner
        if (runner != null && runner.isAvailableInManifest() && !bitmap.isRecycled && bitmap.width > 0 && bitmap.height > 0) {
            currentCoroutineContext().ensureActive()
            val inputLongEdge = runner.preferredInputLongEdge()
            val modelInputRgb = downsampleBitmapToFloatRgb(bitmap, inputLongEdge)
            val mlOut = try {
                runner.segmentOrNull(modelInputRgb, maxGridEdge = inputLongEdge)
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                null
            }
            if (mlOut != null) {
                currentCoroutineContext().ensureActive()
                // Refine coarse ML matte edges against a higher-resolution photo guide (up to 512px)
                val guideLongEdge = maxOf(bitmap.width, bitmap.height).coerceIn(inputLongEdge, 512)
                val guideRgb = downsampleBitmapToFloatRgb(bitmap, guideLongEdge)
                val refinedAlpha = MaskRefinementEngine.refineSegmentationMatteWithGuide(
                    lowResAlpha = mlOut.alphaGrid,
                    lowW = mlOut.width,
                    lowH = mlOut.height,
                    guideRgb = guideRgb.rgb,
                    guideW = guideRgb.width,
                    guideH = guideRgb.height
                )
                return SubjectSegmentationResult(
                    width = guideRgb.width,
                    height = guideRgb.height,
                    alphaGrid = refinedAlpha,
                    alphaB64 = SubjectSegmentationEngine.encodeAlphaB64(refinedAlpha),
                    confidence = mlOut.confidence,
                    isFallback = false,
                    engineLabel = "AI model",
                    usedMlModel = true
                )
            }
        }
        return SubjectSegmentationEngine.segmentBitmap(bitmap).copy(
            engineLabel = "Classic detection",
            usedMlModel = false
        )
    }

    private fun downsampleBitmapToFloatRgb(source: Bitmap, maxEdge: Int): FloatRgbImage {
        val srcW = source.width.coerceAtLeast(1)
        val srcH = source.height.coerceAtLeast(1)
        val scale = maxEdge.toFloat() / maxOf(srcW, srcH).toFloat()
        val dstW = if (scale < 1f) (srcW * scale).toInt().coerceAtLeast(8) else srcW
        val dstH = if (scale < 1f) (srcH * scale).toInt().coerceAtLeast(8) else srcH
        val target = if (dstW != srcW || dstH != srcH) {
            Bitmap.createScaledBitmap(source, dstW, dstH, true)
        } else {
            source
        }
        return try {
            val count = dstW * dstH
            val argb = IntArray(count)
            target.getPixels(argb, 0, dstW, 0, 0, dstW, dstH)
            val rgb = FloatArray(count * 3)
            val inv255 = 1f / 255f
            for (i in 0 until count) {
                val px = argb[i]
                val o = i * 3
                rgb[o] = ((px shr 16) and 0xFF) * inv255
                rgb[o + 1] = ((px shr 8) and 0xFF) * inv255
                rgb[o + 2] = (px and 0xFF) * inv255
            }
            FloatRgbImage(dstW, dstH, rgb)
        } finally {
            if (target !== source && !target.isRecycled) {
                runCatching { target.recycle() }
            }
        }
    }

    companion object {
        const val NO_SKY_FOUND_MESSAGE = "No sky found in this photo"
    }
}
