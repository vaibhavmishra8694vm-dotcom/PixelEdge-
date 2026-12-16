package com.example.core.imaging

import android.graphics.Bitmap
import android.graphics.Color
import com.example.core.graph.MaskReference
import java.util.UUID
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cbrt
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Boolean compositing mode for combining ordered [MaskComponent] layers inside a [NodeMaskStack].
 */
enum class MaskCombineMode(val displayName: String, val shortLabel: String, val shaderId: Int) {
    ADD("Add", "ADD", 0),
    SUBTRACT("Subtract", "SUB", 1),
    INTERSECT("Intersect", "INT", 2);

    companion object {
        fun fromName(raw: String?): MaskCombineMode =
            entries.firstOrNull { it.name == raw } ?: ADD
    }
}

/**
 * Interactive on-canvas selective masking tool mode.
 */
enum class MaskToolMode(val displayName: String) {
    RADIAL("Radial"),
    LINEAR("Linear"),
    BRUSH("Brush"),
    ERASER("Eraser"),
    LUMA_RANGE("Luminance"),
    COLOR_RANGE("Color"),
    SUBJECT("Subject"),
    BACKGROUND("Background"),
    SKY("Sky"),
    REFINE("Refine");

    companion object {
        fun fromName(raw: String?): MaskToolMode =
            entries.firstOrNull { it.name == raw } ?: RADIAL
    }
}

/**
 * Single normalized `[0..1]` UV coordinate along a resolution-independent freehand mask stroke.
 */
data class MaskBrushPoint(
    val x: Float,
    val y: Float
) {
    fun sanitized(): MaskBrushPoint = MaskBrushPoint(
        x = if (x.isFinite()) x.coerceIn(0f, 1f) else 0.5f,
        y = if (y.isFinite()) y.coerceIn(0f, 1f) else 0.5f
    )
}

/**
 * Immutable, resolution-independent freehand brush or eraser stroke recorded in normalized
 * image UV space `[0..1]`. Radius [size] is relative to `min(width, height)` for isotropic circles
 * across all aspect ratios, zoom levels, and tiled full-resolution exports.
 */
data class MaskBrushStroke(
    val id: String = "stroke_${UUID.randomUUID().toString().take(8)}",
    val points: List<MaskBrushPoint>,
    val size: Float = DEFAULT_BRUSH_SIZE,
    val feather: Float = DEFAULT_BRUSH_FEATHER,
    val flow: Float = DEFAULT_BRUSH_FLOW,
    val opacity: Float = DEFAULT_BRUSH_OPACITY,
    val isEraser: Boolean = false
) {
    fun sanitized(): MaskBrushStroke {
        val cleanPoints = points.map { it.sanitized() }.take(MAX_POINTS_PER_STROKE)
        return copy(
            id = id.ifBlank { "stroke_default" },
            points = cleanPoints,
            size = if (size.isFinite()) size.coerceIn(MIN_BRUSH_SIZE, MAX_BRUSH_SIZE) else DEFAULT_BRUSH_SIZE,
            feather = if (feather.isFinite()) feather.coerceIn(0f, 1f) else DEFAULT_BRUSH_FEATHER,
            flow = if (flow.isFinite()) flow.coerceIn(MIN_BRUSH_FLOW, 1f) else DEFAULT_BRUSH_FLOW,
            opacity = if (opacity.isFinite()) opacity.coerceIn(MIN_BRUSH_OPACITY, 1f) else DEFAULT_BRUSH_OPACITY
        )
    }

    companion object {
        const val MIN_BRUSH_SIZE = 0.008f
        const val MAX_BRUSH_SIZE = 0.25f
        const val DEFAULT_BRUSH_SIZE = 0.055f
        const val DEFAULT_BRUSH_FEATHER = 0.60f
        const val MIN_BRUSH_FLOW = 0.05f
        const val DEFAULT_BRUSH_FLOW = 0.75f
        const val MIN_BRUSH_OPACITY = 0.05f
        const val DEFAULT_BRUSH_OPACITY = 1.0f
        const val MAX_POINTS_PER_STROKE = 128
        const val MAX_STROKES_PER_LAYER = 96
    }
}

/**
 * Active freehand mask brush/eraser settings persisted across configuration changes.
 */
data class MaskBrushSettings(
    val size: Float = MaskBrushStroke.DEFAULT_BRUSH_SIZE,
    val feather: Float = MaskBrushStroke.DEFAULT_BRUSH_FEATHER,
    val flow: Float = MaskBrushStroke.DEFAULT_BRUSH_FLOW,
    val opacity: Float = MaskBrushStroke.DEFAULT_BRUSH_OPACITY
) {
    fun sanitized(): MaskBrushSettings = MaskBrushSettings(
        size = if (size.isFinite()) size.coerceIn(MaskBrushStroke.MIN_BRUSH_SIZE, MaskBrushStroke.MAX_BRUSH_SIZE) else MaskBrushStroke.DEFAULT_BRUSH_SIZE,
        feather = if (feather.isFinite()) feather.coerceIn(0f, 1f) else MaskBrushStroke.DEFAULT_BRUSH_FEATHER,
        flow = if (flow.isFinite()) flow.coerceIn(MaskBrushStroke.MIN_BRUSH_FLOW, 1f) else MaskBrushStroke.DEFAULT_BRUSH_FLOW,
        opacity = if (opacity.isFinite()) opacity.coerceIn(MaskBrushStroke.MIN_BRUSH_OPACITY, 1f) else MaskBrushStroke.DEFAULT_BRUSH_OPACITY
    )
}

/**
 * Individual non-destructive mask component inside a [NodeMaskStack].
 */
sealed interface MaskComponent {
    val id: String
    val label: String
    val isEnabled: Boolean
    val combineMode: MaskCombineMode
    val inverted: Boolean
    val opacity: Float

    fun sanitized(): MaskComponent
    fun withEnabled(enabled: Boolean): MaskComponent
    fun withInverted(inv: Boolean): MaskComponent
    fun withCombineMode(mode: MaskCombineMode): MaskComponent
    fun withOpacity(op: Float): MaskComponent
    fun duplicate(newId: String = "mask_${UUID.randomUUID().toString().take(8)}"): MaskComponent

