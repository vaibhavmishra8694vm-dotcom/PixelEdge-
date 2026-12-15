package com.example.core.imaging

import com.example.core.graph.EditGraph
import com.example.core.graph.EditNode
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Sanitized parameters for edge-aware sharpening, micro-structure, and midtone clarity.
 */
data class DetailStructureParams(
    val clarity: Float = 0f,
    val structure: Float = 0f,
    val sharpenAmount: Float = 0f,
    val sharpenRadius: Float = DEFAULT_SHARPEN_RADIUS,
    val haloControl: Float = DEFAULT_HALO_CONTROL
) {
    fun sanitized(): DetailStructureParams = DetailStructureParams(
        clarity = sanitizeUnitSigned(clarity),
        structure = sanitizeUnitSigned(structure),
        sharpenAmount = sanitizeUnitUnsigned(sharpenAmount),
        sharpenRadius = if (sharpenRadius.isFinite()) {
            sharpenRadius.coerceIn(MIN_SHARPEN_RADIUS, MAX_SHARPEN_RADIUS)
        } else {
            DEFAULT_SHARPEN_RADIUS
        },
        haloControl = sanitizeUnitUnsigned(haloControl, DEFAULT_HALO_CONTROL)
    )

    fun isNeutral(): Boolean =
        abs(clarity) < EPS && abs(structure) < EPS && abs(sharpenAmount) < EPS

    /**
     * Computes the exact pixel support radius needed by the GPU kernels so overlapping tiles
     * never produce boundary seams on high-resolution photos.
     */
    fun requiredTileHaloPx(): Int {
        val sharpTap = if (abs(sharpenAmount) >= EPS) (sharpenRadius * 1.5f) else 0f
        val structTap = if (abs(structure) >= EPS) 3.5f else 0f
        val clarityTap = if (abs(clarity) >= EPS) 7.0f else 0f
        return max(sharpTap, max(structTap, clarityTap)).roundToInt().coerceIn(0, 16)
    }

    companion object {
        const val MIN_SHARPEN_RADIUS = 0.5f
        const val MAX_SHARPEN_RADIUS = 3.0f
        const val DEFAULT_SHARPEN_RADIUS = 1.2f
        const val DEFAULT_HALO_CONTROL = 0.55f
        private const val EPS = 0.0005f

        fun fromNode(node: EditNode): DetailStructureParams = DetailStructureParams(
            clarity = node.floatParam(EditGraph.PARAM_CLARITY, 0f),
            structure = node.floatParam(EditGraph.PARAM_STRUCTURE, 0f),
            sharpenAmount = node.floatParam(EditGraph.PARAM_SHARPEN_AMOUNT, 0f),
            sharpenRadius = node.floatParam(EditGraph.PARAM_SHARPEN_RADIUS, DEFAULT_SHARPEN_RADIUS),
            haloControl = node.floatParam(EditGraph.PARAM_HALO_CONTROL, DEFAULT_HALO_CONTROL)
        ).sanitized()
    }
}

/**
 * Sanitized parameters for deterministic, resolution-aware 16-bit organic film grain synthesis.
 */
