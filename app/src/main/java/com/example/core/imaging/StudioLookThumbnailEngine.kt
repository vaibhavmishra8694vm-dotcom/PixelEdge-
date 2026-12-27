package com.example.core.imaging

import android.graphics.Bitmap
import android.util.LruCache
import com.example.core.graph.EditGraph
import com.example.core.graph.EditNodeKind
import com.example.core.graph.NodeParamValue
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Pure-Kotlin offline thumbnail & synthetic-image look evaluator with a small LRU cache.
 * Renders ~112 px previews from the user's current photo lazily without blocking the UI thread.
 */
object StudioLookThumbnailEngine {

    const val THUMB_MAX_EDGE_PX = 112
    private const val MAX_CACHE_ENTRIES = 48

    private val bitmapCache = object : LruCache<String, Bitmap>(MAX_CACHE_ENTRIES) {
        override fun sizeOf(key: String, value: Bitmap): Int = 1
    }

    private val sourceBaseCache = object : LruCache<String, ScaledSource>(4) {}

    private val HSL_BAND_LUT: IntArray = IntArray(360) { deg ->
        var bestIdx = 0
        var bestDist = Float.MAX_VALUE
        for (band in HslBand.entries) {
            val dist = ColorGradingEngine.circularHueDistanceDeg(deg.toFloat(), band.centerHueDeg)
            if (dist < bestDist) {
                bestDist = dist
                bestIdx = band.ordinal
            }
        }
        bestIdx
    }

    internal fun hslBandIndexForHue(hueDeg: Float): Int {
        val normalized = if (hueDeg.isFinite()) ((hueDeg % 360f) + 360f) % 360f else 0f
        return HSL_BAND_LUT[normalized.toInt().coerceIn(0, 359)]
    }

    data class ScaledSource(
        val width: Int,
        val height: Int,
        val pixels: IntArray
    )

    fun clearCache() {
        bitmapCache.evictAll()
        sourceBaseCache.evictAll()
    }

    fun cacheKey(
        sourceKey: String,
        lookId: String,
        strength: Float = StudioLookEngine.DEFAULT_LOOK_STRENGTH
    ): String {
        val quantizedStrength = (StudioLookEngine.clampLookStrength(strength) * 1000f).roundToInt()
        return "$sourceKey|$lookId|$quantizedStrength"
    }

    internal fun sourceKeyForBitmap(bitmap: Bitmap): String {
        val w = bitmap.width
        val h = bitmap.height
        val cfg = bitmap.config?.name ?: "null"
        val gen = bitmap.generationId
        var hash = -3750763034362895579L // FNV-1a 64-bit offset basis
        fun foldLong(v: Long) {
            hash = (hash xor v) * 1099511628211L
        }
        foldLong(w.toLong())
        foldLong(h.toLong())
        foldLong(gen.toLong())
        foldLong(cfg.hashCode().toLong())
        if (!bitmap.isRecycled && w > 0 && h > 0 && bitmap.config != Bitmap.Config.HARDWARE) {
            runCatching {
                val steps = 4
                for (sy in 0 until steps) {
                    val py = ((sy * (h - 1)) / (steps - 1).coerceAtLeast(1)).coerceIn(0, h - 1)
                    for (sx in 0 until steps) {
                        val px = ((sx * (w - 1)) / (steps - 1).coerceAtLeast(1)).coerceIn(0, w - 1)
                        foldLong(bitmap.getPixel(px, py).toLong())
                    }
                }
            }
        }
        return "${w}x${h}_${cfg}_g${gen}_${java.lang.Long.toHexString(hash)}"
    }

    fun getCachedThumbnail(
        sourceBitmap: Bitmap,
        lookId: String,
        strength: Float = StudioLookEngine.DEFAULT_LOOK_STRENGTH
    ): Bitmap? {
        if (sourceBitmap.isRecycled || sourceBitmap.width <= 0 || sourceBitmap.height <= 0) return null
        return bitmapCache.get(cacheKey(sourceKeyForBitmap(sourceBitmap), lookId, strength))
            ?.takeIf { !it.isRecycled }
    }

