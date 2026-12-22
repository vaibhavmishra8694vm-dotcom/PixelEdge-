package com.example.core.imaging

import android.graphics.Bitmap
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Pure-Kotlin 4-channel RGBA portrait mask rasterizer and reference retouch evaluator.
 *
 * Mask channels (normalized `[0, 1]`):
 *   - `R` = skin mask (face oval minus eyes/eyebrows/lips, soft feathered boundary)
 *   - `G` = eye mask (left + right eye contours)
 *   - `B` = teeth/mouth mask (interior mouth cavity; gated by low-sat bright pixel test at eval)
 *   - `A` = face-light mask (soft radial ellipse centered on face)
 *
 * Shared deterministically across live GLSL preview (`GL_TEXTURE3`), tiled full-res export,
 * and pure-JVM unit tests (matching `applyPortraitRetouch` in `StudioShaders.kt`).
 */
object PortraitRetouchEngine {

    const val DEFAULT_MASK_DIM = 256
    private const val MAX_CACHE_ENTRIES = 6

    // Hard safety clamps matching GLSL so eyes/teeth never clip or look neon.
    const val MAX_EYE_BRIGHTEN_GAIN = 1.48f
    const val MAX_TEETH_WHITEN_GAIN = 1.38f
    const val MAX_FACE_LIGHT_EV = 0.55f

    /**
     * Rasterized 4-channel RGBA mask buffer in row-major `[0, height) x [0, width)`.
     * Layout: `data[(y * width + x) * 4 + c]` where `c = 0:skin, 1:eye, 2:teeth, 3:faceLight`.
     */
    class PortraitMaskBuffer(
        val width: Int,
        val height: Int,
        val data: FloatArray
    ) {
        fun sampleChannel(u: Float, v: Float, channel: Int): Float {
            val cu = u.coerceIn(0f, 1f)
            val cv = v.coerceIn(0f, 1f)
            val fx = cu * (width - 1).coerceAtLeast(1)
            val fy = cv * (height - 1).coerceAtLeast(1)
            val x0 = fx.toInt().coerceIn(0, width - 1)
            val y0 = fy.toInt().coerceIn(0, height - 1)
            val x1 = (x0 + 1).coerceIn(0, width - 1)
            val y1 = (y0 + 1).coerceIn(0, height - 1)
            val tx = fx - x0
            val ty = fy - y0
            val c00 = data[(y0 * width + x0) * 4 + channel]
            val c10 = data[(y0 * width + x1) * 4 + channel]
            val c01 = data[(y1 * width + x0) * 4 + channel]
            val c11 = data[(y1 * width + x1) * 4 + channel]
            val top = c00 + (c10 - c00) * tx
            val bot = c01 + (c11 - c01) * tx
            return (top + (bot - top) * ty).coerceIn(0f, 1f)
        }

        fun toRgbaBytes(): ByteArray {
            val out = ByteArray(width * height * 4)
            for (i in data.indices) {
                out[i] = (data[i].coerceIn(0f, 1f) * 255f).roundToInt().coerceIn(0, 255).toByte()
            }
            return out
        }

        fun toArgbIntArray(): IntArray {
            val px = IntArray(width * height)
            for (i in 0 until width * height) {
                val base = i * 4
                val r = (data[base].coerceIn(0f, 1f) * 255f).roundToInt().coerceIn(0, 255)
                val g = (data[base + 1].coerceIn(0f, 1f) * 255f).roundToInt().coerceIn(0, 255)
                val b = (data[base + 2].coerceIn(0f, 1f) * 255f).roundToInt().coerceIn(0, 255)
                val a = (data[base + 3].coerceIn(0f, 1f) * 255f).roundToInt().coerceIn(0, 255)
                px[i] = (a shl 24) or (r shl 16) or (g shl 8) or b
            }
            return px
        }
    }