    data class RadialGradient(
        override val id: String = "mask_rad_${UUID.randomUUID().toString().take(6)}",
        override val label: String = "Radial Mask",
        override val isEnabled: Boolean = true,
        override val combineMode: MaskCombineMode = MaskCombineMode.ADD,
        override val inverted: Boolean = false,
        override val opacity: Float = 1f,
        val centerX: Float = 0.5f,
        val centerY: Float = 0.5f,
        val radiusX: Float = 0.34f,
        val radiusY: Float = 0.26f,
        val rotationDeg: Float = 0f,
        val feather: Float = 0.55f
    ) : MaskComponent {
        override fun sanitized(): RadialGradient = copy(
            id = id.ifBlank { "mask_rad" },
            label = label.ifBlank { "Radial Mask" },
            opacity = if (opacity.isFinite()) opacity.coerceIn(0f, 1f) else 1f,
            centerX = if (centerX.isFinite()) centerX.coerceIn(0f, 1f) else 0.5f,
            centerY = if (centerY.isFinite()) centerY.coerceIn(0f, 1f) else 0.5f,
            radiusX = if (radiusX.isFinite()) radiusX.coerceIn(MIN_RADIAL_RADIUS, MAX_RADIAL_RADIUS) else 0.34f,
            radiusY = if (radiusY.isFinite()) radiusY.coerceIn(MIN_RADIAL_RADIUS, MAX_RADIAL_RADIUS) else 0.26f,
            rotationDeg = if (rotationDeg.isFinite()) normalizeAngleDeg(rotationDeg) else 0f,
            feather = if (feather.isFinite()) feather.coerceIn(MIN_FEATHER, 1f) else 0.55f
        )

        override fun withEnabled(enabled: Boolean): RadialGradient = copy(isEnabled = enabled)
        override fun withInverted(inv: Boolean): RadialGradient = copy(inverted = inv)
        override fun withCombineMode(mode: MaskCombineMode): RadialGradient = copy(combineMode = mode)
        override fun withOpacity(op: Float): RadialGradient = copy(opacity = op.coerceIn(0f, 1f))
        override fun duplicate(newId: String): RadialGradient = copy(
            id = newId,
            label = "$label Copy",
            centerX = (centerX + 0.04f).coerceIn(0.05f, 0.95f),
            centerY = (centerY + 0.04f).coerceIn(0.05f, 0.95f)
        ).sanitized()
    }

    data class LinearGradient(
        override val id: String = "mask_lin_${UUID.randomUUID().toString().take(6)}",
        override val label: String = "Linear Mask",
        override val isEnabled: Boolean = true,
        override val combineMode: MaskCombineMode = MaskCombineMode.ADD,
        override val inverted: Boolean = false,
        override val opacity: Float = 1f,
        val startX: Float = 0.5f,
        val startY: Float = 0.18f,
        val endX: Float = 0.5f,
        val endY: Float = 0.72f,
        val feather: Float = 0.65f
    ) : MaskComponent {
        override fun sanitized(): LinearGradient {
            val sx = if (startX.isFinite()) startX.coerceIn(0f, 1f) else 0.5f
            val sy = if (startY.isFinite()) startY.coerceIn(0f, 1f) else 0.18f
            var ex = if (endX.isFinite()) endX.coerceIn(0f, 1f) else 0.5f
            var ey = if (endY.isFinite()) endY.coerceIn(0f, 1f) else 0.72f
            if (hypot(ex - sx, ey - sy) < MIN_LINEAR_SPAN) {
                ey = (sy + MIN_LINEAR_SPAN).coerceAtMost(1f)
                if (abs(ey - sy) < MIN_LINEAR_SPAN * 0.5f) {
                    ey = (sy - MIN_LINEAR_SPAN).coerceAtLeast(0f)
                }
            }
            return copy(
                id = id.ifBlank { "mask_lin" },
                label = label.ifBlank { "Linear Mask" },
                opacity = if (opacity.isFinite()) opacity.coerceIn(0f, 1f) else 1f,
                startX = sx,
                startY = sy,
                endX = ex,
                endY = ey,
                feather = if (feather.isFinite()) feather.coerceIn(MIN_FEATHER, 1f) else 0.65f
            )
        }

        override fun withEnabled(enabled: Boolean): LinearGradient = copy(isEnabled = enabled)
        override fun withInverted(inv: Boolean): LinearGradient = copy(inverted = inv)
        override fun withCombineMode(mode: MaskCombineMode): LinearGradient = copy(combineMode = mode)
        override fun withOpacity(op: Float): LinearGradient = copy(opacity = op.coerceIn(0f, 1f))
        override fun duplicate(newId: String): LinearGradient = copy(
            id = newId,
            label = "$label Copy",
            startY = (startY + 0.05f).coerceIn(0f, 0.95f),
            endY = (endY + 0.05f).coerceIn(0.05f, 1f)
        ).sanitized()
    }

    data class BrushLayer(
        override val id: String = "mask_brush_${UUID.randomUUID().toString().take(6)}",
        override val label: String = "Brush Mask",
        override val isEnabled: Boolean = true,
        override val combineMode: MaskCombineMode = MaskCombineMode.ADD,
        override val inverted: Boolean = false,
        override val opacity: Float = 1f,
        val strokes: List<MaskBrushStroke> = emptyList()
    ) : MaskComponent {
        override fun sanitized(): BrushLayer = copy(
            id = id.ifBlank { "mask_brush" },
            label = label.ifBlank { "Brush Mask" },
            opacity = if (opacity.isFinite()) opacity.coerceIn(0f, 1f) else 1f,
            strokes = strokes
                .map { it.sanitized() }
                .filter { it.points.isNotEmpty() }
                .takeLast(MaskBrushStroke.MAX_STROKES_PER_LAYER)
        )

        override fun withEnabled(enabled: Boolean): BrushLayer = copy(isEnabled = enabled)
        override fun withInverted(inv: Boolean): BrushLayer = copy(inverted = inv)
        override fun withCombineMode(mode: MaskCombineMode): BrushLayer = copy(combineMode = mode)
        override fun withOpacity(op: Float): BrushLayer = copy(opacity = op.coerceIn(0f, 1f))
        override fun duplicate(newId: String): BrushLayer = copy(
            id = newId,
            label = "$label Copy"
        ).sanitized()
    }