    suspend fun renderThumbnail(
        sourceBitmap: Bitmap,
        look: StudioLookPreset,
        strength: Float = StudioLookEngine.DEFAULT_LOOK_STRENGTH
    ): Bitmap? {
        if (sourceBitmap.isRecycled || sourceBitmap.width <= 0 || sourceBitmap.height <= 0) return null
        val srcKey = sourceKeyForBitmap(sourceBitmap)
        val key = cacheKey(srcKey, look.id, strength)
        bitmapCache.get(key)?.takeIf { !it.isRecycled }?.let { return it }

        currentCoroutineContext().ensureActive()
        val base = getOrBuildScaledSource(sourceBitmap, srcKey) ?: return null
        currentCoroutineContext().ensureActive()
        val outPixels = evaluatePixels(
            srcPixels = base.pixels,
            width = base.width,
            height = base.height,
            look = look,
            strength = strength
        )
        currentCoroutineContext().ensureActive()
        val bmp = Bitmap.createBitmap(outPixels, base.width, base.height, Bitmap.Config.ARGB_8888)
        return try {
            bitmapCache.put(key, bmp)
            bmp
        } catch (t: Throwable) {
            if (!bmp.isRecycled) bmp.recycle()
            throw t
        }
    }

    private fun getOrBuildScaledSource(sourceBitmap: Bitmap, srcKey: String): ScaledSource? {
        sourceBaseCache.get(srcKey)?.let { return it }
        if (sourceBitmap.isRecycled) return null
        val w = sourceBitmap.width
        val h = sourceBitmap.height
        val scale = (THUMB_MAX_EDGE_PX.toFloat() / max(w, h).toFloat()).coerceAtMost(1f)
        val tw = (w * scale).roundToInt().coerceAtLeast(16)
        val th = (h * scale).roundToInt().coerceAtLeast(16)
        var copy: Bitmap? = null
        val scaled = try {
            val working = if (tw == w && th == h) {
                sourceBitmap
            } else {
                Bitmap.createScaledBitmap(sourceBitmap, tw, th, true)
            }
            copy = working
            val pixels = IntArray(tw * th)
            working.getPixels(pixels, 0, tw, 0, 0, tw, th)
            ScaledSource(tw, th, pixels)
        } catch (_: Throwable) {
            null
        } finally {
            if (copy != null && copy !== sourceBitmap && !copy.isRecycled) {
                copy.recycle()
            }
        } ?: return null
        sourceBaseCache.put(srcKey, scaled)
        return scaled
    }