data class FilmGrainParams(
    val amount: Float = 0f,
    val size: Float = DEFAULT_GRAIN_SIZE,
    val roughness: Float = DEFAULT_GRAIN_ROUGHNESS,
    val shadowWeight: Float = DEFAULT_SHADOW_WEIGHT,
    val midtoneWeight: Float = DEFAULT_MIDTONE_WEIGHT,
    val highlightWeight: Float = DEFAULT_HIGHLIGHT_WEIGHT,
    val seed: Int = DEFAULT_GRAIN_SEED
) {
    fun sanitized(): FilmGrainParams = FilmGrainParams(
        amount = sanitizeUnitUnsigned(amount),
        size = if (size.isFinite()) size.coerceIn(MIN_GRAIN_SIZE, MAX_GRAIN_SIZE) else DEFAULT_GRAIN_SIZE,
        roughness = sanitizeUnitUnsigned(roughness, DEFAULT_GRAIN_ROUGHNESS),
        shadowWeight = sanitizeUnitUnsigned(shadowWeight, DEFAULT_SHADOW_WEIGHT),
        midtoneWeight = sanitizeUnitUnsigned(midtoneWeight, DEFAULT_MIDTONE_WEIGHT),
        highlightWeight = sanitizeUnitUnsigned(highlightWeight, DEFAULT_HIGHLIGHT_WEIGHT),
        seed = seed.coerceIn(MIN_GRAIN_SEED, MAX_GRAIN_SEED)
    )

    fun isNeutral(): Boolean = abs(amount) < 0.0005f

    companion object {
        const val MIN_GRAIN_SIZE = 0.5f
        const val MAX_GRAIN_SIZE = 3.0f
        const val DEFAULT_GRAIN_SIZE = 1.25f
        const val DEFAULT_GRAIN_ROUGHNESS = 0.45f
        const val DEFAULT_SHADOW_WEIGHT = 0.65f
        const val DEFAULT_MIDTONE_WEIGHT = 1.0f
        const val DEFAULT_HIGHLIGHT_WEIGHT = 0.35f
        const val MIN_GRAIN_SEED = 1
        const val MAX_GRAIN_SEED = 999
        const val DEFAULT_GRAIN_SEED = 137

        fun fromNode(node: EditNode): FilmGrainParams = FilmGrainParams(
            amount = node.floatParam(EditGraph.PARAM_GRAIN_AMOUNT, 0f),
            size = node.floatParam(EditGraph.PARAM_GRAIN_SIZE, DEFAULT_GRAIN_SIZE),
            roughness = node.floatParam(EditGraph.PARAM_GRAIN_ROUGHNESS, DEFAULT_GRAIN_ROUGHNESS),
            shadowWeight = node.floatParam(EditGraph.PARAM_GRAIN_SHADOW_WEIGHT, DEFAULT_SHADOW_WEIGHT),
            midtoneWeight = node.floatParam(EditGraph.PARAM_GRAIN_MIDTONE_WEIGHT, DEFAULT_MIDTONE_WEIGHT),
            highlightWeight = node.floatParam(EditGraph.PARAM_GRAIN_HIGHLIGHT_WEIGHT, DEFAULT_HIGHLIGHT_WEIGHT),
            seed = node.intParam(EditGraph.PARAM_GRAIN_SEED, DEFAULT_GRAIN_SEED)
        ).sanitized()
    }
}

/**
 * Pure-Kotlin reference math for resolution-aware grain grid normalization, tonal grain weighting,
 * deterministic noise evaluation, and halo budget validation.
 */
object DetailAndGrainEngine {

    const val CANONICAL_GRAIN_LONG_EDGE = 2048f

    /**
     * Computes aspect-preserving canonical grain grid dimensions locked to [CANONICAL_GRAIN_LONG_EDGE]
     * so grain particle size looks consistent across preview proxy resolutions, zoom levels, and exports.
     */
    fun computeCanonicalGridSize(imageWidth: Int, imageHeight: Int): Pair<Float, Float> {
        val w = imageWidth.coerceAtLeast(1).toFloat()
        val h = imageHeight.coerceAtLeast(1).toFloat()
        val aspect = w / h
        return if (aspect >= 1f) {
            CANONICAL_GRAIN_LONG_EDGE to (CANONICAL_GRAIN_LONG_EDGE / aspect)
        } else {
            (CANONICAL_GRAIN_LONG_EDGE * aspect) to CANONICAL_GRAIN_LONG_EDGE
        }
    }

