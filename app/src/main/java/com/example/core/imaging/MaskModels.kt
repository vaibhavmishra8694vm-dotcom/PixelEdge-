package com.example.core.imaging

import java.util.UUID
import kotlin.math.abs
import kotlin.math.hypot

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
            val ex = if (endX.isFinite()) endX.coerceIn(0f, 1f) else 0.5f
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
        val isFallback: Boolean = false,
        val engineLabel: String = "",
        val usedMlModel: Boolean = false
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
                    isFallback = false,
                    engineLabel = "",
                    usedMlModel = false
                ).sanitized()
            }
        }

        override fun sanitized(): SubjectSegmentation = copy(
            id = id.ifBlank { "mask_subj" },
            label = label.ifBlank { target.displayName },
            opacity = if (opacity.isFinite()) opacity.coerceIn(0f, 1f) else 1f,
            maskWidth = maskWidth.coerceIn(8, 512),
            maskHeight = maskHeight.coerceIn(8, 512),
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