    data class LuminanceRange(
        override val id: String = "mask_luma_${UUID.randomUUID().toString().take(6)}",
        override val label: String = "Luminance Mask",
        override val isEnabled: Boolean = true,
        override val combineMode: MaskCombineMode = MaskCombineMode.ADD,
        override val inverted: Boolean = false,
        override val opacity: Float = 1f,
        val targetHighlights: Boolean = true,
        val feather: Float = 0.5f,
        val minLuminance: Float = defaultMinLuminance(targetHighlights, feather),
        val maxLuminance: Float = defaultMaxLuminance(targetHighlights, feather),
        val lowFeather: Float = defaultLowFeather(targetHighlights, feather),
        val highFeather: Float = defaultHighFeather(targetHighlights, feather)
    ) : MaskComponent {
        override fun sanitized(): LuminanceRange {
            val cleanFeather = if (feather.isFinite()) feather.coerceIn(MIN_FEATHER, 1f) else 0.5f
            var lo = if (minLuminance.isFinite()) minLuminance.coerceIn(0f, 0.98f) else 0f
            var hi = if (maxLuminance.isFinite()) maxLuminance.coerceIn(0.02f, 1.0f) else 1f
            if (hi < lo + 0.02f) {
                hi = (lo + 0.02f).coerceAtMost(1f)
                if (hi - lo < 0.02f) lo = (hi - 0.02f).coerceAtLeast(0f)
            }
            val lf = if (lowFeather.isFinite()) lowFeather.coerceIn(0f, 0.65f) else 0.2f
            val hf = if (highFeather.isFinite()) highFeather.coerceIn(0f, 0.65f) else 0.2f
            return copy(
                id = id.ifBlank { "mask_luma" },
                label = label.ifBlank { "Luminance Mask" },
                opacity = if (opacity.isFinite()) opacity.coerceIn(0f, 1f) else 1f,
                feather = cleanFeather,
                minLuminance = lo,
                maxLuminance = hi,
                lowFeather = lf,
                highFeather = hf
            )
        }

        override fun withEnabled(enabled: Boolean): LuminanceRange = copy(isEnabled = enabled)
        override fun withInverted(inv: Boolean): LuminanceRange = copy(inverted = inv)
        override fun withCombineMode(mode: MaskCombineMode): LuminanceRange = copy(combineMode = mode)
        override fun withOpacity(op: Float): LuminanceRange = copy(opacity = op.coerceIn(0f, 1f))
        override fun duplicate(newId: String): LuminanceRange = copy(
            id = newId,
            label = "$label Copy"
        ).sanitized()

        companion object {
            fun defaultMinLuminance(targetHighlights: Boolean, feather: Float): Float {
                val f = if (feather.isFinite()) feather.coerceIn(MIN_FEATHER, 1f) else 0.5f
                if (!targetHighlights) return 0f
                val lo = (0.52f - f * 0.30f).coerceIn(0.15f, 0.60f)
                return (0.70f + f * 0.26f).coerceIn(lo + 0.08f, 1.0f)
            }

            fun defaultMaxLuminance(targetHighlights: Boolean, feather: Float): Float {
                val f = if (feather.isFinite()) feather.coerceIn(MIN_FEATHER, 1f) else 0.5f
                return if (targetHighlights) {
                    1.0f
                } else {
                    (0.24f - f * 0.18f).coerceIn(0.02f, 0.35f)
                }
            }

            fun defaultLowFeather(targetHighlights: Boolean, feather: Float): Float {
                val f = if (feather.isFinite()) feather.coerceIn(MIN_FEATHER, 1f) else 0.5f
                if (!targetHighlights) return 0f
                val lo = (0.52f - f * 0.30f).coerceIn(0.15f, 0.60f)
                val hi = (0.70f + f * 0.26f).coerceIn(lo + 0.08f, 1.0f)
                return (hi - lo).coerceIn(0.04f, 0.65f)
            }

            fun defaultHighFeather(targetHighlights: Boolean, feather: Float): Float {
                val f = if (feather.isFinite()) feather.coerceIn(MIN_FEATHER, 1f) else 0.5f
                if (targetHighlights) return 0f
                val lo = (0.24f - f * 0.18f).coerceIn(0.02f, 0.35f)
                val hi = (0.42f + f * 0.32f).coerceIn(lo + 0.08f, 0.85f)
                return (hi - lo).coerceIn(0.04f, 0.65f)
            }

            fun shadowsPreset(feather: Float = 0.45f): LuminanceRange = LuminanceRange(
                label = "Shadows Luma",
                targetHighlights = false,
                feather = feather
            ).sanitized()

            fun midtonesPreset(): LuminanceRange = LuminanceRange(
                label = "Midtones Luma",
                targetHighlights = false,
                feather = 0.5f,
                minLuminance = 0.28f,
                maxLuminance = 0.72f,
                lowFeather = 0.18f,
                highFeather = 0.18f
            ).sanitized()

            fun highlightsPreset(feather: Float = 0.50f): LuminanceRange = LuminanceRange(
                label = "Highlights Luma",
                targetHighlights = true,
                feather = feather
            ).sanitized()
        }
    }

    data class ColorRange(
        override val id: String = "mask_color_${UUID.randomUUID().toString().take(6)}",
        override val label: String = "Color Range Mask",
        override val isEnabled: Boolean = true,
        override val combineMode: MaskCombineMode = MaskCombineMode.ADD,
        override val inverted: Boolean = false,
        override val opacity: Float = 1f,
        val sampleX: Float = 0.5f,
        val sampleY: Float = 0.5f,
        val targetR: Float = 0.14f,
        val targetG: Float = 0.38f,
        val targetB: Float = 0.82f,
        val colorTolerance: Float = DEFAULT_COLOR_TOLERANCE,
        val smoothness: Float = DEFAULT_COLOR_SMOOTHNESS,
        val lumaWeight: Float = DEFAULT_LUMA_WEIGHT
    ) : MaskComponent {
        override fun sanitized(): ColorRange = copy(
            id = id.ifBlank { "mask_color" },
            label = label.ifBlank { "Color Range Mask" },
            opacity = if (opacity.isFinite()) opacity.coerceIn(0f, 1f) else 1f,
            sampleX = if (sampleX.isFinite()) sampleX.coerceIn(0f, 1f) else 0.5f,
            sampleY = if (sampleY.isFinite()) sampleY.coerceIn(0f, 1f) else 0.5f,
            targetR = if (targetR.isFinite()) targetR.coerceIn(0f, 4f) else 0.14f,
            targetG = if (targetG.isFinite()) targetG.coerceIn(0f, 4f) else 0.38f,
            targetB = if (targetB.isFinite()) targetB.coerceIn(0f, 4f) else 0.82f,
            colorTolerance = if (colorTolerance.isFinite()) {
                colorTolerance.coerceIn(MIN_COLOR_TOLERANCE, MAX_COLOR_TOLERANCE)
            } else {
                DEFAULT_COLOR_TOLERANCE
            },
            smoothness = if (smoothness.isFinite()) smoothness.coerceIn(MIN_FEATHER, 1f) else DEFAULT_COLOR_SMOOTHNESS,
            lumaWeight = if (lumaWeight.isFinite()) lumaWeight.coerceIn(0f, 1f) else DEFAULT_LUMA_WEIGHT
        )

        override fun withEnabled(enabled: Boolean): ColorRange = copy(isEnabled = enabled)
        override fun withInverted(inv: Boolean): ColorRange = copy(inverted = inv)
        override fun withCombineMode(mode: MaskCombineMode): ColorRange = copy(combineMode = mode)
        override fun withOpacity(op: Float): ColorRange = copy(opacity = op.coerceIn(0f, 1f))
        override fun duplicate(newId: String): ColorRange = copy(
            id = newId,
            label = "$label Copy"
        ).sanitized()
    }