    /**
     * Pure-Kotlin evaluator applying a [StudioLookPreset]'s tone, WB, curve, color-grade,
     * HSL, dehaze, and vignette parameters onto ARGB_8888 pixels. Used both for lazy UI
     * thumbnails and headless JVM validation tests.
     */
    fun evaluatePixels(
        srcPixels: IntArray,
        width: Int,
        height: Int,
        look: StudioLookPreset,
        strength: Float = StudioLookEngine.DEFAULT_LOOK_STRENGTH
    ): IntArray {
        val s = StudioLookEngine.clampLookStrength(strength)
        if (s <= 0.0005f || srcPixels.isEmpty()) {
            return srcPixels.copyOf()
        }

        val expParams = scaledParamsFor(look, EditNodeKind.EXPOSURE_TONE, s)
        val wbParams = scaledParamsFor(look, EditNodeKind.WHITE_BALANCE, s)
        val curveParams = scaledParamsFor(look, EditNodeKind.CURVE, s)
        val cgParams = scaledParamsFor(look, EditNodeKind.COLOR_GRADE_LUT, s)
        val hslParams = scaledParamsFor(look, EditNodeKind.HSL_MIXER, s)
        val dehazeParams = scaledParamsFor(look, EditNodeKind.DEHAZE, s)
        val vigParams = scaledParamsFor(look, EditNodeKind.VIGNETTE_OPTICS, s)

        val ev = expParams.f(EditGraph.PARAM_EXPOSURE_EV)
        val evMul = 2f.pow(ev.coerceIn(-4f, 4f))
        val contrast = expParams.f(EditGraph.PARAM_CONTRAST)
        val highlights = expParams.f(EditGraph.PARAM_HIGHLIGHTS)
        val shadows = expParams.f(EditGraph.PARAM_SHADOWS)
        val whites = expParams.f(EditGraph.PARAM_WHITES)
        val blacks = expParams.f(EditGraph.PARAM_BLACKS)

        val temp = wbParams.f(EditGraph.PARAM_TEMPERATURE)
        val tint = wbParams.f(EditGraph.PARAM_TINT)
        val dehaze = dehazeParams.f(EditGraph.PARAM_DEHAZE_STRENGTH)

        val sat = cgParams.f(EditGraph.PARAM_SATURATION)
        val vib = cgParams.f(EditGraph.PARAM_VIBRANCE)
        val shTint = ColorGradingEngine.computeWheelTintRgb(
            cgParams.f(EditGraph.PARAM_GRADE_SHADOW_HUE),
            cgParams.f(EditGraph.PARAM_GRADE_SHADOW_SAT)
        )
        val mdTint = ColorGradingEngine.computeWheelTintRgb(
            cgParams.f(EditGraph.PARAM_GRADE_MID_HUE),
            cgParams.f(EditGraph.PARAM_GRADE_MID_SAT)
        )
        val hiTint = ColorGradingEngine.computeWheelTintRgb(
            cgParams.f(EditGraph.PARAM_GRADE_HIGH_HUE),
            cgParams.f(EditGraph.PARAM_GRADE_HIGH_SAT)
        )
        val balance = cgParams.f(EditGraph.PARAM_GRADE_BALANCE)

        val vigAmt = vigParams.f(EditGraph.PARAM_VIGNETTE_AMOUNT)
        val vigFeather = vigParams.f(EditGraph.PARAM_VIGNETTE_FEATHER, 0.7f).coerceIn(0.1f, 1f)

        val masterLut = buildCurveLut(curveParams, EditGraph.PARAM_CURVE_MASTER)
        val redLut = buildCurveLut(curveParams, EditGraph.PARAM_CURVE_RED)
        val greenLut = buildCurveLut(curveParams, EditGraph.PARAM_CURVE_GREEN)
        val blueLut = buildCurveLut(curveParams, EditGraph.PARAM_CURVE_BLUE)

        val hslVals = (hslParams?.get(EditGraph.PARAM_HSL_BANDS) as? NodeParamValue.FloatListValue)?.values
        val hasHsl = hslVals != null && hslVals.size >= 24 && hslVals.any { abs(it) > 0.001f }

        val out = IntArray(srcPixels.size)
        val invW = if (width > 1) 1f / (width - 1) else 1f
        val invH = if (height > 1) 1f / (height - 1) else 1f

        for (y in 0 until height) {
            val ny = y * invH * 2f - 1f
            val rowOff = y * width
            for (x in 0 until width) {
                val argb = srcPixels[rowOff + x]
                val a = argb and (0xFF shl 24)
                var r = ((argb ushr 16) and 0xFF) / 255f
                var g = ((argb ushr 8) and 0xFF) / 255f
                var b = (argb and 0xFF) / 255f

                // Exposure & WB
                r *= evMul * (1f + temp * 0.24f + tint * 0.08f)
                g *= evMul * (1f - tint * 0.14f)
                b *= evMul * (1f - temp * 0.24f + tint * 0.08f)

                // Tone shaping
                val lum = (0.2126f * r + 0.7152f * g + 0.0722f * b).coerceIn(0f, 1f)
                val shMask = (1f - lum) * (1f - lum)
                val hiMask = lum * lum
                val toneShift = shadows * 0.22f * shMask +
                    highlights * 0.22f * hiMask +
                    blacks * 0.16f * shMask * shMask +
                    whites * 0.16f * hiMask * hiMask +
                    dehaze * (lum - 0.5f) * 0.26f
                val contrastFactor = (1f + contrast * 0.55f).coerceIn(0.45f, 1.85f)
                r = (((r + toneShift) - 0.5f) * contrastFactor + 0.5f).coerceIn(0f, 1f)
                g = (((g + toneShift) - 0.5f) * contrastFactor + 0.5f).coerceIn(0f, 1f)
                b = (((b + toneShift) - 0.5f) * contrastFactor + 0.5f).coerceIn(0f, 1f)

                // Curves
                if (masterLut != null) {
                    r = sampleLut(masterLut, r)
                    g = sampleLut(masterLut, g)
                    b = sampleLut(masterLut, b)
                }
                if (redLut != null) r = sampleLut(redLut, r)
                if (greenLut != null) g = sampleLut(greenLut, g)
                if (blueLut != null) b = sampleLut(blueLut, b)

                // HSL mixer
                if (hasHsl && hslVals != null) {
                    val mx = max(r, max(g, b))
                    val mn = min(r, min(g, b))
                    val d = mx - mn
                    if (d > 0.005f) {
                        var hDeg = when (mx) {
                            r -> ((g - b) / d) % 6f
                            g -> ((b - r) / d) + 2f
                            else -> ((r - g) / d) + 4f
                        } * 60f
                        if (hDeg < 0f) hDeg += 360f
                        val bandIdx = hslBandIndexForHue(hDeg)
                        val bH = hslVals[bandIdx * 3]
                        val bS = hslVals[bandIdx * 3 + 1]
                        val bL = hslVals[bandIdx * 3 + 2]
                        val curLum = (r + g + b) / 3f
                        val satScale = (1f + bS * 0.75f).coerceIn(0f, 2f)
                        r = curLum + (r - curLum) * satScale
                        g = curLum + (g - curLum) * satScale
                        b = curLum + (b - curLum) * satScale
                        val lShift = bL * 0.14f
                        r += lShift + bH * 0.06f
                        g += lShift
                        b += lShift - bH * 0.06f
                    }
                }

                // Saturation & vibrance
                val luma2 = (0.2126f * r + 0.7152f * g + 0.0722f * b).coerceIn(0f, 1f)
                val chroma = max(r, max(g, b)) - min(r, min(g, b))
                val vibBoost = vib * (1f - chroma.coerceIn(0f, 1f)) * 0.6f
                val satScale = (1f + sat + vibBoost).coerceIn(0f, 2.2f)
                r = luma2 + (r - luma2) * satScale
                g = luma2 + (g - luma2) * satScale
                b = luma2 + (b - luma2) * satScale

                // 3-way color grading wheels
                val balLum = (luma2 + balance * 0.25f).coerceIn(0f, 1f)
                val sw = (1f - balLum) * (1f - balLum)
                val hw = balLum * balLum
                val mw = (1f - sw - hw).coerceAtLeast(0f)
                r += (shTint[0] * sw + mdTint[0] * mw + hiTint[0] * hw) * 0.65f
                g += (shTint[1] * sw + mdTint[1] * mw + hiTint[1] * hw) * 0.65f
                b += (shTint[2] * sw + mdTint[2] * mw + hiTint[2] * hw) * 0.65f

                // Vignette
                if (abs(vigAmt) > 0.002f) {
                    val nx = x * invW * 2f - 1f
                    val dist = kotlin.math.sqrt(nx * nx + ny * ny) / 1.4142f
                    val t = ((dist - 0.35f) / vigFeather).coerceIn(0f, 1f)
                    val vm = 1f + vigAmt * 0.6f * (t * t)
                    r *= vm
                    g *= vm
                    b *= vm
                }

                val ri = if (r.isFinite()) (r.coerceIn(0f, 1f) * 255f).roundToInt() else 0
                val gi = if (g.isFinite()) (g.coerceIn(0f, 1f) * 255f).roundToInt() else 0
                val bi = if (b.isFinite()) (b.coerceIn(0f, 1f) * 255f).roundToInt() else 0
                out[rowOff + x] = a or (ri shl 16) or (gi shl 8) or bi
            }
        }
        return out
    }

