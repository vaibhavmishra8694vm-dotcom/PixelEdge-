package com.example

import com.example.core.common.AppResult
import com.example.core.gpu.EditGraphGpuBridge
import com.example.core.graph.BlendMode
import com.example.core.graph.EditGraph
import com.example.core.graph.EditGraphDirtyTracker
import com.example.core.graph.EditGraphHistoryManager
import com.example.core.graph.EditNodeKind
import com.example.core.graph.PxeRecipeCodec
import com.example.core.imaging.HealBrushSettings
import com.example.core.imaging.HealMode
import com.example.core.imaging.HealStroke
import com.example.core.imaging.HealingEngine
import com.example.core.imaging.HealingNodeParams
import com.example.core.imaging.StudioMaskPreset
import com.example.ui.editor.EditorGestureEngine
import com.example.ui.editor.EditorGraphMutations
import com.example.ui.editor.StudioToolCatalog
import com.example.ui.editor.ToolHubCategory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HealingEngineTest {

    @Test
    fun normalizedCoordinateMappingRoundTripsAcrossAspectRatiosAndZoomPan() {
        val cases = listOf(
            Triple(1080f, 1920f, 1.5f),   // 3:2 landscape in portrait viewport
            Triple(1080f, 1920f, 0.5625f), // 9:16 portrait in portrait viewport
            Triple(1920f, 1080f, 1.3333f) // 4:3 in landscape viewport
        )
        for ((cw, ch, asp) in cases) {
            for (scale in listOf(1f, 2.5f, 4.0f)) {
                val panX = if (scale > 1f) 140f else 0f
                val panY = if (scale > 1f) -95f else 0f
                val targetU = 0.37f
                val targetV = 0.64f

                val (sx, sy) = HealingEngine.imageUvToScreen(targetU, targetV, cw, ch, asp, scale, panX, panY)
                val roundTrip = HealingEngine.screenToImageUv(sx, sy, cw, ch, asp, scale, panX, panY, clampToImage = false)
                assertNotNull("In-bounds projection must resolve", roundTrip)
                assertEquals(targetU, roundTrip!!.first, 1e-4f)
                assertEquals(targetV, roundTrip.second, 1e-4f)
            }
        }

        // Touch in letterbox margin returns null when clampToImage=false and clamps when true
        val outside = HealingEngine.screenToImageUv(
            screenX = 540f,
            screenY = 10f,
            canvasWidth = 1080f,
            canvasHeight = 1920f,
            imageAspect = 2.0f,
            scale = 1f,
            panX = 0f,
            panY = 0f,
            clampToImage = false
        )
        assertNull(outside)

        val clamped = HealingEngine.screenToImageUv(
            screenX = 540f,
            screenY = 10f,
            canvasWidth = 1080f,
            canvasHeight = 1920f,
            imageAspect = 2.0f,
            scale = 1f,
            panX = 0f,
            panY = 0f,
            clampToImage = true
        )
        assertNotNull(clamped)
        assertEquals(0f, clamped!!.second, 1e-5f)

        // Screen radius scales strictly linearly with zoom
        val r1x = HealingEngine.imageRadiusToScreenPx(0.05f, 1080f, 1920f, 1.5f, 1f)
        val r3x = HealingEngine.imageRadiusToScreenPx(0.05f, 1080f, 1920f, 1.5f, 3f)
        assertEquals(r1x * 3f, r3x, 1e-3f)
    }

    @Test
    fun strokeSanitizationClampsFeatherOpacityRadiusAndComputesSmoothFalloff() {
        val dirty = HealStroke(
            targetX = Float.NaN,
            targetY = 1.5f,
            endX = -0.3f,
            endY = Float.POSITIVE_INFINITY,
            sourceOffsetX = 4.0f,
            sourceOffsetY = -3.0f,
            radius = 5.0f,
            feather = -2.0f,
            opacity = 0.0f,
            mode = HealMode.CLONE
        ).sanitized()

        assertEquals(0.5f, dirty.targetX, 1e-5f)
        assertEquals(1.0f, dirty.targetY, 1e-5f)
        assertEquals(0.0f, dirty.endX, 1e-5f)
        assertEquals(1.0f, dirty.endY, 1e-5f)
        assertEquals(HealStroke.MAX_RADIUS, dirty.radius, 1e-5f)
        assertEquals(HealStroke.MIN_FEATHER, dirty.feather, 1e-5f)
        assertEquals(HealStroke.MIN_OPACITY, dirty.opacity, 1e-5f)
        assertTrue(dirty.sourceCenterX in 0.01f..0.99f)
        assertTrue(dirty.sourceCenterY in 0.01f..0.99f)

        // Capsule falloff: center == opacity, outside radius == 0, soft feather rolls off smoothly
        val softSpot = HealStroke(
            targetX = 0.40f,
            targetY = 0.50f,
            endX = 0.50f,
            endY = 0.50f,
            radius = 0.06f,
            feather = 0.80f,
            opacity = 0.85f
        )
        val hardSpot = softSpot.copy(feather = 0.05f)

        assertEquals(0.85f, HealingEngine.computeCapsuleFalloffWeight(0.45f, 0.50f, 1.0f, softSpot), 1e-4f)
        assertEquals(0f, HealingEngine.computeCapsuleFalloffWeight(0.45f, 0.60f, 1.0f, softSpot), 1e-5f)
        val nearEdgeSoft = HealingEngine.computeCapsuleFalloffWeight(0.45f, 0.545f, 1.0f, softSpot)
        val nearEdgeHard = HealingEngine.computeCapsuleFalloffWeight(0.45f, 0.545f, 1.0f, hardSpot)
        assertTrue("Soft feather should attenuate earlier than hard brush near edge", nearEdgeSoft < nearEdgeHard)
        assertTrue(nearEdgeSoft in 0.001f..0.85f)
    }

    @Test
    fun geometricFallbackAutoSourceStaysStrictlyInBoundsNearAllCorners() {
        val corners = listOf(0.02f to 0.02f, 0.98f to 0.02f, 0.02f to 0.98f, 0.98f to 0.98f)
        for ((u, v) in corners) {
            val (ox, oy) = HealingEngine.findBestSourceOffset(u, v, u, v, radius = 0.04f, bitmap = null)
            val srcX = u + ox
            val srcY = v + oy
            assertTrue("Source X ($srcX) must be in-bounds for corner ($u,$v)", srcX in 0.01f..0.99f)
            assertTrue("Source Y ($srcY) must be in-bounds for corner ($u,$v)", srcY in 0.01f..0.99f)
            assertTrue("Source offset should be non-zero", kotlin.math.hypot(ox, oy) > 0.01f)
        }
    }

    @Test
    fun strokeAddUpdateRemoveUndoAndDirtyNodeCacheWorkCleanly() {
        val base = EditGraph.defaultStudioGraph("content://photo/heal_test")
        val (withCrop, _) = EditorGraphMutations.selectOrInsertToolNode(base, EditNodeKind.CROP_TRANSFORM)
        val (withHeal, healId) = EditorGraphMutations.selectOrInsertToolNode(withCrop, EditNodeKind.HEAL_RETOUCH)

        // Smart insertion places HEAL_RETOUCH right after CROP_TRANSFORM and before Exposure/Tone
        assertEquals(EditNodeKind.CROP_TRANSFORM, withHeal.nodes[0].kind)
        assertEquals(EditNodeKind.HEAL_RETOUCH, withHeal.nodes[1].kind)

        val history = EditGraphHistoryManager(withHeal)
        val s1 = HealStroke(targetX = 0.30f, targetY = 0.40f, sourceOffsetX = 0.08f, sourceOffsetY = 0.02f, radius = 0.03f)
        val s2 = HealStroke(targetX = 0.62f, targetY = 0.55f, sourceOffsetX = -0.07f, sourceOffsetY = -0.04f, radius = 0.04f, mode = HealMode.CLONE)

        val (g1, idx1) = EditorGraphMutations.addHealStroke(history.state().currentGraph, healId, s1)
        assertEquals(0, idx1)
        history.commit(g1, "Heal Spot 1")

        val (g2, idx2) = EditorGraphMutations.addHealStroke(history.state().currentGraph, healId, s2)
        assertEquals(1, idx2)
        history.commit(g2, "Clone Spot 2")
        assertEquals(2, HealingNodeParams.fromNode(history.state().currentGraph.findNode(healId)!!).strokes.size)

        // Dragging source handle marks stroke as manual source and updates offset
        val gDragged = EditorGraphMutations.updateHealStroke(history.state().currentGraph, healId, 1) {
            it.withSourceCenter(0.75f, 0.45f)
        }
        val movedStroke = HealingNodeParams.fromNode(gDragged.findNode(healId)!!).strokes[1]
        assertTrue(movedStroke.isManualSource)
        assertEquals(0.75f, movedStroke.sourceCenterX, 1e-4f)
        assertEquals(0.45f, movedStroke.sourceCenterY, 1e-4f)

        // Removing specific stroke & undo restores cleanly
        val (gRemoved, nextSel) = EditorGraphMutations.removeHealStroke(gDragged, healId, 0)
        assertEquals(0, nextSel)
        assertEquals(1, HealingNodeParams.fromNode(gRemoved.findNode(healId)!!).strokes.size)
        history.commit(gRemoved, "Remove Spot")
        history.undo()
        assertEquals(2, HealingNodeParams.fromNode(history.state().currentGraph.findNode(healId)!!).strokes.size)

        // Dirty-node invalidation: mutating HEAL_RETOUCH keeps upstream CROP_TRANSFORM clean and invalidates HEAL_RETOUCH
        val tracker = EditGraphDirtyTracker<Unit>()
        val plan1 = EditGraphGpuBridge.compile(g2, showBeforeOriginal = false, dirtyTracker = tracker)
        val healPasses = plan1.activeNodes.filter { it.shaderKindId == EditGraphGpuBridge.SHADER_KIND_HEAL_RETOUCH }
        assertEquals(1, healPasses.size)
        assertEquals(2, healPasses[0].healPayload?.count)

        val plan2 = EditGraphGpuBridge.compile(gDragged, showBeforeOriginal = false, dirtyTracker = tracker)
        assertFalse(plan2.dirtyDiff.isFullCacheHit)
        assertTrue(withHeal.nodes[0].id in plan2.dirtyDiff.cleanNodeIds)
        assertTrue(healId in plan2.dirtyDiff.dirtyNodeIds)
    }

    @Test
    fun gpuBridgeChunksMoreThan32StrokesIntoSequentialPassesWithDistinctCacheKeys() {
        var (graph, healId) = EditorGraphMutations.selectOrInsertToolNode(
            EditGraph.defaultStudioGraph("content://photo/many_spots"),
            EditNodeKind.HEAL_RETOUCH
        )
        for (i in 0 until 40) {
            val u = 0.1f + (i % 10) * 0.08f
            val v = 0.15f + (i / 10) * 0.18f
            val (next, _) = EditorGraphMutations.addHealStroke(
                graph,
                healId,
                HealStroke(targetX = u, targetY = v, sourceOffsetX = 0.05f, sourceOffsetY = 0f, radius = 0.02f)
            )
            graph = next
        }
        val tracker = EditGraphDirtyTracker<Unit>()
        val plan = EditGraphGpuBridge.compile(graph, showBeforeOriginal = false, dirtyTracker = tracker)
        val passes = plan.activeNodes.filter { it.shaderKindId == EditGraphGpuBridge.SHADER_KIND_HEAL_RETOUCH }
        assertEquals(2, passes.size)
        assertEquals(32, passes[0].healPayload?.count)
        assertEquals(8, passes[1].healPayload?.count)
        assertTrue(
            "Sequential heal chunks must have distinct FBO cache fingerprints",
            passes[0].cumulativeFingerprint != passes[1].cumulativeFingerprint
        )
    }

    @Test
    fun pxeCodecRoundTripsHealStrokesBrushSettingsMasksAndToolHubWorks() {
        var (graph, healId) = EditorGraphMutations.selectOrInsertToolNode(
            EditGraph.defaultStudioGraph("content://photo/pxe_heal"),
            EditNodeKind.HEAL_RETOUCH
        )
        graph = EditorGraphMutations.updateHealBrushSettings(graph, healId) {
            HealBrushSettings(radius = 0.055f, feather = 0.42f, opacity = 0.88f, mode = HealMode.CLONE)
        }
        val (gWithStroke, _) = EditorGraphMutations.addHealStroke(
            graph,
            healId,
            HealStroke(
                targetX = 0.25f,
                targetY = 0.35f,
                endX = 0.31f,
                endY = 0.38f,
                sourceOffsetX = 0.12f,
                sourceOffsetY = -0.06f,
                radius = 0.055f,
                feather = 0.42f,
                opacity = 0.88f,
                mode = HealMode.CLONE,
                isManualSource = true
            )
        )
        val masked = EditorGraphMutations.setNodeMask(
            gWithStroke.setNodeBlendMode(healId, BlendMode.NORMAL),
            healId,
            StudioMaskPreset.RADIAL_CENTER,
            inverted = false,
            feather = 0.5f
        )

        val json = PxeRecipeCodec.encode(masked)
        val decoded = PxeRecipeCodec.decode(json)
        assertTrue(decoded is AppResult.Success)
        val restoredNode = (decoded as AppResult.Success).data.graph.findNode(healId)!!
        val restored = HealingNodeParams.fromNode(restoredNode)
        assertEquals(1, restored.strokes.size)
        assertEquals(0.25f, restored.strokes[0].targetX, 1e-4f)
        assertEquals(0.31f, restored.strokes[0].endX, 1e-4f)
        assertEquals(0.12f, restored.strokes[0].sourceOffsetX, 1e-4f)
        assertEquals(HealMode.CLONE, restored.strokes[0].mode)
        assertTrue(restored.strokes[0].isManualSource)
        assertEquals(0.055f, restored.brush.radius, 1e-4f)
        assertEquals(0.42f, restored.brush.feather, 1e-4f)
        assertEquals(HealMode.CLONE, restored.brush.mode)
        assertEquals(StudioMaskPreset.RADIAL_CENTER, StudioMaskPreset.fromMaskReference(restoredNode.maskRef))

        // Tool Hub search & gesture parameter specs
        assertEquals(37, StudioToolCatalog.filter(ToolHubCategory.ALL, "").size)
        assertEquals(listOf(EditNodeKind.HEAL_RETOUCH), StudioToolCatalog.filter(ToolHubCategory.FIX, "blemish").map { it.kind })
        assertEquals(listOf(EditNodeKind.HEAL_RETOUCH), StudioToolCatalog.filter(ToolHubCategory.ALL, "clone").map { it.kind })
        val specs = EditorGestureEngine.paramsForNode(restoredNode)
        assertEquals(listOf("Brush Size", "Feather", "Brush Opacity", "Opacity"), specs.map { it.label })
    }
}