    data class SubjectSegmentation(
        override val id: String = "mask_subj_${UUID.randomUUID().toString().take(6)}",
        override val label: String = "Subject Mask",
        override val isEnabled: Boolean = true,
        override val combineMode: MaskCombineMode = MaskCombineMode.ADD,
        override val inverted: Boolean = false,
        override val opacity: Float = 1f,
        val target: SubjectMaskTarget = SubjectMaskTarget.SUBJECT,
        val maskWidth: Int = SubjectSegmentationEngine.FALLBACK_GRID_SIZE,
        val maskHeight: Int = SubjectSegmentationEngine.FALLBACK_GRID_SIZE,
        val alphaB64: String = "",
        val confidence: Float = 0f,
        val isFallback: Boolean = false
    ) : MaskComponent {
        @Transient
        private var cachedDecodedGrid: FloatArray? = null

        val needsGeneration: Boolean
            get() = alphaB64.isBlank()

        fun decodedAlphaOrFallback(): FloatArray {
            cachedDecodedGrid?.let { return it }
            val clean = sanitized()
            val decoded = SubjectSegmentationEngine.decodeAlphaB64(
                clean.alphaB64,
                clean.maskWidth,
                clean.maskHeight
            ) ?: if (clean.target == SubjectMaskTarget.SKY) {
                SkyZoneSegmentationEngine.buildSkyFallbackResult(
                    width = clean.maskWidth,
                    height = clean.maskHeight
                ).alphaGrid
            } else {
                SubjectSegmentationEngine.buildFallbackResult(
                    width = clean.maskWidth,
                    height = clean.maskHeight
                ).alphaGrid
            }
            cachedDecodedGrid = decoded
            return decoded
        }

        fun withTarget(nextTarget: SubjectMaskTarget): SubjectSegmentation {
            val defaultLabel = when (label) {
                "Subject Mask", "Background Mask", "Sky Mask",
                "Subject", "Background", "Sky" -> nextTarget.displayName
                else -> label
            }
            val preservesMatte = target.usesForegroundSubjectMatte() == nextTarget.usesForegroundSubjectMatte()
            return if (preservesMatte) {
                copy(target = nextTarget, label = defaultLabel).sanitized()
            } else {
                copy(
                    target = nextTarget,
                    label = defaultLabel,
                    alphaB64 = "",
                    confidence = 0f,
                    isFallback = false
                ).sanitized()
            }
        }

        override fun sanitized(): SubjectSegmentation = copy(
            id = id.ifBlank { "mask_subj" },
            label = label.ifBlank { target.displayName },
            opacity = if (opacity.isFinite()) opacity.coerceIn(0f, 1f) else 1f,
            maskWidth = maskWidth.coerceIn(8, 256),
            maskHeight = maskHeight.coerceIn(8, 256),
            confidence = if (confidence.isFinite()) confidence.coerceIn(0f, 1f) else 0f
        )

        override fun withEnabled(enabled: Boolean): SubjectSegmentation = copy(isEnabled = enabled)
        override fun withInverted(inv: Boolean): SubjectSegmentation = copy(inverted = inv)
        override fun withCombineMode(mode: MaskCombineMode): SubjectSegmentation = copy(combineMode = mode)
        override fun withOpacity(op: Float): SubjectSegmentation = copy(opacity = op.coerceIn(0f, 1f))
        override fun duplicate(newId: String): SubjectSegmentation = copy(
            id = newId,
            label = "$label Copy"
        ).sanitized()
    }

    companion object {
        const val MIN_RADIAL_RADIUS = 0.03f
        const val MAX_RADIAL_RADIUS = 1.50f
        const val MIN_LINEAR_SPAN = 0.02f
        const val MIN_FEATHER = 0.02f
        const val MIN_COLOR_TOLERANCE = 0.02f
        const val MAX_COLOR_TOLERANCE = 0.65f
        const val DEFAULT_COLOR_TOLERANCE = 0.18f
        const val DEFAULT_COLOR_SMOOTHNESS = 0.45f
        const val DEFAULT_LUMA_WEIGHT = 0.30f

        fun normalizeAngleDeg(deg: Float): Float {
            var a = deg % 360f
            if (a > 180f) a -= 360f
            if (a < -180f) a += 360f
            return a
        }
    }
}

/**
 * First-class, non-destructive multi-component mask stack attachable to any [com.example.core.graph.EditNode].
 */
data class NodeMaskStack(
    val components: List<MaskComponent> = emptyList(),
    val inverted: Boolean = false,
    val opacity: Float = 1f,
    val refinement: MaskRefinementParams = MaskRefinementParams()
) {
    val clampedOpacity: Float
        get() = if (opacity.isFinite()) opacity.coerceIn(0f, 1f) else 1f

    val isEmpty: Boolean
        get() = components.isEmpty()

    val hasActiveMask: Boolean
        get() = components.any { comp ->
            comp.isEnabled && comp.opacity > 0.001f &&
                (comp !is MaskComponent.BrushLayer || comp.strokes.isNotEmpty())
        }

    fun sanitized(): NodeMaskStack = NodeMaskStack(
        components = components.map { it.sanitized() }.take(MAX_COMPONENTS),
        inverted = inverted,
        opacity = clampedOpacity,
        refinement = refinement.sanitized()
    )

    fun findComponent(componentId: String?): MaskComponent? =
        if (componentId == null) null else components.firstOrNull { it.id == componentId }

    fun addComponent(component: MaskComponent): NodeMaskStack =
        copy(components = (components + component.sanitized()).take(MAX_COMPONENTS))

    fun updateComponent(componentId: String, transform: (MaskComponent) -> MaskComponent): NodeMaskStack =
        copy(
            components = components.map { comp ->
                if (comp.id == componentId) transform(comp).sanitized() else comp
            }
        )

    fun removeComponent(componentId: String): NodeMaskStack =
        copy(components = components.filterNot { it.id == componentId })

    fun duplicateComponent(componentId: String): Pair<NodeMaskStack, String?> {
        val idx = components.indexOfFirst { it.id == componentId }
        if (idx < 0 || components.size >= MAX_COMPONENTS) return this to null
        val dup = components[idx].duplicate()
        val mutable = components.toMutableList()
        mutable.add(idx + 1, dup)
        return copy(components = mutable) to dup.id
    }

    fun summaryLabel(): String {
        val enabled = components.filter { it.isEnabled }
        if (enabled.isEmpty()) return "Bypassed"
        val base = if (enabled.size == 1) enabled.first().label else "${enabled.size} Masks"
        val invSuffix = if (inverted) " (Inv)" else ""
        val refSuffix = if (!refinement.isNeutral()) " • Refined" else ""
        return "$base$invSuffix$refSuffix"
    }

    companion object {
        const val MAX_COMPONENTS = 16
    }
}

typealias MaskStack = NodeMaskStack
typealias NodeMask = NodeMaskStack

/**
 * Pure-Kotlin deterministic selective masking math matching PixelEdge's 16-bit GPU shaders
 * 1:1 across preview zoom levels, tiled 50MP exports, and local JVM unit tests.
 */
object MaskEngine {

    const val DEFAULT_BRUSH_TEX_LONG_EDGE = 512

    fun metricScaleForAspect(aspect: Float): Pair<Float, Float> {
        val safe = if (aspect.isFinite() && aspect > 0.01f) aspect else 1f
        return if (safe >= 1f) safe to 1f else 1f to (1f / safe)
    }

    /**
     * Cosine C1-smooth falloff from `1.0` at `t <= 0` to `0.0` at `t >= 1`.
     */
    fun cosineFalloff(t: Float): Float {
        val c = if (t.isFinite()) t.coerceIn(0f, 1f) else 1f
        return 0.5f + 0.5f * cos(PI.toFloat() * c)
    }

