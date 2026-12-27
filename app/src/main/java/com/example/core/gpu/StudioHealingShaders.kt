package com.example.core.gpu

import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Modular GLSL ES 3.00 16-bit linear scene-referred Healing, Spot Removal, and Clone Stamp kernels
 * spliced into [StudioShaders.NODE_EVAL_FRAGMENT_SHADER].
 *
 * Uses aspect-corrected isotropic capsule distances so brush dabs and strokes remain geometrically
 * circular across any photo aspect ratio and resolution, with frequency-aware outer-ring tonal
 * transfer for seamless Poisson/Laplacian-style healing without color halos or harsh edges.
 *
 * When a stroke's source patch or outer healing ring extends outside the current tile's padded
 * window during tiled export, [computeRequiredExternalRectPx] computes the tight full-image region
 * needed so the renderer can bind a bounded secondary texture (`uHealSrcTex`) instead of clamping
 * to the tile edge.
 */
object StudioHealingShaders {

    const val HEALING_MAX_STROKES = 32
    const val HEALING_MIN_RADIUS_NORM = 0.002f
    const val HEALING_RING_RADIUS_FACTOR = 1.18f
    const val HEALING_MAX_EXTERNAL_TEX_EDGE_PX = 1024
    const val HEALING_LOW_MEM_EXTERNAL_TEX_EDGE_PX = 512

    /**
     * Computes the minimal full-image pixel rect needed outside [tilePaddedRect] to satisfy all
     * active heal/clone strokes overlapping the current tile, or `null` if every sample already
     * falls within [tilePaddedRect] (or touches the true outer edge of the full image).
     */
    fun computeRequiredExternalRectPx(
        healPayload: HealStrokeGpuPayload,
        tilePaddedRect: PixelRect,
        fullImageWidth: Int,
        fullImageHeight: Int,
        marginPx: Int = 2
    ): PixelRect? {
        val count = min(min(healPayload.count, HEALING_MAX_STROKES), healPayload.geomVec4.size / 4)
        if (count <= 0) return null
        val fullW = fullImageWidth.coerceAtLeast(1)
        val fullH = fullImageHeight.coerceAtLeast(1)
        val aspect = (fullW.toFloat() / fullH.toFloat()).coerceAtLeast(0.01f)
        val invAspectScaleX = if (aspect >= 1f) 1f / aspect else 1f
        val invAspectScaleY = if (aspect >= 1f) 1f else aspect

        val tileMinU = tilePaddedRect.left.toFloat() / fullW.toFloat()
        val tileMinV = tilePaddedRect.top.toFloat() / fullH.toFloat()
        val tileMaxU = tilePaddedRect.right.toFloat() / fullW.toFloat()
        val tileMaxV = tilePaddedRect.bottom.toFloat() / fullH.toFloat()
        val canOverflowLeft = tilePaddedRect.left > 0
        val canOverflowTop = tilePaddedRect.top > 0
        val canOverflowRight = tilePaddedRect.right < fullW
        val canOverflowBottom = tilePaddedRect.bottom < fullH
        val marginU = marginPx.coerceAtLeast(0).toFloat() / fullW.toFloat()
        val marginV = marginPx.coerceAtLeast(0).toFloat() / fullH.toFloat()

        var hasOverflow = false
        var needMinU = 1f
        var needMinV = 1f
        var needMaxU = 0f
        var needMaxV = 0f

        fun overflowsTile(minU: Float, minV: Float, maxU: Float, maxV: Float): Boolean {
            if (maxU <= minU || maxV <= minV) return false
            return (canOverflowLeft && minU < tileMinU + marginU) ||
                (canOverflowTop && minV < tileMinV + marginV) ||
                (canOverflowRight && maxU > tileMaxU - marginU) ||
                (canOverflowBottom && maxV > tileMaxV - marginV)
        }

        fun unionRect(minU: Float, minV: Float, maxU: Float, maxV: Float) {
            if (!overflowsTile(minU, minV, maxU, maxV)) return
            if (!hasOverflow) {
                hasOverflow = true
                needMinU = minU
                needMinV = minV
                needMaxU = maxU
                needMaxV = maxV
            } else {
                needMinU = min(needMinU, minU)
                needMinV = min(needMinV, minV)
                needMaxU = max(needMaxU, maxU)
                needMaxV = max(needMaxV, maxV)
            }
        }

        for (i in 0 until count) {
            val o = i * 4
            if (o + 3 >= healPayload.patchVec4.size || o + 3 >= healPayload.metaVec4.size) break
            val opacity = healPayload.metaVec4[o].coerceIn(0f, 1f)
            if (opacity <= 0.0005f) continue

            val ax = healPayload.geomVec4[o]
            val ay = healPayload.geomVec4[o + 1]
            val bx = healPayload.geomVec4[o + 2]
            val by = healPayload.geomVec4[o + 3]
            val srcOffX = healPayload.patchVec4[o]
            val srcOffY = healPayload.patchVec4[o + 1]
            val r = max(healPayload.patchVec4[o + 2], HEALING_MIN_RADIUS_NORM)
            val isHealMode = healPayload.metaVec4[o + 1] < 0.5f

            val rUvX = r * invAspectScaleX
            val rUvY = r * invAspectScaleY
            val capMinU = min(ax, bx)
            val capMaxU = max(ax, bx)
            val capMinV = min(ay, by)
            val capMaxV = max(ay, by)

            // Only strokes whose target capsule overlaps this tile can read pixels while shading it
            if (capMaxU + rUvX < tileMinU || capMinU - rUvX > tileMaxU ||
                capMaxV + rUvY < tileMinV || capMinV - rUvY > tileMaxV
            ) {
                continue
            }

            val samplePad = if (isHealMode) HEALING_RING_RADIUS_FACTOR else 1.0f
            val padUvX = rUvX * samplePad
            val padUvY = rUvY * samplePad

            // Direct source patch (plus outer ring in Heal mode)
            unionRect(
                minU = (capMinU + srcOffX - padUvX).coerceIn(0f, 1f),
                minV = (capMinV + srcOffY - padUvY).coerceIn(0f, 1f),
                maxU = (capMaxU + srcOffX + padUvX).coerceIn(0f, 1f),
                maxV = (capMaxV + srcOffY + padUvY).coerceIn(0f, 1f)
            )

            // Destination outer ring (Heal mode only)
            if (isHealMode) {
                unionRect(
                    minU = (capMinU - padUvX).coerceIn(0f, 1f),
                    minV = (capMinV - padUvY).coerceIn(0f, 1f),
                    maxU = (capMaxU + padUvX).coerceIn(0f, 1f),
                    maxV = (capMaxV + padUvY).coerceIn(0f, 1f)
                )
            }
        }

        if (!hasOverflow) return null
        val left = (floor(needMinU * fullW.toDouble()).toInt() - marginPx).coerceIn(0, fullW - 1)
        val top = (floor(needMinV * fullH.toDouble()).toInt() - marginPx).coerceIn(0, fullH - 1)
        val right = (ceil(needMaxU * fullW.toDouble()).toInt() + marginPx).coerceIn(left + 1, fullW)
        val bottom = (ceil(needMaxV * fullH.toDouble()).toInt() + marginPx).coerceIn(top + 1, fullH)
        return PixelRect(left, top, right, bottom)
    }

