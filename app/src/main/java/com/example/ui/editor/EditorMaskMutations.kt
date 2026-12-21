package com.example.ui.editor

import com.example.core.graph.EditGraph
import com.example.core.graph.EditNode
import com.example.core.graph.EditNodeId
import com.example.core.imaging.MagicWandResult
import com.example.core.imaging.MaskBrushPoint
import com.example.core.imaging.MaskBrushStroke
import com.example.core.imaging.MaskCombineMode
import com.example.core.imaging.MaskComponent
import com.example.core.imaging.MaskRefinementParams
import com.example.core.imaging.MaskToolMode
import com.example.core.imaging.NodeMaskStack
import com.example.core.imaging.SelectionMaskEngine
import com.example.core.imaging.SubjectMaskTarget
import com.example.core.imaging.SubjectSegmentationResult

/**
 * Pure, immutable graph mutation helpers for PixelEdge's multi-component selective masking engine.
 * Every mutation preserves full undo/redo history and triggers minimal downstream dirty invalidation.
 */
internal object EditorMaskMutations {

    fun currentStackForNode(node: EditNode): NodeMaskStack =
        node.effectiveMaskStack() ?: NodeMaskStack()

    fun addMaskComponent(
        graph: EditGraph,
        nodeId: EditNodeId,
        toolMode: MaskToolMode,
        combineMode: MaskCombineMode = MaskCombineMode.ADD
    ): Pair<EditGraph, String?> {
        val node = graph.findNode(nodeId) ?: return graph to null
        val stack = currentStackForNode(node)
        if (stack.components.size >= NodeMaskStack.MAX_COMPONENTS) {
            return graph to stack.components.lastOrNull()?.id
        }
        val countOfType = stack.components.count { matchesTool(it, toolMode) }
        val suffix = if (countOfType == 0) "" else " ${countOfType + 1}"
        val newComponent: MaskComponent = when (toolMode) {
            MaskToolMode.RADIAL -> MaskComponent.RadialGradient(
                label = "Radial$suffix",
                combineMode = combineMode
            )
            MaskToolMode.LINEAR -> MaskComponent.LinearGradient(
                label = "Linear$suffix",
                combineMode = combineMode
            )
            MaskToolMode.BRUSH, MaskToolMode.ERASER -> MaskComponent.BrushLayer(
                label = "Brush$suffix",
                combineMode = combineMode
            )
            MaskToolMode.LUMA_RANGE -> MaskComponent.LuminanceRange.highlightsPreset().copy(
                label = "Luminance$suffix",
                combineMode = combineMode
            )
            MaskToolMode.COLOR_RANGE -> MaskComponent.ColorRange(
                label = "Color$suffix",
                combineMode = combineMode
            )
            MaskToolMode.SUBJECT -> MaskComponent.SubjectSegmentation(
                label = "Subject$suffix",
                combineMode = combineMode,
                target = SubjectMaskTarget.SUBJECT
            )
            MaskToolMode.BACKGROUND -> MaskComponent.SubjectSegmentation(
                label = "Background$suffix",
                combineMode = combineMode,
                target = SubjectMaskTarget.BACKGROUND
            )
            MaskToolMode.SKY -> MaskComponent.SubjectSegmentation(
                label = "Sky$suffix",
                combineMode = combineMode,
                target = SubjectMaskTarget.SKY
            )
            MaskToolMode.LASSO -> MaskComponent.Lasso(
                label = "Lasso$suffix",
                combineMode = combineMode
            )
            MaskToolMode.SHAPE -> MaskComponent.Shape(
                label = "Shape$suffix",
                combineMode = combineMode
            )
            MaskToolMode.MAGIC_WAND -> MaskComponent.MagicWand(
                label = "Wand$suffix",
                combineMode = combineMode
            )
            MaskToolMode.REFINE -> MaskComponent.RadialGradient(
                label = "Radial$suffix",
                combineMode = combineMode
            )
        }
        val updatedStack = stack.addComponent(newComponent)
        return graph.setNodeMaskStack(nodeId, updatedStack) to newComponent.id
    }