    /**
     * Evaluates an aspect-corrected, arbitrarily rotated [MaskComponent.RadialGradient] at UV `(u, v)`.
     */
    fun evaluateRadialWeight(
        comp: MaskComponent.RadialGradient,
        u: Float,
        v: Float,
        imageAspect: Float
    ): Float {
        val c = comp.sanitized()
        val (sx, sy) = metricScaleForAspect(imageAspect)
        val dx = (u - c.centerX) * sx
        val dy = (v - c.centerY) * sy
        val rad = c.rotationDeg * (PI.toFloat() / 180f)
        val cosR = cos(rad)
        val sinR = sin(rad)
        val lx = dx * cosR + dy * sinR
        val ly = -dx * sinR + dy * cosR
        val normDist = hypot(lx / max(c.radiusX, 0.005f), ly / max(c.radiusY, 0.005f))

        val inner = (1f - c.feather).coerceIn(0f, 0.98f)
        val t = ((normDist - inner) / max(1f - inner, 0.001f)).coerceIn(0f, 1f)
        val raw = cosineFalloff(t)
        return if (c.inverted) 1f - raw else raw
    }

    /**
     * Evaluates an aspect-corrected [MaskComponent.LinearGradient] from `(startX, startY)` (1.0)
     * to `(endX, endY)` (0.0) with smooth transition width governed by `feather`.
     */
    fun evaluateLinearWeight(
        comp: MaskComponent.LinearGradient,
        u: Float,
        v: Float,
        imageAspect: Float
    ): Float {
        val c = comp.sanitized()
        val (sx, sy) = metricScaleForAspect(imageAspect)
        val px = u * sx
        val py = v * sy
        val ax = c.startX * sx
        val ay = c.startY * sy
        val bx = c.endX * sx
        val by = c.endY * sy
        val abx = bx - ax
        val aby = by - ay
        val len2 = max(abx * abx + aby * aby, 1e-6f)
        val proj = ((px - ax) * abx + (py - ay) * aby) / len2

        val halfBand = 0.5f * c.feather.coerceIn(MaskComponent.MIN_FEATHER, 1f)
        val lo = 0.5f - halfBand
        val hi = 0.5f + halfBand
        val t = ((proj - lo) / max(hi - lo, 0.001f)).coerceIn(0f, 1f)
        val raw = cosineFalloff(t)
        return if (c.inverted) 1f - raw else raw
    }

    /**
     * Evaluates a [MaskComponent.BrushLayer] directly at UV `(u, v)` using the exact same
     * capsule SDF + flow/opacity/eraser semantics as [rasterizeBrushLayer].
     */
    fun evaluateBrushLayerWeight(
        comp: MaskComponent.BrushLayer,
        u: Float,
        v: Float,
        imageAspect: Float
    ): Float {
        val c = comp.sanitized()
        if (c.strokes.isEmpty()) return if (c.inverted) 1f else 0f
        val (sx, sy) = metricScaleForAspect(imageAspect)
        val px = u * sx
        val py = v * sy

        var layerVal = 0f
        for (stroke in c.strokes) {
            val contrib = evaluateSingleStrokeAtMetric(stroke, px, py, sx, sy)
            if (contrib > 0.0001f) {
                layerVal = if (stroke.isEraser) {
                    (layerVal * (1f - contrib)).coerceIn(0f, 1f)
                } else {
                    (layerVal + contrib * (1f - layerVal)).coerceIn(0f, 1f)
                }
            }
        }
        return if (c.inverted) 1f - layerVal else layerVal
    }

    fun srgbChannelToLinear(c: Float): Float {
        val x = if (c.isFinite()) c.coerceIn(0f, 1f) else 0f
        return if (x <= 0.04045f) x / 12.92f else ((x + 0.055f) / 1.055f).pow(2.4f)
    }

    fun linearChannelToSrgb(c: Float): Float {
        val x = if (c.isFinite()) c.coerceIn(0f, 1f) else 0f
        return if (x <= 0.0031308f) x * 12.92f else 1.055f * x.pow(1f / 2.4f) - 0.055f
    }

    /**
     * Converts linear scene-referred RGB to perceptual OKLab `(L, a, b)`.
     * Matches `StudioMaskShaders` and `StudioSelectiveShaders` GLSL 1:1.
     */
    fun linearRgbToOkLab(r: Float, g: Float, b: Float): Triple<Float, Float, Float> {
        val sr = if (r.isFinite()) max(r, 0f) else 0f
        val sg = if (g.isFinite()) max(g, 0f) else 0f
        val sb = if (b.isFinite()) max(b, 0f) else 0f
        val l = max(0.4122214708f * sr + 0.5363325363f * sg + 0.0514459929f * sb, 0f)
        val m = max(0.2119034982f * sr + 0.6806995451f * sg + 0.1073969566f * sb, 0f)
        val s = max(0.0883024619f * sr + 0.2817188376f * sg + 0.6299787005f * sb, 0f)
        val l_ = cbrt(l.toDouble()).toFloat()
        val m_ = cbrt(m.toDouble()).toFloat()
        val s_ = cbrt(s.toDouble()).toFloat()
        val okL = 0.2104542553f * l_ + 0.7936177850f * m_ - 0.0040720468f * s_
        val okA = 1.9779984951f * l_ - 2.4285922050f * m_ + 0.4505937099f * s_
        val okB = 0.0259040371f * l_ + 0.7827717662f * m_ - 0.8086757660f * s_
        return Triple(okL, okA, okB)
    }

    /**
     * Samples a clean 3x3 neighborhood average around normalized bitmap UV `(u, v)` and returns
     * linear working RGB `(r, g, b)`.
     */
    fun sampleAverageLinearRgbFromBitmap(
        bitmap: Bitmap?,
        u: Float,
        v: Float
    ): Triple<Float, Float, Float> {
        if (bitmap == null || bitmap.isRecycled || bitmap.width <= 0 || bitmap.height <= 0) {
            return Triple(0.18f, 0.18f, 0.18f)
        }
        val w = bitmap.width
        val h = bitmap.height
        val cx = (u.coerceIn(0f, 1f) * (w - 1)).roundToInt().coerceIn(0, w - 1)
        val cy = (v.coerceIn(0f, 1f) * (h - 1)).roundToInt().coerceIn(0, h - 1)
        var sumR = 0f
        var sumG = 0f
        var sumB = 0f
        var count = 0
        for (dy in -1..1) {
            val py = (cy + dy).coerceIn(0, h - 1)
            for (dx in -1..1) {
                val px = (cx + dx).coerceIn(0, w - 1)
                val argb = bitmap.getPixel(px, py)
                sumR += srgbChannelToLinear(Color.red(argb) / 255f)
                sumG += srgbChannelToLinear(Color.green(argb) / 255f)
                sumB += srgbChannelToLinear(Color.blue(argb) / 255f)
                count++
            }
        }
        val inv = 1f / count.coerceAtLeast(1)
        return Triple(sumR * inv, sumG * inv, sumB * inv)
    }

