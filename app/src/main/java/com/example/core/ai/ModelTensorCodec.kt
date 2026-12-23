package com.example.core.ai

import kotlin.math.exp
import kotlin.math.roundToInt

/**
 * Pure-Kotlin tensor packing/unpacking codec driven entirely by [AiModelManifestEntry].
 * Supports NHWC/NCHW layouts, RGB/BGR channel order, per-channel normalization, and
 * FLOAT32 / FLOAT16 (stored as float values at the LiteRT boundary) / INT8 / UINT8 quantization.
 */
object ModelTensorCodec {

    /**
     * Converts a `FloatRgbImage` tile (values nominally in `[0, 1]`, or scene-referred HDR
     * clamped to `[0, 1]` for standard SDR-trained models) into a flat float tensor matching
     * `entry.inputShape`, `entry.layout`, `entry.channelOrder`, and `entry.normalization`.
     *
     * When [edgePadToShape] is true (recommended for restoration/SR tiles), smaller tiles are
     * edge-clamped into the top-left corner of the fixed model input with zero resampling blur.
     * When false (recommended for segmentation), the image is bilinearly resized to the model input.
     */
    fun packImageToFloatTensor(
        src: FloatRgbImage,
        entry: AiModelManifestEntry,
        edgePadToShape: Boolean = true
    ): FloatArray {
        val dstW = entry.inputWidth
        val dstH = entry.inputHeight
        val cCount = entry.inputChannels.coerceAtLeast(3)
        val out = FloatArray(dstW * dstH * cCount)
        val norm = entry.normalization
        val range = norm.max - norm.min
        val bgr = entry.channelOrder == AiChannelOrder.BGR

        for (y in 0 until dstH) {
            for (x in 0 until dstW) {
                val (rRaw, gRaw, bRaw) = if (edgePadToShape) {
                    val sx = x.coerceIn(0, src.width - 1)
                    val sy = y.coerceIn(0, src.height - 1)
                    val si = (sy * src.width + sx) * 3
                    Triple(
                        clamp01(src.rgb[si]),
                        clamp01(src.rgb[si + 1]),
                        clamp01(src.rgb[si + 2])
                    )
                } else {
                    sampleBilinearRgb(src, x, y, dstW, dstH)
                }

                val c0 = if (bgr) bRaw else rRaw
                val c1 = gRaw
                val c2 = if (bgr) rRaw else bRaw

                val v0 = ((norm.min + c0 * range) - norm.mean[0]) / norm.std[0]
                val v1 = ((norm.min + c1 * range) - norm.mean[1]) / norm.std[1]
                val v2 = ((norm.min + c2 * range) - norm.mean[2]) / norm.std[2]

                writeChannel(out, entry.inputLayout, dstW, dstH, cCount, x, y, 0, sanitize(v0))
                writeChannel(out, entry.inputLayout, dstW, dstH, cCount, x, y, 1, sanitize(v1))
                writeChannel(out, entry.inputLayout, dstW, dstH, cCount, x, y, 2, sanitize(v2))
            }
        }
        return out
    }

    /**
     * Quantizes a float tensor into signed INT8 bytes using `entry.quantScale` / `entry.quantZeroPoint`.
     */
    fun floatToInt8(values: FloatArray, entry: AiModelManifestEntry): ByteArray {
        val invScale = 1f / entry.quantScale.coerceAtLeast(1e-6f)
        val zp = entry.quantZeroPoint
        return ByteArray(values.size) { i ->
            val q = (values[i] * invScale).roundToInt() + zp
            q.coerceIn(-128, 127).toByte()
        }
    }

    /**
     * Dequantizes signed INT8 bytes back into float tensor values.
     */
    fun int8ToFloat(values: ByteArray, entry: AiModelManifestEntry): FloatArray {
        val scale = entry.quantScale
        val zp = entry.quantZeroPoint
        return FloatArray(values.size) { i ->
            (values[i].toInt() - zp) * scale
        }
    }

    /**
     * Quantizes a float tensor into unsigned UINT8 bytes packed inside a `ByteArray`.
     */
    fun floatToUint8(values: FloatArray, entry: AiModelManifestEntry): ByteArray {
        val invScale = 1f / entry.quantScale.coerceAtLeast(1e-6f)
        val zp = entry.quantZeroPoint
        return ByteArray(values.size) { i ->
            val q = (values[i] * invScale).roundToInt() + zp
            q.coerceIn(0, 255).toByte()
        }
    }