    fun ensureOrSelectToolComponent(
        graph: EditGraph,
        nodeId: EditNodeId,
        toolMode: MaskToolMode,
        preferredComponentId: String?
    ): Pair<EditGraph, String?> {
        val node = graph.findNode(nodeId) ?: return graph to null
        val stack = currentStackForNode(node)
        if (toolMode == MaskToolMode.REFINE) {
            if (stack.isEmpty) {
                return addMaskComponent(graph, nodeId, MaskToolMode.RADIAL, MaskCombineMode.ADD)
            }
            val preserved = stack.findComponent(preferredComponentId) ?: stack.components.lastOrNull()
            val nextGraph = if (node.maskStack == null && node.maskRef != null) {
                graph.setNodeMaskStack(nodeId, stack)
            } else {
                graph
            }
            return nextGraph to preserved?.id
        }
        val existingPreferred = stack.findComponent(preferredComponentId)?.takeIf { matchesTool(it, toolMode) }
        if (existingPreferred != null) {
            val nextGraph = if (node.maskStack == null && node.maskRef != null) {
                graph.setNodeMaskStack(nodeId, stack)
            } else {
                graph
            }
            return nextGraph to existingPreferred.id
        }
        val existingMatch = stack.components.lastOrNull { matchesTool(it, toolMode) }
        if (existingMatch != null) {
            val nextGraph = if (node.maskStack == null && node.maskRef != null) {
                graph.setNodeMaskStack(nodeId, stack)
            } else {
                graph
            }
            return nextGraph to existingMatch.id
        }
        // For Eraser, do not create an empty brush layer if none exists unless user paints.
        // For Subject/Background/Sky without an existing segmentation layer, ViewModel triggers async segmentation.
        if (toolMode == MaskToolMode.ERASER ||
            toolMode == MaskToolMode.SUBJECT ||
            toolMode == MaskToolMode.BACKGROUND ||
            toolMode == MaskToolMode.SKY
        ) {
            return graph to stack.components.lastOrNull()?.id
        }
        return addMaskComponent(graph, nodeId, toolMode, MaskCombineMode.ADD)
    }

    fun upsertSubjectSegmentationMask(
        graph: EditGraph,
        nodeId: EditNodeId,
        target: SubjectMaskTarget,
        result: SubjectSegmentationResult,
        preferredComponentId: String?,
        combineMode: MaskCombineMode = MaskCombineMode.ADD,
        forceNewLayer: Boolean = false
    ): Pair<EditGraph, String?> {
        val node = graph.findNode(nodeId) ?: return graph to null
        val stack = currentStackForNode(node)
        val existing = if (forceNewLayer) {
            null
        } else {
            (stack.findComponent(preferredComponentId) as? MaskComponent.SubjectSegmentation)
                ?: stack.components.filterIsInstance<MaskComponent.SubjectSegmentation>().lastOrNull()
        }
        return if (existing != null) {
            val updatedStack = stack.updateComponent(existing.id) { comp ->
                val subj = comp as MaskComponent.SubjectSegmentation
                subj.withTarget(target).copy(
                    isEnabled = true,
                    maskWidth = result.width,
                    maskHeight = result.height,
                    alphaB64 = result.alphaB64,
                    confidence = result.confidence,
                    isFallback = result.isFallback,
                    engineLabel = result.engineLabel,
                    usedMlModel = result.usedMlModel
                ).sanitized()
            }
            graph.setNodeMaskStack(nodeId, updatedStack) to existing.id
        } else {
            if (stack.components.size >= NodeMaskStack.MAX_COMPONENTS) {
                return graph to stack.components.lastOrNull()?.id
            }
            val countOfType = stack.components.count { it is MaskComponent.SubjectSegmentation }
            val suffix = if (countOfType == 0) "" else " ${countOfType + 1}"
            val created = MaskComponent.SubjectSegmentation(
                label = "${target.displayName}$suffix",
                combineMode = combineMode,
                target = target,
                maskWidth = result.width,
                maskHeight = result.height,
                alphaB64 = result.alphaB64,
                confidence = result.confidence,
                isFallback = result.isFallback,
                engineLabel = result.engineLabel,
                usedMlModel = result.usedMlModel
            ).sanitized()
            graph.setNodeMaskStack(nodeId, stack.addComponent(created)) to created.id
        }
    }