    /**
     * Evaluates a dual-ramp [MaskComponent.LuminanceRange] component for perceptual luma in `[0..1.5]`.
     * Supports shadows, midtones, highlights, and arbitrary custom tonal windows without banding.
     */
    fun evaluateLuminanceRangeWeight(
        comp: MaskComponent.LuminanceRange,
        perceptualLuma: Float
    ): Float {
        val c = comp.sanitized()
        val pL = if (perceptualLuma.isFinite()) perceptualLuma else 0.5f
        val lower = if (c.minLuminance <= 0.001f && c.lowFeather <= 0.001f) {
            1f
        } else {
            val lo0 = (c.minLuminance - c.lowFeather).coerceAtLeast(0f)
            val lo1 = max(c.minLuminance, lo0 + 0.001f)
            val t = ((pL - lo0) / (lo1 - lo0)).coerceIn(0f, 1f)
            t * t * (3f - 2f * t)
        }
        val upper = if (c.maxLuminance >= 0.999f && c.highFeather <= 0.001f) {
            1f
        } else {
            val hi0 = c.maxLuminance
            val hi1 = max(c.maxLuminance + c.highFeather, hi0 + 0.001f)
            val t = ((pL - hi0) / (hi1 - hi0)).coerceIn(0f, 1f)
            1f - (t * t * (3f - 2f * t))
        }
        val raw = (lower * upper).coerceIn(0f, 1f)
        return if (c.inverted) 1f - raw else raw
    }

    /**
     * Evaluates a perceptual OKLab [MaskComponent.ColorRange] mask component against a linear pixel.
     */
    fun evaluateColorRangeWeight(
        comp: MaskComponent.ColorRange,
        linearR: Float,
        linearG: Float,
        linearB: Float
    ): Float {
        val c = comp.sanitized()
        val (pL, pA, pB) = linearRgbToOkLab(linearR, linearG, linearB)
        val (tL, tA, tB) = linearRgbToOkLab(c.targetR, c.targetG, c.targetB)
        val dL = pL - tL
        val dA = pA - tA
        val dB = pB - tB
        val dist = sqrt(c.lumaWeight * dL * dL + dA * dA + dB * dB)
        val tol = c.colorTolerance
        val inner = (tol * (1f - c.smoothness * 0.65f)).coerceIn(0.005f, tol)
        val outer = max(tol * (1f + c.smoothness * 0.85f), inner + 0.015f)
        val t = ((dist - inner) / (outer - inner)).coerceIn(0f, 1f)
        val raw = cosineFalloff(t)
        return if (c.inverted) 1f - raw else raw
    }

    fun evaluateSubjectWeight(
        comp: MaskComponent.SubjectSegmentation,
        u: Float,
        v: Float
    ): Float {
        val clean = comp.sanitized()
        val grid = clean.decodedAlphaOrFallback()
        val raw = SubjectSegmentationEngine.sampleAtUv(
            alphaGrid = grid,
            gridWidth = clean.maskWidth,
            gridHeight = clean.maskHeight,
            u = u,
            v = v
        )
        val effectiveInvert = (clean.target == SubjectMaskTarget.BACKGROUND) xor clean.inverted
        return if (effectiveInvert) 1f - raw else raw
    }

    /**
     * Combines an incoming component mask weight into the running accumulator according to
     * [MaskCombineMode], matching `StudioMaskShaders` 1:1.
     */
    fun combineWeights(
        accum: Float,
        componentValue: Float,
        mode: MaskCombineMode,
        isFirst: Boolean
    ): Float {
        val v = componentValue.coerceIn(0f, 1f)
        if (isFirst) {
            return if (mode == MaskCombineMode.SUBTRACT) (1f - v).coerceIn(0f, 1f) else v
        }
        val a = accum.coerceIn(0f, 1f)
        return when (mode) {
            MaskCombineMode.ADD -> (a + v).coerceIn(0f, 1f)
            MaskCombineMode.SUBTRACT -> (a - v).coerceIn(0f, 1f)
            MaskCombineMode.INTERSECT -> (a * v).coerceIn(0f, 1f)
        }
    }

    /**
     * Evaluates an entire [NodeMaskStack] at UV `(u, v)` including component ordering,
     * boolean compositing, per-component opacity/invert, and global invert/opacity.
     */
    fun evaluateStackAt(
        stack: NodeMaskStack?,
        u: Float,
        v: Float,
        imageAspect: Float,
        perceptualLuma: Float = 0.5f,
        linearR: Float = srgbChannelToLinear(perceptualLuma),
        linearG: Float = srgbChannelToLinear(perceptualLuma),
        linearB: Float = srgbChannelToLinear(perceptualLuma)
    ): Float {
        if (stack == null || !stack.hasActiveMask) return 1f
        val clean = stack.sanitized()
        var accum = 1f
        var isFirst = true
        for (comp in clean.components) {
            if (!comp.isEnabled || comp.opacity <= 0.001f) continue
            if (comp is MaskComponent.BrushLayer && comp.strokes.isEmpty()) continue
            val raw = when (comp) {
                is MaskComponent.RadialGradient -> evaluateRadialWeight(comp, u, v, imageAspect)
                is MaskComponent.LinearGradient -> evaluateLinearWeight(comp, u, v, imageAspect)
                is MaskComponent.BrushLayer -> evaluateBrushLayerWeight(comp, u, v, imageAspect)
                is MaskComponent.LuminanceRange -> evaluateLuminanceRangeWeight(comp, perceptualLuma)
                is MaskComponent.ColorRange -> evaluateColorRangeWeight(comp, linearR, linearG, linearB)
                is MaskComponent.SubjectSegmentation -> evaluateSubjectWeight(comp, u, v)
            }
            val scaled = (raw * comp.opacity).coerceIn(0f, 1f)
            accum = combineWeights(accum, scaled, comp.combineMode, isFirst)
            isFirst = false
        }
        if (isFirst) return 1f
        val afterGlobalInvert = if (clean.inverted) 1f - accum else accum
        val afterDensity = MaskRefinementEngine.evaluateDensity(afterGlobalInvert, clean.refinement.density)
        return (afterDensity * clean.clampedOpacity).coerceIn(0f, 1f)
    }

