package com.example

import com.example.core.graph.EditNodeKind
import com.example.ui.editor.EditorToolPanelPolicy
import com.example.ui.editor.StudioToolId
import com.example.ui.editor.ToolPanelMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EditorToolPanelPolicyTest {

    private val expectedCollapsedControls = setOf(
        StudioToolId.TUNE_IMAGE,
        StudioToolId.DETAILS,
        StudioToolId.DEHAZE,
        StudioToolId.TONAL_CONTRAST,
        StudioToolId.WHITE_BALANCE,
        StudioToolId.COLOUR,
        StudioToolId.VIGNETTE,
        StudioToolId.DENOISE,
        StudioToolId.BLOOM,
        StudioToolId.HALATION
    )

    private val expectedCollapsedStyles = setOf(
        StudioToolId.LENS_BLUR,
        StudioToolId.MOTION_BLUR,
        StudioToolId.PORTRAIT,
        StudioToolId.GRAINY_FILM,
        StudioToolId.GLAMOUR_GLOW,
        StudioToolId.VINTAGE,
        StudioToolId.BLACK_AND_WHITE,
        StudioToolId.RETROLUX,
        StudioToolId.DRAMA,
        StudioToolId.NOIR,
        StudioToolId.GRUNGE,
        StudioToolId.HDR_SCAPE
    )

    private val expectedAutoOpen = setOf(
        StudioToolId.CURVES,
        StudioToolId.COLOUR_GRADE,
        StudioToolId.HSL_COLOR,
        StudioToolId.SELECTIVE,
        StudioToolId.BRUSH,
        StudioToolId.HEALING,
        StudioToolId.CROP,
        StudioToolId.PERSPECTIVE,
        StudioToolId.FRAMES,
        StudioToolId.TEXT,
        StudioToolId.DOUBLE_EXPOSURE,
        StudioToolId.EXPAND,
        StudioToolId.CHROMATIC_ABERRATION,
        StudioToolId.OPTICS,
        StudioToolId.RESTORE
    )

    @Test
    fun allStudioTools_areExplicitlyClassifiedAndPartitioned() {
        val allIds = StudioToolId.entries.toSet()
        assertEquals(allIds, expectedCollapsedControls + expectedCollapsedStyles + expectedAutoOpen)
        assertTrue((expectedCollapsedControls intersect expectedCollapsedStyles).isEmpty())
        assertTrue((expectedCollapsedControls intersect expectedAutoOpen).isEmpty())
        assertTrue((expectedCollapsedStyles intersect expectedAutoOpen).isEmpty())

        expectedCollapsedControls.forEach { id ->
            assertEquals("Expected COLLAPSED_CONTROLS for $id", ToolPanelMode.COLLAPSED_CONTROLS, EditorToolPanelPolicy.panelModeFor(id))
            assertFalse(EditorToolPanelPolicy.autoOpensControlPanel(id))
            assertFalse(EditorToolPanelPolicy.usesStylesToggleLabel(id))
        }
        expectedCollapsedStyles.forEach { id ->
            assertEquals("Expected COLLAPSED_STYLES for $id", ToolPanelMode.COLLAPSED_STYLES, EditorToolPanelPolicy.panelModeFor(id))
            assertFalse(EditorToolPanelPolicy.autoOpensControlPanel(id))
            assertTrue(EditorToolPanelPolicy.usesStylesToggleLabel(id))
        }
        expectedAutoOpen.forEach { id ->
            assertEquals("Expected AUTO_OPEN for $id", ToolPanelMode.AUTO_OPEN, EditorToolPanelPolicy.panelModeFor(id))
            assertTrue(EditorToolPanelPolicy.autoOpensControlPanel(id))
            assertFalse(EditorToolPanelPolicy.usesStylesToggleLabel(id))
        }
    }

    @Test
    fun looksMode_alwaysAutoOpens() {
        assertTrue(EditorToolPanelPolicy.AUTO_OPEN_LOOKS_MODE)
    }

    @Test
    fun floatingQuickPanel_respectsExpandedStateForCollapsedStyleTools() {
        val collapsedKinds = listOf(
            EditNodeKind.LENS_BLUR,
            EditNodeKind.MOTION_BLUR,
            EditNodeKind.PORTRAIT_RETOUCH,
            EditNodeKind.FILM_GRAIN,
            EditNodeKind.GLAMOUR_GLOW,
            EditNodeKind.VINTAGE,
            EditNodeKind.BLACK_WHITE,
            EditNodeKind.RETRO_LUX,
            EditNodeKind.DRAMA,
            EditNodeKind.NOIR,
            EditNodeKind.GRUNGE,
            EditNodeKind.HDR_SCAPE
        )
        collapsedKinds.forEach { kind ->
            assertTrue("Expected $kind to be a collapsed style kind", EditorToolPanelPolicy.isCollapsedStyleNodeKind(kind))
            assertFalse(
                "Collapsed $kind must stay hidden until Styles button is tapped",
                EditorToolPanelPolicy.shouldShowFloatingQuickPanel(kind, isPanelExpanded = false)
            )
            assertTrue(
                "Collapsed $kind must show once Styles button is tapped",
                EditorToolPanelPolicy.shouldShowFloatingQuickPanel(kind, isPanelExpanded = true)
            )
        }
    }

    @Test
    fun floatingQuickPanel_alwaysShowsForAutoOpenTools() {
        val autoKinds = listOf(
            EditNodeKind.CURVE,
            EditNodeKind.COLOR_GRADE_LUT,
            EditNodeKind.HSL_MIXER,
            EditNodeKind.SELECTIVE_POINTS,
            EditNodeKind.BRUSH_ADJUST,
            EditNodeKind.HEAL_RETOUCH,
            EditNodeKind.CROP_TRANSFORM,
            EditNodeKind.FRAME_BORDER,
            EditNodeKind.TEXT_OVERLAY,
            EditNodeKind.DOUBLE_EXPOSURE,
            EditNodeKind.CANVAS_EXPAND,
            EditNodeKind.CHROMATIC_ABERRATION,
            EditNodeKind.AI_RESTORE
        )
        autoKinds.forEach { kind ->
            assertTrue(
                "Auto-open $kind must show controls immediately",
                EditorToolPanelPolicy.shouldShowFloatingQuickPanel(kind, isPanelExpanded = false)
            )
        }
    }
}
