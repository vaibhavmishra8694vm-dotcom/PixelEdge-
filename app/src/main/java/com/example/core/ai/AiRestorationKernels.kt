package com.example.core.ai

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max

/**
 * Pure-Kotlin Catmull-Rom bicubic super-resolution kernel with subtle anti-ringing edge recovery.
 * Used as the offline fallback whenever the bundled `pixeledge_superres_2x4x_fp16.tflite` is absent.
 */
object SuperResUpscaleKernel {

    fun upscaleTile(
        input: FloatArray,
        inW: Int,
        inH: Int,
        output: FloatArray,
        outW: Int,
        outH: Int,
        deblurGain: Float,
        denoiseGain: Float,
        detailPreserve: Float
    ) {
        val safeDeblur = deblurGain.coerceIn(0f, 1f)
        val safeDetail = detailPreserve.coerceIn(0f, 1f)
        val safeDenoise = denoiseGain.coerceIn(0f, 1f)
        val scaleX = inW.toFloat() / outW.toFloat()
        val scaleY = inH.toFloat() / outH.toFloat()

        for (oy in 0 until outH) {
            val srcY = ((oy + 0.5f) * scaleY) - 0.5f
            val y1 = floor(srcY).toInt()
            val fy = srcY - y1
            for (ox in 0 until outW) {
                val srcX = ((ox + 0.5f) * scaleX) - 0.5f
                val x1 = floor(srcX).toInt()
                val fx = srcX - x1

                var outR = 0f
                var outG = 0f
                var outB = 0f
                var minR = 64f; var maxR = 0f
                var minG = 64f; var maxG = 0f
                var minB = 64f; var maxB = 0f

                for (m in -1..2) {
                    val sy = (y1 + m).coerceIn(0, inH - 1)
                    val wy = catmullRom(m - fy)
                    for (n in -1..2) {
                        val sx = (x1 + n).coerceIn(0, inW - 1)
                        val wx = catmullRom(n - fx)
                        val w = wx * wy
                        val si = (sy * inW + sx) * 3
                        val r = input[si]
                        val g = input[si + 1]
                        val b = input[si + 2]
                        outR += r * w
                        outG += g * w
                        outB += b * w
                        if (m in 0..1 && n in 0..1) {
                            if (r < minR) minR = r; if (r > maxR) maxR = r
                            if (g < minG) minG = g; if (g > maxG) maxG = g
                            if (b < minB) minB = b; if (b > maxB) maxB = b
                        }
                    }
                }

                // Anti-ringing clamp against local 2x2 neighborhood
                val overshoot = (0.04f + safeDeblur * 0.14f) * (1f - safeDenoise * 0.45f)
                val cr = outR.coerceIn((minR - overshoot).coerceAtLeast(0f), maxR + overshoot)
                val cg = outG.coerceIn((minG - overshoot).coerceAtLeast(0f), maxG + overshoot)
                val cb = outB.coerceIn((minB - overshoot).coerceAtLeast(0f), maxB + overshoot)

                // Subtle detail-preserving micro-edge lift
                val cx = x1.coerceIn(0, inW - 1)
                val cy = y1.coerceIn(0, inH - 1)
                val ci = (cy * inW + cx) * 3
                val detailMix = safeDetail * safeDeblur * 0.18f
                val oi = (oy * outW + ox) * 3
                output[oi] = (cr + (cr - input[ci]) * detailMix).coerceIn(0f, 64f)
                output[oi + 1] = (cg + (cg - input[ci + 1]) * detailMix).coerceIn(0f, 64f)
                output[oi + 2] = (cb + (cb - input[ci + 2]) * detailMix).coerceIn(0f, 64f)
            }
        }
    }

    private fun catmullRom(t: Float): Float {
        val x = abs(t)
        return when {
            x <= 1f -> (1.5f * x - 2.5f) * x * x + 1f
            x < 2f -> ((-0.5f * x + 2.5f) * x - 4f) * x + 2f
            else -> 0f
        }
    }
}