    /**
     * Resolution-independent, tile-consistent anti-aliased rasterizer for freehand brush/eraser
     * strokes. Uses tight per-stroke bounding boxes so even complex multi-stroke brush masks
     * rasterize in a few milliseconds and match 1:1 across preview zoom and 50MP tiled exports.
     */
    fun rasterizeBrushLayer(
        strokes: List<MaskBrushStroke>,
        width: Int,
        height: Int,
        fullImageAspect: Float,
        uvLeft: Float = 0f,
        uvTop: Float = 0f,
        uvWidth: Float = 1f,
        uvHeight: Float = 1f
    ): FloatArray {
        val w = width.coerceAtLeast(1)
        val h = height.coerceAtLeast(1)
        val out = FloatArray(w * h)
        if (strokes.isEmpty()) return out

        val (sx, sy) = metricScaleForAspect(fullImageAspect)
        val safeUvW = uvWidth.coerceAtLeast(1e-5f)
        val safeUvH = uvHeight.coerceAtLeast(1e-5f)

        for (rawStroke in strokes) {
            val stroke = rawStroke.sanitized()
            val pts = stroke.points
            if (pts.isEmpty()) continue

            val radius = stroke.size
            val innerR = radius * (1f - stroke.feather * 0.92f).coerceIn(0.04f, 0.98f)
            val spanR = max(radius - innerR, 1e-4f)

            // Compute tight UV bounding box of stroke expanded by metric brush radius
            var minU = 1f
            var maxU = 0f
            var minV = 1f
            var maxV = 0f
            for (p in pts) {
                if (p.x < minU) minU = p.x
                if (p.x > maxU) maxU = p.x
                if (p.y < minV) minV = p.y
                if (p.y > maxV) maxV = p.y
            }
            val padU = radius / sx + (safeUvW / w) * 2f
            val padV = radius / sy + (safeUvH / h) * 2f

            val x0 = floor(((minU - padU - uvLeft) / safeUvW) * w).toInt().coerceIn(0, w - 1)
            val x1 = ceil(((maxU + padU - uvLeft) / safeUvW) * w).toInt().coerceIn(0, w - 1)
            val y0 = floor(((minV - padV - uvTop) / safeUvH) * h).toInt().coerceIn(0, h - 1)
            val y1 = ceil(((maxV + padV - uvTop) / safeUvH) * h).toInt().coerceIn(0, h - 1)
            if (x1 < x0 || y1 < y0) continue

            // Pre-project points into isotropic metric space once per stroke
            val segCount = max(1, pts.size - 1)
            val mx = FloatArray(pts.size) { pts[it].x * sx }
            val my = FloatArray(pts.size) { pts[it].y * sy }
            val rSq = radius * radius

            for (pyIdx in y0..y1) {
                val v = uvTop + ((pyIdx + 0.5f) / h) * safeUvH
                val pmY = v * sy
                val rowOffset = pyIdx * w
                for (pxIdx in x0..x1) {
                    val u = uvLeft + ((pxIdx + 0.5f) / w) * safeUvW
                    val pmX = u * sx

                    var minDistSq = Float.POSITIVE_INFINITY
                    if (pts.size == 1) {
                        val dx = pmX - mx[0]
                        val dy = pmY - my[0]
                        minDistSq = dx * dx + dy * dy
                    } else {
                        for (s in 0 until segCount) {
                            val dSq = pointToSegmentDistSq(
                                pmX, pmY,
                                mx[s], my[s],
                                mx[s + 1], my[s + 1]
                            )
                            if (dSq < minDistSq) minDistSq = dSq
                        }
                    }

                    if (minDistSq >= rSq) continue
                    val dist = sqrt(minDistSq)
                    val t = ((dist - innerR) / spanR).coerceIn(0f, 1f)
                    val falloff = cosineFalloff(t)
                    val contrib = (falloff * stroke.flow).coerceAtMost(stroke.opacity).coerceIn(0f, 1f)
                    if (contrib <= 0.0001f) continue

                    val idx = rowOffset + pxIdx
                    val prev = out[idx]
                    out[idx] = if (stroke.isEraser) {
                        (prev * (1f - contrib)).coerceIn(0f, 1f)
                    } else {
                        (prev + contrib * (1f - prev)).coerceIn(0f, 1f)
                    }
                }
            }
        }
        return out
    }

    /**
     * Computes ideal brush mask texture dimensions preserving image aspect ratio cleanly.
     */
    fun computeBrushTextureSize(
        imageAspect: Float,
        longEdge: Int = DEFAULT_BRUSH_TEX_LONG_EDGE
    ): Pair<Int, Int> {
        val safeAsp = if (imageAspect.isFinite() && imageAspect > 0.05f) imageAspect else 1f
        val clampedLong = longEdge.coerceIn(64, 1024)
        return if (safeAsp >= 1f) {
            clampedLong to (clampedLong / safeAsp).toInt().coerceIn(32, clampedLong)
        } else {
            (clampedLong * safeAsp).toInt().coerceIn(32, clampedLong) to clampedLong
        }
    }

    /**
     * Simplifies a raw touch polyline in normalized UV space to keep strokes smooth yet compact
     * for `.pxe` recipe serialization and fast rasterization.
     */
    fun simplifyStrokePoints(
        rawPoints: List<MaskBrushPoint>,
        minSpacingUv: Float = 0.004f,
        maxPoints: Int = MaskBrushStroke.MAX_POINTS_PER_STROKE
    ): List<MaskBrushPoint> {
        if (rawPoints.isEmpty()) return emptyList()
        val sanitized = rawPoints.map { it.sanitized() }
        if (sanitized.size == 1) return sanitized

        val filtered = ArrayList<MaskBrushPoint>(min(sanitized.size, maxPoints))
        filtered.add(sanitized.first())
        val minSq = (minSpacingUv.coerceAtLeast(0.001f)).let { it * it }
        for (i in 1 until sanitized.lastIndex) {
            val prev = filtered.last()
            val cur = sanitized[i]
            val dx = cur.x - prev.x
            val dy = cur.y - prev.y
            if (dx * dx + dy * dy >= minSq) {
                filtered.add(cur)
            }
        }
        val last = sanitized.last()
        if (filtered.last() != last) filtered.add(last)

        if (filtered.size <= maxPoints) return filtered
        // Uniform resampling preserving exact start & end points
        val resampled = ArrayList<MaskBrushPoint>(maxPoints)
        for (i in 0 until maxPoints) {
            val t = i.toFloat() / (maxPoints - 1).toFloat()
            val srcIdx = (t * (filtered.size - 1)).toInt().coerceIn(0, filtered.lastIndex)
            resampled.add(filtered[srcIdx])
        }
        return resampled
    }

    /**
     * Upgrades a legacy single-preset [MaskReference] into an equivalent [NodeMaskStack].
     */
    fun fromLegacyMaskReference(ref: MaskReference?): NodeMaskStack? {
        if (ref == null) return null
        val preset = StudioMaskPreset.fromMaskReference(ref)
        val feather = ref.featherPx.coerceIn(0.05f, 1f)
        val comp: MaskComponent = when (preset) {
            StudioMaskPreset.NONE -> return null
            StudioMaskPreset.RADIAL_CENTER -> MaskComponent.RadialGradient(
                id = "legacy_radial",
                label = "Radial Mask",
                centerX = 0.5f,
                centerY = 0.5f,
                radiusX = 0.45f,
                radiusY = 0.45f,
                rotationDeg = 0f,
                feather = feather,
                inverted = ref.inverted
            )
            StudioMaskPreset.LINEAR_TOP -> MaskComponent.LinearGradient(
                id = "legacy_linear",
                label = "Linear Mask",
                startX = 0.5f,
                startY = 0.15f,
                endX = 0.5f,
                endY = 0.72f,
                feather = feather,
                inverted = ref.inverted
            )
            StudioMaskPreset.LUMA_HIGHLIGHTS -> MaskComponent.LuminanceRange(
                id = "legacy_luma_hi",
                label = "Highlights Mask",
                targetHighlights = true,
                feather = feather,
                inverted = ref.inverted
            )
            StudioMaskPreset.LUMA_SHADOWS -> MaskComponent.LuminanceRange(
                id = "legacy_luma_sh",
                label = "Shadows Mask",
                targetHighlights = false,
                feather = feather,
                inverted = ref.inverted
            )
        }
        return NodeMaskStack(components = listOf(comp))
    }

