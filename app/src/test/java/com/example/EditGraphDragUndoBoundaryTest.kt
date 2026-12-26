package com.example

import com.example.core.graph.EditGraph
import com.example.core.graph.EditGraphHistoryManager
import com.example.core.graph.EditNodeId
import com.example.core.graph.NodeParamValue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EditGraphDragUndoBoundaryTest {

    private fun baseExposureGraph(): EditGraph =
        EditGraph.defaultStudioGraph("content://photo/undo-boundary")

    private fun withExposure(graph: EditGraph, ev: Float): EditGraph =
        graph.updateParameter(
            EditNodeId("node_exposure"),
            EditGraph.PARAM_EXPOSURE_EV,
            NodeParamValue.FloatValue(ev)
        )

    private fun exposureOf(graph: EditGraph): Float =
        graph.findNode(EditNodeId("node_exposure"))
            ?.parameters
            ?.get(EditGraph.PARAM_EXPOSURE_EV)
            ?.let { (it as NodeParamValue.FloatValue).value }
            ?: error("Missing exposure param")

    @Test
    fun singleDrag_coalescesFramesIntoOneUndoStep() {
        val manager = EditGraphHistoryManager(baseExposureGraph())
        manager.endCoalesceSession()

        manager.commit(withExposure(manager.state().currentGraph, 0.2f), "Tune Image: Exposure", coalesceSameAction = true)
        manager.commit(withExposure(manager.state().currentGraph, 0.5f), "Tune Image: Exposure", coalesceSameAction = true)
        manager.commit(withExposure(manager.state().currentGraph, 1.0f), "Tune Image: Exposure", coalesceSameAction = true)
        manager.endCoalesceSession()

        assertEquals(1, manager.state().undoDepth)
        assertEquals(1.0f, exposureOf(manager.state().currentGraph), 1e-4f)

        val undone = manager.undo()
        assertEquals(0.0f, exposureOf(undone.currentGraph), 1e-4f)
        assertFalse(undone.canUndo)
    }

    @Test
    fun twoSeparateDragsOnSameParam_createTwoUndoSteps() {
        val manager = EditGraphHistoryManager(baseExposureGraph())

        // Drag 1
        manager.endCoalesceSession()
        manager.commit(withExposure(manager.state().currentGraph, 0.4f), "Tune Image: Exposure", coalesceSameAction = true)
        manager.commit(withExposure(manager.state().currentGraph, 0.8f), "Tune Image: Exposure", coalesceSameAction = true)
        manager.endCoalesceSession()

        // Drag 2 on the exact same parameter label
        manager.endCoalesceSession()
        manager.commit(withExposure(manager.state().currentGraph, 1.2f), "Tune Image: Exposure", coalesceSameAction = true)
        manager.commit(withExposure(manager.state().currentGraph, 1.6f), "Tune Image: Exposure", coalesceSameAction = true)
        manager.endCoalesceSession()

        assertEquals(2, manager.state().undoDepth)
        assertEquals(1.6f, exposureOf(manager.state().currentGraph), 1e-4f)

        val afterFirstUndo = manager.undo()
        assertEquals(0.8f, exposureOf(afterFirstUndo.currentGraph), 1e-4f)
        assertTrue(afterFirstUndo.canUndo)

        val afterSecondUndo = manager.undo()
        assertEquals(0.0f, exposureOf(afterSecondUndo.currentGraph), 1e-4f)
        assertFalse(afterSecondUndo.canUndo)
    }

    @Test
    fun switchAwayAndBackWithoutEditing_stillSplitsUndoSteps() {
        val manager = EditGraphHistoryManager(baseExposureGraph())

        manager.commit(withExposure(manager.state().currentGraph, 0.5f), "Tune Image: Exposure", coalesceSameAction = true)
        // Simulated parameter switch A -> B -> A without changing B
        manager.endCoalesceSession()
        manager.endCoalesceSession()
        manager.commit(withExposure(manager.state().currentGraph, 1.1f), "Tune Image: Exposure", coalesceSameAction = true)

        assertEquals(2, manager.state().undoDepth)
        assertEquals(0.5f, exposureOf(manager.undo().currentGraph), 1e-4f)
        assertEquals(0.0f, exposureOf(manager.undo().currentGraph), 1e-4f)
    }

    @Test
    fun unchangedCommitAfterBoundary_doesNotConsumeBoundary() {
        val manager = EditGraphHistoryManager(baseExposureGraph())

        manager.commit(withExposure(manager.state().currentGraph, 0.5f), "Tune Image: Exposure", coalesceSameAction = true)
        manager.endCoalesceSession()
        // Cancelled / no-op commit matching current state
        manager.commit(manager.state().currentGraph, "Tune Image: Exposure", coalesceSameAction = true)
        // Next actual drag must still create a second undo step
        manager.commit(withExposure(manager.state().currentGraph, 0.9f), "Tune Image: Exposure", coalesceSameAction = true)

        assertEquals(2, manager.state().undoDepth)
        assertEquals(0.5f, exposureOf(manager.undo().currentGraph), 1e-4f)
    }

    @Test
    fun dragAfterUndoAndRedo_startsFreshUndoEntry() {
        val manager = EditGraphHistoryManager(baseExposureGraph())

        manager.commit(withExposure(manager.state().currentGraph, 0.5f), "Tune Image: Exposure", coalesceSameAction = true)
        manager.commit(withExposure(manager.state().currentGraph, 1.0f), "Tune Image: Exposure", coalesceSameAction = true)
        manager.endCoalesceSession()

        manager.commit(withExposure(manager.state().currentGraph, 1.5f), "Tune Image: Exposure", coalesceSameAction = true)
        assertEquals(2, manager.state().undoDepth)

        // Undo back to 1.0f, then drag same parameter to 2.0f -> must push 1.0f cleanly
        manager.undo()
        assertEquals(1.0f, exposureOf(manager.state().currentGraph), 1e-4f)
        manager.commit(withExposure(manager.state().currentGraph, 2.0f), "Tune Image: Exposure", coalesceSameAction = true)
        assertEquals(2, manager.state().undoDepth)
        assertEquals(1.0f, exposureOf(manager.undo().currentGraph), 1e-4f)

        // Redo to 2.0f, then drag same parameter to 2.5f -> must push 2.0f cleanly
        manager.redo()
        assertEquals(2.0f, exposureOf(manager.state().currentGraph), 1e-4f)
        manager.commit(withExposure(manager.state().currentGraph, 2.5f), "Tune Image: Exposure", coalesceSameAction = true)
        assertEquals(3, manager.state().undoDepth)
        assertEquals(2.0f, exposureOf(manager.undo().currentGraph), 1e-4f)
    }

    @Test
    fun legacyCoalescingWithoutExplicitBoundary_keepsWorking() {
        val manager = EditGraphHistoryManager(baseExposureGraph())

        manager.commit(withExposure(manager.state().currentGraph, 0.3f), "Lens Blur", coalesceSameAction = true)
        manager.commit(withExposure(manager.state().currentGraph, 0.7f), "Lens Blur", coalesceSameAction = true)

        assertEquals(1, manager.state().undoDepth)
        assertEquals(0.0f, exposureOf(manager.undo().currentGraph), 1e-4f)
    }
}