/**
 * Guarded, skin/midtone-aware pure-Kotlin Face/Detail restoration kernel.
 * Cleans low-amplitude noise while keeping fine pores, eyelashes, and high-frequency texture natural.
 */
object FaceDetailRestoreKernel {

    fun processTile(
        input: FloatArray,
        output: FloatArray,
        width: Int,
        height: Int,
        blend: Float,
        deblurGain: Float,
        denoiseGain: Float,
        detailPreserve: Float
    ) {
        val safeBlend = blend.coerceIn(0f, AiRestorationParams.MAX_FACE_RESTORE_BLEND)
        val safeDetail = detailPreserve.coerceIn(AiRestorationParams.MIN_FACE_DETAIL_PRESERVE, 1f)
        val tempBuf = FloatArray(width * height * 3)

        DspFallbackRestorationKernel.processTile(
            input = input,
            output = tempBuf,
            width = width,
            height = height,
            deblurGain = deblurGain,
            denoiseGain = denoiseGain,
            detailPreserve = safeDetail
        )

        val count = width * height
        for (i in 0 until count) {
            val o = i * 3
            val r = input[o]
            val g = input[o + 1]
            val b = input[o + 2]
            val skinMask = computeSkinAffinityMask(r, g, b)
            // Keep high-frequency micro-texture alive; reduce smoothing when detailPreserve is high
            val effectiveMask = safeBlend * (0.35f + 0.65f * skinMask) * (1f - (safeDetail - 0.4f) * 0.28f)
            val m = effectiveMask.coerceIn(0f, AiRestorationParams.MAX_FACE_RESTORE_BLEND)
            output[o] = (r + (tempBuf[o] - r) * m).coerceIn(0f, 64f)
            output[o + 1] = (g + (tempBuf[o + 1] - g) * m).coerceIn(0f, 64f)
            output[o + 2] = (b + (tempBuf[o + 2] - b) * m).coerceIn(0f, 64f)
        }
    }

    internal fun computeSkinAffinityMask(r: Float, g: Float, b: Float): Float {
        val lum = r * 0.2126f + g * 0.7152f + b * 0.0722f
        val midtoneWeight = smoothStep(0.06f, 0.22f, lum) * (1f - smoothStep(0.80f, 1.05f, lum))
        val rgDiff = r - g
        val gbDiff = g - b
        val warmth = smoothStep(-0.02f, 0.08f, rgDiff) * smoothStep(-0.06f, 0.06f, gbDiff)
        return (midtoneWeight * warmth).coerceIn(0f, 1f)
    }

    private fun smoothStep(edge0: Float, edge1: Float, x: Float): Float {
        val t = ((x - edge0) / max(edge1 - edge0, 1e-5f)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }
}

/**
 * High-quality pure-Kotlin edge-preserving restoration kernel matching the 16-bit GL shader
 * (`StudioAiRestoreShaders.AI_RESTORE_FUNCTIONS_GLSL`):
 * 1) 3x3 luminance-guided bilateral denoise (preserves edges while cleaning sensor grain).
 * 2) Anti-ringing local deconvolution/unsharp deblur clamped to neighborhood extrema.
 */
object DspFallbackRestorationKernel {