    fun setSubjectMaskTarget(
        graph: EditGraph,
        nodeId: EditNodeId,
        componentId: String,
        target: SubjectMaskTarget
    ): EditGraph = mutateStack(graph, nodeId) { stack ->
        stack.updateComponent(componentId) { comp ->
            if (comp is MaskComponent.SubjectSegmentation) {
                comp.withTarget(target)
            } else {
                comp
            }
        }
    }

    fun updateRadialComponent(
        graph: EditGraph,
        nodeId: EditNodeId,
        componentId: String,
        transform: (MaskComponent.RadialGradient) -> MaskComponent.RadialGradient
    ): EditGraph = mutateStack(graph, nodeId) { stack ->
        stack.updateComponent(componentId) { comp ->
            if (comp is MaskComponent.RadialGradient) transform(comp) else comp
        }
    }

    fun updateLinearComponent(
        graph: EditGraph,
        nodeId: EditNodeId,
        componentId: String,
        transform: (MaskComponent.LinearGradient) -> MaskComponent.LinearGradient
    ): EditGraph = mutateStack(graph, nodeId) { stack ->
        stack.updateComponent(componentId) { comp ->
            if (comp is MaskComponent.LinearGradient) transform(comp) else comp
        }
    }

    fun updateLuminanceRangeComponent(
        graph: EditGraph,
        nodeId: EditNodeId,
        componentId: String,
        transform: (MaskComponent.LuminanceRange) -> MaskComponent.LuminanceRange
    ): EditGraph = mutateStack(graph, nodeId) { stack ->
        stack.updateComponent(componentId) { comp ->
            if (comp is MaskComponent.LuminanceRange) transform(comp) else comp
        }
    }

    fun updateColorRangeComponent(
        graph: EditGraph,
        nodeId: EditNodeId,
        componentId: String,
        transform: (MaskComponent.ColorRange) -> MaskComponent.ColorRange
    ): EditGraph = mutateStack(graph, nodeId) { stack ->
        stack.updateComponent(componentId) { comp ->
            if (comp is MaskComponent.ColorRange) transform(comp) else comp
        }
    }

    fun upsertColorRangeSample(
        graph: EditGraph,
        nodeId: EditNodeId,
        preferredComponentId: String?,
        sampleX: Float,
        sampleY: Float,
        targetR: Float,
        targetG: Float,
        targetB: Float
    ): Pair<EditGraph, String?> {
        val node = graph.findNode(nodeId) ?: return graph to null
        val stack = currentStackForNode(node)
        val existing = (stack.findComponent(preferredComponentId) as? MaskComponent.ColorRange)
            ?: stack.components.filterIsInstance<MaskComponent.ColorRange>().lastOrNull()
        return if (existing != null) {
            val updated = stack.updateComponent(existing.id) { comp ->
                val cr = comp as MaskComponent.ColorRange
                cr.copy(
                    isEnabled = true,
                    sampleX = sampleX,
                    sampleY = sampleY,
                    targetR = targetR,
                    targetG = targetG,
                    targetB = targetB
                )
            }
            graph.setNodeMaskStack(nodeId, updated) to existing.id
        } else {
            val created = MaskComponent.ColorRange(
                label = "Color",
                sampleX = sampleX,
                sampleY = sampleY,
                targetR = targetR,
                targetG = targetG,
                targetB = targetB
            )
            graph.setNodeMaskStack(nodeId, stack.addComponent(created)) to created.id
        }
    }

