package com.example

import com.example.core.common.AppResult
import com.example.core.common.MonotonicGeneration
import com.example.core.common.ResourceLeaseManager
import com.example.core.graph.DraftRecoveryEngine
import com.example.core.graph.DraftRecoverySource
import com.example.core.graph.EditGraph
import com.example.core.graph.EditGraphDirtyTracker
import com.example.core.graph.EditNodeKind
import com.example.core.graph.NodeParamValue
import com.example.core.graph.PxeRecipeCodec
import com.example.domain.model.ProjectDraft
import com.example.ui.editor.AdjustableParamSpec
import com.example.ui.editor.CanvasViewportState
import com.example.ui.editor.EditorGestureEngine
import com.example.ui.editor.ParamValueFormat
import com.example.ui.editor.StudioToolCatalog
import com.example.ui.editor.ToolHubCategory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList

class Phase9UiPolishAndLifecycleTest {

    @Test
    fun effectiveHorizontalSweepCanvasWidth_passesThroughPhonesAndCapsTablets() {
        assertEquals(360f, EditorGestureEngine.effectiveHorizontalSweepCanvasWidth(360f, 520f), 0.001f)
        assertEquals(520f, EditorGestureEngine.effectiveHorizontalSweepCanvasWidth(1280f, 520f), 0.001f)
        assertEquals(900f, EditorGestureEngine.effectiveHorizontalSweepCanvasWidth(900f, 0f), 0.001f)
        assertEquals(1f, EditorGestureEngine.effectiveHorizontalSweepCanvasWidth(0f, 520f), 0.001f)
        assertEquals(1f, EditorGestureEngine.effectiveHorizontalSweepCanvasWidth(Float.NaN, 520f), 0.001f)

        val spec = AdjustableParamSpec(
            key = "exposure",
            label = "Exposure",
            min = -2.5f,
            max = 2.5f,
            defaultValue = 0f,
            format = ParamValueFormat.EV
        )
        val tabletEffectiveWidth = EditorGestureEngine.effectiveHorizontalSweepCanvasWidth(1280f, 520f)
        val fullDeltaUncapped = EditorGestureEngine.computeHorizontalValue(
            startValue = 0f,
            totalDxPx = 220f,
            canvasWidthPx = 1280f,
            spec = spec
        )
        val fullDeltaCapped = EditorGestureEngine.computeHorizontalValue(
            startValue = 0f,
            totalDxPx = 220f,
            canvasWidthPx = tabletEffectiveWidth,
            spec = spec
        )
        assertTrue(fullDeltaCapped > fullDeltaUncapped * 2.0f)
    }

    @Test
    fun stepVerticalSelection_clampsToBoundsAndResetsRemainderAtEdges() {
        val stayTop = EditorGestureEngine.stepVerticalSelection(
            currentIndex = 0,
            paramCount = 5,
            accumulatedDyPx = 200f,
            stepThresholdPx = 76f
        )
        assertEquals(0, stayTop.newIndex)
        assertEquals(0f, stayTop.remainingDyPx, 0.001f)
        assertFalse(stayTop.stepped)

        val stepDown = EditorGestureEngine.stepVerticalSelection(
            currentIndex = 1,
            paramCount = 5,
            accumulatedDyPx = -90f,
            stepThresholdPx = 76f
        )
        assertEquals(2, stepDown.newIndex)
        assertEquals(-14f, stepDown.remainingDyPx, 0.001f)
        assertTrue(stepDown.stepped)

        val clampBottom = EditorGestureEngine.stepVerticalSelection(
            currentIndex = 3,
            paramCount = 5,
            accumulatedDyPx = -400f,
            stepThresholdPx = 76f
        )
        assertEquals(4, clampBottom.newIndex)
        assertEquals(0f, clampBottom.remainingDyPx, 0.001f)
        assertTrue(clampBottom.stepped)
    }

