package com.example.ui.editor

import com.example.core.ai.AiRestorationParams
import com.example.core.graph.EditGraph
import com.example.core.graph.EditNode
import com.example.core.graph.EditNodeKind
import com.example.core.imaging.BloomGlowParams
import com.example.core.imaging.ColorGradingEngine
import com.example.core.imaging.ColorWheelZone
import com.example.core.imaging.CurveChannel
import com.example.core.imaging.DehazeParams
import com.example.core.imaging.DetailStructureParams
import com.example.core.imaging.FilmGrainParams
import com.example.core.imaging.GeometryTransformParams
import com.example.core.imaging.HalationParams
import com.example.core.imaging.HealStroke
import com.example.core.imaging.HslBand
import com.example.core.imaging.LevelsParams
import com.example.core.imaging.MaskRefinementEngine
import com.example.core.imaging.MaskRefinementParams
import com.example.core.imaging.NoiseReductionParams
import com.example.core.imaging.SelectiveControlPoint
import com.example.core.imaging.SelectiveControlPointEngine
import com.example.core.imaging.ToneCurveEngine
import com.example.core.imaging.VignetteOpticsParams
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

enum class ParamValueFormat {
    EV,
    SIGNED_PERCENT,
    UNSIGNED_PERCENT,
    GAMMA,
    DEGREES,
    STRAIGHTEN_DEG,
    RADIUS,
    INTEGER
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
    val isIntParam: Boolean = false,
    val curvePointIndex: Int? = null,
    val hslBand: HslBand? = null,
    val hslComponent: Int? = null, // 0=Hue, 1=Saturation, 2=Luminance
    val selectiveField: Int? = null, // 0=Bright, 1=Contrast, 2=Sat, 3=Struct, 4=Warmth, 5=Radius, 6=Affinity
    val maskRefinementField: Int? = null // 0=EdgeSnap, 1=Feather, 2=ShiftEdge, 3=Density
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
    const val DEFAULT_AXIS_SLOP_DP = 28f
    const val DEFAULT_AXIS_SLOP_PX = 18f
    const val AXIS_DOMINANCE_RATIO = 1.15f
    const val DEFAULT_VERTICAL_STEP_DP = 110f
    const val DEFAULT_VERTICAL_STEP_PX = 76f
    const val HORIZONTAL_SWEEP_FACTOR = 1.8f
    const val HORIZONTAL_SWEEP_FRACTION = HORIZONTAL_SWEEP_FACTOR
    const val LONG_PRESS_COMPARE_DELAY_MS = 300L
    const val PARAM_KEY_OPACITY = "__node_opacity__"

    /**
     * Explicit single-finger gesture ownership check so Snapseed-style parameter swipes never
     * intercept active overlay tools (brush painting, non-refine masking, healing, selective pins,
     * crop handles, double exposure positioning, expand handles, text overlay, or portrait manual box).
     */
    fun canStartParameterSwipe(
        isMaskEditingMode: Boolean,
        activeMaskTool: com.example.core.imaging.MaskToolMode,
        isLooksMode: Boolean,
        interactionMode: EditorInteractionMode,
        selectedNodeKind: EditNodeKind?,
        activeToolId: StudioToolId? = null,
        showCropFrameOverlay: Boolean = false,
        hasPortraitManualRegion: Boolean = false
    ): Boolean {
        if (interactionMode != EditorInteractionMode.TUNE) return false
        if (isMaskEditingMode) {
            return activeMaskTool == com.example.core.imaging.MaskToolMode.REFINE
        }
        if (isLooksMode) return true
        return when (selectedNodeKind) {
            EditNodeKind.BRUSH_ADJUST,
            EditNodeKind.HEAL_RETOUCH,
            EditNodeKind.SELECTIVE_POINTS,
            EditNodeKind.DOUBLE_EXPOSURE,
            EditNodeKind.CANVAS_EXPAND,
            EditNodeKind.TEXT_OVERLAY -> false
            EditNodeKind.CROP_TRANSFORM ->
                activeToolId == StudioToolId.PERSPECTIVE || !showCropFrameOverlay
            EditNodeKind.PORTRAIT_RETOUCH -> !hasPortraitManualRegion
            else -> true
        }
    }

    /**
     * Returns true only when a stationary 1-finger hold on the canvas will not conflict with
     * active editing overlays (masking, brush/eraser, crop, heal/clone, selective points,
     * snapshot comparison, or running background analysis).
     */
    fun shouldAllowLongPressCompare(
        isMaskEditingMode: Boolean,
        isComparingSnapshot: Boolean,
        isGeneratingSmartMask: Boolean,
        isAiRestoreRunning: Boolean,
        interactionMode: EditorInteractionMode,
        selectedNodeKind: EditNodeKind?
    ): Boolean {
        if (isMaskEditingMode || isComparingSnapshot || isGeneratingSmartMask || isAiRestoreRunning) {
            return false
        }
        if (interactionMode == EditorInteractionMode.TUNE) {
            when (selectedNodeKind) {
                EditNodeKind.CROP_TRANSFORM,
                EditNodeKind.HEAL_RETOUCH,
                EditNodeKind.SELECTIVE_POINTS,
                EditNodeKind.BRUSH_ADJUST,
                EditNodeKind.DOUBLE_EXPOSURE,
                EditNodeKind.CANVAS_EXPAND -> return false
                else -> Unit
            }
        }
        return true
    }