    fun appendBrushStroke(
        graph: EditGraph,
        nodeId: EditNodeId,
        preferredComponentId: String?,
        stroke: MaskBrushStroke
    ): Pair<EditGraph, String?> {
        val node = graph.findNode(nodeId) ?: return graph to null
        val cleanStroke = stroke.sanitized()
        if (cleanStroke.points.isEmpty()) return graph to preferredComponentId
        var stack = currentStackForNode(node)
        val targetBrush = (stack.findComponent(preferredComponentId) as? MaskComponent.BrushLayer)
            ?: stack.components.filterIsInstance<MaskComponent.BrushLayer>().lastOrNull()

        val targetId: String
        if (targetBrush != null) {
            targetId = targetBrush.id
            stack = stack.updateComponent(targetId) { comp ->
                val b = comp as MaskComponent.BrushLayer
                b.copy(
                    isEnabled = true,
                    strokes = (b.strokes + cleanStroke).takeLast(MaskBrushStroke.MAX_STROKES_PER_LAYER)
                )
            }
        } else {
            val newLayer = MaskComponent.BrushLayer(
                label = "Brush",
                combineMode = if (cleanStroke.isEraser) MaskCombineMode.SUBTRACT else MaskCombineMode.ADD,
                strokes = listOf(
                    if (cleanStroke.isEraser) cleanStroke.copy(isEraser = false) else cleanStroke
                )
            )
            targetId = newLayer.id
            stack = stack.addComponent(newLayer)
        }
        return graph.setNodeMaskStack(nodeId, stack) to targetId
    }

    fun undoLastBrushStroke(
        graph: EditGraph,
        nodeId: EditNodeId,
        componentId: String?
    ): EditGraph = mutateStack(graph, nodeId) { stack ->
        val target = (stack.findComponent(componentId) as? MaskComponent.BrushLayer)
            ?: stack.components.filterIsInstance<MaskComponent.BrushLayer>().lastOrNull()
            ?: return@mutateStack stack
        if (target.strokes.isEmpty()) return@mutateStack stack
        stack.updateComponent(target.id) { comp ->
            val b = comp as MaskComponent.BrushLayer
            b.copy(strokes = b.strokes.dropLast(1))
        }
    }

    fun toggleComponentEnabled(
        graph: EditGraph,
        nodeId: EditNodeId,
        componentId: String
    ): EditGraph = mutateStack(graph, nodeId) { stack ->
        stack.updateComponent(componentId) { it.withEnabled(!it.isEnabled) }
    }

    fun toggleComponentInverted(
        graph: EditGraph,
        nodeId: EditNodeId,
        componentId: String
    ): EditGraph = mutateStack(graph, nodeId) { stack ->
        stack.updateComponent(componentId) { it.withInverted(!it.inverted) }
    }

    fun renameComponent(
        graph: EditGraph,
        nodeId: EditNodeId,
        componentId: String,
        newLabel: String
    ): EditGraph {
        val cleanLabel = newLabel.trim().take(40)
        if (cleanLabel.isEmpty()) return graph
        return mutateStack(graph, nodeId) { stack ->
            stack.updateComponent(componentId) { comp ->
                when (comp) {
                    is MaskComponent.RadialGradient -> comp.copy(label = cleanLabel)
                    is MaskComponent.LinearGradient -> comp.copy(label = cleanLabel)
                    is MaskComponent.BrushLayer -> comp.copy(label = cleanLabel)
                    is MaskComponent.LuminanceRange -> comp.copy(label = cleanLabel)
                    is MaskComponent.ColorRange -> comp.copy(label = cleanLabel)
                    is MaskComponent.SubjectSegmentation -> comp.copy(label = cleanLabel)
                    is MaskComponent.Lasso -> comp.copy(label = cleanLabel)
                    is MaskComponent.Shape -> comp.copy(label = cleanLabel)
                    is MaskComponent.MagicWand -> comp.copy(label = cleanLabel)
                }
            }
        }
    }

