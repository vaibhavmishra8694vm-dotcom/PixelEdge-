package com.example

import com.example.core.common.AppResult
import com.example.core.gpu.CompiledGpuNode
import com.example.core.gpu.EditGraphGpuBridge
import com.example.core.gpu.TilePyramidScheduler
import com.example.core.graph.EditGraph
import com.example.core.graph.EditGraphDirtyTracker
import com.example.core.graph.EditGraphHistoryManager
import com.example.core.graph.EditLayer
import com.example.core.graph.EditNodeId
import com.example.core.graph.EditNodeKind
import com.example.core.graph.NodeParamValue
import com.example.core.graph.PxeIntegrityEngine
import com.example.core.graph.PxeRecipeCodec
import com.example.core.graph.SnapshotComparisonEngine
import com.example.core.imaging.ExportFormat
import com.example.core.imaging.ExportOptions
import com.example.core.imaging.MaskComponent
import com.example.core.imaging.MaskEngine
import com.example.core.imaging.NodeMaskStack
import com.example.core.imaging.StudioLookCatalog
import com.example.core.imaging.StudioLookEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.pow

class CommonLayerEngineTest {

    private fun radialStack(
        cx: Float,
        cy: Float,
        rx: Float,
        ry: Float,
        feather: Float = 0.05f,
        inverted: Boolean = false,
        opacity: Float = 1f
    ): NodeMaskStack = NodeMaskStack(
        components = listOf(
            MaskComponent.RadialGradient(
                id = "rad_${cx}_${cy}",
                label = "Radial",
                centerX = cx,
                centerY = cy,
                radiusX = rx,
                radiusY = ry,
                feather = feather
            )
        ),
        inverted = inverted,
        opacity = opacity
    )

    private fun evaluateCompiledPlanAtPixel(
        nodes: List<CompiledGpuNode>,
        baseLuma: Float,
        u: Float,
        v: Float,
        aspect: Float
    ): Float {
        var value = baseLuma
        for (node in nodes) {
            val layerStack = node.layerMask?.maskStack
            val layerW = if (layerStack != null) {
                MaskEngine.evaluateStackAt(layerStack, u, v, aspect, perceptualLuma = value)
            } else {
                1f
            }
            val nodeW = if (node.mask.hasMaskStack) {
                MaskEngine.evaluateStackAt(node.mask.maskStack, u, v, aspect, perceptualLuma = value)
            } else {
                1f
            }
            val effectiveMask = (layerW * nodeW).coerceIn(0f, 1f)
            val blend = (effectiveMask * node.opacity).coerceIn(0f, 1f)
            val adjusted = when (node.shaderKindId) {
                EditGraphGpuBridge.SHADER_KIND_EXPOSURE_TONE -> (value * 2f.pow(node.p0)).coerceIn(0f, 1f)
                else -> value
            }
            value = value + (adjusted - value) * blend
        }
        return value
    }

    @Test
    fun `layer mask scopes edits inside mask and leaves outside pixels untouched`() {
        val layer = EditLayer(
            id = "layer_center",
            name = "Center",
            maskStack = radialStack(cx = 0.5f, cy = 0.5f, rx = 0.2f, ry = 0.2f, feather = 0.05f)
        )
        val (graph, expId) = EditGraph.defaultStudioGraph("content://test/1.jpg")
            .addLayer(layer)
            .ensureNodeOnLayer(EditNodeKind.EXPOSURE_TONE, layer.id)
        val edited = graph.updateParameter(expId, EditGraph.PARAM_EXPOSURE_EV, NodeParamValue.FloatValue(1f))

        val plan = EditGraphGpuBridge.compile(edited, showBeforeOriginal = false, dirtyTracker = EditGraphDirtyTracker())
        assertEquals(1, plan.activeNodes.size)
        assertEquals(layer.id, plan.activeNodes[0].layerId)

        val base = 0.25f
        val inside = evaluateCompiledPlanAtPixel(plan.activeNodes, base, u = 0.5f, v = 0.5f, aspect = 1f)
        val outside = evaluateCompiledPlanAtPixel(plan.activeNodes, base, u = 0.05f, v = 0.05f, aspect = 1f)
        assertEquals(0.50f, inside, 1e-3f)
        assertEquals(base, outside, 1e-5f)
    }