    @Test
    fun computeClampedViewport_clampsZoomAndPanToBounds() {
        val zoomed = EditorGestureEngine.computeClampedViewport(
            current = CanvasViewportState(scale = 2f, panX = 0f, panY = 0f),
            zoomFactor = 1.5f,
            panDeltaX = 10_000f,
            panDeltaY = -10_000f,
            canvasWidthPx = 400f,
            canvasHeightPx = 600f
        )
        assertEquals(3f, zoomed.scale, 0.001f)
        assertEquals(400f, zoomed.panX, 0.001f)
        assertEquals(-600f, zoomed.panY, 0.001f)

        val reset = EditorGestureEngine.computeClampedViewport(
            current = zoomed,
            zoomFactor = 0.1f,
            panDeltaX = 50f,
            panDeltaY = 50f,
            canvasWidthPx = 400f,
            canvasHeightPx = 600f
        )
        assertEquals(1f, reset.scale, 0.001f)
        assertEquals(0f, reset.panX, 0.001f)
        assertEquals(0f, reset.panY, 0.001f)
    }

    @Test
    fun studioToolCatalog_filtersByCategoryAndKeywordsAndCoversRealNodes() {
        val all = StudioToolCatalog.filter(ToolHubCategory.ALL, "")
        assertTrue(all.size >= 16)

        val curvesMatch = StudioToolCatalog.filter(ToolHubCategory.REFINE, "gamma")
        assertTrue(curvesMatch.any { it.kind == EditNodeKind.CURVE })

        val healMatch = StudioToolCatalog.filter(ToolHubCategory.FIX, "spot")
        assertTrue(healMatch.any { it.kind == EditNodeKind.HEAL_RETOUCH })

        val opticalMatch = StudioToolCatalog.filter(ToolHubCategory.STYLE, "halation")
        assertTrue(opticalMatch.any { it.kind == EditNodeKind.HALATION })

        val defaultGraph = EditGraph.defaultStudioGraph("content://test/1")
        defaultGraph.nodes.forEach { node ->
            assertTrue(
                "Expected params for ${node.kind}",
                EditorGestureEngine.paramsForNode(node).isNotEmpty()
            )
        }
    }

    @Test
    fun resourceLeaseManager_defersRetireUntilLastLeaseReleasedAndTracksHasActive() {
        val retired = CopyOnWriteArrayList<String>()
        val manager = ResourceLeaseManager<String>(
            isStillValid = { it.isNotBlank() },
            onRetire = { retired.add(it) }
        )

        assertFalse(manager.hasActiveResource())
        val gen1 = manager.replace("proxy_v1")
        assertTrue(manager.hasActiveResource())
        assertEquals(gen1, manager.currentGeneration())

        val lease = manager.acquireLease()
        assertNotNull(lease)
        assertEquals("proxy_v1", lease!!.value)

        // Replace while leased -> proxy_v1 must NOT retire yet
        val gen2 = manager.replace("proxy_v2")
        assertTrue(gen2 > gen1)
        assertTrue(manager.hasActiveResource())
        assertTrue(retired.isEmpty())

        // Releasing lease now triggers deterministic retirement of proxy_v1
        manager.releaseLease(lease)
        assertEquals(listOf("proxy_v1"), retired.toList())
        assertTrue(manager.hasActiveResource())

        manager.retireAll()
        assertFalse(manager.hasActiveResource())
        assertNull(manager.acquireLease())
        assertEquals(listOf("proxy_v1", "proxy_v2"), retired.toList())
    }

    @Test
    fun monotonicGeneration_concurrentAdvancesNeverMissSupersededTokens() = runBlocking {
        val gen = MonotonicGeneration()
        val initial = gen.advance()
        val tokens = (1..20).map {
            async(Dispatchers.Default) {
                gen.advance()
            }
        }.awaitAll()

        val latest = tokens.maxOrNull()!!
        assertFalse(gen.isCurrent(initial))
        assertEquals(latest, gen.current())
        assertTrue(gen.isCurrent(latest))
    }