    /** Small synchronized LRU cache so preview & tiled export share rasterized masks. */
    private val maskCache = object : LinkedHashMap<String, PortraitMaskBuffer>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, PortraitMaskBuffer>?): Boolean =
            size > MAX_CACHE_ENTRIES
    }

    /** Clears cached masks (e.g. on memory trim). */
    fun clearCache() {
        synchronized(maskCache) { maskCache.clear() }
    }

    /** Returns an Android ARGB_8888 Bitmap encoding `(R=skin, G=eyes, B=teeth, A=faceLight)`. */
    fun getOrBuildMaskBitmap(
        params: PortraitRetouchParams,
        fullWidth: Int,
        fullHeight: Int,
        maxDim: Int = DEFAULT_MASK_DIM
    ): Bitmap? {
        val regions = params.activeRegions()
        if (regions.isEmpty()) return null
        val asp = fullWidth.coerceAtLeast(1).toFloat() / fullHeight.coerceAtLeast(1).toFloat()
        val w = if (asp >= 1f) maxDim else (maxDim * asp).roundToInt().coerceAtLeast(64)
        val h = if (asp >= 1f) (maxDim / asp).roundToInt().coerceAtLeast(64) else maxDim
        val key = "${PortraitRetouchParams.maskKey(params.maskGeometryFingerprint())}:${w}x$h"
        val buffer = synchronized(maskCache) { maskCache[key] } ?: rasterizeMasks(
            regions = regions,
            width = w,
            height = h,
            guideLuma = null
        ).also { built ->
            synchronized(maskCache) { maskCache[key] = built }
        }
        val argb = buffer.toArgbIntArray()
        return Bitmap.createBitmap(argb, w, h, Bitmap.Config.ARGB_8888)
    }

    /**
     * Rasterizes 4-channel portrait masks from normalized face contours (or fallback ellipse).
     * When [guideLuma] is provided (`width * height` perceptual luma in `[0, 1]`), the skin mask
     * edge is refined using [MaskRefinementEngine.evaluateRefinementAt] to hug face boundaries.
     */
    fun rasterizeMasks(
        regions: List<PortraitFaceRegion>,
        width: Int,
        height: Int,
        guideLuma: FloatArray? = null
    ): PortraitMaskBuffer {
        val w = width.coerceAtLeast(8)
        val h = height.coerceAtLeast(8)
        val data = FloatArray(w * h * 4)
        if (regions.isEmpty()) return PortraitMaskBuffer(w, h, data)

        val rawSkin = FloatArray(w * h)
        for (region in regions) {
            val oval = if (region.faceOval.size >= 3) region.faceOval else buildBoundsOval(region.bounds)
            val mouth = if (region.mouthCavity.size >= 3) region.mouthCavity else region.outerLips
            val outerMouth = if (region.outerLips.size >= 3) region.outerLips else mouth

            val rad = region.headEulerZDeg * Math.PI / 180.0
            val cosR = cos(-rad).toFloat()
            val sinR = sin(-rad).toFloat()
            val cx = region.bounds.centerX
            val cy = region.bounds.centerY
            val rx = max(region.bounds.width * 0.52f, 0.02f)
            val ry = max(region.bounds.height * 0.58f, 0.02f)

            val xStart = ((region.bounds.left - 0.14f).coerceIn(0f, 1f) * (w - 1)).toInt()
            val xEnd = ((region.bounds.right + 0.14f).coerceIn(0f, 1f) * (w - 1)).toInt()
            val yStart = ((region.bounds.top - 0.14f).coerceIn(0f, 1f) * (h - 1)).toInt()
            val yEnd = ((region.bounds.bottom + 0.14f).coerceIn(0f, 1f) * (h - 1)).toInt()

            for (y in yStart..yEnd) {
                val v = y.toFloat() / (h - 1).coerceAtLeast(1)
                for (x in xStart..xEnd) {
                    val u = x.toFloat() / (w - 1).coerceAtLeast(1)
                    val idx = y * w + x

                    // Soft radial ellipse for face-light channel (A)
                    val dx = u - cx
                    val dy = v - cy
                    val lx = dx * cosR - dy * sinR
                    val ly = dx * sinR + dy * cosR
                    val ed = hypot(lx / rx, ly / ry)
                    if (ed < 1.25f) {
                        val lightW = smoothFalloff(ed, 0.25f, 1.25f)
                        if (lightW > data[idx * 4 + 3]) data[idx * 4 + 3] = lightW
                    }

                    // Eye contours (G)
                    val inLeftEye = region.leftEye.size >= 3 && pointInPolygon(u, v, region.leftEye)
                    val inRightEye = region.rightEye.size >= 3 && pointInPolygon(u, v, region.rightEye)
                    if (inLeftEye || inRightEye) {
                        data[idx * 4 + 1] = 1f
                    }

                    // Mouth / teeth region (B)
                    val inMouth = mouth.size >= 3 && pointInPolygon(u, v, mouth)
                    if (inMouth) {
                        data[idx * 4 + 2] = 1f
                    }

                    // Skin mask (R): face oval minus eyes, brows, and outer lips
                    val inOval = pointInPolygon(u, v, oval)
                    if (inOval) {
                        val inBrow = (region.leftEyebrow.size >= 3 && pointInPolygon(u, v, region.leftEyebrow)) ||
                            (region.rightEyebrow.size >= 3 && pointInPolygon(u, v, region.rightEyebrow))
                        val inLips = outerMouth.size >= 3 && pointInPolygon(u, v, outerMouth)
                        if (!inLeftEye && !inRightEye && !inBrow && !inLips && !inMouth) {
                            rawSkin[idx] = 1f
                        }
                    }
                }
            }
        }

        // Feather skin, eyes, teeth slightly (radius proportional to mask size).
        val skinBlur = boxBlurSeparable(rawSkin, w, h, radius = max(1, (min(w, h) / 110)))
        val eyeRaw = FloatArray(w * h) { data[it * 4 + 1] }
        val teethRaw = FloatArray(w * h) { data[it * 4 + 2] }
        val eyeSoft = boxBlurSeparable(eyeRaw, w, h, radius = 1)
        val teethSoft = boxBlurSeparable(teethRaw, w, h, radius = 1)

        val refineParams = MaskRefinementParams(edgeSnap = 0.55f, featherRadius = 0.25f, shiftEdge = 0f, density = 1f)
        val useRefine = guideLuma != null && guideLuma.size == w * h
        val nbMask = if (useRefine) FloatArray(8) else FloatArray(0)
        val nbLuma = if (useRefine) FloatArray(8) else FloatArray(0)

        for (y in 0 until h) {
            for (x in 0 until w) {
                val idx = y * w + x
                var s = skinBlur[idx]
                if (useRefine && s > 0.01f && s < 0.99f) {
                    var n = 0
                    for (dy in -1..1) {
                        for (dx in -1..1) {
                            if (dx == 0 && dy == 0) continue
                            val nx = (x + dx).coerceIn(0, w - 1)
                            val ny = (y + dy).coerceIn(0, h - 1)
                            val nIdx = ny * w + nx
                            nbMask[n] = skinBlur[nIdx]
                            nbLuma[n] = guideLuma[nIdx]
                            n++
                        }
                    }
                    s = MaskRefinementEngine.evaluateRefinementAt(
                        centerMask = s,
                        centerPerceptualLuma = guideLuma[idx],
                        neighborMasks = nbMask,
                        neighborPerceptualLumas = nbLuma,
                        params = refineParams
                    )
                }
                data[idx * 4] = s.coerceIn(0f, 1f)
                data[idx * 4 + 1] = eyeSoft[idx].coerceIn(0f, 1f)
                data[idx * 4 + 2] = teethSoft[idx].coerceIn(0f, 1f)
            }
        }
        return PortraitMaskBuffer(w, h, data)
    }

    /** Matches GLSL `portraitSkinLikelihood`. */
    fun skinLikelihood(r: Float, g: Float, b: Float): Float {
        val maxC = max(r, max(g, b))
        val minC = min(r, min(g, b))
        if (maxC < 0.01f) return 0f
        val chroma = (maxC - minC) / maxC
        val rg = smoothstep(-0.02f, 0.08f, r - g)
        val gb = smoothstep(-0.02f, 0.09f, g - b)
        val rb = smoothstep(0.02f, 0.24f, r - b)
        val cLo = smoothstep(0.05f, 0.20f, chroma)
        val cHi = 1f - smoothstep(0.66f, 0.90f, chroma)
        return (rg * gb * rb * cLo * cHi).coerceIn(0f, 1f)
    }

    /** Matches GLSL `portraitTeethLikelihood` (low saturation + relatively bright inside lips). */
    fun teethLikelihood(r: Float, g: Float, b: Float): Float {
        val lum = luma(r, g, b)
        val maxC = max(r, max(g, b))
        val minC = min(r, min(g, b))
        val sat = if (maxC > 1e-4f) (maxC - minC) / maxC else 0f
        val brightW = smoothstep(0.06f, 0.26f, lum)
        val lowSatW = 1f - smoothstep(0.24f, 0.56f, sat)
        // Reject strong red lip pixels even when slightly bright
        val notLipRed = 1f - smoothstep(0.14f, 0.34f, r - g)
        return (brightW * lowSatW * notLipRed).coerceIn(0f, 1f)
    }

    /**
     * Exact pure-Kotlin reference evaluation of a single pixel matching GLSL `applyPortraitRetouch`.
     * All operations are linear scene-referred RGB.
     */
    fun applyPixelReference(
        r: Float,
        g: Float,
        b: Float,
        smoothR: Float,
        smoothG: Float,
        smoothB: Float,
        eyeBlurLuma: Float,
        skinMask: Float,
        eyeMask: Float,
        teethMask: Float,
        faceLightMask: Float,
        params: PortraitRetouchParams
    ): FloatArray {
        val p = params.sanitized()
        if (!p.hasEffect()) return floatArrayOf(r, g, b)

        var or = max(r, 0f)
        var og = max(g, 0f)
        var ob = max(b, 0f)
        val mSkin = skinMask.coerceIn(0f, 1f)
        val mEye = eyeMask.coerceIn(0f, 1f)
        val mTeeth = teethMask.coerceIn(0f, 1f)
        val mLight = faceLightMask.coerceIn(0f, 1f)

        // 1) Frequency-separation skin smoothing + texture preservation (strictly inside skin mask)
        if (p.skinSmoothing > 0.0005f && mSkin > 0.001f) {
            val gate = mSkin * (0.35f + 0.65f * skinLikelihood(or, og, ob))
            val lowR = max(smoothR, 0f)
            val lowG = max(smoothG, 0f)
            val lowB = max(smoothB, 0f)
            val highR = or - lowR
            val highG = og - lowG
            val highB = ob - lowB
            val keep = p.textureKeep.coerceIn(0f, 1f)
            val smoothedR = max(lowR + highR * keep, 0f)
            val smoothedG = max(lowG + highG * keep, 0f)
            val smoothedB = max(lowB + highB * keep, 0f)
            val mixAmt = (p.skinSmoothing * 0.85f * gate).coerceIn(0f, 1f)
            or += (smoothedR - or) * mixAmt
            og += (smoothedG - og) * mixAmt
            ob += (smoothedB - ob) * mixAmt
        }

        // 2) Skin tone warmth / coolness (inside skin mask)
        if (abs(p.skinTone) > 0.0005f && mSkin > 0.001f) {
            val t = p.skinTone * 0.16f * mSkin
            or *= 2.0.pow(t.toDouble()).toFloat()
            og *= 2.0.pow((t * 0.18f).toDouble()).toFloat()
            ob *= 2.0.pow((-t * 0.90f).toDouble()).toFloat()
        }

        // 3) Face light (soft radial ellipse lift, clamped so highlights stay clean)
        if (abs(p.faceLight) > 0.0005f && mLight > 0.001f) {
            val ev = (p.faceLight * MAX_FACE_LIGHT_EV * mLight).coerceIn(-0.4f, MAX_FACE_LIGHT_EV)
            val gain = 2.0.pow(ev.toDouble()).toFloat()
            val curL = luma(or, og, ob)
            val rolloff = 1f - smoothstep(0.65f, 1.0f, curL) * 0.55f
            val effGain = 1f + (gain - 1f) * rolloff
            or *= effGain
            og *= effGain
            ob *= effGain
        }

        // 4) Eye clarity (micro-contrast) + clamped eye brighten
        if ((p.eyeClarity > 0.0005f || p.eyeBrighten > 0.0005f) && mEye > 0.001f) {
            val baseL = max(luma(or, og, ob), 1e-5f)
            if (p.eyeClarity > 0.0005f) {
                val baseP = baseL.toDouble().pow(0.45).toFloat()
                val detail = baseP - eyeBlurLuma
                val soft = (detail / (1f + abs(detail) * 2.5f)).coerceIn(-0.08f, 0.08f)
                val targetP = max(baseP + soft * p.eyeClarity * 1.15f * mEye, 1e-5f)
                val cGain = (targetP / baseP).toDouble().pow(2.2222).toFloat().coerceIn(0.65f, 1.65f)
                or *= cGain
                og *= cGain
                ob *= cGain
            }
            if (p.eyeBrighten > 0.0005f) {
                val curL = luma(or, og, ob)
                val highlightProtect = 1f - smoothstep(0.58f, 0.96f, curL) * 0.78f
                val bGain = (1f + p.eyeBrighten * 0.42f * mEye * highlightProtect).coerceAtMost(MAX_EYE_BRIGHTEN_GAIN)
                or = min(or * bGain, 0.98f)
                og = min(og * bGain, 0.98f)
                ob = min(ob * bGain, 0.98f)
            }
        }

        // 5) Teeth whitening (desaturate yellow cast + clamped lift strictly inside bright low-sat teeth)
        if (p.teethWhitening > 0.0005f && mTeeth > 0.001f) {
            val tGate = mTeeth * teethLikelihood(or, og, ob)
            if (tGate > 0.001f) {
                val amt = (p.teethWhitening * tGate).coerceIn(0f, 1f)
                val lum = luma(or, og, ob)
                val desat = (0.48f * amt).coerceIn(0f, 0.6f)
                or += (lum - or) * desat
                og += (lum - og) * desat
                ob += (lum - ob) * desat
                val highlightProtect = 1f - smoothstep(0.62f, 0.96f, lum) * 0.80f
                val gain = (1f + 0.30f * amt * highlightProtect).coerceAtMost(MAX_TEETH_WHITEN_GAIN)
                // Slight cool shift removes yellow cast naturally without clipping blue
                or = min(or * gain, 0.97f)
                og = min(og * gain, 0.97f)
                ob = min(ob * gain * (1f + 0.04f * amt * highlightProtect), 0.97f)
            }
        }

        return floatArrayOf(max(or, 0f), max(og, 0f), max(ob, 0f))
    }

    /**
     * Tile-boundary exact reference evaluator over a full linear RGB image (`FloatArray` of `w*h*3`)
     * for unit testing tile equivalence and smoothing/clamping invariants.
     */
    fun evalRegionReference(
        fullRgb: FloatArray,
        fullWidth: Int,
        fullHeight: Int,
        tileLeft: Int,
        tileTop: Int,
        tileWidth: Int,
        tileHeight: Int,
        mask: PortraitMaskBuffer,
        params: PortraitRetouchParams
    ): FloatArray {
        val out = FloatArray(tileWidth * tileHeight * 3)
        val p = params.sanitized()
        if (!p.hasEffect()) {
            for (ty in 0 until tileHeight) {
                val fy = (tileTop + ty).coerceIn(0, fullHeight - 1)
                for (tx in 0 until tileWidth) {
                    val fx = (tileLeft + tx).coerceIn(0, fullWidth - 1)
                    val s = (fy * fullWidth + fx) * 3
                    val d = (ty * tileWidth + tx) * 3
                    out[d] = fullRgb[s]
                    out[d + 1] = fullRgb[s + 1]
                    out[d + 2] = fullRgb[s + 2]
                }
            }
            return out
        }

        val sigmaColor = 0.085f
        val inv2Sig2 = 1f / (2f * sigmaColor * sigmaColor)
        val offsets = arrayOf(
            intArrayOf(-1, 0), intArrayOf(1, 0), intArrayOf(0, -1), intArrayOf(0, 1),
            intArrayOf(-1, -1), intArrayOf(1, -1), intArrayOf(-1, 1), intArrayOf(1, 1),
            intArrayOf(-2, 0), intArrayOf(2, 0), intArrayOf(0, -2), intArrayOf(0, 2)
        )

        for (ty in 0 until tileHeight) {
            val fy = (tileTop + ty).coerceIn(0, fullHeight - 1)
            val v = fy.toFloat() / (fullHeight - 1).coerceAtLeast(1)
            for (tx in 0 until tileWidth) {
                val fx = (tileLeft + tx).coerceIn(0, fullWidth - 1)
                val u = fx.toFloat() / (fullWidth - 1).coerceAtLeast(1)
                val s = (fy * fullWidth + fx) * 3
                val cr = fullRgb[s]
                val cg = fullRgb[s + 1]
                val cb = fullRgb[s + 2]
                val cL = luma(cr, cg, cb)

                // Edge-preserving bilateral neighborhood mean
                var wSum = 1f
                var rSum = cr
                var gSum = cg
                var bSum = cb
                var eyeLSum = 0f
                var eyeCount = 0
                for (i in offsets.indices) {
                    val nx = (fx + offsets[i][0]).coerceIn(0, fullWidth - 1)
                    val ny = (fy + offsets[i][1]).coerceIn(0, fullHeight - 1)
                    val ns = (ny * fullWidth + nx) * 3
                    val nr = fullRgb[ns]
                    val ng = fullRgb[ns + 1]
                    val nb = fullRgb[ns + 2]
                    val nL = luma(nr, ng, nb)
                    val dL = nL - cL
                    val w = exp(-dL * dL * inv2Sig2)
                    wSum += w
                    rSum += nr * w
                    gSum += ng * w
                    bSum += nb * w
                    if (i < 8) {
                        eyeLSum += max(nL, 1e-6f).toDouble().pow(0.45).toFloat()
                        eyeCount++
                    }
                }
                val smR = rSum / wSum
                val smG = gSum / wSum
                val smB = bSum / wSum
                val eyeBlur = if (eyeCount > 0) eyeLSum / eyeCount else max(cL, 1e-6f).toDouble().pow(0.45).toFloat()

                val mSkin = mask.sampleChannel(u, v, 0)
                val mEye = mask.sampleChannel(u, v, 1)
                val mTeeth = mask.sampleChannel(u, v, 2)
                val mLight = mask.sampleChannel(u, v, 3)

                val res = applyPixelReference(
                    r = cr, g = cg, b = cb,
                    smoothR = smR, smoothG = smG, smoothB = smB,
                    eyeBlurLuma = eyeBlur,
                    skinMask = mSkin, eyeMask = mEye, teethMask = mTeeth, faceLightMask = mLight,
                    params = p
                )
                val d = (ty * tileWidth + tx) * 3
                out[d] = res[0]
                out[d + 1] = res[1]
                out[d + 2] = res[2]
            }
        }
        return out
    }

    private fun buildBoundsOval(bounds: NormRect): List<NormPoint> = List(20) { i ->
        val a = (i.toFloat() / 20f) * (2f * Math.PI.toFloat())
        NormPoint(
            x = (bounds.centerX + cos(a) * bounds.width * 0.48f).coerceIn(0f, 1f),
            y = (bounds.centerY + sin(a) * bounds.height * 0.50f).coerceIn(0f, 1f)
        )
    }

    private fun pointInPolygon(x: Float, y: Float, poly: List<NormPoint>): Boolean {
        var inside = false
        var j = poly.lastIndex
        for (i in poly.indices) {
            val pi = poly[i]
            val pj = poly[j]
            val intersects = ((pi.y > y) != (pj.y > y)) &&
                (x < (pj.x - pi.x) * (y - pi.y) / ((pj.y - pi.y).takeIf { abs(it) > 1e-6f } ?: 1e-6f) + pi.x)
            if (intersects) inside = !inside
            j = i
        }
        return inside
    }

    private fun boxBlurSeparable(src: FloatArray, w: Int, h: Int, radius: Int): FloatArray {
        if (radius <= 0) return src
        val tmp = FloatArray(src.size)
        val out = FloatArray(src.size)
        val span = radius * 2 + 1
        for (y in 0 until h) {
            val row = y * w
            for (x in 0 until w) {
                var sum = 0f
                for (dx in -radius..radius) {
                    val nx = (x + dx).coerceIn(0, w - 1)
                    sum += src[row + nx]
                }
                tmp[row + x] = sum / span
            }
        }
        for (y in 0 until h) {
            for (x in 0 until w) {
                var sum = 0f
                for (dy in -radius..radius) {
                    val ny = (y + dy).coerceIn(0, h - 1)
                    sum += tmp[ny * w + x]
                }
                out[y * w + x] = sum / span
            }
        }
        return out
    }

    private fun luma(r: Float, g: Float, b: Float): Float =
        0.2126f * r + 0.7152f * g + 0.0722f * b

    private fun smoothstep(edge0: Float, edge1: Float, x: Float): Float {
        val t = ((x - edge0) / max(edge1 - edge0, 1e-6f)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    private fun smoothFalloff(d: Float, inner: Float, outer: Float): Float =
        1f - smoothstep(inner, outer, d)
}