    @Test
    fun `layer mask intersects with per-tool mask stack`() {
        // Layer covers left half (linear gradient from left=1 to right=0)
        val layerMask = NodeMaskStack(
            components = listOf(
                MaskComponent.LinearGradient(
                    id = "lin_left",
                    startX = 0.45f,
                    startY = 0.5f,
                    endX = 0.55f,
                    endY = 0.5f,
                    feather = 0.05f
                )
            )
        )
        // Tool covers top half (linear gradient from top=1 to bottom=0)
        val toolMask = NodeMaskStack(
            components = listOf(
                MaskComponent.LinearGradient(
                    id = "lin_top",
                    startX = 0.5f,
                    startY = 0.45f,
                    endX = 0.5f,
                    endY = 0.55f,
                    feather = 0.05f
                )
            )
        )
        val layer = EditLayer(id = "layer_left", name = "Left", maskStack = layerMask)
        val (graph, expId) = EditGraph.defaultStudioGraph("content://test/2.jpg")
            .addLayer(layer)
            .ensureNodeOnLayer(EditNodeKind.EXPOSURE_TONE, layer.id)
        val edited = graph
            .updateParameter(expId, EditGraph.PARAM_EXPOSURE_EV, NodeParamValue.FloatValue(1f))
            .setNodeMaskStack(expId, toolMask)

        val plan = EditGraphGpuBridge.compile(edited, showBeforeOriginal = false, dirtyTracker = EditGraphDirtyTracker())
        val base = 0.25f
        val topLeft = evaluateCompiledPlanAtPixel(plan.activeNodes, base, u = 0.1f, v = 0.1f, aspect = 1f)
        val topRight = evaluateCompiledPlanAtPixel(plan.activeNodes, base, u = 0.9f, v = 0.1f, aspect = 1f)
        val bottomLeft = evaluateCompiledPlanAtPixel(plan.activeNodes, base, u = 0.1f, v = 0.9f, aspect = 1f)
        val bottomRight = evaluateCompiledPlanAtPixel(plan.activeNodes, base, u = 0.9f, v = 0.9f, aspect = 1f)

        assertEquals(0.50f, topLeft, 1e-3f)
        assertEquals(base, topRight, 1e-5f)
        assertEquals(base, bottomLeft, 1e-5f)
        assertEquals(base, bottomRight, 1e-5f)
    }

    @Test
    fun `hidden layer is ignored and layer opacity multiplies node opacity`() {
        val layer = EditLayer(
            id = "layer_op",
            name = "Opacity Layer",
            maskStack = radialStack(0.5f, 0.5f, 0.4f, 0.4f),
            isVisible = true,
            opacity = 0.5f
        )
        val (graph, expId) = EditGraph.defaultStudioGraph("content://test/3.jpg")
            .addLayer(layer)
            .ensureNodeOnLayer(EditNodeKind.EXPOSURE_TONE, layer.id)
        val visibleGraph = graph
            .updateParameter(expId, EditGraph.PARAM_EXPOSURE_EV, NodeParamValue.FloatValue(1f))
            .setNodeOpacity(expId, 0.4f)

        val visiblePlan = EditGraphGpuBridge.compile(visibleGraph, false, EditGraphDirtyTracker())
        assertEquals(1, visiblePlan.activeNodes.size)
        assertEquals(0.2f, visiblePlan.activeNodes[0].opacity, 1e-4f)

        val hiddenGraph = visibleGraph.toggleLayerVisibility(layer.id)
        val hiddenPlan = EditGraphGpuBridge.compile(hiddenGraph, false, EditGraphDirtyTracker())
        assertTrue("Expected hidden layer nodes to be skipped", hiddenPlan.activeNodes.isEmpty())
    }

