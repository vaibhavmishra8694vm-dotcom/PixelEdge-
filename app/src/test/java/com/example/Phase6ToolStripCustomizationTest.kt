package com.example

import com.example.core.graph.EditGraph
import com.example.core.graph.EditLayer
import com.example.core.graph.EditNodeKind
import com.example.ui.editor.EditorGestureEngine
import com.example.ui.editor.EditorInteractionMode
import com.example.ui.editor.StudioToolCatalog
import com.example.ui.editor.StudioToolId
import com.example.ui.editor.ToolStripEditorLogic
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Phase6ToolStripCustomizationTest {

    @Test
    fun encodeAndDecodePreserveCustomOrderAndFilterDuplicatesOrHidden() {
        val custom = listOf(
            StudioToolId.BRUSH,
            StudioToolId.TONAL_CONTRAST,
            StudioToolId.PORTRAIT, // hidden placeholder must be stripped
            StudioToolId.BRUSH, // duplicate must be stripped
            StudioToolId.GRAINY_FILM,
            StudioToolId.OPTICS
        )

        val encoded = StudioToolCatalog.encodePinnedToolIds(custom)
        assertEquals("BRUSH,TONAL_CONTRAST,PORTRAIT,GRAINY_FILM,OPTICS", encoded)

        val decoded = StudioToolCatalog.decodePinnedToolIds(encoded)
        assertEquals(
            listOf(
                StudioToolId.BRUSH,
                StudioToolId.TONAL_CONTRAST,
                StudioToolId.PORTRAIT,
                StudioToolId.GRAINY_FILM,
                StudioToolId.OPTICS
            ),
            decoded
        )
    }

    @Test
    fun decodeFallsBackToDefaultsWhenNullEmptyOrInvalid() {
        val defaults = StudioToolCatalog.defaultPinnedToolIds
        assertEquals(defaults, StudioToolCatalog.decodePinnedToolIds(null))
        assertEquals(defaults, StudioToolCatalog.decodePinnedToolIds(""))
        assertEquals(defaults, StudioToolCatalog.decodePinnedToolIds("   , ,  "))
        assertEquals(defaults, StudioToolCatalog.decodePinnedToolIds("UNKNOWN_TOOL,ALSO_UNKNOWN"))
    }

    @Test
    fun decodeSkipsUnknownIdsWhileKeepingValidOnes() {
        val decoded = StudioToolCatalog.decodePinnedToolIds("NOPE, DRAMA, , PORTRAIT, RETRO_FAKE, VINTAGE")
        assertEquals(listOf(StudioToolId.DRAMA, StudioToolId.PORTRAIT, StudioToolId.VINTAGE), decoded)
    }

    @Test
    fun resolveStripToolsMatchesCustomOrderAndFallsBackOnEmpty() {
        val resolved = StudioToolCatalog.resolveStripTools(
            listOf(StudioToolId.NOIR, StudioToolId.PERSPECTIVE, StudioToolId.COLOUR)
        )
        assertEquals(
            listOf(StudioToolId.NOIR, StudioToolId.PERSPECTIVE, StudioToolId.COLOUR),
            resolved.map { it.id }
        )

        assertEquals(
            StudioToolCatalog.defaultPinnedToolIds,
            StudioToolCatalog.resolveStripTools(emptyList()).map { it.id }
        )
    }

    @Test
    fun toolStripEditorLogicTogglesPinsAndProtectsLastItem() {
        val start = listOf(StudioToolId.TUNE_IMAGE, StudioToolId.BRUSH)
        val added = ToolStripEditorLogic.togglePin(start, StudioToolId.DRAMA)
        assertEquals(listOf(StudioToolId.TUNE_IMAGE, StudioToolId.BRUSH, StudioToolId.DRAMA), added)

        val portraitToggled = ToolStripEditorLogic.togglePin(start, StudioToolId.PORTRAIT)
        assertEquals(start + StudioToolId.PORTRAIT, portraitToggled)

        val removed = ToolStripEditorLogic.togglePin(start, StudioToolId.TUNE_IMAGE)
        assertEquals(listOf(StudioToolId.BRUSH), removed)

        // Cannot remove the final remaining pinned tool
        val protectedLast = ToolStripEditorLogic.togglePin(removed, StudioToolId.BRUSH)
        assertEquals(listOf(StudioToolId.BRUSH), protectedLast)
    }

    @Test
    fun toolStripEditorLogicMovesItemsSafely() {
        val start = listOf(StudioToolId.TUNE_IMAGE, StudioToolId.CURVES, StudioToolId.DETAILS, StudioToolId.BRUSH)
        assertEquals(
            listOf(StudioToolId.CURVES, StudioToolId.TUNE_IMAGE, StudioToolId.DETAILS, StudioToolId.BRUSH),
            ToolStripEditorLogic.move(start, 0, 1)
        )
        assertEquals(
            listOf(StudioToolId.TUNE_IMAGE, StudioToolId.BRUSH, StudioToolId.CURVES, StudioToolId.DETAILS),
            ToolStripEditorLogic.move(start, 3, 1)
        )
        // Out of bounds returns unchanged list
        assertEquals(start, ToolStripEditorLogic.move(start, -1, 2))
        assertEquals(start, ToolStripEditorLogic.move(start, 1, 99))
    }

    @Test
    fun newPhaseToolsAreLayerCapableAndBrushDisablesLongPressCompare() {
        val newKinds = listOf(
            EditNodeKind.COLOUR,
            EditNodeKind.DRAMA,
            EditNodeKind.VINTAGE,
            EditNodeKind.RETRO_LUX,
            EditNodeKind.GRUNGE,
            EditNodeKind.BLACK_WHITE,
            EditNodeKind.NOIR,
            EditNodeKind.GLAMOUR_GLOW,
            EditNodeKind.TONAL_CONTRAST,
            EditNodeKind.BRUSH_ADJUST
        )
        newKinds.forEach { kind ->
            assertFalse(
                "Expected $kind to support common layers & masks",
                EditLayer.isGlobalOnly(kind)
            )
            assertTrue(
                "Expected defaultNodeForKind to exist for $kind",
                EditGraph.defaultNodeForKind(kind, com.example.core.graph.EditNodeId("t_${kind.name}")).kind == kind
            )
        }

        assertFalse(
            EditorGestureEngine.shouldAllowLongPressCompare(
                isMaskEditingMode = false,
                isComparingSnapshot = false,
                isGeneratingSmartMask = false,
                isAiRestoreRunning = false,
                interactionMode = EditorInteractionMode.TUNE,
                selectedNodeKind = EditNodeKind.BRUSH_ADJUST
            )
        )
        assertTrue(
            EditorGestureEngine.shouldAllowLongPressCompare(
                isMaskEditingMode = false,
                isComparingSnapshot = false,
                isGeneratingSmartMask = false,
                isAiRestoreRunning = false,
                interactionMode = EditorInteractionMode.TUNE,
                selectedNodeKind = EditNodeKind.TONAL_CONTRAST
            )
        )
    }
}
