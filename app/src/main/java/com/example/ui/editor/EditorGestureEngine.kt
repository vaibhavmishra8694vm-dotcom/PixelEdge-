package com.example.ui.editor

import com.example.core.graph.EditGraph
import com.example.core.graph.EditNode
import com.example.core.graph.EditNodeKind
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

enum class ParamValueFormat {
    EV,
    SIGNED_PERCENT,
    UNSIGNED_PERCENT
}

/**
 * Descriptor for a single continuously tunable parameter exposed to on-canvas swipe gestures.
 */
data class AdjustableParamSpec(
    val key: String,
    val label: String,
    val min: Float,
    val max: Float,
    val defaultValue: Float,
    val format: ParamValueFormat,
    val isOpacity: Boolean = false
) {
    val span: Float
        get() = (max - min).coerceAtLeast(0.0001f)
}

/**
 * Output of a vertical swipe selection step, carrying remainder pixels for smooth continuous scrolling.
 */
data class VerticalStepResult(
    val newIndex: Int,
    val remainingDyPx: Float,
    val stepped: Boolean
)

/**
 * Pure, deterministic Snapseed-style gesture math and parameter mapping engine.
 * Keeps gesture recognition, stepping, value mapping, and viewport clamping 100% testable on JVM.
 */
object EditorGestureEngine {

    const val MIN_ZOOM = 1f
    const val MAX_ZOOM = 6f
    const val DOUBLE_TAP_ZOOM = 2.5f
    const val DEFAULT_AXIS_SLOP_PX = 18f
    const val AXIS_DOMINANCE_RATIO = 1.15f
    const val DEFAULT_VERTICAL_STEP_PX = 76f
    const val HORIZONTAL_SWEEP_FRACTION = 0.82f
    const val PARAM_KEY_OPACITY = "__node_opacity__"

    fun paramsForNode(node: EditNode): List<AdjustableParamSpec> = when (node.kind) {
        EditNodeKind.EXPOSURE_TONE -> listOf(
            AdjustableParamSpec(
                key = EditGraph.PARAM_EXPOSURE_EV,
                label = "Exposure",
                min = -2.5f,
                max = 2.5f,
                defaultValue = 0f,
                format = ParamValueFormat.EV
            ),
            AdjustableParamSpec(
                key = EditGraph.PARAM_CONTRAST,
                label = "Contrast",
                min = -1f,
                max = 1f,
                defaultValue = 0f,
                format = ParamValueFormat.SIGNED_PERCENT
            ),
            AdjustableParamSpec(
                key = EditGraph.PARAM_HIGHLIGHTS,
                label = "Highlights",
                min = -1f,
                max = 1f,
                defaultValue = 0f,
                format = ParamValueFormat.SIGNED_PERCENT
            ),
            AdjustableParamSpec(
                key = EditGraph.PARAM_SHADOWS,
                label = "Shadows",
                min = -1f,
                max = 1f,
                defaultValue = 0f,
                format = ParamValueFormat.SIGNED_PERCENT
            ),
            opacitySpec()
        )
        EditNodeKind.WHITE_BALANCE -> listOf(
            AdjustableParamSpec(
                key = EditGraph.PARAM_TEMPERATURE,
                label = "Temperature",
                min = -1f,
                max = 1f,
                defaultValue = 0f,
                format = ParamValueFormat.SIGNED_PERCENT
            ),
            AdjustableParamSpec(
                key = EditGraph.PARAM_TINT,
                label = "Tint",
                min = -1f,
                max = 1f,
                defaultValue = 0f,
                format = ParamValueFormat.SIGNED_PERCENT
            ),
            opacitySpec()
        )
        EditNodeKind.COLOR_GRADE_LUT -> listOf(
            AdjustableParamSpec(
                key = EditGraph.PARAM_VIBRANCE,
                label = "Vibrance",
                min = -1f,
                max = 1f,
                defaultValue = 0f,
                format = ParamValueFormat.SIGNED_PERCENT
            ),
            AdjustableParamSpec(
                key = EditGraph.PARAM_SATURATION,
                label = "Saturation",
                min = -1f,
                max = 1f,
                defaultValue = 0f,
                format = ParamValueFormat.SIGNED_PERCENT
            ),
            opacitySpec()
        )
        EditNodeKind.VIGNETTE_OPTICS -> listOf(
            AdjustableParamSpec(
                key = EditGraph.PARAM_VIGNETTE_AMOUNT,
                label = "Vignette",
                min = -1f,
                max = 1f,
                defaultValue = 0f,
                format = ParamValueFormat.SIGNED_PERCENT
            ),
            AdjustableParamSpec(
                key = EditGraph.PARAM_VIGNETTE_FEATHER,
                label = "Feather",
                min = 0.15f,
                max = 1f,
                defaultValue = 0.65f,
                format = ParamValueFormat.UNSIGNED_PERCENT
            ),
            opacitySpec()
        )
        EditNodeKind.SHARPEN_DETAIL -> listOf(
            AdjustableParamSpec(
                key = EditGraph.PARAM_CLARITY,
                label = "Clarity",
                min = -1f,
                max = 1f,
                defaultValue = 0f,
                format = ParamValueFormat.SIGNED_PERCENT
            ),
            opacitySpec()
        )
        else -> listOf(opacitySpec())
    }