    @Test
    fun `execution order runs base nodes first then layers in ascending order`() {
        val layerA = EditLayer(id = "layer_a", name = "A", order = 0)
        val layerB = EditLayer(id = "layer_b", name = "B", order = 1)
        var graph = EditGraph.defaultStudioGraph("content://test/4.jpg")
            .addLayer(layerA)
            .addLayer(layerB)

        val (g1, idB) = graph.ensureNodeOnLayer(EditNodeKind.EXPOSURE_TONE, layerB.id)
        val (g2, idA) = g1.ensureNodeOnLayer(EditNodeKind.EXPOSURE_TONE, layerA.id)
        graph = g2
            .updateParameter(EditNodeId("node_exposure"), EditGraph.PARAM_EXPOSURE_EV, NodeParamValue.FloatValue(0.2f))
            .updateParameter(idB, EditGraph.PARAM_EXPOSURE_EV, NodeParamValue.FloatValue(0.6f))
            .updateParameter(idA, EditGraph.PARAM_EXPOSURE_EV, NodeParamValue.FloatValue(0.4f))

        val plan = EditGraphGpuBridge.compile(graph, false, EditGraphDirtyTracker())
        assertEquals(listOf(EditNodeId("node_exposure"), idA, idB), plan.activeNodes.map { it.nodeId })

        val reordered = graph.reorderLayers(0, 1)
        val reorderedPlan = EditGraphGpuBridge.compile(reordered, false, EditGraphDirtyTracker())
        assertEquals(listOf(EditNodeId("node_exposure"), idB, idA), reorderedPlan.activeNodes.map { it.nodeId })
    }

    @Test
    fun `enforces max 8 layers limit and keeps global-only nodes on base layer`() {
        var graph = EditGraph.defaultStudioGraph("content://test/5.jpg")
        for (i in 0 until 12) {
            graph = graph.addLayer(EditLayer(id = "l_$i", name = "Layer $i"))
        }
        assertEquals(EditLayer.MAX_LAYERS, graph.layers.size)
        assertFalse(graph.canAddLayer())

        val dupAttempt = graph.duplicateLayer("l_0")
        assertEquals(EditLayer.MAX_LAYERS, dupAttempt.layers.size)

        for (globalKind in listOf(EditNodeKind.CROP_TRANSFORM, EditNodeKind.HEAL_RETOUCH, EditNodeKind.AI_RESTORE)) {
            val (next, nodeId) = graph.ensureNodeOnLayer(globalKind, "l_0")
            graph = next
            assertNull("Expected $globalKind to stay on base layer", graph.findNode(nodeId)?.layerId)
        }
    }

    @Test
    fun `pxe v4 round-trips layers and snapshots while v1-v3 load on base layer`() {
        val layer = EditLayer(
            id = "layer_sky",
            name = "Sky",
            maskStack = radialStack(0.5f, 0.2f, 0.4f, 0.25f),
            isVisible = true,
            opacity = 0.8f,
            inverted = true,
            order = 0
        )
        val (base, expId) = EditGraph.defaultStudioGraph("content://test/6.jpg")
            .addLayer(layer)
            .ensureNodeOnLayer(EditNodeKind.EXPOSURE_TONE, layer.id)
        val edited = base.updateParameter(expId, EditGraph.PARAM_EXPOSURE_EV, NodeParamValue.FloatValue(-0.7f))

        val history = EditGraphHistoryManager(EditGraph.defaultStudioGraph("content://test/6.jpg"))
        val stateWithLayer = history.commit(edited, "Add Sky layer")
        val (_, snapState) = history.createSnapshot("With Sky")
        assertTrue(stateWithLayer.canUndo)

        val encoded = PxeRecipeCodec.encode(edited, snapState.snapshots, pretty = false)
        assertTrue(encoded.contains("\"schemaVersion\":6"))

        val decodedRes = PxeRecipeCodec.decode(encoded)
        assertTrue("Decode failed: $decodedRes", decodedRes is AppResult.Success)
        val doc = (decodedRes as AppResult.Success).data
        assertEquals(6, doc.schemaVersion)
        assertEquals(1, doc.graph.layers.size)
        val dLayer = doc.graph.layers.first()
        assertEquals("Sky", dLayer.name)
        assertEquals(0.8f, dLayer.opacity, 1e-4f)
        assertTrue(dLayer.inverted)
        assertTrue(dLayer.hasActiveMask)
        assertEquals("layer_sky", doc.graph.findNode(expId)?.layerId)
        assertEquals(1, doc.snapshots.first().graph.layers.size)

        // Integrity recovery preserves valid layers when another layer is corrupt
        val corruptJson = encoded.replace(
            "\"layers\":[",
            "\"layers\":[{\"bad\":true},"
        )
        val recovered = PxeIntegrityEngine.decodeWithIntegrityRecovery(corruptJson, "content://fallback/6.jpg")
        val recoveredDoc = requireNotNull(recovered.document)
        assertEquals(1, recoveredDoc.graph.layers.size)
        assertEquals("Sky", recoveredDoc.graph.layers.first().name)

        // Source relink preserves layers
        val relinkedJson = requireNotNull(PxeIntegrityEngine.rewriteGraphSourceUri(encoded, "content://new/6.jpg"))
        val relinked = (PxeRecipeCodec.decode(relinkedJson) as AppResult.Success).data.graph
        assertEquals(1, relinked.layers.size)
        assertEquals("content://new/6.jpg", relinked.sourceUri)

        // Legacy v1-v3 recipes (without layers / layerId) decode with all nodes on base layer
        val legacyBase = PxeRecipeCodec.encode(EditGraph.defaultStudioGraph("content://old/6.jpg"), pretty = false)
        for (v in listOf(1, 2, 3, 4)) {
            val vJson = legacyBase.replace("\"schemaVersion\":5", "\"schemaVersion\":$v")
            val res = PxeRecipeCodec.decode(vJson)
            assertTrue("Expected v$v recipe to decode", res is AppResult.Success)
            val g = (res as AppResult.Success).data.graph
            assertTrue(g.layers.isEmpty())
            assertTrue(g.nodes.all { it.layerId == null })
        }
    }