    fun setLassoPoints(
        graph: EditGraph,
        nodeId: EditNodeId,
        preferredComponentId: String?,
        points: List<MaskBrushPoint>,
        isPolygonMode: Boolean
    ): Pair<EditGraph, String?> {
        val node = graph.findNode(nodeId) ?: return graph to null
        var stack = currentStackForNode(node)
        val existing = (stack.findComponent(preferredComponentId) as? MaskComponent.Lasso)
            ?: stack.components.filterIsInstance<MaskComponent.Lasso>().lastOrNull()
        val cleanPts = SelectionMaskEngine.simplifyLassoPoints(points)
        val targetId: String
        if (existing != null) {
            targetId = existing.id
            stack = stack.updateComponent(targetId) { comp ->
                val l = comp as MaskComponent.Lasso
                l.copy(isEnabled = true, points = cleanPts, isPolygonMode = isPolygonMode).sanitized()
            }
        } else {
            val count = stack.components.count { it is MaskComponent.Lasso }
            val suffix = if (count == 0) "" else " ${count + 1}"
            val created = MaskComponent.Lasso(
                label = "Lasso$suffix",
                points = cleanPts,
                isPolygonMode = isPolygonMode
            ).sanitized()
            targetId = created.id
            stack = stack.addComponent(created)
        }
        return graph.setNodeMaskStack(nodeId, stack) to targetId
    }

    fun setLassoPolygonMode(
        graph: EditGraph,
        nodeId: EditNodeId,
        componentId: String?,
        isPolygonMode: Boolean
    ): EditGraph = mutateStack(graph, nodeId) { stack ->
        val id = componentId ?: stack.components.filterIsInstance<MaskComponent.Lasso>().lastOrNull()?.id
            ?: return@mutateStack stack
        stack.updateComponent(id) { comp ->
            if (comp is MaskComponent.Lasso) comp.copy(isPolygonMode = isPolygonMode) else comp
        }
    }

    fun updateShapeComponent(
        graph: EditGraph,
        nodeId: EditNodeId,
        componentId: String,
        transform: (MaskComponent.Shape) -> MaskComponent.Shape
    ): EditGraph = mutateStack(graph, nodeId) { stack ->
        stack.updateComponent(componentId) { comp ->
            if (comp is MaskComponent.Shape) transform(comp) else comp
        }
    }

    fun upsertMagicWandMask(
        graph: EditGraph,
        nodeId: EditNodeId,
        preferredComponentId: String?,
        seedX: Float,
        seedY: Float,
        tolerance: Float,
        contiguous: Boolean,
        feather: Float,
        result: MagicWandResult
    ): Pair<EditGraph, String?> {
        val node = graph.findNode(nodeId) ?: return graph to null
        var stack = currentStackForNode(node)
        val existing = (stack.findComponent(preferredComponentId) as? MaskComponent.MagicWand)
            ?: stack.components.filterIsInstance<MaskComponent.MagicWand>().lastOrNull()
        val targetId: String
        if (existing != null) {
            targetId = existing.id
            stack = stack.updateComponent(targetId) { comp ->
                val w = comp as MaskComponent.MagicWand
                w.copy(
                    isEnabled = true,
                    seedX = seedX,
                    seedY = seedY,
                    tolerance = tolerance,
                    contiguous = contiguous,
                    feather = feather,
                    maskWidth = result.width,
                    maskHeight = result.height,
                    alphaB64 = result.alphaB64
                ).sanitized()
            }
        } else {
            val count = stack.components.count { it is MaskComponent.MagicWand }
            val suffix = if (count == 0) "" else " ${count + 1}"
            val created = MaskComponent.MagicWand(
                label = "Wand$suffix",
                seedX = seedX,
                seedY = seedY,
                tolerance = tolerance,
                contiguous = contiguous,
                feather = feather,
                maskWidth = result.width,
                maskHeight = result.height,
                alphaB64 = result.alphaB64
            ).sanitized()
            targetId = created.id
            stack = stack.addComponent(created)
        }
        return graph.setNodeMaskStack(nodeId, stack) to targetId
    }