    private fun scaledParamsFor(
        look: StudioLookPreset,
        kind: EditNodeKind,
        strength: Float
    ): Map<String, NodeParamValue>? {
        val recipe = look.nodeRecipes[kind] ?: return null
        val baseline = EditGraph.defaultNodeForKind(kind, com.example.core.graph.EditNodeId("thumb_${kind.name}"))
        return StudioLookEngine.scaleNodeParameters(kind, baseline.parameters, recipe, strength)
    }

    private fun Map<String, NodeParamValue>?.f(key: String, default: Float = 0f): Float {
        if (this == null) return default
        val v = (this[key] as? NodeParamValue.FloatValue)?.value ?: return default
        return if (v.isFinite()) v else default
    }

    private fun buildCurveLut(params: Map<String, NodeParamValue>?, key: String): FloatArray? {
        val raw = (params?.get(key) as? NodeParamValue.FloatListValue)?.values ?: return null
        if (raw.size < 4) return null
        val pts = ToneCurveEngine.sanitizePoints(ToneCurveEngine.decodePoints(raw))
        val isIdentity = pts.all { abs(it.y - it.x) < 0.002f }
        if (isIdentity) return null
        val spline = ToneCurveEngine.buildSpline(pts)
        val lut = FloatArray(256)
        for (i in 0 until 256) {
            val x = i / 255f
            lut[i] = spline.evaluate(x).coerceIn(0f, 1f)
        }
        return lut
    }

    private fun sampleLut(lut: FloatArray, x: Float): Float {
        val pos = x.coerceIn(0f, 1f) * 255f
        val lo = pos.toInt().coerceIn(0, 255)
        val hi = (lo + 1).coerceIn(0, 255)
        val frac = pos - lo
        return lut[lo] + (lut[hi] - lut[lo]) * frac
    }
}