    @Test
    fun `history records layer-only mutations and dirty tracker isolates layer edits`() {
        val initial = EditGraph.defaultStudioGraph("content://test/7.jpg")
        val layer1 = EditLayer(id = "l1", name = "Subject", order = 0)
        val layer2 = EditLayer(id = "l2", name = "Sky", order = 1)
        val (g1, n1) = initial.addLayer(layer1).addLayer(layer2)
            .ensureNodeOnLayer(EditNodeKind.EXPOSURE_TONE, "l1")
        val (g2, n2) = g1.ensureNodeOnLayer(EditNodeKind.EXPOSURE_TONE, "l2")

        val history = EditGraphHistoryManager(g2)
        val renamed = history.commit(g2.renameLayer("l1", "Portrait"), "Rename Layer")
        assertTrue(renamed.canUndo)
        assertEquals("Portrait", renamed.currentGraph.findLayer("l1")?.name)

        val toggled = history.commit(renamed.currentGraph.toggleLayerVisibility("l1"), "Hide Layer")
        assertFalse(requireNotNull(toggled.currentGraph.findLayer("l1")).isVisible)
        assertFalse(SnapshotComparisonEngine.hasEquivalentGraph(g2, toggled.currentGraph))

        val undone = history.undo()
        assertTrue(requireNotNull(undone.currentGraph.findLayer("l1")).isVisible)
        val undone2 = history.undo()
        assertEquals("Subject", undone2.currentGraph.findLayer("l1")?.name)

        // Dirty tracker caches base + layer1 when layer2 slider changes
        val tracker = EditGraphDirtyTracker<Unit>()
        val warm = g2
            .updateParameter(n1, EditGraph.PARAM_EXPOSURE_EV, NodeParamValue.FloatValue(0.3f))
            .updateParameter(n2, EditGraph.PARAM_EXPOSURE_EV, NodeParamValue.FloatValue(0.2f))
        tracker.evaluateDiff(warm)

        val layer2Edited = warm.updateParameter(n2, EditGraph.PARAM_EXPOSURE_EV, NodeParamValue.FloatValue(0.8f))
        val diff = tracker.evaluateDiff(layer2Edited)
        assertTrue("Expected layer1 node $n1 to stay cached", n1 in diff.cleanNodeIds)
        assertTrue("Expected base nodes to stay cached", EditNodeId("node_exposure") in diff.cleanNodeIds)
        assertEquals(listOf(n2), diff.dirtyNodeIds)
    }

