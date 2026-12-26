package com.example

import androidx.lifecycle.SavedStateHandle
import com.example.core.graph.EditGraph
import com.example.core.graph.EditNodeKind
import com.example.ui.editor.CanvasViewportState
import com.example.ui.editor.EditorSavedStateStore
import com.example.ui.editor.EditorWindowLayout
import com.example.ui.editor.EditorWindowLayoutMode
import com.example.ui.editor.StudioToolId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class EditorWindowLayoutTest {

    @Test
    fun `phone portrait stays compact`() {
        assertEquals(EditorWindowLayoutMode.COMPACT, EditorWindowLayout.classify(360f, 800f))
        assertEquals(EditorWindowLayoutMode.COMPACT, EditorWindowLayout.classify(390f, 844f))
        assertEquals(EditorWindowLayoutMode.COMPACT, EditorWindowLayout.classify(412f, 915f))
    }

    @Test
    fun `phone landscape and tablets use wide layout`() {
        assertEquals(EditorWindowLayoutMode.WIDE, EditorWindowLayout.classify(640f, 360f))
        assertEquals(EditorWindowLayoutMode.WIDE, EditorWindowLayout.classify(844f, 390f))
        assertEquals(EditorWindowLayoutMode.WIDE, EditorWindowLayout.classify(800f, 1280f))
        assertEquals(EditorWindowLayoutMode.WIDE, EditorWindowLayout.classify(1280f, 800f))
    }

    @Test
    fun `foldable portrait split stays compact and wide unfold uses wide`() {
        assertEquals(EditorWindowLayoutMode.COMPACT, EditorWindowLayout.classify(673f, 841f))
        assertEquals(EditorWindowLayoutMode.COMPACT, EditorWindowLayout.classify(500f, 800f))
        assertEquals(EditorWindowLayoutMode.WIDE, EditorWindowLayout.classify(760f, 720f))
        assertEquals(EditorWindowLayoutMode.WIDE, EditorWindowLayout.classify(840f, 700f))
    }

    @Test
    fun `invalid dimensions default safely to compact`() {
        assertEquals(EditorWindowLayoutMode.COMPACT, EditorWindowLayout.classify(0f, 800f))
        assertEquals(EditorWindowLayoutMode.COMPACT, EditorWindowLayout.classify(Float.NaN, 800f))
        assertEquals(EditorWindowLayoutMode.COMPACT, EditorWindowLayout.classify(800f, -1f))
    }

    @Test
    fun `side panel width always leaves at least 55 percent for the photo`() {
        val widths = listOf(640f, 720f, 800f, 844f, 1024f, 1280f, 1600f)
        widths.forEach { windowW ->
            val panelW = EditorWindowLayout.sidePanelWidthDp(windowW)
            val photoW = windowW - panelW
            assertTrue(
                "Expected photo width >= 55% for window=$windowW, got photo=$photoW panel=$panelW",
                photoW >= windowW * 0.55f - 0.01f
            )
            assertTrue(panelW <= EditorWindowLayout.MAX_SIDE_PANEL_WIDTH_DP)
        }
    }

    @Test
    fun `navigation rail switches at 600dp`() {
        assertFalse(EditorWindowLayout.shouldUseNavigationRail(390f))
        assertFalse(EditorWindowLayout.shouldUseNavigationRail(599f))
        assertTrue(EditorWindowLayout.shouldUseNavigationRail(600f))
        assertTrue(EditorWindowLayout.shouldUseNavigationRail(1024f))
    }

    @Test
    fun `gallery columns scale upward on wide windows and leave compact unchanged`() {
        assertEquals(3, EditorWindowLayout.galleryAdaptiveColumns(baseColumns = 3, windowWidthDp = 390f))
        assertEquals(4, EditorWindowLayout.galleryAdaptiveColumns(baseColumns = 3, windowWidthDp = 640f))
        assertEquals(5, EditorWindowLayout.galleryAdaptiveColumns(baseColumns = 3, windowWidthDp = 900f))
        assertEquals(6, EditorWindowLayout.galleryAdaptiveColumns(baseColumns = 3, windowWidthDp = 1280f))
        assertEquals(8, EditorWindowLayout.galleryAdaptiveColumns(baseColumns = 6, windowWidthDp = 1280f))
    }

    @Test
    fun `viewport resize clamp is a no-op while dragging`() {
        val viewport = CanvasViewportState(scale = 2.0f, panX = 999f, panY = -999f)
        val result = EditorWindowLayout.clampViewportForCanvasResize(
            viewport = viewport,
            canvasWidthPx = 400f,
            canvasHeightPx = 300f,
            isDragging = true
        )
        assertSame(viewport, result)
    }

    @Test
    fun `viewport resize clamp keeps zoom and clamps pan to new canvas bounds`() {
        val viewport = CanvasViewportState(scale = 2.0f, panX = 500f, panY = -400f)
        val result = EditorWindowLayout.clampViewportForCanvasResize(
            viewport = viewport,
            canvasWidthPx = 400f,
            canvasHeightPx = 300f,
            isDragging = false
        )
        assertEquals(2.0f, result.scale, 0.0001f)
        // maxX = 400 * (2 - 1) / 2 = 200; maxY = 300 * (2 - 1) / 2 = 150
        assertEquals(200f, result.panX, 0.0001f)
        assertEquals(-150f, result.panY, 0.0001f)
    }

    @Test
    fun `saved state store persists and restores activeToolId for multi-variant nodes`() {
        val handle = SavedStateHandle()
        val store = EditorSavedStateStore(handle)
        val baseGraph = EditGraph.defaultStudioGraph("content://photo/1")
        val cropNode = EditGraph.defaultNodeForKind(EditNodeKind.CROP_TRANSFORM, com.example.core.graph.EditNodeId("crop_1"))
        val graph = baseGraph.copy(nodes = baseGraph.nodes + cropNode)

        store.saveSelectedNode(cropNode.id, 1)
        store.saveActiveToolId(StudioToolId.PERSPECTIVE)

        val restoredNodeId = store.restoreSelectedNodeId(graph)
        val restoredToolId = store.restoreActiveToolId(graph, restoredNodeId)
        assertEquals(cropNode.id, restoredNodeId)
        assertEquals(StudioToolId.PERSPECTIVE, restoredToolId)
    }
}