    /**
     * Deterministic state tracker for the 300ms hold-to-compare canvas gesture.
     */
    class LongPressCompareTracker(
        private val delayMs: Long = LONG_PRESS_COMPARE_DELAY_MS,
        private val slopPx: Float = DEFAULT_AXIS_SLOP_PX
    ) {
        var armed: Boolean = false
            private set
        var isHoldingOriginal: Boolean = false
            private set
        private var startX: Float = 0f
        private var startY: Float = 0f
        private var downTimeMs: Long = 0L

        fun onDown(x: Float, y: Float, timeMs: Long, allowed: Boolean) {
            armed = allowed
            isHoldingOriginal = false
            startX = x
            startY = y
            downTimeMs = timeMs
        }

        /** Returns true if a previously active hold should deactivate now. */
        fun onMove(x: Float, y: Float): Boolean {
            if (!armed && !isHoldingOriginal) return false
            val dx = x - startX
            val dy = y - startY
            if (dx * dx + dy * dy > slopPx * slopPx) {
                val wasHolding = isHoldingOriginal
                if (!wasHolding) {
                    armed = false
                }
                // Keep hold active if already triggered; only cancel pending pre-300ms hold on drag.
                return false
            }
            return false
        }

        /** Evaluates whether the timer elapsed without drag cancellation; returns true on transition to holding. */
        fun onCheckTimer(nowMs: Long): Boolean {
            if (!armed || isHoldingOriginal) return false
            if (nowMs - downTimeMs >= delayMs) {
                isHoldingOriginal = true
                armed = false
                return true
            }
            return false
        }

        /** Cancels pending or active hold (e.g. two-finger pinch/zoom). Returns true if active hold ended. */
        fun onMultiTouch(): Boolean {
            armed = false
            val wasHolding = isHoldingOriginal
            isHoldingOriginal = false
            return wasHolding
        }

        /** Releases finger. Returns true if active hold ended. */
        fun onRelease(): Boolean {
            armed = false
            val wasHolding = isHoldingOriginal
            isHoldingOriginal = false
            return wasHolding
        }
    }

    val LOOK_STRENGTH_SPEC = AdjustableParamSpec(
        key = "lookStrength",
        label = "Look Strength",
        min = 0f,
        max = 1.5f,
        defaultValue = 1.0f,
        format = ParamValueFormat.UNSIGNED_PERCENT
    )

    fun isNodeEdited(node: EditNode): Boolean {
        val baseline = EditGraph.defaultNodeForKind(node.kind, node.id)
        return node.parameters != baseline.parameters ||
            node.clampedOpacity < 0.995f ||
            node.blendMode != baseline.blendMode ||
            node.hasAnyMask
    }