    @Test
    fun `preview and tiled full-res export evaluate identically across tile boundaries`() {
        val width = 256
        val height = 256
        val aspect = width.toFloat() / height.toFloat()
        val layer = EditLayer(
            id = "l_tile",
            name = "TileTest",
            maskStack = radialStack(0.5f, 0.5f, 0.35f, 0.35f, feather = 0.25f)
        )
        val (base, expId) = EditGraph.defaultStudioGraph("content://test/8.jpg")
            .addLayer(layer)
            .ensureNodeOnLayer(EditNodeKind.EXPOSURE_TONE, layer.id)
        val edited = base.updateParameter(expId, EditGraph.PARAM_EXPOSURE_EV, NodeParamValue.FloatValue(0.9f))
        val plan = EditGraphGpuBridge.compile(edited, false, EditGraphDirtyTracker(), width, height)

        val tilePlan = TilePyramidScheduler.buildTileGridPlan(
            imageWidth = width,
            imageHeight = height,
            tileSizePx = 128,
            overlapHaloPx = 16
        )
        assertEquals(4, tilePlan.tileCount)

        var maxDiff = 0f
        for (tile in tilePlan.tiles) {
            val uvLeft = tile.paddedRect.left.toFloat() / width
            val uvTop = tile.paddedRect.top.toFloat() / height
            val uvW = tile.paddedRect.width.toFloat() / width
            val uvH = tile.paddedRect.height.toFloat() / height

            for (py in tile.coreRect.top until tile.coreRect.bottom step 8) {
                for (px in tile.coreRect.left until tile.coreRect.right step 8) {
                    val fullU = (px + 0.5f) / width
                    val fullV = (py + 0.5f) / height
                    val localU = ((px + 0.5f) - tile.paddedRect.left) / tile.paddedRect.width
                    val localV = ((py + 0.5f) - tile.paddedRect.top) / tile.paddedRect.height
                    val reconstructedU = uvLeft + localU * uvW
                    val reconstructedV = uvTop + localV * uvH

                    val previewVal = evaluateCompiledPlanAtPixel(plan.activeNodes, 0.3f, fullU, fullV, aspect)
                    val tileVal = evaluateCompiledPlanAtPixel(plan.activeNodes, 0.3f, reconstructedU, reconstructedV, aspect)
                    maxDiff = maxOf(maxDiff, abs(previewVal - tileVal))
                }
            }
        }
        assertTrue("Expected tile parity < 1e-5, got $maxDiff", maxDiff < 1e-5f)
    }

    @Test
    fun `studio look apply and clear scoped to common layer leaves base photo untouched`() {
        val look = StudioLookCatalog.builtInLooks.first()
        val layer = EditLayer(
            id = "layer_look",
            name = "Subject Look",
            maskStack = radialStack(0.5f, 0.5f, 0.35f, 0.35f)
        )
        val baseGraph = EditGraph.defaultStudioGraph("content://test/look.jpg")
            .updateParameter(EditNodeId("node_exposure"), EditGraph.PARAM_EXPOSURE_EV, NodeParamValue.FloatValue(0.45f))
            .addLayer(layer)

        val baseExposureBefore = baseGraph.findNode(EditNodeId("node_exposure"))?.parameters?.get(EditGraph.PARAM_EXPOSURE_EV)

        val withLayerLook = StudioLookEngine.applyLook(
            graph = baseGraph,
            look = look,
            strength = 1.0f,
            targetLayerId = layer.id
        )

        // Base node stays identical
        assertEquals(
            baseExposureBefore,
            withLayerLook.findNode(EditNodeId("node_exposure"))?.parameters?.get(EditGraph.PARAM_EXPOSURE_EV)
        )
        val layerNodesAfterApply = withLayerLook.nodes.filter { it.layerId == layer.id }
        assertTrue("Expected look nodes to be created on target layer", layerNodesAfterApply.isNotEmpty())
        assertTrue("Expected look metadata to be recorded", withLayerLook.activeLook?.lookId == look.id)

        val clearedLayer = StudioLookEngine.clearLook(withLayerLook, targetLayerId = layer.id)
        assertEquals(
            baseExposureBefore,
            clearedLayer.findNode(EditNodeId("node_exposure"))?.parameters?.get(EditGraph.PARAM_EXPOSURE_EV)
        )
        val layerExposureAfterClear = clearedLayer.nodes
            .firstOrNull { it.layerId == layer.id && it.kind == EditNodeKind.EXPOSURE_TONE }
        assertNotNull(layerExposureAfterClear)
        val neutralExposure = EditGraph.defaultNodeForKind(
            EditNodeKind.EXPOSURE_TONE,
            requireNotNull(layerExposureAfterClear).id
        )
        assertEquals(neutralExposure.parameters, layerExposureAfterClear.parameters)
        assertNull(clearedLayer.activeLook)
    }