    fun setComponentCombineMode(
        graph: EditGraph,
        nodeId: EditNodeId,
        componentId: String,
        mode: MaskCombineMode
    ): EditGraph = mutateStack(graph, nodeId) { stack ->
        stack.updateComponent(componentId) { it.withCombineMode(mode) }
    }

    fun adjustComponentFeather(
        graph: EditGraph,
        nodeId: EditNodeId,
        componentId: String,
        delta: Float
    ): EditGraph = mutateStack(graph, nodeId) { stack ->
        stack.updateComponent(componentId) { comp ->
            when (comp) {
                is MaskComponent.RadialGradient -> comp.copy(feather = (comp.feather + delta).coerceIn(MaskComponent.MIN_FEATHER, 1f))
                is MaskComponent.LinearGradient -> comp.copy(feather = (comp.feather + delta).coerceIn(MaskComponent.MIN_FEATHER, 1f))
                is MaskComponent.LuminanceRange -> {
                    val nextFeather = (comp.feather + delta).coerceIn(MaskComponent.MIN_FEATHER, 1f)
                    val nextLow = if (comp.minLuminance > 0.001f || comp.lowFeather > 0.001f) {
                        (comp.lowFeather + delta * 0.5f).coerceIn(0f, 0.65f)
                    } else 0f
                    val nextHigh = if (comp.maxLuminance < 0.999f || comp.highFeather > 0.001f) {
                        (comp.highFeather + delta * 0.5f).coerceIn(0f, 0.65f)
                    } else 0f
                    comp.copy(feather = nextFeather, lowFeather = nextLow, highFeather = nextHigh)
                }
                is MaskComponent.ColorRange -> comp.copy(
                    smoothness = (comp.smoothness + delta).coerceIn(MaskComponent.MIN_FEATHER, 1f)
                )
                is MaskComponent.Lasso -> comp.copy(feather = (comp.feather + delta).coerceIn(0f, 1f))
                is MaskComponent.Shape -> comp.copy(feather = (comp.feather + delta).coerceIn(0f, 1f))
                is MaskComponent.MagicWand -> comp.copy(feather = (comp.feather + delta).coerceIn(0f, 1f))
                is MaskComponent.BrushLayer, is MaskComponent.SubjectSegmentation -> comp
            }
        }
    }

    fun adjustComponentOpacity(
        graph: EditGraph,
        nodeId: EditNodeId,
        componentId: String,
        delta: Float
    ): EditGraph = mutateStack(graph, nodeId) { stack ->
        stack.updateComponent(componentId) { comp ->
            comp.withOpacity((comp.opacity + delta).coerceIn(0.05f, 1f))
        }
    }

    fun duplicateComponent(
        graph: EditGraph,
        nodeId: EditNodeId,
        componentId: String
    ): Pair<EditGraph, String?> {
        val node = graph.findNode(nodeId) ?: return graph to null
        val (updated, dupId) = currentStackForNode(node).duplicateComponent(componentId)
        if (dupId == null) return graph to null
        return graph.setNodeMaskStack(nodeId, updated) to dupId
    }

    fun removeComponent(
        graph: EditGraph,
        nodeId: EditNodeId,
        componentId: String
    ): Pair<EditGraph, String?> {
        val node = graph.findNode(nodeId) ?: return graph to null
        val updated = currentStackForNode(node).removeComponent(componentId)
        val nextGraph = if (updated.isEmpty) {
            clearNodeMask(graph, nodeId)
        } else {
            graph.setNodeMaskStack(nodeId, updated)
        }
        return nextGraph to updated.components.lastOrNull()?.id
    }

    fun updateMaskRefinement(
        graph: EditGraph,
        nodeId: EditNodeId,
        transform: (MaskRefinementParams) -> MaskRefinementParams
    ): EditGraph = mutateStack(graph, nodeId) { stack ->
        if (stack.isEmpty) stack
        else stack.copy(refinement = transform(stack.refinement).sanitized())
    }