    fun paramsForNode(
        node: EditNode,
        curveChannel: CurveChannel = CurveChannel.MASTER,
        wheelZone: ColorWheelZone = ColorWheelZone.SHADOWS,
        hslBand: HslBand = HslBand.RED,
        selectivePointIndex: Int = -1,
        activeToolId: StudioToolId? = null
    ): List<AdjustableParamSpec> = when (node.kind) {
        EditNodeKind.EXPOSURE_TONE -> listOf(
            AdjustableParamSpec(EditGraph.PARAM_EXPOSURE_EV, "Exposure", -2.5f, 2.5f, 0f, ParamValueFormat.EV),
            AdjustableParamSpec(EditGraph.PARAM_CONTRAST, "Contrast", -1f, 1f, 0f, ParamValueFormat.SIGNED_PERCENT),
            AdjustableParamSpec(EditGraph.PARAM_HIGHLIGHTS, "Highlights", -1f, 1f, 0f, ParamValueFormat.SIGNED_PERCENT),
            AdjustableParamSpec(EditGraph.PARAM_SHADOWS, "Shadows", -1f, 1f, 0f, ParamValueFormat.SIGNED_PERCENT),
            AdjustableParamSpec(EditGraph.PARAM_WHITES, "Whites", -1f, 1f, 0f, ParamValueFormat.SIGNED_PERCENT),
            AdjustableParamSpec(EditGraph.PARAM_BLACKS, "Blacks", -1f, 1f, 0f, ParamValueFormat.SIGNED_PERCENT),
            AdjustableParamSpec(EditGraph.PARAM_SCENE_TONE_ROLLOFF, "Tone Roll-off", 0f, 1f, 1f, ParamValueFormat.UNSIGNED_PERCENT),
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
            AdjustableParamSpec(
                EditGraph.PARAM_VIGNETTE_MIDPOINT,
                "Midpoint",
                0f,
                1f,
                VignetteOpticsParams.DEFAULT_MIDPOINT,
                ParamValueFormat.UNSIGNED_PERCENT
            ),
            AdjustableParamSpec(
                EditGraph.PARAM_VIGNETTE_FEATHER,
                "Feather",
                VignetteOpticsParams.MIN_FEATHER,
                1f,
                VignetteOpticsParams.DEFAULT_FEATHER,
                ParamValueFormat.UNSIGNED_PERCENT
            ),
            AdjustableParamSpec(
                EditGraph.PARAM_VIGNETTE_ROUNDNESS,
                "Roundness",
                0f,
                1f,
                VignetteOpticsParams.DEFAULT_ROUNDNESS,
                ParamValueFormat.UNSIGNED_PERCENT
            ),
            AdjustableParamSpec(
                EditGraph.PARAM_VIGNETTE_HIGHLIGHT_PROTECT,
                "Highlight Prot.",
                0f,
                1f,
                VignetteOpticsParams.DEFAULT_HIGHLIGHT_PROTECT,
                ParamValueFormat.UNSIGNED_PERCENT
            ),
            opacitySpec()
        )
        EditNodeKind.SHARPEN_DETAIL -> listOf(
            AdjustableParamSpec(EditGraph.PARAM_STRUCTURE, "Structure", -1f, 1f, 0f, ParamValueFormat.SIGNED_PERCENT),
            AdjustableParamSpec(EditGraph.PARAM_SHARPEN_AMOUNT, "Sharpening", 0f, 1f, 0f, ParamValueFormat.UNSIGNED_PERCENT),
            AdjustableParamSpec(EditGraph.PARAM_CLARITY, "Clarity", -1f, 1f, 0f, ParamValueFormat.SIGNED_PERCENT),
            AdjustableParamSpec(
                EditGraph.PARAM_SHARPEN_RADIUS,
                "Radius",
                DetailStructureParams.MIN_SHARPEN_RADIUS,
                DetailStructureParams.MAX_SHARPEN_RADIUS,
                DetailStructureParams.DEFAULT_SHARPEN_RADIUS,
                ParamValueFormat.RADIUS
            ),
            AdjustableParamSpec(
                EditGraph.PARAM_HALO_CONTROL,
                "Halo Control",
                0f,
                1f,
                DetailStructureParams.DEFAULT_HALO_CONTROL,
                ParamValueFormat.UNSIGNED_PERCENT
            ),
            opacitySpec()
        )
        EditNodeKind.FILM_GRAIN -> listOf(
            AdjustableParamSpec(EditGraph.PARAM_GRAIN_AMOUNT, "Grain Amount", 0f, 1f, 0f, ParamValueFormat.UNSIGNED_PERCENT),
            AdjustableParamSpec(
                EditGraph.PARAM_GRAIN_SIZE,
                "Grain Size",
                FilmGrainParams.MIN_GRAIN_SIZE,
                FilmGrainParams.MAX_GRAIN_SIZE,
                FilmGrainParams.DEFAULT_GRAIN_SIZE,
                ParamValueFormat.RADIUS
            ),
            AdjustableParamSpec(
                EditGraph.PARAM_GRAIN_ROUGHNESS,
                "Roughness",
                0f,
                1f,
                FilmGrainParams.DEFAULT_GRAIN_ROUGHNESS,
                ParamValueFormat.UNSIGNED_PERCENT
            ),
            AdjustableParamSpec(
                EditGraph.PARAM_GRAIN_SHADOW_WEIGHT,
                "Shadows",
                0f,
                1f,
                FilmGrainParams.DEFAULT_SHADOW_WEIGHT,
                ParamValueFormat.UNSIGNED_PERCENT
            ),
            AdjustableParamSpec(
                EditGraph.PARAM_GRAIN_MIDTONE_WEIGHT,
                "Midtones",
                0f,
                1f,
                FilmGrainParams.DEFAULT_MIDTONE_WEIGHT,
                ParamValueFormat.UNSIGNED_PERCENT
            ),
            AdjustableParamSpec(
                EditGraph.PARAM_GRAIN_HIGHLIGHT_WEIGHT,
                "Highlights",
                0f,
                1f,
                FilmGrainParams.DEFAULT_HIGHLIGHT_WEIGHT,
                ParamValueFormat.UNSIGNED_PERCENT
            ),
            AdjustableParamSpec(
                EditGraph.PARAM_GRAIN_SEED,
                "Grain Seed",
                FilmGrainParams.MIN_GRAIN_SEED.toFloat(),
                FilmGrainParams.MAX_GRAIN_SEED.toFloat(),
                FilmGrainParams.DEFAULT_GRAIN_SEED.toFloat(),
                ParamValueFormat.INTEGER,
                isIntParam = true
            ),
            opacitySpec()
        )
        EditNodeKind.CROP_TRANSFORM -> when (activeToolId) {
            StudioToolId.CROP -> listOf(
                AdjustableParamSpec(
                    EditGraph.PARAM_STRAIGHTEN_DEG,
                    "Straighten",
                    GeometryTransformParams.MIN_STRAIGHTEN_DEG,
                    GeometryTransformParams.MAX_STRAIGHTEN_DEG,
                    0f,
                    ParamValueFormat.STRAIGHTEN_DEG
                )
            )
            StudioToolId.PERSPECTIVE -> listOf(
                AdjustableParamSpec(
                    EditGraph.PARAM_PERSPECTIVE_V,
                    "Vertical",
                    -1f,
                    1f,
                    0f,
                    ParamValueFormat.SIGNED_PERCENT
                ),
                AdjustableParamSpec(
                    EditGraph.PARAM_PERSPECTIVE_H,
                    "Horizontal",
                    -1f,
                    1f,
                    0f,
                    ParamValueFormat.SIGNED_PERCENT
                ),
                AdjustableParamSpec(
                    EditGraph.PARAM_STRAIGHTEN_DEG,
                    "Rotate",
                    GeometryTransformParams.MIN_STRAIGHTEN_DEG,
                    GeometryTransformParams.MAX_STRAIGHTEN_DEG,
                    0f,
                    ParamValueFormat.STRAIGHTEN_DEG
                ),
                AdjustableParamSpec(
                    EditGraph.PARAM_PERSPECTIVE_SCALE,
                    "Scale",
                    GeometryTransformParams.MIN_PERSPECTIVE_SCALE,
                    GeometryTransformParams.MAX_PERSPECTIVE_SCALE,
                    1f,
                    ParamValueFormat.UNSIGNED_PERCENT
                ),
                AdjustableParamSpec(
                    EditGraph.PARAM_LENS_DISTORTION,
                    "Lens Distortion",
                    -1f,
                    1f,
                    0f,
                    ParamValueFormat.SIGNED_PERCENT
                )
            )
            else -> listOf(
                AdjustableParamSpec(
                    EditGraph.PARAM_STRAIGHTEN_DEG,
                    "Straighten",
                    GeometryTransformParams.MIN_STRAIGHTEN_DEG,
                    GeometryTransformParams.MAX_STRAIGHTEN_DEG,
                    0f,
                    ParamValueFormat.STRAIGHTEN_DEG
                ),
                AdjustableParamSpec(
                    EditGraph.PARAM_PERSPECTIVE_V,
                    "Vertical Persp.",
                    -1f,
                    1f,
                    0f,
                    ParamValueFormat.SIGNED_PERCENT
                ),
                AdjustableParamSpec(
                    EditGraph.PARAM_PERSPECTIVE_H,
                    "Horizontal Persp.",
                    -1f,
                    1f,
                    0f,
                    ParamValueFormat.SIGNED_PERCENT
                ),
                AdjustableParamSpec(
                    EditGraph.PARAM_PERSPECTIVE_SCALE,
                    "Scale",
                    GeometryTransformParams.MIN_PERSPECTIVE_SCALE,
                    GeometryTransformParams.MAX_PERSPECTIVE_SCALE,
                    1f,
                    ParamValueFormat.UNSIGNED_PERCENT
                ),
                AdjustableParamSpec(
                    EditGraph.PARAM_LENS_DISTORTION,
                    "Lens Distortion",
                    -1f,
                    1f,
                    0f,
                    ParamValueFormat.SIGNED_PERCENT
                )
            )
        }
        EditNodeKind.NOISE_REDUCTION -> listOf(
            AdjustableParamSpec(EditGraph.PARAM_DENOISE_LUMA, "Luma Denoise", 0f, 1f, 0f, ParamValueFormat.UNSIGNED_PERCENT),
            AdjustableParamSpec(
                EditGraph.PARAM_DENOISE_DETAIL,
                "Detail Preserve",
                0f,
                1f,
                NoiseReductionParams.DEFAULT_DETAIL_PRESERVE,
                ParamValueFormat.UNSIGNED_PERCENT
            ),
            AdjustableParamSpec(EditGraph.PARAM_DENOISE_CHROMA, "Color Denoise", 0f, 1f, 0f, ParamValueFormat.UNSIGNED_PERCENT),
            AdjustableParamSpec(
                EditGraph.PARAM_DENOISE_CHROMA_EDGE,
                "Edge Protect",
                0f,
                1f,
                NoiseReductionParams.DEFAULT_CHROMA_EDGE_PROTECT,
                ParamValueFormat.UNSIGNED_PERCENT
            ),
            opacitySpec()
        )
        EditNodeKind.DEHAZE -> listOf(
            AdjustableParamSpec(EditGraph.PARAM_DEHAZE_STRENGTH, "Dehaze", -1f, 1f, 0f, ParamValueFormat.SIGNED_PERCENT),
            AdjustableParamSpec(
                EditGraph.PARAM_DEHAZE_DEPTH_PROTECT,
                "Depth Protect",
                0f,
                1f,
                DehazeParams.DEFAULT_DEPTH_PROTECT,
                ParamValueFormat.UNSIGNED_PERCENT
            ),
            AdjustableParamSpec(
                EditGraph.PARAM_DEHAZE_HIGHLIGHT_ROLLOFF,
                "Highlight Roll",
                0f,
                1f,
                DehazeParams.DEFAULT_HIGHLIGHT_ROLLOFF,
                ParamValueFormat.UNSIGNED_PERCENT
            ),
            opacitySpec()
        )
        EditNodeKind.BLOOM_GLOW -> listOf(
            AdjustableParamSpec(EditGraph.PARAM_BLOOM_INTENSITY, "Bloom Intensity", 0f, 1f, 0f, ParamValueFormat.UNSIGNED_PERCENT),
            AdjustableParamSpec(
                EditGraph.PARAM_BLOOM_THRESHOLD,
                "Threshold",
                BloomGlowParams.MIN_THRESHOLD,
                1f,
                BloomGlowParams.DEFAULT_THRESHOLD,
                ParamValueFormat.UNSIGNED_PERCENT
            ),
            AdjustableParamSpec(
                EditGraph.PARAM_BLOOM_RADIUS,
                "Radius",
                BloomGlowParams.MIN_RADIUS,
                1f,
                BloomGlowParams.DEFAULT_RADIUS,
                ParamValueFormat.UNSIGNED_PERCENT
            ),
            AdjustableParamSpec(
                EditGraph.PARAM_BLOOM_WARMTH,
                "Warmth",
                -1f,
                1f,
                BloomGlowParams.DEFAULT_WARMTH,
                ParamValueFormat.SIGNED_PERCENT
            ),
            opacitySpec()
        )
        EditNodeKind.HALATION -> listOf(
            AdjustableParamSpec(EditGraph.PARAM_HALATION_INTENSITY, "Halation", 0f, 1f, 0f, ParamValueFormat.UNSIGNED_PERCENT),
            AdjustableParamSpec(
                EditGraph.PARAM_HALATION_THRESHOLD,
                "Threshold",
                HalationParams.MIN_THRESHOLD,
                1f,
                HalationParams.DEFAULT_THRESHOLD,
                ParamValueFormat.UNSIGNED_PERCENT
            ),
            AdjustableParamSpec(
                EditGraph.PARAM_HALATION_SPREAD,
                "Spread",
                HalationParams.MIN_SPREAD,
                1f,
                HalationParams.DEFAULT_SPREAD,
                ParamValueFormat.UNSIGNED_PERCENT
            ),
            AdjustableParamSpec(
                EditGraph.PARAM_HALATION_WARMTH,
                "Warmth",
                0f,
                1f,
                HalationParams.DEFAULT_WARMTH,
                ParamValueFormat.UNSIGNED_PERCENT
            ),
            opacitySpec()
        )
        EditNodeKind.CHROMATIC_ABERRATION -> listOf(
            AdjustableParamSpec(EditGraph.PARAM_CA_DEFRINGE, "Defringe", 0f, 1f, 0f, ParamValueFormat.UNSIGNED_PERCENT),
            AdjustableParamSpec(EditGraph.PARAM_CA_RED_CYAN, "Red / Cyan CA", -1f, 1f, 0f, ParamValueFormat.SIGNED_PERCENT),
            AdjustableParamSpec(EditGraph.PARAM_CA_BLUE_YELLOW, "Blue / Yellow CA", -1f, 1f, 0f, ParamValueFormat.SIGNED_PERCENT),
            opacitySpec()
        )
        EditNodeKind.HEAL_RETOUCH -> listOf(
            AdjustableParamSpec(
                EditGraph.PARAM_HEAL_BRUSH_RADIUS,
                "Brush Size",
                HealStroke.MIN_RADIUS,
                HealStroke.MAX_RADIUS,
                HealStroke.DEFAULT_RADIUS,
                ParamValueFormat.UNSIGNED_PERCENT
            ),
            AdjustableParamSpec(
                EditGraph.PARAM_HEAL_BRUSH_FEATHER,
                "Feather",
                HealStroke.MIN_FEATHER,
                1f,
                HealStroke.DEFAULT_FEATHER,
                ParamValueFormat.UNSIGNED_PERCENT
            ),
            AdjustableParamSpec(
                EditGraph.PARAM_HEAL_BRUSH_OPACITY,
                "Brush Opacity",
                HealStroke.MIN_OPACITY,
                1f,
                HealStroke.DEFAULT_OPACITY,
                ParamValueFormat.UNSIGNED_PERCENT
            ),
            opacitySpec()
        )
        EditNodeKind.SELECTIVE_POINTS -> buildSelectivePointParams(node, selectivePointIndex)
        EditNodeKind.AI_RESTORE -> listOf(
            AdjustableParamSpec(
                EditGraph.PARAM_AI_RESTORE_STRENGTH,
                "Strength",
                0f,
                1f,
                AiRestorationParams.DEFAULT_STRENGTH,
                ParamValueFormat.UNSIGNED_PERCENT
            ),
            AdjustableParamSpec(
                EditGraph.PARAM_AI_RESTORE_BLEND,
                "Blend",
                0f,
                1f,
                AiRestorationParams.DEFAULT_BLEND,
                ParamValueFormat.UNSIGNED_PERCENT
            ),
            AdjustableParamSpec(
                EditGraph.PARAM_AI_RESTORE_DEBLUR,
                "Deblur",
                0f,
                1f,
                AiRestorationParams.DEFAULT_DEBLUR,
                ParamValueFormat.UNSIGNED_PERCENT
            ),
            AdjustableParamSpec(
                EditGraph.PARAM_AI_RESTORE_DENOISE,
                "Denoise",
                0f,
                1f,
                AiRestorationParams.DEFAULT_DENOISE,
                ParamValueFormat.UNSIGNED_PERCENT
            ),
            AdjustableParamSpec(
                EditGraph.PARAM_AI_RESTORE_DETAIL,
                "Detail Preserve",
                0f,
                1f,
                AiRestorationParams.DEFAULT_DETAIL_PRESERVE,
                ParamValueFormat.UNSIGNED_PERCENT
            ),
            opacitySpec()
        )
        EditNodeKind.LENS_BLUR -> listOf(
            AdjustableParamSpec(EditGraph.PARAM_LENS_BLUR_AMOUNT, "Blur", 0f, 1f, 0f, ParamValueFormat.UNSIGNED_PERCENT),
            AdjustableParamSpec(EditGraph.PARAM_LENS_BLUR_RADIUS, "Focus", 0.05f, 0.85f, 0.28f, ParamValueFormat.UNSIGNED_PERCENT),
            AdjustableParamSpec(EditGraph.PARAM_LENS_BLUR_TRANSITION, "Falloff", 0.02f, 0.80f, 0.22f, ParamValueFormat.UNSIGNED_PERCENT),
            AdjustableParamSpec(EditGraph.PARAM_LENS_BLUR_BOKEH_BRIGHTNESS, "Bokeh", 0f, 1f, 0.20f, ParamValueFormat.UNSIGNED_PERCENT),
            AdjustableParamSpec(EditGraph.PARAM_LENS_BLUR_ANGLE, "Angle", 0f, 360f, 0f, ParamValueFormat.DEGREES),
            opacitySpec()
        )
        EditNodeKind.MOTION_BLUR -> listOf(
            AdjustableParamSpec(EditGraph.PARAM_MOTION_BLUR_STRENGTH, "Strength", 0f, 1f, 0f, ParamValueFormat.UNSIGNED_PERCENT),
            AdjustableParamSpec(EditGraph.PARAM_MOTION_BLUR_DISTANCE, "Distance", 0f, 0.12f, 0.04f, ParamValueFormat.UNSIGNED_PERCENT),
            AdjustableParamSpec(EditGraph.PARAM_MOTION_BLUR_ANGLE, "Angle", 0f, 360f, 0f, ParamValueFormat.DEGREES),
            opacitySpec()
        )
        EditNodeKind.COLOUR -> listOf(
            AdjustableParamSpec(EditGraph.PARAM_SATURATION, "Saturation", -1f, 1f, 0f, ParamValueFormat.SIGNED_PERCENT),
            AdjustableParamSpec(EditGraph.PARAM_VIBRANCE, "Vibrance", -1f, 1f, 0f, ParamValueFormat.SIGNED_PERCENT),
            AdjustableParamSpec(EditGraph.PARAM_COLOUR_WARMTH, "Warmth", -1f, 1f, 0f, ParamValueFormat.SIGNED_PERCENT),
            opacitySpec()
        )
        EditNodeKind.DRAMA -> listOf(
            AdjustableParamSpec(EditGraph.PARAM_STYLE_STRENGTH, "Filter strength", 0f, 1f, 0.6f, ParamValueFormat.UNSIGNED_PERCENT),
            AdjustableParamSpec(EditGraph.PARAM_STYLE_SATURATION, "Saturation", -1f, 1f, 0f, ParamValueFormat.SIGNED_PERCENT),
            opacitySpec()
        )
        EditNodeKind.VINTAGE -> listOf(
            AdjustableParamSpec(EditGraph.PARAM_STYLE_BRIGHTNESS, "Brightness", -1f, 1f, 0f, ParamValueFormat.SIGNED_PERCENT),
            AdjustableParamSpec(EditGraph.PARAM_STYLE_SATURATION, "Saturation", -1f, 1f, 0f, ParamValueFormat.SIGNED_PERCENT),
            AdjustableParamSpec(EditGraph.PARAM_STYLE_STRENGTH, "Style strength", 0f, 1f, 0.65f, ParamValueFormat.UNSIGNED_PERCENT),
            AdjustableParamSpec(EditGraph.PARAM_STYLE_BLUR, "Blur", 0f, 1f, 0f, ParamValueFormat.UNSIGNED_PERCENT),
            AdjustableParamSpec(EditGraph.PARAM_STYLE_VIGNETTE, "Vignette", 0f, 1f, 0.25f, ParamValueFormat.UNSIGNED_PERCENT),
            opacitySpec()
        )
        EditNodeKind.RETRO_LUX -> listOf(
            AdjustableParamSpec(EditGraph.PARAM_STYLE_BRIGHTNESS, "Brightness", -1f, 1f, 0f, ParamValueFormat.SIGNED_PERCENT),
            AdjustableParamSpec(EditGraph.PARAM_STYLE_CONTRAST, "Contrast", -1f, 1f, 0f, ParamValueFormat.SIGNED_PERCENT),
            AdjustableParamSpec(EditGraph.PARAM_STYLE_SATURATION, "Saturation", -1f, 1f, 0f, ParamValueFormat.SIGNED_PERCENT),
            AdjustableParamSpec(EditGraph.PARAM_STYLE_STRENGTH, "Style strength", 0f, 1f, 0.65f, ParamValueFormat.UNSIGNED_PERCENT),
            AdjustableParamSpec(EditGraph.PARAM_STYLE_SCRATCHES, "Scratches", 0f, 1f, 0.15f, ParamValueFormat.UNSIGNED_PERCENT),
            AdjustableParamSpec(EditGraph.PARAM_STYLE_LIGHT_LEAKS, "Light leaks", 0f, 1f, 0.2f, ParamValueFormat.UNSIGNED_PERCENT),
            opacitySpec()
        )
        EditNodeKind.GRUNGE -> listOf(
            AdjustableParamSpec(EditGraph.PARAM_STYLE_BRIGHTNESS, "Brightness", -1f, 1f, 0f, ParamValueFormat.SIGNED_PERCENT),
            AdjustableParamSpec(EditGraph.PARAM_STYLE_CONTRAST, "Contrast", -1f, 1f, 0f, ParamValueFormat.SIGNED_PERCENT),
            AdjustableParamSpec(EditGraph.PARAM_STYLE_SATURATION, "Saturation", -1f, 1f, 0f, ParamValueFormat.SIGNED_PERCENT),
            AdjustableParamSpec(EditGraph.PARAM_STYLE_STRENGTH, "Style strength", 0f, 1f, 0.65f, ParamValueFormat.UNSIGNED_PERCENT),
            AdjustableParamSpec(EditGraph.PARAM_STYLE_TEXTURE, "Texture", 0f, 1f, 0.35f, ParamValueFormat.UNSIGNED_PERCENT),
            opacitySpec()
        )
        EditNodeKind.BLACK_WHITE -> listOf(
            AdjustableParamSpec(EditGraph.PARAM_STYLE_BRIGHTNESS, "Brightness", -1f, 1f, 0f, ParamValueFormat.SIGNED_PERCENT),
            AdjustableParamSpec(EditGraph.PARAM_STYLE_CONTRAST, "Contrast", -1f, 1f, 0f, ParamValueFormat.SIGNED_PERCENT),
            AdjustableParamSpec(EditGraph.PARAM_STYLE_GRAIN, "Grain", 0f, 1f, 0f, ParamValueFormat.UNSIGNED_PERCENT),
            opacitySpec()
        )
        EditNodeKind.NOIR -> listOf(
            AdjustableParamSpec(EditGraph.PARAM_STYLE_BRIGHTNESS, "Brightness", -1f, 1f, 0f, ParamValueFormat.SIGNED_PERCENT),
            AdjustableParamSpec(EditGraph.PARAM_STYLE_STRENGTH, "Style strength", 0f, 1f, 0.75f, ParamValueFormat.UNSIGNED_PERCENT),
            AdjustableParamSpec(EditGraph.PARAM_STYLE_FADE, "Fade", 0f, 1f, 0f, ParamValueFormat.UNSIGNED_PERCENT),
            AdjustableParamSpec(EditGraph.PARAM_STYLE_GRAIN, "Grain", 0f, 1f, 0.15f, ParamValueFormat.UNSIGNED_PERCENT),
            opacitySpec()
        )
        EditNodeKind.GLAMOUR_GLOW -> listOf(
            AdjustableParamSpec(EditGraph.PARAM_STYLE_GLOW, "Glow", 0f, 1f, 0.5f, ParamValueFormat.UNSIGNED_PERCENT),
            AdjustableParamSpec(EditGraph.PARAM_STYLE_SATURATION, "Saturation", -1f, 1f, 0f, ParamValueFormat.SIGNED_PERCENT),
            AdjustableParamSpec(EditGraph.PARAM_STYLE_WARMTH, "Warmth", -1f, 1f, 0f, ParamValueFormat.SIGNED_PERCENT),
            opacitySpec()
        )
        EditNodeKind.TONAL_CONTRAST -> listOf(
            AdjustableParamSpec(EditGraph.PARAM_TONAL_HIGH, "High tones", -1f, 1f, 0f, ParamValueFormat.SIGNED_PERCENT),
            AdjustableParamSpec(EditGraph.PARAM_TONAL_MID, "Mid tones", -1f, 1f, 0f, ParamValueFormat.SIGNED_PERCENT),
            AdjustableParamSpec(EditGraph.PARAM_TONAL_LOW, "Low tones", -1f, 1f, 0f, ParamValueFormat.SIGNED_PERCENT),
            AdjustableParamSpec(EditGraph.PARAM_TONAL_PROTECT_SHADOWS, "Protect shadows", 0f, 1f, 0.2f, ParamValueFormat.UNSIGNED_PERCENT),
            AdjustableParamSpec(EditGraph.PARAM_TONAL_PROTECT_HIGHLIGHTS, "Protect highlights", 0f, 1f, 0.2f, ParamValueFormat.UNSIGNED_PERCENT),
            opacitySpec()
        )
        EditNodeKind.BRUSH_ADJUST -> listOf(
            AdjustableParamSpec(EditGraph.PARAM_BRUSH_RADIUS, "Brush Size", 0.01f, 0.25f, 0.06f, ParamValueFormat.UNSIGNED_PERCENT),
            AdjustableParamSpec(EditGraph.PARAM_BRUSH_SOFTNESS, "Softness", 0f, 1f, 0.5f, ParamValueFormat.UNSIGNED_PERCENT),
            AdjustableParamSpec(EditGraph.PARAM_BRUSH_FLOW, "Flow", 0.05f, 1f, 0.85f, ParamValueFormat.UNSIGNED_PERCENT),
            opacitySpec()
        )
        EditNodeKind.HDR_SCAPE -> listOf(
            AdjustableParamSpec(EditGraph.PARAM_STYLE_STRENGTH, "Filter strength", 0f, 1f, 0f, ParamValueFormat.UNSIGNED_PERCENT),
            AdjustableParamSpec(EditGraph.PARAM_STYLE_BRIGHTNESS, "Brightness", -1f, 1f, 0f, ParamValueFormat.SIGNED_PERCENT),
            AdjustableParamSpec(EditGraph.PARAM_STYLE_SATURATION, "Saturation", -1f, 1f, 0f, ParamValueFormat.SIGNED_PERCENT),
            opacitySpec()
        )
        EditNodeKind.DOUBLE_EXPOSURE -> listOf(
            AdjustableParamSpec(EditGraph.PARAM_DBL_BRIGHTNESS, "Brightness", -1f, 1f, 0f, ParamValueFormat.SIGNED_PERCENT),
            AdjustableParamSpec(EditGraph.PARAM_DBL_CONTRAST, "Contrast", -1f, 1f, 0f, ParamValueFormat.SIGNED_PERCENT),
            AdjustableParamSpec(EditGraph.PARAM_DBL_SATURATION, "Saturation", -1f, 1f, 0f, ParamValueFormat.SIGNED_PERCENT),
            opacitySpec()
        )
        EditNodeKind.PORTRAIT_RETOUCH -> listOf(
            AdjustableParamSpec(EditGraph.PARAM_PORTRAIT_SKIN_SMOOTH, "Skin smoothing", 0f, 1f, 0f, ParamValueFormat.UNSIGNED_PERCENT),
            AdjustableParamSpec(EditGraph.PARAM_PORTRAIT_TEXTURE_KEEP, "Texture keep", 0f, 1f, 0.5f, ParamValueFormat.UNSIGNED_PERCENT),
            AdjustableParamSpec(EditGraph.PARAM_PORTRAIT_FACE_LIGHT, "Face light", -0.5f, 1f, 0f, ParamValueFormat.SIGNED_PERCENT),
            AdjustableParamSpec(EditGraph.PARAM_PORTRAIT_SKIN_TONE, "Skin tone", -1f, 1f, 0f, ParamValueFormat.SIGNED_PERCENT),
            AdjustableParamSpec(EditGraph.PARAM_PORTRAIT_EYE_CLARITY, "Eye clarity", 0f, 1f, 0f, ParamValueFormat.UNSIGNED_PERCENT),
            AdjustableParamSpec(EditGraph.PARAM_PORTRAIT_EYE_BRIGHTEN, "Eye brighten", 0f, 1f, 0f, ParamValueFormat.UNSIGNED_PERCENT),
            AdjustableParamSpec(EditGraph.PARAM_PORTRAIT_TEETH_WHITE, "Teeth whitening", 0f, 1f, 0f, ParamValueFormat.UNSIGNED_PERCENT),
            opacitySpec()
        )
        else -> listOf(opacitySpec())
    }