    /**
     * Dequantizes unsigned UINT8 bytes (0..255) back into float tensor values.
     */
    fun uint8ToFloat(values: ByteArray, entry: AiModelManifestEntry): FloatArray {
        val scale = entry.quantScale
        val zp = entry.quantZeroPoint
        return FloatArray(values.size) { i ->
            ((values[i].toInt() and 0xFF) - zp) * scale
        }
    }

    /**
     * Unpacks a float output tensor back into a `FloatRgbImage` of size `targetWidth x targetHeight`.
     * Crops from top-left when [cropFromEdgePad] is true, or bilinearly resizes otherwise.
     */
    fun unpackFloatTensorToRgb(
        tensor: FloatArray,
        entry: AiModelManifestEntry,
        targetWidth: Int,
        targetHeight: Int,
        cropFromEdgePad: Boolean = true
    ): FloatRgbImage {
        val outW = entry.outputWidth
        val outH = entry.outputHeight
        val cCount = entry.outputChannels.coerceAtLeast(3)
        val norm = entry.normalization
        val range = norm.max - norm.min
        val invRange = if (range > 1e-6f) 1f / range else 1f
        val bgr = entry.channelOrder == AiChannelOrder.BGR

        val rgb = FloatArray(targetWidth * targetHeight * 3)
        for (y in 0 until targetHeight) {
            for (x in 0 until targetWidth) {
                val (raw0, raw1, raw2) = if (cropFromEdgePad) {
                    val sx = x.coerceIn(0, outW - 1)
                    val sy = y.coerceIn(0, outH - 1)
                    Triple(
                        readChannel(tensor, entry.outputLayout, outW, outH, cCount, sx, sy, 0),
                        readChannel(tensor, entry.outputLayout, outW, outH, cCount, sx, sy, 1),
                        readChannel(tensor, entry.outputLayout, outW, outH, cCount, sx, sy, 2)
                    )
                } else {
                    val fx = if (targetWidth <= 1) 0f else (x.toFloat() / (targetWidth - 1)) * (outW - 1)
                    val fy = if (targetHeight <= 1) 0f else (y.toFloat() / (targetHeight - 1)) * (outH - 1)
                    Triple(
                        sampleChannelBilinear(tensor, entry.outputLayout, outW, outH, cCount, fx, fy, 0),
                        sampleChannelBilinear(tensor, entry.outputLayout, outW, outH, cCount, fx, fy, 1),
                        sampleChannelBilinear(tensor, entry.outputLayout, outW, outH, cCount, fx, fy, 2)
                    )
                }

                val d0 = clamp01(((raw0 * norm.std[0] + norm.mean[0]) - norm.min) * invRange)
                val d1 = clamp01(((raw1 * norm.std[1] + norm.mean[1]) - norm.min) * invRange)
                val d2 = clamp01(((raw2 * norm.std[2] + norm.mean[2]) - norm.min) * invRange)

                val di = (y * targetWidth + x) * 3
                rgb[di] = if (bgr) d2 else d0
                rgb[di + 1] = d1
                rgb[di + 2] = if (bgr) d0 else d2
            }
        }
        return FloatRgbImage(targetWidth, targetHeight, rgb)
    }