    private fun opacitySpec(): AdjustableParamSpec = AdjustableParamSpec(
        key = PARAM_KEY_OPACITY,
        label = "Opacity",
        min = 0f,
        max = 1f,
        defaultValue = 1f,
        format = ParamValueFormat.UNSIGNED_PERCENT,
        isOpacity = true
    )

    fun readParamValue(node: EditNode, spec: AdjustableParamSpec): Float =
        if (spec.isOpacity) {
            node.clampedOpacity
        } else {
            node.floatParam(spec.key, spec.defaultValue).coerceIn(spec.min, spec.max)
        }

    fun formatParamValue(spec: AdjustableParamSpec, value: Float): String {
        val clamped = value.coerceIn(spec.min, spec.max)
        return when (spec.format) {
            ParamValueFormat.EV -> {
                val safeZero = if (abs(clamped) < 0.005f) 0f else clamped
                String.format(Locale.US, "%+.2f EV", safeZero)
            }
            ParamValueFormat.SIGNED_PERCENT -> {
                val pct = (clamped * 100f).roundToInt()
                if (pct == 0) "0" else String.format(Locale.US, "%+d", pct)
            }
            ParamValueFormat.UNSIGNED_PERCENT -> "${(clamped * 100f).roundToInt()}%"
        }
    }

    fun normalizedPosition(spec: AdjustableParamSpec, value: Float): Float =
        ((value.coerceIn(spec.min, spec.max) - spec.min) / spec.span).coerceIn(0f, 1f)

    fun normalizedDefaultPosition(spec: AdjustableParamSpec): Float =
        normalizedPosition(spec, spec.defaultValue)

    fun isNearDefault(spec: AdjustableParamSpec, value: Float): Boolean =
        abs(value - spec.defaultValue) < (spec.span * 0.004f)

    /**
     * Locks single-finger drag to vertical parameter selection or horizontal value tuning
     * once pointer movement clears [slopPx] with clear axis dominance.
     */
    fun determineAxisLock(
        dx: Float,
        dy: Float,
        slopPx: Float = DEFAULT_AXIS_SLOP_PX
    ): GestureAxisLock {
        val absX = abs(dx)
        val absY = abs(dy)
        if (absX < slopPx && absY < slopPx) return GestureAxisLock.NONE
        return when {
            absY > absX * AXIS_DOMINANCE_RATIO -> GestureAxisLock.VERTICAL_SELECT
            absX > absY * AXIS_DOMINANCE_RATIO -> GestureAxisLock.HORIZONTAL_ADJUST
            absY >= absX -> GestureAxisLock.VERTICAL_SELECT
            else -> GestureAxisLock.HORIZONTAL_ADJUST
        }
    }