    @Test
    fun editGraphDirtyTracker_invalidatesOnlyModifiedAndDownstreamNodes() {
        val tracker = EditGraphDirtyTracker<String>(maxCacheEntries = 8)
        val baseline = EditGraph.defaultStudioGraph("content://photo/42")
        val firstDiff = tracker.evaluateDiff(baseline)
        assertFalse(firstDiff.isFullCacheHit)
        assertEquals(0, firstDiff.dirtyFromIndex)
        assertEquals(baseline.nodes.size, firstDiff.dirtyCount)

        // Identical graph yields full cache hit
        val secondDiff = tracker.evaluateDiff(baseline)
        assertTrue(secondDiff.isFullCacheHit)
        assertEquals(baseline.nodes.size, secondDiff.reusedUpstreamCount)
        assertEquals(0, secondDiff.dirtyCount)

        // Mutating an interior node (not index 0) preserves upstream nodes
        val wbIndex = baseline.nodes.indexOfFirst { it.kind == EditNodeKind.WHITE_BALANCE }
        assertTrue(wbIndex > 0)
        val wbNode = baseline.nodes[wbIndex]
        val modified = baseline.updateParameter(
            nodeId = wbNode.id,
            key = EditGraph.PARAM_TEMPERATURE,
            value = NodeParamValue.FloatValue(0.35f)
        )
        val partialDiff = tracker.evaluateDiff(modified)
        assertFalse(partialDiff.isFullCacheHit)
        assertEquals(wbIndex, partialDiff.dirtyFromIndex)
        assertEquals(wbIndex, partialDiff.reusedUpstreamCount)
        assertEquals(baseline.nodes.size - wbIndex, partialDiff.dirtyCount)
    }

    @Test
    fun pxeCodecAndDraftRecoveryEngine_roundTripAndRecoverUnsavedSession() {
        val base = EditGraph.defaultStudioGraph("content://photo/99")
        val expNode = base.nodes.first { it.kind == EditNodeKind.EXPOSURE_TONE }
        val edited = base.updateParameter(
            nodeId = expNode.id,
            key = EditGraph.PARAM_EXPOSURE_EV,
            value = NodeParamValue.FloatValue(0.85f)
        )
        val encoded = PxeRecipeCodec.encode(edited)
        val decoded = PxeRecipeCodec.decode(encoded)
        assertTrue(decoded is AppResult.Success)
        val roundTrippedGraph = (decoded as AppResult.Success).data.graph
        assertEquals(edited, roundTrippedGraph)

        val resolution = DraftRecoveryEngine.resolveInitialDraft(
            photoUri = "content://photo/99",
            savedStateGraph = edited,
            hadSavedGraphOnInit = true,
            persistedDraft = null,
            nowMillis = 123_456L
        )
        assertEquals(DraftRecoverySource.PROCESS_DEATH_SESSION, resolution.source)
        assertTrue(resolution.shouldFlushToRoomImmediately)
        assertTrue(resolution.shouldNotifyRecoveryBanner)
        assertEquals(1, resolution.editedNodeCount)

        val roomResolution = DraftRecoveryEngine.resolveInitialDraft(
            photoUri = "content://photo/99",
            savedStateGraph = null,
            hadSavedGraphOnInit = false,
            persistedDraft = ProjectDraft(
                photoUri = "content://photo/99",
                displayName = "IMG_99.DNG",
                formatName = "RAW",
                width = 4000,
                height = 3000,
                graphJson = encoded,
                updatedAtMillis = 999_000L
            )
        )
        assertEquals(DraftRecoverySource.SAVED_ROOM_DRAFT, roomResolution.source)
        assertTrue(roomResolution.shouldReplaceHistoryBaseline)
        assertFalse(roomResolution.shouldFlushToRoomImmediately)
    }
}
