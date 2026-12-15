package com.example

import com.example.core.graph.BlendMode
import com.example.core.graph.EditGraph
import com.example.core.graph.EditGraphDirtyTracker
import com.example.core.graph.EditGraphHistoryManager
import com.example.core.graph.EditNode
import com.example.core.graph.EditNodeId
import com.example.core.graph.EditNodeKind
import com.example.core.graph.MaskReference
import com.example.core.graph.NodeParamValue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class EditGraphEngineTest {

    @Test
    fun editGraphImmutableMutationsPreserveOrderAndClamping() {
        val base = EditGraph.defaultStudioGraph("content://media/external/images/media/101")
        assertEquals(6, base.nodes.size)
        val expId = EditNodeId("node_exposure")
        val wbId = EditNodeId("node_white_balance")

        val edited = base
            .updateParameter(expId, EditGraph.PARAM_EXPOSURE_EV, NodeParamValue.FloatValue(1.25f))
            .setNodeOpacity(expId, 1.5f) // should clamp to 1.0
            .setNodeBlendMode(wbId, BlendMode.SOFT_LIGHT)
            .setNodeMask(wbId, MaskReference("sky_mask", inverted = true, featherPx = 12f))
            .reorderNode(0, 2)

        // Original immutable graph unchanged
        assertEquals(0f, base.findNode(expId)!!.floatParam(EditGraph.PARAM_EXPOSURE_EV), 1e-6f)
        assertEquals(expId, base.nodes[0].id)

        // Edited graph reflects mutations accurately
        assertEquals(expId, edited.nodes[2].id)
        assertEquals(1.25f, edited.findNode(expId)!!.floatParam(EditGraph.PARAM_EXPOSURE_EV), 1e-6f)
        assertEquals(1f, edited.findNode(expId)!!.opacity, 1e-6f)
        assertEquals(BlendMode.SOFT_LIGHT, edited.findNode(wbId)!!.blendMode)
        assertTrue(edited.findNode(wbId)!!.maskRef!!.inverted)

        // Single-node reset leaves other nodes intact
        val resetOne = edited.resetNode(expId)
        assertEquals(0f, resetOne.findNode(expId)!!.floatParam(EditGraph.PARAM_EXPOSURE_EV), 1e-6f)
        assertEquals(BlendMode.SOFT_LIGHT, resetOne.findNode(wbId)!!.blendMode)

        // Full graph reset resets every node back to defaults
        val resetAll = edited.resetAll()
        assertFalse(resetAll.hasActiveAdjustments())
        assertEquals(BlendMode.NORMAL, resetAll.findNode(wbId)!!.blendMode)
    }

    @Test
    fun dirtyTrackerInvalidatesOnlyModifiedAndDownstreamNodes() {
        val tracker = EditGraphDirtyTracker<String>(maxCacheEntries = 4)
        val g0 = EditGraph.defaultStudioGraph("content://photo/1")

        // Initial pass: all 6 nodes dirty
        val diff0 = tracker.evaluateDiff(g0)
        assertFalse(diff0.isFullCacheHit)
        assertEquals(0, diff0.dirtyFromIndex)
        assertEquals(0, diff0.reusedUpstreamCount)
        assertEquals(6, diff0.dirtyCount)

        // Identical graph: full cache hit
        val diffSame = tracker.evaluateDiff(g0)
        assertTrue(diffSame.isFullCacheHit)
        assertEquals(-1, diffSame.dirtyFromIndex)
        assertEquals(6, diffSame.reusedUpstreamCount)
        assertEquals(0, diffSame.dirtyCount)

        // Modify node index 3 (Color Grade) -> indices 0, 1, 2 stay CLEAN; indices 3, 4, 5 are DIRTY
        val colorId = EditNodeId("node_color_grade")
        val g1 = g0.updateParameter(colorId, EditGraph.PARAM_VIBRANCE, NodeParamValue.FloatValue(0.45f))
        val diff1 = tracker.evaluateDiff(g1)

        assertFalse(diff1.isFullCacheHit)
        assertEquals(3, diff1.dirtyFromIndex)
        assertEquals(
            listOf(
                EditNodeId("node_exposure"),
                EditNodeId("node_tone_curve"),
                EditNodeId("node_white_balance")
            ),
            diff1.cleanNodeIds
        )
        assertEquals(
            listOf(
                EditNodeId("node_color_grade"),
                EditNodeId("node_hsl_mixer"),
                EditNodeId("node_vignette")
            ),
            diff1.dirtyNodeIds
        )
        // Upstream cumulative fingerprints must remain identical, downstream must differ
        assertEquals(
            diff0.cumulativeFingerprints[EditNodeId("node_white_balance")],
            diff1.cumulativeFingerprints[EditNodeId("node_white_balance")]
        )
        assertNotEquals(
            diff0.cumulativeFingerprints[EditNodeId("node_vignette")],
            diff1.cumulativeFingerprints[EditNodeId("node_vignette")]
        )

        // Reorder nodes 1 and 2 -> index 0 stays CLEAN, indices 1..5 are DIRTY
        val g2 = g1.reorderNode(1, 2)
        val diff2 = tracker.evaluateDiff(g2)
        assertEquals(1, diff2.dirtyFromIndex)
        assertEquals(listOf(EditNodeId("node_exposure")), diff2.cleanNodeIds)
        assertEquals(5, diff2.dirtyCount)

        // Verify LRU cache eviction cap
        for (i in 1..6) {
            tracker.putCachedOutput(i.toLong(), "frame_$i")
        }
        assertEquals(4, tracker.cachedEntryCount())
    }

    @Test
    fun historyManagerSupportsUnlimitedUndoRedoCoalescingSnapshotsAndBeforeAfter() {
        val base = EditGraph.defaultStudioGraph("content://photo/42")
        val expId = EditNodeId("node_exposure")
        val history = EditGraphHistoryManager(base)

        // Push 25 distinct edits (verifying unlimited undo stack)
        for (step in 1..25) {
            val next = history.state().currentGraph.updateParameter(
                expId,
                EditGraph.PARAM_EXPOSURE_EV,
                NodeParamValue.FloatValue(step * 0.1f)
            )
            history.commit(next, "Step $step", coalesceSameAction = false)
        }
        assertEquals(25, history.state().undoDepth)
        assertEquals(2.5f, history.state().currentGraph.findNode(expId)!!.floatParam(EditGraph.PARAM_EXPOSURE_EV), 1e-4f)

        // Create named snapshot at 2.5 EV
        val (snap, afterSnap) = history.createSnapshot("Bright Studio")
        assertEquals(1, afterSnap.snapshots.size)

        // Undo 10 steps -> 1.5 EV
        repeat(10) { history.undo() }
        assertEquals(15, history.state().undoDepth)
        assertEquals(10, history.state().redoDepth)
        assertEquals(1.5f, history.state().currentGraph.findNode(expId)!!.floatParam(EditGraph.PARAM_EXPOSURE_EV), 1e-4f)

        // Redo 3 steps -> 1.8 EV
        repeat(3) { history.redo() }
        assertEquals(18, history.state().undoDepth)
        assertEquals(7, history.state().redoDepth)
        assertEquals(1.8f, history.state().currentGraph.findNode(expId)!!.floatParam(EditGraph.PARAM_EXPOSURE_EV), 1e-4f)

        // Coalesced rapid slider drags produce only ONE new undo step and clear redo branch
        val drag1 = history.state().currentGraph.updateParameter(expId, EditGraph.PARAM_CONTRAST, NodeParamValue.FloatValue(0.2f))
        val drag2 = drag1.updateParameter(expId, EditGraph.PARAM_CONTRAST, NodeParamValue.FloatValue(0.5f))
        val drag3 = drag2.updateParameter(expId, EditGraph.PARAM_CONTRAST, NodeParamValue.FloatValue(0.8f))
        history.commit(drag1, "Contrast", coalesceSameAction = true)
        history.commit(drag2, "Contrast", coalesceSameAction = true)
        history.commit(drag3, "Contrast", coalesceSameAction = true)

        assertEquals(19, history.state().undoDepth)
        assertFalse(history.state().canRedo)
        assertEquals(0.8f, history.state().currentGraph.findNode(expId)!!.floatParam(EditGraph.PARAM_CONTRAST), 1e-4f)

        // Before/After toggle
        val beforeOn = history.toggleBeforeAfter()
        assertTrue(beforeOn.showBeforeOriginal)
        val beforeOff = history.toggleBeforeAfter()
        assertFalse(beforeOff.showBeforeOriginal)

        // Restore snapshot pushes cleanly onto history and restores 2.5 EV
        val restored = history.restoreSnapshot(snap.id)
        assertEquals(2.5f, restored.currentGraph.findNode(expId)!!.floatParam(EditGraph.PARAM_EXPOSURE_EV), 1e-4f)
        assertEquals(0f, restored.currentGraph.findNode(expId)!!.floatParam(EditGraph.PARAM_CONTRAST), 1e-4f)

        // Undo after snapshot restore returns to 0.8 contrast state
        history.undo()
        assertEquals(0.8f, history.state().currentGraph.findNode(expId)!!.floatParam(EditGraph.PARAM_CONTRAST), 1e-4f)

        // Delete snapshot removes it from list
        history.deleteSnapshot(snap.id)
        assertTrue(history.state().snapshots.isEmpty())
    }

    @Test
    fun addAndRemoveCustomNodesWorksCleanly() {
        val base = EditGraph.defaultStudioGraph("content://photo/99")
        val clarityNode = EditNode(
            id = EditNodeId("node_clarity_1"),
            kind = EditNodeKind.SHARPEN_DETAIL,
            parameters = mapOf(EditGraph.PARAM_CLARITY to NodeParamValue.FloatValue(0.35f))
        )
        val added = base.addNode(clarityNode, insertAtIndex = 1)
        assertEquals(7, added.nodes.size)
        assertEquals(clarityNode.id, added.nodes[1].id)

        val removed = added.removeNode(clarityNode.id)
        assertEquals(6, removed.nodes.size)
        assertEquals(null, removed.findNode(clarityNode.id))
    }
}