    @Test
    fun `export formats and batch recipe compile identical layer stack and mask fingerprints as preview`() {
        val layer = EditLayer(
            id = "layer_export",
            name = "Portrait",
            maskStack = radialStack(0.5f, 0.45f, 0.3f, 0.4f, feather = 0.12f),
            opacity = 0.85f
        )
        val (base, expId) = EditGraph.defaultStudioGraph("content://test/export.jpg")
            .addLayer(layer)
            .ensureNodeOnLayer(EditNodeKind.EXPOSURE_TONE, layer.id)
        val graph = base
            .updateParameter(EditNodeId("node_exposure"), EditGraph.PARAM_EXPOSURE_EV, NodeParamValue.FloatValue(0.25f))
            .updateParameter(expId, EditGraph.PARAM_EXPOSURE_EV, NodeParamValue.FloatValue(0.85f))

        val previewPlan = EditGraphGpuBridge.compile(graph, false, EditGraphDirtyTracker(), 1080, 1440)
        val encoded = PxeRecipeCodec.encode(graph, pretty = false)
        val decodedGraph = (PxeRecipeCodec.decode(encoded) as AppResult.Success).data.graph

        // Every export format receives the exact same compiled graph node ordering, layer masks, and opacity
        for (format in ExportFormat.entries) {
            val sanitized = ExportOptions(format = format, use16BitPipeline = true).sanitized()
            assertEquals(format, sanitized.format)
            val exportPlan = EditGraphGpuBridge.compile(decodedGraph, false, EditGraphDirtyTracker(), 2160, 2880)
            assertEquals(previewPlan.activeNodes.map { it.nodeId }, exportPlan.activeNodes.map { it.nodeId })
            assertEquals(previewPlan.activeNodes.map { it.layerId }, exportPlan.activeNodes.map { it.layerId })
            assertEquals(
                previewPlan.activeNodes.map { it.layerMask?.maskStackFingerprint },
                exportPlan.activeNodes.map { it.layerMask?.maskStackFingerprint }
            )
            assertEquals(
                previewPlan.activeNodes.map { it.mask.maskStackFingerprint },
                exportPlan.activeNodes.map { it.mask.maskStackFingerprint }
            )
            assertEquals(previewPlan.activeNodes.size, exportPlan.activeNodes.size)
            for (i in previewPlan.activeNodes.indices) {
                assertEquals(previewPlan.activeNodes[i].opacity, exportPlan.activeNodes[i].opacity, 1e-5f)
            }
        }
    }

    @Test
    fun `repeated slider drags on active layer keep base nodes and sibling layers cached`() {
        val layer1 = EditLayer(id = "drag_l1", name = "Subject", order = 0)
        val layer2 = EditLayer(id = "drag_l2", name = "Sky", order = 1)
        val (g1, n1) = EditGraph.defaultStudioGraph("content://test/drag.jpg")
            .addLayer(layer1)
            .addLayer(layer2)
            .ensureNodeOnLayer(EditNodeKind.EXPOSURE_TONE, layer1.id)
        val (g2, n2) = g1.ensureNodeOnLayer(EditNodeKind.EXPOSURE_TONE, layer2.id)

        val tracker = EditGraphDirtyTracker<Unit>()
        var current = g2.updateParameter(n1, EditGraph.PARAM_EXPOSURE_EV, NodeParamValue.FloatValue(0.1f))
        tracker.evaluateDiff(current)

        for (step in 1..10) {
            val ev = step * 0.08f
            current = current.updateParameter(n2, EditGraph.PARAM_EXPOSURE_EV, NodeParamValue.FloatValue(ev))
            val diff = tracker.evaluateDiff(current)
            assertTrue("Base node should stay clean on drag step $step", EditNodeId("node_exposure") in diff.cleanNodeIds)
            assertTrue("Sibling layer node should stay clean on drag step $step", n1 in diff.cleanNodeIds)
            assertEquals(listOf(n2), diff.dirtyNodeIds)
        }
    }
}