    fun computeMaskStackFingerprint(stack: NodeMaskStack): Long {
        var h = 0x517CC1B727220A95L
        val ref = stack.refinement.sanitized()
        h = mixLong(h, if (stack.inverted) 1L else 0L)
        h = mixLong(h, stack.clampedOpacity.toBits().toLong())
        h = mixLong(h, ref.edgeSnap.toBits().toLong())
        h = mixLong(h, ref.featherRadius.toBits().toLong())
        h = mixLong(h, ref.shiftEdge.toBits().toLong())
        h = mixLong(h, ref.density.toBits().toLong())
        h = mixLong(h, stack.components.size.toLong())
        for (comp in stack.components) {
            h = mixLong(h, comp.id.hashCode().toLong())
            h = mixLong(h, if (comp.isEnabled) 1L else 0L)
            h = mixLong(h, comp.combineMode.ordinal.toLong())
            h = mixLong(h, if (comp.inverted) 1L else 0L)
            h = mixLong(h, comp.opacity.toBits().toLong())
            when (comp) {
                is MaskComponent.RadialGradient -> {
                    h = mixLong(h, 11L)
                    h = mixLong(h, comp.centerX.toBits().toLong())
                    h = mixLong(h, comp.centerY.toBits().toLong())
                    h = mixLong(h, comp.radiusX.toBits().toLong())
                    h = mixLong(h, comp.radiusY.toBits().toLong())
                    h = mixLong(h, comp.rotationDeg.toBits().toLong())
                    h = mixLong(h, comp.feather.toBits().toLong())
                }
                is MaskComponent.LinearGradient -> {
                    h = mixLong(h, 22L)
                    h = mixLong(h, comp.startX.toBits().toLong())
                    h = mixLong(h, comp.startY.toBits().toLong())
                    h = mixLong(h, comp.endX.toBits().toLong())
                    h = mixLong(h, comp.endY.toBits().toLong())
                    h = mixLong(h, comp.feather.toBits().toLong())
                }
                is MaskComponent.BrushLayer -> {
                    h = mixLong(h, 33L)
                    h = mixLong(h, computeBrushLayerFingerprint(comp.strokes))
                }
                is MaskComponent.LuminanceRange -> {
                    h = mixLong(h, 44L)
                    h = mixLong(h, if (comp.targetHighlights) 1L else 0L)
                    h = mixLong(h, comp.feather.toBits().toLong())
                    h = mixLong(h, comp.minLuminance.toBits().toLong())
                    h = mixLong(h, comp.maxLuminance.toBits().toLong())
                    h = mixLong(h, comp.lowFeather.toBits().toLong())
                    h = mixLong(h, comp.highFeather.toBits().toLong())
                }
                is MaskComponent.ColorRange -> {
                    h = mixLong(h, 55L)
                    h = mixLong(h, comp.sampleX.toBits().toLong())
                    h = mixLong(h, comp.sampleY.toBits().toLong())
                    h = mixLong(h, comp.targetR.toBits().toLong())
                    h = mixLong(h, comp.targetG.toBits().toLong())
                    h = mixLong(h, comp.targetB.toBits().toLong())
                    h = mixLong(h, comp.colorTolerance.toBits().toLong())
                    h = mixLong(h, comp.smoothness.toBits().toLong())
                    h = mixLong(h, comp.lumaWeight.toBits().toLong())
                }
                is MaskComponent.SubjectSegmentation -> {
                    h = mixLong(h, 66L)
                    h = mixLong(h, comp.target.ordinal.toLong())
                    h = mixLong(h, comp.maskWidth.toLong())
                    h = mixLong(h, comp.maskHeight.toLong())
                    h = mixLong(h, comp.alphaB64.hashCode().toLong())
                    h = mixLong(h, comp.confidence.toBits().toLong())
                    h = mixLong(h, if (comp.isFallback) 1L else 0L)
                }
            }
        }
        return h
    }

    fun computeBrushLayerFingerprint(strokes: List<MaskBrushStroke>): Long {
        var h = 0x2545F4914F6CDD1DL
        h = mixLong(h, strokes.size.toLong())
        for (st in strokes) {
            h = mixLong(h, st.size.toBits().toLong())
            h = mixLong(h, st.feather.toBits().toLong())
            h = mixLong(h, st.flow.toBits().toLong())
            h = mixLong(h, st.opacity.toBits().toLong())
            h = mixLong(h, if (st.isEraser) 1L else 0L)
            h = mixLong(h, st.points.size.toLong())
            for (pt in st.points) {
                h = mixLong(h, pt.x.toBits().toLong())
                h = mixLong(h, pt.y.toBits().toLong())
            }
        }
        return h
    }

    private fun evaluateSingleStrokeAtMetric(
        stroke: MaskBrushStroke,
        pmX: Float,
        pmY: Float,
        sx: Float,
        sy: Float
    ): Float {
        val pts = stroke.points
        if (pts.isEmpty()) return 0f
        var minDistSq = Float.POSITIVE_INFINITY
        if (pts.size == 1) {
            val dx = pmX - pts[0].x * sx
            val dy = pmY - pts[0].y * sy
            minDistSq = dx * dx + dy * dy
        } else {
            for (i in 0 until pts.lastIndex) {
                val dSq = pointToSegmentDistSq(
                    pmX, pmY,
                    pts[i].x * sx, pts[i].y * sy,
                    pts[i + 1].x * sx, pts[i + 1].y * sy
                )
                if (dSq < minDistSq) minDistSq = dSq
            }
        }
        val radius = stroke.size
        if (minDistSq >= radius * radius) return 0f
        val innerR = radius * (1f - stroke.feather * 0.92f).coerceIn(0.04f, 0.98f)
        val t = ((sqrt(minDistSq) - innerR) / max(radius - innerR, 1e-4f)).coerceIn(0f, 1f)
        return (cosineFalloff(t) * stroke.flow).coerceAtMost(stroke.opacity).coerceIn(0f, 1f)
    }

    private fun pointToSegmentDistSq(
        px: Float,
        py: Float,
        ax: Float,
        ay: Float,
        bx: Float,
        by: Float
    ): Float {
        val abx = bx - ax
        val aby = by - ay
        val lenSq = abx * abx + aby * aby
        if (lenSq <= 1e-8f) {
            val dx = px - ax
            val dy = py - ay
            return dx * dx + dy * dy
        }
        val t = (((px - ax) * abx + (py - ay) * aby) / lenSq).coerceIn(0f, 1f)
        val cx = ax + abx * t
        val cy = ay + aby * t
        val dx = px - cx
        val dy = py - cy
        return dx * dx + dy * dy
    }

    private fun mixLong(seed: Long, value: Long): Long {
        var x = seed xor (value + 0x9E3779B97F4A7C15UL.toLong() + (seed shl 6) + (seed ushr 2))
        x = (x xor (x ushr 30)) * -0x40a7b892e31b1a47L
        x = (x xor (x ushr 27)) * -0x6b2fb644ecceee15L
        return x xor (x ushr 31)
    }
}
