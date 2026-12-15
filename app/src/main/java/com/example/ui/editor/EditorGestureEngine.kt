package com.example.ui.editor

import com.example.core.graph.EditGraph
import com.example.core.graph.EditNode
import com.example.core.graph.EditNodeKind
import com.example.core.imaging.ColorGradingEngine
import com.example.core.imaging.ColorWheelZone
import com.example.core.imaging.CurveChannel
import com.example.core.imaging.HslBand
import com.example.core.imaging.LevelsParams
import com.example.core.imaging.ToneCurveEngine
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

enum class ParamValueFormat {
    EV,
    SIGNED_PERCENT,
    UNSIGNED_PERCENT,
    GAMMA,
    DEGREES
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
    val isOpacity: Boolean = false,
    val curvePointIndex: Int? = null,
    val hslBand: HslBand? = null,
    val hslComponent: Int? = null // 0=Hue, 1=Saturation, 2=Luminance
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

    fun isNodeEdited(node: EditNode): Boolean {
        val baseline = EditGraph.defaultNodeForKind(node.kind, node.id)
        return node.parameters != baseline.parameters ||
            node.clampedOpacity < 0.995f ||
            node.blendMode != baseline.blendMode ||
            node.maskRef != null
    }

    fun paramsForNode(
        node: EditNode,
        curveChannel: CurveChannel = CurveChannel.MASTER,
        wheelZone: ColorWheelZone = ColorWheelZone.SHADOWS,
        hslBand: HslBand = HslBand.RED
    ): List<AdjustableParamSpec> = when (node.kind) {
        EditNodeKind.EXPOSURE_TONE -> listOf(
            AdjustableParamSpec(EditGraph.PARAM_EXPOSURE_EV, "Exposure", -2.5f, 2.5f, 0f, ParamValueFormat.EV),
            AdjustableParamSpec(EditGraph.PARAM_CONTRAST, "Contrast", -1f, 1f, 0f, ParamValueFormat.SIGNED_PERCENT),
            AdjustableParamSpec(EditGraph.PARAM_HIGHLIGHTS, "Highlights", -1f, 1f, 0f, ParamValueFormat.SIGNED_PERCENT),
            AdjustableParamSpec(EditGraph.PARAM_SHADOWS, "Shadows", -1f, 1f, 0f, ParamValueFormat.SIGNED_PERCENT),
            AdjustableParamSpec(EditGraph.PARAM_WHITES, "Whites", -1f, 1f, 0f, ParamValueFormat.SIGNED_PERCENT),
            AdjustableParamSpec(EditGraph.PARAM_BLACKS, "Blacks", -1f, 1f, 0f, ParamValueFormat.SIGNED_PERCENT),
            opacitySpec()
        )
        EditNodeKind.CURVE -> buildCurveAndLevelsParams(node, curveChannel)
        EditNodeKind.WHITE_BALANCE -> listOf(
            AdjustableParamSpec(EditGraph.PARAM_TEMPERATURE, "Temperature", -1f, 1f, 0f, ParamValueFormat.SIGNED_PERCENT),
            AdjustableParamSpec(EditGraph.PARAM_TINT, "Tint", -1f, 1f, 0f, ParamValueFormat.SIGNED_PERCENT),
            opacitySpec()
        )
        EditNodeKind.COLOR_GRADE_LUT -> listOf(
            AdjustableParamSpec(
                wheelZone.hueParamKey,
                "${wheelZone.shortLabel} Hue",
                0f,
                360f,
                0f,
                ParamValueFormat.DEGREES
            ),
            AdjustableParamSpec(
                wheelZone.satParamKey,
                "${wheelZone.shortLabel} Sat",
                0f,
                1f,
                0f,
                ParamValueFormat.UNSIGNED_PERCENT
            ),
            AdjustableParamSpec(
                wheelZone.lumParamKey,
                "${wheelZone.shortLabel} Lum",
                -1f,
                1f,
                0f,
                ParamValueFormat.SIGNED_PERCENT
            ),
            AdjustableParamSpec(EditGraph.PARAM_VIBRANCE, "Vibrance", -1f, 1f, 0f, ParamValueFormat.SIGNED_PERCENT),
            AdjustableParamSpec(EditGraph.PARAM_SATURATION, "Saturation", -1f, 1f, 0f, ParamValueFormat.SIGNED_PERCENT),
            AdjustableParamSpec(EditGraph.PARAM_GRADE_BALANCE, "Balance", -1f, 1f, 0f, ParamValueFormat.SIGNED_PERCENT),
            opacitySpec()
        )
        EditNodeKind.HSL_MIXER -> listOf(
            AdjustableParamSpec(
                key = "hsl_${hslBand.name}_hue",
                label = "${hslBand.displayName} Hue",
                min = -1f,
                max = 1f,
                defaultValue = 0f,
                format = ParamValueFormat.SIGNED_PERCENT,
                hslBand = hslBand,
                hslComponent = 0
            ),
            AdjustableParamSpec(
                key = "hsl_${hslBand.name}_sat",
                label = "${hslBand.displayName} Sat",
                min = -1f,
                max = 1f,
                defaultValue = 0f,
                format = ParamValueFormat.SIGNED_PERCENT,
                hslBand = hslBand,
                hslComponent = 1
            ),
            AdjustableParamSpec(
                key = "hsl_${hslBand.name}_lum",
                label = "${hslBand.displayName} Lum",
                min = -1f,
                max = 1f,
                defaultValue = 0f,
                format = ParamValueFormat.SIGNED_PERCENT,
                hslBand = hslBand,
                hslComponent = 2
            ),
            opacitySpec()
        )
        EditNodeKind.VIGNETTE_OPTICS -> listOf(
            AdjustableParamSpec(EditGraph.PARAM_VIGNETTE_AMOUNT, "Vignette", -1f, 1f, 0f, ParamValueFormat.SIGNED_PERCENT),
            AdjustableParamSpec(EditGraph.PARAM_VIGNETTE_FEATHER, "Feather", 0.15f, 1f, 0.65f, ParamValueFormat.UNSIGNED_PERCENT),
            opacitySpec()
        )
        EditNodeKind.SHARPEN_DETAIL -> listOf(
            AdjustableParamSpec(EditGraph.PARAM_CLARITY, "Clarity", -1f, 1f, 0f, ParamValueFormat.SIGNED_PERCENT),
            opacitySpec()
        )
        else -> listOf(opacitySpec())
    }