    fun processTile(
        input: FloatArray,
        output: FloatArray,
        width: Int,
        height: Int,
        deblurGain: Float,
        denoiseGain: Float,
        detailPreserve: Float
    ) {
        val safeDeblur = deblurGain.coerceIn(0f, 1f)
        val safeDenoise = denoiseGain.coerceIn(0f, 1f)
        val safeDetail = detailPreserve.coerceIn(0f, 1f)
        val sigmaRange = (0.04f + (1f - safeDetail) * 0.14f).coerceAtLeast(0.02f)
        val invTwoSigmaSq = 1f / (2f * sigmaRange * sigmaRange)

        for (y in 0 until height) {
            val y0 = (y - 1).coerceAtLeast(0)
            val y2 = (y + 1).coerceAtMost(height - 1)
            for (x in 0 until width) {
                val x0 = (x - 1).coerceAtLeast(0)
                val x2 = (x + 1).coerceAtMost(width - 1)

                val ci = (y * width + x) * 3
                val cr = input[ci]
                val cg = input[ci + 1]
                val cb = input[ci + 2]
                val cLum = luma(cr, cg, cb)

                var sumR = cr
                var sumG = cg
                var sumB = cb
                var sumW = 1f

                var blurR = 0f
                var blurG = 0f
                var blurB = 0f
                var minLum = cLum
                var maxLum = cLum

                val nCoords = intArrayOf(
                    x0, y0, x, y0, x2, y0,
                    x0, y,         x2, y,
                    x0, y2, x, y2, x2, y2
                )
                for (k in 0 until 8) {
                    val nx = nCoords[k * 2]
                    val ny = nCoords[k * 2 + 1]
                    val ni = (ny * width + nx) * 3
                    val nr = input[ni]
                    val ng = input[ni + 1]
                    val nb = input[ni + 2]
                    val nLum = luma(nr, ng, nb)

                    val isAxial = (nx == x || ny == y)
                    val spatialW = if (isAxial) 0.72f else 0.45f
                    val dLum = nLum - cLum
                    val rangeW = exp(-(dLum * dLum) * invTwoSigmaSq)
                    val bw = spatialW * rangeW

                    sumR += nr * bw
                    sumG += ng * bw
                    sumB += nb * bw
                    sumW += bw

                    val boxW = if (isAxial) 0.15f else 0.10f
                    blurR += nr * boxW
                    blurG += ng * boxW
                    blurB += nb * boxW

                    if (nLum < minLum) minLum = nLum
                    if (nLum > maxLum) maxLum = nLum
                }

                val invW = 1f / max(sumW, 1e-5f)
                val denoisedR = lerp(cr, sumR * invW, safeDenoise)
                val denoisedG = lerp(cg, sumG * invW, safeDenoise)
                val denoisedB = lerp(cb, sumB * invW, safeDenoise)

                if (safeDeblur > 0.001f) {
                    val sharpAmount = safeDeblur * 1.15f
                    val edgeSpan = (maxLum - minLum).coerceAtLeast(0.01f)
                    val noiseGate = smoothStep(0.006f, 0.032f, edgeSpan)
                    val gain = sharpAmount * noiseGate

                    val margin = 0.04f + (1f - safeDetail) * 0.08f
                    val rawR = denoisedR + (denoisedR - blurR) * gain
                    val rawG = denoisedG + (denoisedG - blurG) * gain
                    val rawB = denoisedB + (denoisedB - blurB) * gain
                    val rawLum = luma(rawR, rawG, rawB)
                    val clampedLum = rawLum.coerceIn(
                        (minLum - margin).coerceAtLeast(0f),
                        maxLum + margin
                    )
                    val lumScale = if (rawLum > 1e-4f) (clampedLum / rawLum).coerceIn(0.4f, 2.2f) else 1f
                    output[ci] = (rawR * lumScale).coerceIn(0f, 64f)
                    output[ci + 1] = (rawG * lumScale).coerceIn(0f, 64f)
                    output[ci + 2] = (rawB * lumScale).coerceIn(0f, 64f)
                } else {
                    output[ci] = denoisedR.coerceIn(0f, 64f)
                    output[ci + 1] = denoisedG.coerceIn(0f, 64f)
                    output[ci + 2] = denoisedB.coerceIn(0f, 64f)
                }
            }
        }
    }

    private fun luma(r: Float, g: Float, b: Float): Float =
        r * 0.2126f + g * 0.7152f + b * 0.0722f

    private fun lerp(a: Float, b: Float, t: Float): Float = a + (b - a) * t

    private fun smoothStep(edge0: Float, edge1: Float, x: Float): Float {
        val t = ((x - edge0) / max(edge1 - edge0, 1e-5f)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }
}