    /**
     * Bounds an external heal source FBO/texture to [maxEdgePx] while preserving aspect ratio
     * and keeping small local regions at native 1:1 resolution.
     */
    fun computeExternalTargetSize(rect: PixelRect, maxEdgePx: Int): Pair<Int, Int> {
        val safeMax = maxEdgePx.coerceAtLeast(16)
        val w = rect.width.coerceAtLeast(1)
        val h = rect.height.coerceAtLeast(1)
        val longEdge = max(w, h)
        if (longEdge <= safeMax) return w to h
        val scale = safeMax.toFloat() / longEdge.toFloat()
        return (w * scale).roundToInt().coerceIn(1, safeMax) to
            (h * scale).roundToInt().coerceIn(1, safeMax)
    }

    val HEALING_UNIFORMS_GLSL = """
        uniform int uHealCount;
        uniform int uHasHealSrcTex;
        uniform sampler2D uHealSrcTex;
        uniform vec4 uHealSrcUvWindow; // xy = left,top; zw = width,height in full-image [0..1] UV
        uniform vec4 uHealGeom[32];    // xy = targetStartUv, zw = targetEndUv
        uniform vec4 uHealPatch[32];   // xy = sourceOffsetUv, z = radiusNorm, w = feather
        uniform vec4 uHealMeta[32];    // x = opacity, y = mode (0.0=Heal, 1.0=Clone)
    """.trimIndent()