    private fun buildSelectivePointParams(
        node: EditNode,
        selectivePointIndex: Int
    ): List<AdjustableParamSpec> {
        val points = SelectiveControlPointEngine.decodePoints(node.floatListParam(EditGraph.PARAM_SELECTIVE_POINTS))
        val targetIdx = if (selectivePointIndex in points.indices) selectivePointIndex else points.lastIndex
        val prefix = if (targetIdx >= 0) "P${targetIdx + 1} " else ""
        return listOf(
            AdjustableParamSpec("sel_brightness", "${prefix}Brightness", -1.5f, 1.5f, 0f, ParamValueFormat.EV, selectiveField = 0),
            AdjustableParamSpec("sel_contrast", "${prefix}Contrast", -1f, 1f, 0f, ParamValueFormat.SIGNED_PERCENT, selectiveField = 1),
            AdjustableParamSpec("sel_saturation", "${prefix}Saturation", -1f, 1f, 0f, ParamValueFormat.SIGNED_PERCENT, selectiveField = 2),
            AdjustableParamSpec("sel_structure", "${prefix}Structure", -1f, 1f, 0f, ParamValueFormat.SIGNED_PERCENT, selectiveField = 3),
            AdjustableParamSpec("sel_warmth", "${prefix}Warmth", -1f, 1f, 0f, ParamValueFormat.SIGNED_PERCENT, selectiveField = 4),
            AdjustableParamSpec(
                key = "sel_radius",
                label = "${prefix}Pin Radius",
                min = SelectiveControlPoint.MIN_RADIUS,
                max = SelectiveControlPoint.MAX_RADIUS,
                defaultValue = SelectiveControlPoint.DEFAULT_RADIUS,
                format = ParamValueFormat.UNSIGNED_PERCENT,
                selectiveField = 5
            ),
            AdjustableParamSpec(
                key = "sel_affinity",
                label = "${prefix}Color Affinity",
                min = SelectiveControlPoint.MIN_AFFINITY,
                max = SelectiveControlPoint.MAX_AFFINITY,
                defaultValue = SelectiveControlPoint.DEFAULT_AFFINITY,
                format = ParamValueFormat.UNSIGNED_PERCENT,
                selectiveField = 6
            ),
            opacitySpec()
        )
    }