    /**
     * Unpacks a segmentation output tensor (1-channel matte/logit or 2-channel [bg, fg] logits)
     * into a `[0, 1]` foreground alpha matte resized bilinearly to `targetWidth x targetHeight`.
     */
    fun unpackSegmentationAlpha(
        tensor: FloatArray,
        entry: AiModelManifestEntry,
        targetWidth: Int,
        targetHeight: Int
    ): FloatArray {
        val outW = entry.outputWidth
        val outH = entry.outputHeight
        val cCount = entry.outputChannels.coerceAtLeast(1)

        // Build normalized foreground probability map at model output resolution first.
        val rawMap = FloatArray(outW * outH)
        var minVal = Float.POSITIVE_INFINITY
        var maxVal = Float.NEGATIVE_INFINITY

        if (cCount == 1) {
            for (y in 0 until outH) {
                for (x in 0 until outW) {
                    val v = sanitize(readChannel(tensor, entry.outputLayout, outW, outH, cCount, x, y, 0))
                    rawMap[y * outW + x] = v
                    if (v < minVal) minVal = v
                    if (v > maxVal) maxVal = v
                }
            }
            val needsSigmoid = minVal < -0.05f || maxVal > 1.05f
            if (needsSigmoid) {
                for (i in rawMap.indices) {
                    rawMap[i] = sigmoid(rawMap[i])
                }
            } else {
                for (i in rawMap.indices) {
                    rawMap[i] = rawMap[i].coerceIn(0f, 1f)
                }
            }
        } else if (cCount == 2) {
            // 2-channel: treat channel 0 as background, channel 1 as foreground (2-class softmax)
            for (y in 0 until outH) {
                for (x in 0 until outW) {
                    val bg = sanitize(readChannel(tensor, entry.outputLayout, outW, outH, cCount, x, y, 0))
                    val fg = sanitize(readChannel(tensor, entry.outputLayout, outW, outH, cCount, x, y, 1))
                    rawMap[y * outW + x] = sigmoid(fg - bg)
                }
            }
        } else {
            // Multi-class (e.g., 6-class MediaPipe Selfie Multiclass): channel 0 = background, 1..N-1 = foreground.
            // Detect whether outputs are already normalized probabilities in [0, 1] or unnormalized logits.
            var looksLikeLogits = false
            for (y in 0 until outH) {
                for (x in 0 until outW) {
                    var sum = 0f
                    for (c in 0 until cCount) {
                        val v = sanitize(readChannel(tensor, entry.outputLayout, outW, outH, cCount, x, y, c))
                        if (v < -0.05f || v > 1.05f) {
                            looksLikeLogits = true
                            break
                        }
                        sum += v
                    }
                    if (!looksLikeLogits && (sum < 0.7f || sum > 1.3f)) {
                        looksLikeLogits = true
                    }
                    if (looksLikeLogits) break
                }
                if (looksLikeLogits) break
            }
            for (y in 0 until outH) {
                for (x in 0 until outW) {
                    val bgProb = if (looksLikeLogits) {
                        var maxLogit = Float.NEGATIVE_INFINITY
                        for (c in 0 until cCount) {
                            val v = sanitize(readChannel(tensor, entry.outputLayout, outW, outH, cCount, x, y, c))
                            if (v > maxLogit) maxLogit = v
                        }
                        var expSum = 0.0
                        for (c in 0 until cCount) {
                            val v = sanitize(readChannel(tensor, entry.outputLayout, outW, outH, cCount, x, y, c))
                            expSum += exp((v - maxLogit).coerceIn(-30f, 0f).toDouble())
                        }
                        val bgLogit = sanitize(readChannel(tensor, entry.outputLayout, outW, outH, cCount, x, y, 0))
                        val bgExp = exp((bgLogit - maxLogit).coerceIn(-30f, 0f).toDouble())
                        (bgExp / expSum.coerceAtLeast(1e-9)).toFloat()
                    } else {
                        sanitize(readChannel(tensor, entry.outputLayout, outW, outH, cCount, x, y, 0)).coerceIn(0f, 1f)
                    }
                    rawMap[y * outW + x] = (1f - bgProb).coerceIn(0f, 1f)
                }
            }
        }

        if (outW == targetWidth && outH == targetHeight) return rawMap

        val resized = FloatArray(targetWidth * targetHeight)
        for (y in 0 until targetHeight) {
            val fy = if (targetHeight <= 1) 0f else (y.toFloat() / (targetHeight - 1)) * (outH - 1)
            val y0 = fy.toInt().coerceIn(0, outH - 1)
            val y1 = (y0 + 1).coerceAtMost(outH - 1)
            val wy = fy - y0
            for (x in 0 until targetWidth) {
                val fx = if (targetWidth <= 1) 0f else (x.toFloat() / (targetWidth - 1)) * (outW - 1)
                val x0 = fx.toInt().coerceIn(0, outW - 1)
                val x1 = (x0 + 1).coerceAtMost(outW - 1)
                val wx = fx - x0
                val p00 = rawMap[y0 * outW + x0]
                val p10 = rawMap[y0 * outW + x1]
                val p01 = rawMap[y1 * outW + x0]
                val p11 = rawMap[y1 * outW + x1]
                val top = p00 + (p10 - p00) * wx
                val bot = p01 + (p11 - p01) * wx
                resized[y * targetWidth + x] = (top + (bot - top) * wy).coerceIn(0f, 1f)
            }
        }
        return resized
    }