    private fun buildCurveAndLevelsParams(
        node: EditNode,
        channel: CurveChannel
    ): List<AdjustableParamSpec> {
        val points = ToneCurveEngine.decodePoints(node.floatListParam(channel.paramKey))
        val result = ArrayList<AdjustableParamSpec>(points.size + 6)
        val defaultLabels = listOf("Blacks Pt", "Shadows Pt", "Midtones Pt", "Highlights Pt", "Whites Pt")
        points.forEachIndexed { idx, pt ->
            val knotLabel = if (points.size == 5) {
                "${channel.shortLabel} ${defaultLabels[idx]}"
            } else {
                "${channel.shortLabel} Knot ${idx + 1}"
            }
            result.add(
                AdjustableParamSpec(
                    key = "${channel.paramKey}_pt_$idx",
                    label = knotLabel,
                    min = 0f,
                    max = 1f,
                    defaultValue = pt.x,
                    format = ParamValueFormat.UNSIGNED_PERCENT,
                    curvePointIndex = idx
                )
            )
        }
        result.add(
            AdjustableParamSpec(
                key = EditGraph.PARAM_LEVELS_IN_BLACK,
                label = "In Black",
                min = 0f,
                max = 1f - LevelsParams.MIN_LEVEL_SPAN,
                defaultValue = 0f,
                format = ParamValueFormat.UNSIGNED_PERCENT
            )
        )
        result.add(
            AdjustableParamSpec(
                key = EditGraph.PARAM_LEVELS_IN_WHITE,
                label = "In White",
                min = LevelsParams.MIN_LEVEL_SPAN,
                max = 1f,
                defaultValue = 1f,
                format = ParamValueFormat.UNSIGNED_PERCENT
            )
        )
        result.add(
            AdjustableParamSpec(
                key = EditGraph.PARAM_LEVELS_GAMMA,
                label = "Mid Gamma",
                min = LevelsParams.MIN_GAMMA,
                max = LevelsParams.MAX_GAMMA,
                defaultValue = 1f,
                format = ParamValueFormat.GAMMA
            )
        )
        result.add(
            AdjustableParamSpec(
                key = EditGraph.PARAM_LEVELS_OUT_BLACK,
                label = "Out Black",
                min = 0f,
                max = 1f,
                defaultValue = 0f,
                format = ParamValueFormat.UNSIGNED_PERCENT
            )
        )
        result.add(
            AdjustableParamSpec(
                key = EditGraph.PARAM_LEVELS_OUT_WHITE,
                label = "Out White",
                min = 0f,
                max = 1f,
                defaultValue = 1f,
                format = ParamValueFormat.UNSIGNED_PERCENT
            )
        )
        result.add(opacitySpec())
        return result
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

    fun readParamValue(
        node: EditNode,
        spec: AdjustableParamSpec,
        curveChannel: CurveChannel = CurveChannel.MASTER
    ): Float = when {
        spec.curvePointIndex != null -> {
            val pts = ToneCurveEngine.decodePoints(node.floatListParam(curveChannel.paramKey))
            pts.getOrNull(spec.curvePointIndex)?.y?.coerceIn(0f, 1f) ?: spec.defaultValue
        }
        spec.hslBand != null && spec.hslComponent != null -> {
            val bands = ColorGradingEngine.decodeHslBands(node.floatListParam(EditGraph.PARAM_HSL_BANDS))
            val adj = bands[spec.hslBand.ordinal]
            when (spec.hslComponent) {
                0 -> adj.hue
                1 -> adj.saturation
                else -> adj.luminance
            }
        }
        spec.isOpacity -> node.clampedOpacity
        else -> node.floatParam(spec.key, spec.defaultValue).coerceIn(spec.min, spec.max)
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
            ParamValueFormat.GAMMA -> String.format(Locale.US, "%.2f", clamped)
            ParamValueFormat.DEGREES -> "${clamped.roundToInt()}°"
        }
    }

    fun normalizedPosition(spec: AdjustableParamSpec, value: Float): Float =
        ((value.coerceIn(spec.min, spec.max) - spec.min) / spec.span).coerceIn(0f, 1f)

    fun normalizedDefaultPosition(spec: AdjustableParamSpec): Float =
        normalizedPosition(spec, spec.defaultValue)

    fun isNearDefault(spec: AdjustableParamSpec, value: Float): Boolean =
        abs(value - spec.defaultValue) < (spec.span * 0.004f)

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

    fun stepVerticalSelection(
        currentIndex: Int,
        paramCount: Int,
        accumulatedDyPx: Float,
        stepThresholdPx: Float = DEFAULT_VERTICAL_STEP_PX
    ): VerticalStepResult {
        if (paramCount <= 1 || stepThresholdPx <= 1f) {
            return VerticalStepResult(newIndex = 0, remainingDyPx = 0f, stepped = false)
        }
        val safeCurrent = currentIndex.coerceIn(0, paramCount - 1)
        val steps = (accumulatedDyPx / stepThresholdPx).toInt()
        if (steps == 0) {
            return VerticalStepResult(newIndex = safeCurrent, remainingDyPx = accumulatedDyPx, stepped = false)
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