    val HEALING_FUNCTIONS_GLSL = """
        vec3 sampleHealInput(vec2 targetFullUv) {
            vec2 clampedFull = clamp(targetFullUv, vec2(0.0), vec2(1.0));
            vec2 tileSpan = max(uTileUvWindow.zw, vec2(0.0005));
            vec2 localUv = (clampedFull - uTileUvWindow.xy) / tileSpan;
            vec2 halfLocal = uTexelSize * 0.5;
            bool insideTile =
                localUv.x >= halfLocal.x && localUv.x <= (1.0 - halfLocal.x) &&
                localUv.y >= halfLocal.y && localUv.y <= (1.0 - halfLocal.y);
            if (insideTile) {
                return max(texture(uInputTex, localUv).rgb, vec3(0.0));
            }
            if (uHasHealSrcTex == 1) {
                vec2 extSpan = max(uHealSrcUvWindow.zw, vec2(0.0005));
                vec2 extUv = (clampedFull - uHealSrcUvWindow.xy) / extSpan;
                if (extUv.x >= 0.0 && extUv.x <= 1.0 && extUv.y >= 0.0 && extUv.y <= 1.0) {
                    return max(texture(uHealSrcTex, extUv).rgb, vec3(0.0));
                }
            }
            return max(texture(uInputTex, clamp(localUv, vec2(0.0), vec2(1.0))).rgb, vec3(0.0));
        }

        vec3 sampleRingMean8(vec2 centerFullUv, vec2 ringFullUvRadius) {
            vec2 diag = ringFullUvRadius * 0.7071;
            vec3 sum =
                sampleHealInput(centerFullUv + vec2( ringFullUvRadius.x,  0.0)) +
                sampleHealInput(centerFullUv + vec2(-ringFullUvRadius.x,  0.0)) +
                sampleHealInput(centerFullUv + vec2( 0.0,  ringFullUvRadius.y)) +
                sampleHealInput(centerFullUv + vec2( 0.0, -ringFullUvRadius.y)) +
                sampleHealInput(centerFullUv + vec2( diag.x,  diag.y)) +
                sampleHealInput(centerFullUv + vec2(-diag.x,  diag.y)) +
                sampleHealInput(centerFullUv + vec2( diag.x, -diag.y)) +
                sampleHealInput(centerFullUv + vec2(-diag.x, -diag.y));
            return sum * 0.125;
        }

        vec3 applyHealRetouch(vec3 rgb) {
            vec3 outRgb = max(rgb, vec3(0.0));
            if (uHealCount <= 0) return outRgb;

            float asp = max(uFullImageAspect, 0.01);
            vec2 aspectScale = (asp >= 1.0) ? vec2(asp, 1.0) : vec2(1.0, 1.0 / asp);
            vec2 invAspectScale = vec2(1.0) / max(aspectScale, vec2(0.001));
            vec2 tileSpan = max(uTileUvWindow.zw, vec2(0.0005));
            vec2 fullUv = uTileUvWindow.xy + vTexCoord * tileSpan;
            vec2 pM = fullUv * aspectScale;

            for (int i = 0; i < 32; i++) {
                if (i >= uHealCount) break;

                vec4 geom = uHealGeom[i];
                vec4 patchInfo = uHealPatch[i];
                vec4 meta = uHealMeta[i];

                float r = max(patchInfo.z, $HEALING_MIN_RADIUS_NORM);
                vec2 aM = geom.xy * aspectScale;
                vec2 bM = geom.zw * aspectScale;
                vec2 ab = bM - aM;
                float abLen2 = dot(ab, ab);
                float proj = (abLen2 > 1e-8) ? clamp(dot(pM - aM, ab) / abLen2, 0.0, 1.0) : 0.0;
                vec2 closestM = aM + ab * proj;
                float dist = length(pM - closestM);

                // Fast early-out keeps 98%+ of pixels at zero extra texture fetches
                if (dist >= r) continue;

                float feather = clamp(patchInfo.w, 0.05, 1.0);
                float innerR = r * clamp(1.0 - feather * 0.88, 0.05, 0.96);
                float alpha = (1.0 - smoothstep(innerR, r, dist)) * clamp(meta.x, 0.0, 1.0);
                if (alpha <= 0.0005) continue;

                vec2 fullSrcOffset = patchInfo.xy;
                vec3 srcSample = sampleHealInput(fullUv + fullSrcOffset);

                vec3 patchRgb = srcSample;
                if (meta.y < 0.5) {
                    // Frequency-aware seamless healing: transfer source high-frequency texture while
                    // matching target surrounding low-frequency illumination & color in 16-bit linear space
                    vec2 closestFullUv = closestM * invAspectScale;
                    vec2 ringFullUvRadius = (r * $HEALING_RING_RADIUS_FACTOR) * invAspectScale;
                    vec3 dstRingMean = sampleRingMean8(closestFullUv, ringFullUvRadius);
                    vec3 srcRingMean = sampleRingMean8(closestFullUv + fullSrcOffset, ringFullUvRadius);

                    vec3 gain = clamp((dstRingMean + vec3(0.015)) / (srcRingMean + vec3(0.015)), vec3(0.45), vec3(2.25));
                    vec3 ratioHealed = max(srcSample * gain, vec3(0.0));
                    vec3 diffHealed = max(srcSample + (dstRingMean - srcRingMean), vec3(0.0));
                    float lowToneBlend = 1.0 - smoothstep(0.02, 0.14, luma(dstRingMean));
                    patchRgb = mix(ratioHealed, diffHealed, lowToneBlend * 0.45);
                }

                outRgb = mix(outRgb, patchRgb, clamp(alpha, 0.0, 1.0));
            }
            return max(outRgb, vec3(0.0));
        }
    """.trimIndent()
}