    fun resetMaskRefinement(
        graph: EditGraph,
        nodeId: EditNodeId
    ): EditGraph = mutateStack(graph, nodeId) { stack ->
        if (stack.isEmpty) stack else stack.copy(refinement = MaskRefinementParams())
    }

    fun toggleGlobalMaskInverted(
        graph: EditGraph,
        nodeId: EditNodeId
    ): EditGraph = mutateStack(graph, nodeId) { stack ->
        if (stack.isEmpty) stack else stack.copy(inverted = !stack.inverted)
    }

    fun adjustGlobalMaskOpacity(
        graph: EditGraph,
        nodeId: EditNodeId,
        delta: Float
    ): EditGraph = mutateStack(graph, nodeId) { stack ->
        if (stack.isEmpty) stack else stack.copy(opacity = (stack.clampedOpacity + delta).coerceIn(0.05f, 1f))
    }

    fun clearNodeMask(
        graph: EditGraph,
        nodeId: EditNodeId
    ): EditGraph = graph.updateNode(nodeId) { node ->
        node.copy(maskRef = null, maskStack = null)
    }

    fun toolModeForComponent(component: MaskComponent?): MaskToolMode = when (component) {
        is MaskComponent.RadialGradient -> MaskToolMode.RADIAL
        is MaskComponent.LinearGradient -> MaskToolMode.LINEAR
        is MaskComponent.BrushLayer -> MaskToolMode.BRUSH
        is MaskComponent.LuminanceRange -> MaskToolMode.LUMA_RANGE
        is MaskComponent.ColorRange -> MaskToolMode.COLOR_RANGE
        is MaskComponent.SubjectSegmentation -> when (component.target) {
            SubjectMaskTarget.SUBJECT -> MaskToolMode.SUBJECT
            SubjectMaskTarget.BACKGROUND -> MaskToolMode.BACKGROUND
            SubjectMaskTarget.SKY -> MaskToolMode.SKY
        }
        is MaskComponent.Lasso -> MaskToolMode.LASSO
        is MaskComponent.Shape -> MaskToolMode.SHAPE
        is MaskComponent.MagicWand -> MaskToolMode.MAGIC_WAND
        else -> MaskToolMode.RADIAL
    }

    private fun matchesTool(comp: MaskComponent, tool: MaskToolMode): Boolean = when (tool) {
        MaskToolMode.RADIAL -> comp is MaskComponent.RadialGradient
        MaskToolMode.LINEAR -> comp is MaskComponent.LinearGradient
        MaskToolMode.BRUSH, MaskToolMode.ERASER -> comp is MaskComponent.BrushLayer
        MaskToolMode.LUMA_RANGE -> comp is MaskComponent.LuminanceRange
        MaskToolMode.COLOR_RANGE -> comp is MaskComponent.ColorRange
        MaskToolMode.SUBJECT, MaskToolMode.BACKGROUND ->
            comp is MaskComponent.SubjectSegmentation && comp.target.usesForegroundSubjectMatte()
        MaskToolMode.SKY ->
            comp is MaskComponent.SubjectSegmentation && comp.target == SubjectMaskTarget.SKY
        MaskToolMode.LASSO -> comp is MaskComponent.Lasso
        MaskToolMode.SHAPE -> comp is MaskComponent.Shape
        MaskToolMode.MAGIC_WAND -> comp is MaskComponent.MagicWand
        MaskToolMode.REFINE -> false
    }

    private fun mutateStack(
        graph: EditGraph,
        nodeId: EditNodeId,
        transform: (NodeMaskStack) -> NodeMaskStack
    ): EditGraph {
        val node = graph.findNode(nodeId) ?: return graph
        val current = currentStackForNode(node)
        val updated = transform(current).sanitized()
        return if (updated.isEmpty) {
            clearNodeMask(graph, nodeId)
        } else {
            graph.setNodeMaskStack(nodeId, updated)
        }
    }
}