    /**
     * Translates accumulated vertical drag pixels into bounded parameter index steps.
     * Dragging down (positive dy) advances to the next parameter; dragging up selects previous.
     */
    fun stepVerticalSelection(
        currentIndex: Int,
        paramCount: Int,
        accumulatedDyPx: Float,
        stepThresholdPx: Float = DEFAULT_VERTICAL_STEP_PX
    ): VerticalStepResult {
        if (paramCount <= 1 || stepThresholdPx <= 1f) {
            return VerticalStepResult(
                newIndex = 0,
                remainingDyPx = 0f,
                stepped = false
            )
        }
        val safeCurrent = currentIndex.coerceIn(0, paramCount - 1)
        val steps = (accumulatedDyPx / stepThresholdPx).toInt()
        if (steps == 0) {
            return VerticalStepResult(
                newIndex = safeCurrent,
                remainingDyPx = accumulatedDyPx,
                stepped = false
            )
        }
        val targetIndex = (safeCurrent + steps).coerceIn(0, paramCount - 1)
        val actualDelta = targetIndex - safeCurrent
        val remainder = if (targetIndex == 0 || targetIndex == paramCount - 1) {
            0f
        } else {
            accumulatedDyPx - (actualDelta * stepThresholdPx)
        }
        return VerticalStepResult(
            newIndex = targetIndex,
            remainingDyPx = remainder,
            stepped = targetIndex != safeCurrent
        )
    }

    /**
     * Maps horizontal drag distance across the canvas width cleanly to the active parameter range
     * and strictly clamps to `[spec.min, spec.max]`.
     */
    fun computeHorizontalValue(
        startValue: Float,
        totalDxPx: Float,
        canvasWidthPx: Float,
        spec: AdjustableParamSpec,
        sweepFraction: Float = HORIZONTAL_SWEEP_FRACTION
    ): Float {
        val effectiveWidth = (canvasWidthPx * sweepFraction).coerceAtLeast(180f)
        val normalizedDelta = totalDxPx / effectiveWidth
        val raw = startValue + (normalizedDelta * spec.span)
        return raw.coerceIn(spec.min, spec.max)
    }

    /**
     * Detects when a live horizontal drag sweeps cleanly across the neutral default value (e.g. 0),
     * enabling a subtle tactile detent tick without sticky snapping.
     */
    fun crossedDefaultValue(
        previousValue: Float,
        newValue: Float,
        spec: AdjustableParamSpec
    ): Boolean {
        val prevDelta = previousValue - spec.defaultValue
        val nextDelta = newValue - spec.defaultValue
        return (prevDelta < 0f && nextDelta >= 0f) || (prevDelta > 0f && nextDelta <= 0f)
    }

    fun shouldSingleFingerPan(
        interactionMode: EditorInteractionMode,
        viewport: CanvasViewportState
    ): Boolean = interactionMode == EditorInteractionMode.INSPECT || viewport.isZoomed

    fun computeClampedViewport(
        current: CanvasViewportState,
        zoomFactor: Float,
        panDeltaX: Float,
        panDeltaY: Float,
        canvasWidthPx: Float,
        canvasHeightPx: Float
    ): CanvasViewportState {
        val safeZoom = if (zoomFactor.isFinite() && zoomFactor > 0f) zoomFactor else 1f
        val newScale = (current.scale * safeZoom).coerceIn(MIN_ZOOM, MAX_ZOOM)
        if (newScale <= 1.01f) {
            return CanvasViewportState(scale = 1f, panX = 0f, panY = 0f)
        }
        val maxX = ((canvasWidthPx * (newScale - 1f)) / 2f).coerceAtLeast(0f)
        val maxY = ((canvasHeightPx * (newScale - 1f)) / 2f).coerceAtLeast(0f)
        return CanvasViewportState(
            scale = newScale,
            panX = (current.panX + panDeltaX).coerceIn(-maxX, maxX),
            panY = (current.panY + panDeltaY).coerceIn(-maxY, maxY)
        )
    }

    fun toggleDoubleTapZoom(current: CanvasViewportState): CanvasViewportState =
        if (current.isZoomed) {
            CanvasViewportState(scale = 1f, panX = 0f, panY = 0f)
        } else {
            CanvasViewportState(scale = DOUBLE_TAP_ZOOM, panX = 0f, panY = 0f)
        }
}