    private fun sampleBilinearRgb(
        src: FloatRgbImage,
        dx: Int,
        dy: Int,
        dstW: Int,
        dstH: Int
    ): Triple<Float, Float, Float> {
        val fx = if (dstW <= 1) 0f else (dx.toFloat() / (dstW - 1)) * (src.width - 1)
        val fy = if (dstH <= 1) 0f else (dy.toFloat() / (dstH - 1)) * (src.height - 1)
        val x0 = fx.toInt().coerceIn(0, src.width - 1)
        val y0 = fy.toInt().coerceIn(0, src.height - 1)
        val x1 = (x0 + 1).coerceAtMost(src.width - 1)
        val y1 = (y0 + 1).coerceAtMost(src.height - 1)
        val wx = fx - x0
        val wy = fy - y0
        val i00 = (y0 * src.width + x0) * 3
        val i10 = (y0 * src.width + x1) * 3
        val i01 = (y1 * src.width + x0) * 3
        val i11 = (y1 * src.width + x1) * 3
        fun interp(c: Int): Float {
            val top = src.rgb[i00 + c] + (src.rgb[i10 + c] - src.rgb[i00 + c]) * wx
            val bot = src.rgb[i01 + c] + (src.rgb[i11 + c] - src.rgb[i01 + c]) * wx
            return clamp01(top + (bot - top) * wy)
        }
        return Triple(interp(0), interp(1), interp(2))
    }

    private fun sampleChannelBilinear(
        tensor: FloatArray,
        layout: AiTensorLayout,
        w: Int,
        h: Int,
        cCount: Int,
        fx: Float,
        fy: Float,
        c: Int
    ): Float {
        val x0 = fx.toInt().coerceIn(0, w - 1)
        val y0 = fy.toInt().coerceIn(0, h - 1)
        val x1 = (x0 + 1).coerceAtMost(w - 1)
        val y1 = (y0 + 1).coerceAtMost(h - 1)
        val wx = fx - x0
        val wy = fy - y0
        val v00 = readChannel(tensor, layout, w, h, cCount, x0, y0, c)
        val v10 = readChannel(tensor, layout, w, h, cCount, x1, y0, c)
        val v01 = readChannel(tensor, layout, w, h, cCount, x0, y1, c)
        val v11 = readChannel(tensor, layout, w, h, cCount, x1, y1, c)
        val top = v00 + (v10 - v00) * wx
        val bot = v01 + (v11 - v01) * wx
        return top + (bot - top) * wy
    }

    private fun writeChannel(
        buf: FloatArray,
        layout: AiTensorLayout,
        w: Int,
        h: Int,
        cCount: Int,
        x: Int,
        y: Int,
        c: Int,
        value: Float
    ) {
        val idx = when (layout) {
            AiTensorLayout.NHWC -> (y * w + x) * cCount + c
            AiTensorLayout.NCHW -> (c * h + y) * w + x
        }
        buf[idx] = value
    }

    private fun readChannel(
        buf: FloatArray,
        layout: AiTensorLayout,
        w: Int,
        h: Int,
        cCount: Int,
        x: Int,
        y: Int,
        c: Int
    ): Float {
        val idx = when (layout) {
            AiTensorLayout.NHWC -> (y * w + x) * cCount + c
            AiTensorLayout.NCHW -> (c * h + y) * w + x
        }
        return buf[idx]
    }

    private fun sigmoid(x: Float): Float {
        val clamped = x.coerceIn(-20f, 20f)
        return (1.0 / (1.0 + exp(-clamped.toDouble()))).toFloat()
    }

    private fun clamp01(v: Float): Float = if (v.isFinite()) v.coerceIn(0f, 1f) else 0f
    private fun sanitize(v: Float): Float = if (v.isFinite()) v else 0f
}
