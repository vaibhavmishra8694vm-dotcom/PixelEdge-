package com.example.ui.editor

import com.example.core.graph.EditNodeKind
import com.example.core.imaging.StyleToolEngine

/**
 * Default panel visibility mode when a tool is first opened.
 */
enum class ToolPanelMode {
    /** Start collapsed; manual "Controls" button opens the parameter row & value ruler. */
    COLLAPSED_CONTROLS,

    /** Start collapsed; manual "Styles" button opens the style/mode picker & controls. */
    COLLAPSED_STYLES,

    /** Auto-open controls because canvas swipe alone cannot operate the tool. */
    AUTO_OPEN
}

/**
 * Single central policy defining which tools start collapsed vs auto-open, and which
 * collapsed tools show the "Styles" toggle label.
 */
object EditorToolPanelPolicy {

    const val AUTO_OPEN_LOOKS_MODE: Boolean = true

    fun panelModeFor(toolId: StudioToolId): ToolPanelMode = when (toolId) {
        // Pure numeric slider tools — start collapsed with swipe + HUD + Controls toggle.
        StudioToolId.TUNE_IMAGE,
        StudioToolId.DETAILS,
        StudioToolId.DEHAZE,
        StudioToolId.TONAL_CONTRAST,
        StudioToolId.WHITE_BALANCE,
        StudioToolId.COLOUR,
        StudioToolId.VIGNETTE,
        StudioToolId.DENOISE,
        StudioToolId.BLOOM,
        StudioToolId.HALATION -> ToolPanelMode.COLLAPSED_CONTROLS

        // Style / mode / preset picker tools — start collapsed with explicit "Styles" button.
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
        StudioToolId.HDR_SCAPE -> ToolPanelMode.COLLAPSED_STYLES

        // Tools that swipe alone cannot operate — auto-open controls immediately.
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
        StudioToolId.RESTORE -> ToolPanelMode.AUTO_OPEN
    }

    fun panelModeForNode(
        nodeKind: EditNodeKind,
        activeToolId: StudioToolId? = null
    ): ToolPanelMode {
        val resolvedId = activeToolId?.takeIf { it.defaultNodeKind == nodeKind }
            ?: StudioToolCatalog.defaultToolIdForKind(nodeKind)
        return panelModeFor(resolvedId)
    }

    fun autoOpensControlPanel(toolId: StudioToolId): Boolean =
        panelModeFor(toolId) == ToolPanelMode.AUTO_OPEN

    fun autoOpensControlPanelForNode(
        nodeKind: EditNodeKind,
        activeToolId: StudioToolId? = null
    ): Boolean = panelModeForNode(nodeKind, activeToolId) == ToolPanelMode.AUTO_OPEN

    fun usesStylesToggleLabel(toolId: StudioToolId): Boolean =
        panelModeFor(toolId) == ToolPanelMode.COLLAPSED_STYLES

    fun usesStylesToggleLabelForNode(
        nodeKind: EditNodeKind,
        activeToolId: StudioToolId? = null
    ): Boolean = panelModeForNode(nodeKind, activeToolId) == ToolPanelMode.COLLAPSED_STYLES

    /**
     * Returns true when a floating quick-picker bar (Styles / Blur / Portrait / Film / HDR)
     * should be rendered for the active node. Collapsed-style tools show their picker only
     * when the user explicitly toggles the "Styles" button ([isPanelExpanded] == true).
     */
    fun shouldShowFloatingQuickPanel(
        nodeKind: EditNodeKind,
        activeToolId: StudioToolId? = null,
        isPanelExpanded: Boolean
    ): Boolean {
        val mode = panelModeForNode(nodeKind, activeToolId)
        return when (mode) {
            ToolPanelMode.AUTO_OPEN -> true
            ToolPanelMode.COLLAPSED_STYLES -> isPanelExpanded
            ToolPanelMode.COLLAPSED_CONTROLS -> isPanelExpanded
        }
    }

    fun isCollapsedStyleNodeKind(kind: EditNodeKind): Boolean =
        kind == EditNodeKind.LENS_BLUR ||
            kind == EditNodeKind.MOTION_BLUR ||
            kind == EditNodeKind.PORTRAIT_RETOUCH ||
            kind == EditNodeKind.FILM_GRAIN ||
            kind == EditNodeKind.HDR_SCAPE ||
            StyleToolEngine.isStyleToolKind(kind)
}