    fun maskRefinementParams(): List<AdjustableParamSpec> = listOf(
        AdjustableParamSpec(
            key = "mask_refine_edge_snap",
            label = "Edge Snap",
            min = 0f,
            max = 1f,
            defaultValue = MaskRefinementParams.DEFAULT_EDGE_SNAP,
            format = ParamValueFormat.UNSIGNED_PERCENT,
            maskRefinementField = MaskRefinementParams.PARAM_EDGE_SNAP
        ),
        AdjustableParamSpec(
            key = "mask_refine_feather",
            label = "Feather",
            min = 0f,
            max = 1f,
            defaultValue = MaskRefinementParams.DEFAULT_FEATHER,
            format = ParamValueFormat.UNSIGNED_PERCENT,
            maskRefinementField = MaskRefinementParams.PARAM_FEATHER
        ),
        AdjustableParamSpec(
            key = "mask_refine_shift_edge",
            label = "Shift Edge",
            min = -1f,
            max = 1f,
            defaultValue = MaskRefinementParams.DEFAULT_SHIFT_EDGE,
            format = ParamValueFormat.SIGNED_PERCENT,
            maskRefinementField = MaskRefinementParams.PARAM_SHIFT_EDGE
        ),
        AdjustableParamSpec(
            key = "mask_refine_density",
            label = "Density",
            min = 0f,
            max = 1f,
            defaultValue = MaskRefinementParams.DEFAULT_DENSITY,
            format = ParamValueFormat.UNSIGNED_PERCENT,
            maskRefinementField = MaskRefinementParams.PARAM_DENSITY
        )
    )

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
        curveChannel: CurveChannel = CurveChannel.MASTER,
        selectivePointIndex: Int = -1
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
        spec.selectiveField != null -> {
            val pts = SelectiveControlPointEngine.decodePoints(node.floatListParam(EditGraph.PARAM_SELECTIVE_POINTS))
            val pin = pts.getOrNull(selectivePointIndex) ?: pts.lastOrNull()
            if (pin == null) {
                spec.defaultValue
            } else {
                when (spec.selectiveField) {
                    0 -> pin.brightness
                    1 -> pin.contrast
                    2 -> pin.saturation
                    3 -> pin.structure
                    4 -> pin.warmth
                    5 -> pin.radius
                    else -> pin.affinityStrength
                }
            }
        }
        spec.maskRefinementField != null -> {
            val ref = node.effectiveMaskStack()?.refinement ?: MaskRefinementParams()
            MaskRefinementEngine.paramValue(ref, spec.maskRefinementField)
        }
        spec.isOpacity -> node.clampedOpacity
        spec.isIntParam -> node.intParam(spec.key, spec.defaultValue.roundToInt()).toFloat().coerceIn(spec.min, spec.max)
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
            ParamValueFormat.STRAIGHTEN_DEG -> {
                val safeZero = if (abs(clamped) < 0.05f) 0f else clamped
                if (safeZero == 0f) "0.0°" else String.format(Locale.US, "%+.1f°", safeZero)
            }
            ParamValueFormat.RADIUS -> String.format(Locale.US, "%.1f px", clamped)
            ParamValueFormat.INTEGER -> "#${clamped.roundToInt()}"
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
        // Reversed natural direction: swipe UP (negative dy) moves DOWN the list (+1 next),
        // swipe DOWN (positive dy) moves UP the list (-1 previous).
        val steps = -(accumulatedDyPx / stepThresholdPx).toInt()
        if (steps == 0) {
            return VerticalStepResult(newIndex = safeCurrent, remainingDyPx = accumulatedDyPx, stepped = false)
        }
        val targetIndex = (safeCurrent + steps).coerceIn(0, paramCount - 1)
        val actualIndexDelta = targetIndex - safeCurrent
        val remainder = if (targetIndex == 0 || targetIndex == paramCount - 1) {
            0f
        } else {
            accumulatedDyPx + (actualIndexDelta * stepThresholdPx)
        }
        return VerticalStepResult(
            newIndex = targetIndex,
            remainingDyPx = remainder,
            stepped = targetIndex != safeCurrent
        )
    }

    /**
     * Computes parameter index directly from the gesture start index and total vertical drag delta
     * (truncating toward zero and clamping to valid bounds) to prevent frame-by-frame drift.
     * Swipe UP (negative dy) moves DOWN the list (+1 next); swipe DOWN (positive dy) moves UP (-1 previous).
     */
    fun selectIndexFromTotalDelta(
        startIndex: Int,
        paramCount: Int,
        totalDyPx: Float,
        stepThresholdPx: Float
    ): Int {
        if (paramCount <= 1 || !stepThresholdPx.isFinite() || stepThresholdPx <= 1f || !totalDyPx.isFinite()) {
            return 0.coerceAtMost((paramCount - 1).coerceAtLeast(0))
        }
        val safeStart = startIndex.coerceIn(0, paramCount - 1)
        val steps = -(totalDyPx / stepThresholdPx).toInt()
        return (safeStart + steps).coerceIn(0, paramCount - 1)
    }

    fun effectiveHorizontalSweepCanvasWidth(
        canvasWidthPx: Float,
        maxReferenceWidthPx: Float
    ): Float {
        if (!canvasWidthPx.isFinite() || canvasWidthPx <= 0f) return 1f
        if (!maxReferenceWidthPx.isFinite() || maxReferenceWidthPx <= 0f) return canvasWidthPx
        return minOf(canvasWidthPx, maxReferenceWidthPx)
    }

    fun computeHorizontalValue(
        startValue: Float,
        totalDxPx: Float,
        canvasWidthPx: Float,
        spec: AdjustableParamSpec,
        sweepFraction: Float = HORIZONTAL_SWEEP_FACTOR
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