    /**
     * Smooth tonal weight curve matching the GPU film grain shader (Shadows / Midtones / Highlights).
     */
    fun computeTonalGrainWeight(
        linearLuma: Float,
        shadowWeight: Float,
        midtoneWeight: Float,
        highlightWeight: Float
    ): Float {
        val safeLuma = if (linearLuma.isFinite()) linearLuma.coerceAtLeast(0f) else 0f
        val t = safeLuma.pow(0.45f).coerceIn(0f, 1.2f)
        val wSh = 1f - smoothstep(0.06f, 0.42f, t)
        val wHi = smoothstep(0.55f, 0.96f, t)
        val wMid = (1f - wSh - wHi).coerceIn(0f, 1f)
        return (wSh * shadowWeight + wMid * midtoneWeight + wHi * highlightWeight).coerceIn(0f, 1.5f)
    }

    /**
     * Pure-Kotlin mirror of the GPU deterministic 2-octave value-noise film grain generator.
     * Guarantees reproducible output for identical `(u, v, imageAspect, params)` across platforms.
     */
    fun evaluateDeterministicGrainSample(
        u: Float,
        v: Float,
        imageWidth: Int,
        imageHeight: Int,
        linearLuma: Float,
        params: FilmGrainParams
    ): Float {
        val p = params.sanitized()
        if (p.isNeutral()) return 0f

        val (canonW, canonH) = computeCanonicalGridSize(imageWidth, imageHeight)
        val scale = p.size * 1.35f
        val gx = (u.coerceIn(0f, 1f) * canonW) / scale
        val gy = (v.coerceIn(0f, 1f) * canonH) / scale

        val seedF = p.seed.toFloat()
        val oct1 = valueNoise2D(gx, gy, seedF)
        val oct2 = valueNoise2D(gx * 2.13f + 19.7f, gy * 2.13f + 37.3f, seedF + 17f)
        val mixed = oct1 + ((oct1 * 0.45f + oct2 * 0.55f) - oct1) * p.roughness
        val signed = (mixed * 2f - 1f).coerceIn(-1f, 1f)

        val toneWeight = computeTonalGrainWeight(
            linearLuma = linearLuma,
            shadowWeight = p.shadowWeight,
            midtoneWeight = p.midtoneWeight,
            highlightWeight = p.highlightWeight
        )
        return signed * p.amount * toneWeight
    }

    private fun valueNoise2D(x: Float, y: Float, seed: Float): Float {
        val ix = floor(x)
        val iy = floor(y)
        val fx = x - ix
        val fy = y - iy
        val ux = fx * fx * (3f - 2f * fx)
        val uy = fy * fy * (3f - 2f * fy)

        val a = hash21(ix, iy, seed)
        val b = hash21(ix + 1f, iy, seed)
        val c = hash21(ix, iy + 1f, seed)
        val d = hash21(ix + 1f, iy + 1f, seed)

        val top = a + (b - a) * ux
        val bottom = c + (d - c) * ux
        return top + (bottom - top) * uy
    }

    private fun hash21(px: Float, py: Float, seed: Float): Float {
        var x = fract((px + seed * 0.1031f) * 0.1031f)
        var y = fract((py + seed * 0.11369f) * 0.1031f)
        var z = fract((px + seed * 0.13787f) * 0.1031f)
        val d = x * (y + 33.33f) + y * (z + 33.33f) + z * (x + 33.33f)
        x += d
        y += d
        z += d
        return fract((x + y) * z)
    }

    private fun fract(v: Float): Float = v - floor(v)

    private fun smoothstep(edge0: Float, edge1: Float, x: Float): Float {
        val t = ((x - edge0) / (edge1 - edge0).coerceAtLeast(1e-5f)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }
}

private fun sanitizeUnitSigned(value: Float): Float =
    if (value.isFinite()) value.coerceIn(-1f, 1f) else 0f

private fun sanitizeUnitUnsigned(value: Float, fallback: Float = 0f): Float =
    if (value.isFinite()) value.coerceIn(0f, 1f) else fallback
