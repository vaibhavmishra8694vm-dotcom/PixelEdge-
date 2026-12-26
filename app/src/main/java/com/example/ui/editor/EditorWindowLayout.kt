package com.example.ui.editor

/**
 * Window-size classification for PixelEdge's adaptive editor layout.
 * Decided purely from the current window dimensions (never device type),
 * so tablets, unfolded foldables, landscape phones, and split-screen windows
 * all respond smoothly.
 */
enum class EditorWindowLayoutMode {
    COMPACT,
    WIDE
}

/**
 * Pure, JVM-testable window layout policies for the editor, navigation chrome,
 * and gallery grid.
 */
object EditorWindowLayout {
    const val WIDE_MIN_WIDTH_DP = 720f
    const val LANDSCAPE_WIDE_MIN_WIDTH_DP = 600f
    const val NAVIGATION_RAIL_MIN_WIDTH_DP = 600f

    const val MIN_SIDE_PANEL_WIDTH_DP = 320f
    const val MAX_SIDE_PANEL_WIDTH_DP = 400f
    const val MAX_SIDE_PANEL_FRACTION = 0.45f
    const val MIN_ALLOWED_SIDE_PANEL_DP = 240f

    /**
     * Returns [EditorWindowLayoutMode.WIDE] for tablets, landscape phones, and
     * unfolded wide windows; keeps phone portrait and narrow split-screen windows
     * in [EditorWindowLayoutMode.COMPACT].
     */
    fun classify(widthDp: Float, heightDp: Float): EditorWindowLayoutMode {
        if (!widthDp.isFinite() || !heightDp.isFinite() || widthDp <= 0f || heightDp <= 0f) {
            return EditorWindowLayoutMode.COMPACT
        }
        return if (widthDp >= WIDE_MIN_WIDTH_DP ||
            (widthDp >= LANDSCAPE_WIDE_MIN_WIDTH_DP && widthDp > heightDp)
        ) {
            EditorWindowLayoutMode.WIDE
        } else {
            EditorWindowLayoutMode.COMPACT
        }
    }

    /**
     * Computes the docked side-panel width in dp for [EditorWindowLayoutMode.WIDE],
     * guaranteeing the photo canvas retains at least 55% of the window width.
     */
    fun sidePanelWidthDp(windowWidthDp: Float): Float {
        if (!windowWidthDp.isFinite() || windowWidthDp <= 0f) return MIN_SIDE_PANEL_WIDTH_DP
        val fractionCap = windowWidthDp * MAX_SIDE_PANEL_FRACTION
        return if (fractionCap < MIN_SIDE_PANEL_WIDTH_DP) {
            fractionCap.coerceAtLeast(MIN_ALLOWED_SIDE_PANEL_DP.coerceAtMost(windowWidthDp * 0.5f))
        } else {
            fractionCap.coerceIn(MIN_SIDE_PANEL_WIDTH_DP, MAX_SIDE_PANEL_WIDTH_DP)
        }
    }

    /**
     * Switches bottom NavigationBar to a start-side NavigationRail on wide windows.
     */
    fun shouldUseNavigationRail(windowWidthDp: Float): Boolean =
        windowWidthDp.isFinite() && windowWidthDp >= NAVIGATION_RAIL_MIN_WIDTH_DP

    /**
     * Scales gallery grid column count upward on wider windows without altering
     * the user's chosen column count on phone portrait (< 600dp).
     */
    fun galleryAdaptiveColumns(baseColumns: Int, windowWidthDp: Float): Int {
        val safeBase = baseColumns.coerceAtLeast(1)
        return when {
            !windowWidthDp.isFinite() -> safeBase
            windowWidthDp >= 1100f -> (safeBase + 3).coerceAtMost(8)
            windowWidthDp >= 840f -> (safeBase + 2).coerceAtMost(7)
            windowWidthDp >= 600f -> (safeBase + 1).coerceAtMost(6)
            else -> safeBase
        }
    }

    /**
     * Re-clamps stored raw-pixel pan offsets when the canvas container resizes
     * (rotation, fold/unfold, split-screen resize). Returns [viewport] untouched
     * while a gesture is active so the photo never jumps mid-drag.
     */
    fun clampViewportForCanvasResize(
        viewport: CanvasViewportState,
        canvasWidthPx: Float,
        canvasHeightPx: Float,
        isDragging: Boolean
    ): CanvasViewportState {
        if (isDragging) return viewport
        if (!canvasWidthPx.isFinite() || !canvasHeightPx.isFinite() ||
            canvasWidthPx <= 0f || canvasHeightPx <= 0f
        ) {
            return viewport
        }
        val clamped = EditorGestureEngine.computeClampedViewport(
            current = viewport,
            zoomFactor = 1f,
            panDeltaX = 0f,
            panDeltaY = 0f,
            canvasWidthPx = canvasWidthPx,
            canvasHeightPx = canvasHeightPx
        )
        return clamped
    }
}
