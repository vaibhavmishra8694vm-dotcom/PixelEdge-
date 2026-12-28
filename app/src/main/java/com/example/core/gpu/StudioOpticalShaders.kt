package com.example.core.gpu

import kotlin.math.ceil
import kotlin.math.hypot
import kotlin.math.max

/**
 * Modular GLSL ES 3.00 optical, atmospheric, and noise-reduction shader kernels
 * spliced into [StudioShaders.NODE_EVAL_FRAGMENT_SHADER].
 *
 * Non-blur optical kernels stay within an 8-texel spatial halo, while `applyLensBlur`
 * and `applyMotionBlur` can reach up to [MAX_LENS_BLUR_RADIUS_PX] (44 px) and
 * [MAX_MOTION_BLUR_SPAN_PX] (52.8 px in spin/zoom modes) respectively. Callers must
 * size tile halos from [requiredBlurHaloPx] (and shrink tile cores via
 * [TilePyramidScheduler.resolveAdaptiveTileDimensions]) so tiled exports match preview.
 */
object StudioOpticalShaders {

    const val MAX_OPTICAL_KERNEL_HALO_PX = 8
    const val MAX_LENS_BLUR_RADIUS_PCT = 0.022f
    const val MAX_LENS_BLUR_RADIUS_PX = 44.0f
    const val MAX_MOTION_BLUR_BASE_SPAN_PX = 44.0f
    const val MAX_MOTION_BLUR_RADIAL_MULTIPLIER = 1.2f
    const val MAX_MOTION_BLUR_SPAN_PX = MAX_MOTION_BLUR_BASE_SPAN_PX * MAX_MOTION_BLUR_RADIAL_MULTIPLIER // 52.8f
    const val MAX_BLUR_HALO_PX = 53 // ceil(52.8f)

    fun requiredLensBlurHaloPx(imageWidth: Int, imageHeight: Int, amount: Float): Int {
        if (!amount.isFinite() || amount <= 0.001f) return 0
        val diag = hypot(imageWidth.coerceAtLeast(1).toFloat(), imageHeight.coerceAtLeast(1).toFloat())
        val radiusPx = (diag * MAX_LENS_BLUR_RADIUS_PCT * amount.coerceIn(0f, 1f))
            .coerceAtMost(MAX_LENS_BLUR_RADIUS_PX)
        return if (radiusPx <= 0.25f) 0 else ceil(radiusPx.toDouble()).toInt().coerceIn(0, MAX_BLUR_HALO_PX)
    }

    fun requiredMotionBlurHaloPx(
        imageWidth: Int,
        imageHeight: Int,
        strength: Float,
        distancePct: Float,
        isRadialSpinOrZoom: Boolean
    ): Int {
        if (!strength.isFinite() || !distancePct.isFinite() || strength <= 0.001f || distancePct <= 0.0005f) {
            return 0
        }
        val diag = hypot(imageWidth.coerceAtLeast(1).toFloat(), imageHeight.coerceAtLeast(1).toFloat())
        val baseSpan = (diag * distancePct.coerceIn(0f, 0.12f) * 0.5f * strength.coerceIn(0f, 1f))
            .coerceAtMost(MAX_MOTION_BLUR_BASE_SPAN_PX)
        if (baseSpan <= 0.25f) return 0
        val maxReachPx = if (isRadialSpinOrZoom) {
            baseSpan * MAX_MOTION_BLUR_RADIAL_MULTIPLIER
        } else {
            baseSpan
        }
        return ceil(maxReachPx.toDouble()).toInt().coerceIn(0, MAX_BLUR_HALO_PX)
    }

    fun requiredBlurHaloPx(
        imageWidth: Int,
        imageHeight: Int,
        lensBlurAmount: Float = 0f,
        motionBlurStrength: Float = 0f,
        motionBlurDistancePct: Float = 0f,
        motionBlurIsRadial: Boolean = false
    ): Int {
        val lensHalo = requiredLensBlurHaloPx(imageWidth, imageHeight, lensBlurAmount)
        val motionHalo = requiredMotionBlurHaloPx(
            imageWidth = imageWidth,
            imageHeight = imageHeight,
            strength = motionBlurStrength,
            distancePct = motionBlurDistancePct,
            isRadialSpinOrZoom = motionBlurIsRadial
        )
        return max(lensHalo, motionHalo)
    }

    val OPTICAL_FUNCTIONS_GLSL = """
        vec3 applyVignetteOptics(vec3 rgb, vec4 p, vec4 p2) {
            // p: x=amount, y=midpoint, z=roundness, w=feather; p2: x=highlightProtection
            vec3 safeRgb = max(rgb, vec3(0.0));
            float asp = max(uFullImageAspect, 0.1);
            vec2 fullUv = uTileUvWindow.xy + vTexCoord * uTileUvWindow.zw;
            vec2 centered = (fullUv - vec2(0.5)) * 2.0;

            float circleBlend = clamp(p.z * 2.0, 0.0, 1.0);
            float ax = (asp >= 1.0) ? (1.0 + (asp - 1.0) * circleBlend) : 1.0;
            float ay = (asp < 1.0) ? (1.0 + ((1.0 / asp) - 1.0) * circleBlend) : 1.0;
            float normScale = max(max(ax, ay), 1.0);

            vec2 d = abs(centered * vec2(ax, ay)) / normScale;
            float squircleFactor = clamp((p.z - 0.5) * 2.0, 0.0, 1.0);
            float expP = 2.0 + squircleFactor * 1.6;
            float dist = pow(pow(max(d.x, 1e-6), expP) + pow(max(d.y, 1e-6), expP), 1.0 / expP);

            float inner = clamp(p.y * 0.95 - p.w * 0.38, 0.02, 1.05);
            float outer = clamp(p.y * 0.95 + 0.26 + p.w * 0.80, inner + 0.08, 1.85);
            float mask = smoothstep(inner, outer, dist);

            float lum = max(luma(safeRgb), 0.0);
            float hiMask = smoothstep(0.45, 1.35, lum);
            float protectFactor = (p.x < 0.0)
                ? (1.0 - clamp(p2.x, 0.0, 1.0) * 0.72 * hiMask)
                : 1.0;
            float gain = exp2(p.x * 1.85 * mask * protectFactor);
            return max(safeRgb * gain, vec3(0.0));
        }

        vec3 linearToPercYcc(vec3 linRgb) {
            vec3 perc = pow(max(linRgb, vec3(1e-6)), vec3(0.45));
            float y = dot(perc, vec3(0.2126, 0.7152, 0.0722));
            return vec3(y, perc.b - y, perc.r - y);
        }

        vec3 percYccToLinear(vec3 ycc) {
            float r = ycc.x + ycc.z;
            float b = ycc.x + ycc.y;
            float g = ycc.x - 0.2972595 * ycc.z - 0.1009508 * ycc.y;
            return pow(max(vec3(r, g, b), vec3(1e-6)), vec3(2.222222));
        }

        vec3 applyNoiseReduction(vec3 rgb, vec4 p) {
            // p: x=lumaAmount, y=detailPreserve, z=chromaAmount, w=chromaEdgeProtect
            vec3 safeRgb = max(rgb, vec3(0.0));
            vec3 centerYcc = linearToPercYcc(safeRgb);

            float lumaAmt = clamp(p.x, 0.0, 1.0);
            float detailPres = clamp(p.y, 0.0, 1.0);
            float chromaAmt = clamp(p.z, 0.0, 1.0);
            float chromaEdge = clamp(p.w, 0.0, 1.0);

            float sigmaL = mix(0.135, 0.022, detailPres) * (0.35 + 0.65 * lumaAmt);
            float inv2SigL2 = 1.0 / max(2.0 * sigmaL * sigmaL, 0.0002);

            float sigmaCLum = mix(0.24, 0.045, chromaEdge);
            float inv2SigCLum2 = 1.0 / max(2.0 * sigmaCLum * sigmaCLum, 0.0004);
            float sigmaChroma = 0.22 * (0.4 + 0.6 * chromaAmt);
            float inv2SigC2 = 1.0 / max(2.0 * sigmaChroma * sigmaChroma, 0.0008);

            float lumaSum = centerYcc.x;
            float lumaW = 1.0;
            vec2 chromaSum = centerYcc.yz;
            float chromaW = 1.0;

            // 12-tap dual-ring edge-preserving bilateral gather (max offset 4.6 texels)
            vec2 dirs[12];
            dirs[0]  = vec2( 1.0,  0.0);
            dirs[1]  = vec2(-1.0,  0.0);
            dirs[2]  = vec2( 0.0,  1.0);
            dirs[3]  = vec2( 0.0, -1.0);
            dirs[4]  = vec2( 0.7071,  0.7071);
            dirs[5]  = vec2(-0.7071,  0.7071);
            dirs[6]  = vec2( 0.7071, -0.7071);
            dirs[7]  = vec2(-0.7071, -0.7071);
            dirs[8]  = vec2( 1.0,  0.0);
            dirs[9]  = vec2(-1.0,  0.0);
            dirs[10] = vec2( 0.0,  1.0);
            dirs[11] = vec2( 0.0, -1.0);

            for (int i = 0; i < 12; i++) {
                float spatialW = (i < 4) ? 0.85 : ((i < 8) ? 0.62 : 0.42);
                if (lumaAmt > 0.0005) {
                    float radL = (i < 8) ? 1.25 : 2.65;
                    vec3 sYcc = linearToPercYcc(texture(uInputTex, vTexCoord + dirs[i] * radL * uTexelSize).rgb);
                    float dY = sYcc.x - centerYcc.x;
                    float wL = spatialW * exp(-(dY * dY) * inv2SigL2);
                    lumaSum += sYcc.x * wL;
                    lumaW += wL;
                }
                if (chromaAmt > 0.0005) {
                    float radC = (i < 8) ? 2.35 : 4.55;
                    vec3 sYcc = linearToPercYcc(texture(uInputTex, vTexCoord + dirs[i] * radC * uTexelSize).rgb);
                    float dY = sYcc.x - centerYcc.x;
                    vec2 dC = sYcc.yz - centerYcc.yz;
                    float wC = spatialW * exp(-(dY * dY) * inv2SigCLum2 - dot(dC, dC) * inv2SigC2);
                    chromaSum += sYcc.yz * wC;
                    chromaW += wC;
                }
            }

            float outY = mix(centerYcc.x, lumaSum / max(lumaW, 0.0001), lumaAmt);
            vec2 outC = mix(centerYcc.yz, chromaSum / max(chromaW, 0.0001), chromaAmt);
            return max(percYccToLinear(vec3(outY, outC)), vec3(0.0));
        }

        vec3 applyDehaze(vec3 rgb, vec4 p) {
            // p: x=strength (-1..1), y=depthProtect (0..1), z=highlightRollOff (0..1)
            vec3 safeRgb = max(rgb, vec3(0.0));
            float strength = clamp(p.x, -1.0, 1.0);

            if (strength < -0.0005) {
                // Negative Dehaze: gentle aerial haze/mist veil preserving HDR highlights
                float mistAmt = (-strength) * 0.58;
                float lum = max(luma(safeRgb), 0.0);
                float depthWeight = mix(0.75, 1.0, 1.0 - smoothstep(0.0, 0.85, lum));
                vec3 airlight = vec3(0.74, 0.77, 0.82);
                return max(mix(safeRgb, max(safeRgb, airlight), mistAmt * depthWeight), vec3(0.0));
            }

            vec3 clampedLin = clamp(safeRgb, vec3(1e-6), vec3(1.0));
            vec3 hdrExcess = max(safeRgb - vec3(1.0), vec3(0.0));
            vec3 centerPerc = pow(clampedLin, vec3(0.45));

            // 9-tap local dark-channel minimum (radius 5.2 texels <= 6px halo budget)
            float darkMin = min(centerPerc.r, min(centerPerc.g, centerPerc.b));
            vec2 r = uTexelSize * 5.2;
            vec2 d = r * 0.7071;
            vec2 offsets[8];
            offsets[0] = vec2( r.x,  0.0);
            offsets[1] = vec2(-r.x,  0.0);
            offsets[2] = vec2( 0.0,  r.y);
            offsets[3] = vec2( 0.0, -r.y);
            offsets[4] = vec2( d.x,  d.y);
            offsets[5] = vec2(-d.x,  d.y);
            offsets[6] = vec2( d.x, -d.y);
            offsets[7] = vec2(-d.x, -d.y);

            for (int i = 0; i < 8; i++) {
                vec3 s = pow(clamp(texture(uInputTex, vTexCoord + offsets[i]).rgb, 1e-6, 1.0), vec3(0.45));
                float sMin = min(s.r, min(s.g, s.b));
                darkMin = min(darkMin, sMin);
            }

            float omega = clamp(strength * 0.88, 0.0, 0.92);
            float minT = 0.22 + clamp(p.y, 0.0, 1.0) * 0.30;
            float transmission = clamp(1.0 - omega * darkMin, minT, 1.0);

            vec3 airlightPerc = vec3(0.92, 0.93, 0.95);
            vec3 restoredPerc = (centerPerc - airlightPerc * (1.0 - transmission)) / transmission;

            // Highlight roll-off prevents bright skies/clouds from clipping hard
            float roll = clamp(p.z, 0.0, 1.0);
            float knee = mix(0.95, 0.72, roll);
            vec3 over = max(restoredPerc - vec3(knee), vec3(0.0));
            vec3 headroom = vec3(max(1.0 - knee, 0.05));
            restoredPerc = min(restoredPerc, vec3(knee)) + headroom * (over / (over + headroom));
            restoredPerc = max(restoredPerc, vec3(1e-6));

            vec3 restoredLin = pow(restoredPerc, vec3(2.222222)) + hdrExcess;
            // Subtle atmospheric color restoration
            float outLum = luma(restoredLin);
            float satBoost = 1.0 + strength * 0.16 * (1.0 - smoothstep(0.65, 1.25, outLum));
            return max(mix(vec3(outLum), restoredLin, satBoost), vec3(0.0));
        }

        vec3 applyBloomGlow(vec3 rgb, vec4 p) {
            // p: x=intensity, y=threshold, z=radius, w=warmth (-1..1)
            vec3 safeRgb = max(rgb, vec3(0.0));
            float intensity = clamp(p.x, 0.0, 1.0);
            float threshold = clamp(p.y, 0.15, 1.0);
            float radiusPx = mix(2.0, 7.5, clamp(p.z, 0.10, 1.0));
            float warmth = clamp(p.w, -1.0, 1.0);

            vec2 ring1 = uTexelSize * (radiusPx * 0.48);
            vec2 ring2 = uTexelSize * radiusPx;
            vec2 dirs[8];
            dirs[0] = vec2( 1.0,  0.0);
            dirs[1] = vec2(-1.0,  0.0);
            dirs[2] = vec2( 0.0,  1.0);
            dirs[3] = vec2( 0.0, -1.0);
            dirs[4] = vec2( 0.7071,  0.7071);
            dirs[5] = vec2(-0.7071,  0.7071);
            dirs[6] = vec2( 0.7071, -0.7071);
            dirs[7] = vec2(-0.7071, -0.7071);

            vec3 bloomSum = vec3(0.0);
            float weightSum = 0.0;

            // Center contribution
            float cLum = pow(max(luma(safeRgb), 1e-6), 0.45);
            float cEx = max(cLum - threshold, 0.0);
            float cKnee = (cEx * cEx) / (cEx + 0.20);
            bloomSum += safeRgb * (cKnee / max(cLum, 0.001)) * 0.25;
            weightSum += 0.25;

            for (int i = 0; i < 8; i++) {
                vec3 s1 = max(texture(uInputTex, vTexCoord + dirs[i] * ring1).rgb, vec3(0.0));
                float l1 = pow(max(luma(s1), 1e-6), 0.45);
                float e1 = max(l1 - threshold, 0.0);
                float k1 = (e1 * e1) / (e1 + 0.20);
                bloomSum += s1 * (k1 / max(l1, 0.001)) * 0.12;
                weightSum += 0.12;

                vec3 s2 = max(texture(uInputTex, vTexCoord + dirs[i] * ring2).rgb, vec3(0.0));
                float l2 = pow(max(luma(s2), 1e-6), 0.45);
                float e2 = max(l2 - threshold, 0.0);
                float k2 = (e2 * e2) / (e2 + 0.20);
                bloomSum += s2 * (k2 / max(l2, 0.001)) * 0.065;
                weightSum += 0.065;
            }

            vec3 bloomAvg = bloomSum / max(weightSum, 0.001);
            vec3 warmTint = vec3(1.0 + warmth * 0.20, 1.0 + warmth * 0.04, 1.0 - warmth * 0.20);
            vec3 addGlow = bloomAvg * warmTint * (intensity * 1.45);
            // Smooth linear energy roll-off so highlights glow instead of hard-clipping
            return max(safeRgb + addGlow / (vec3(1.0) + safeRgb * 0.28), vec3(0.0));
        }

        vec3 applyHalation(vec3 rgb, vec4 p) {
            // p: x=intensity, y=threshold, z=spread, w=warmth (0..1)
            vec3 safeRgb = max(rgb, vec3(0.0));
            float intensity = clamp(p.x, 0.0, 1.0);
            float threshold = clamp(p.y, 0.20, 1.0);
            float spreadPx = mix(2.0, 7.5, clamp(p.z, 0.10, 1.0));
            float warmth = clamp(p.w, 0.0, 1.0);

            vec2 ring1 = uTexelSize * (spreadPx * 0.50);
            vec2 ring2 = uTexelSize * spreadPx;
            vec2 dirs[8];
            dirs[0] = vec2( 1.0,  0.0);
            dirs[1] = vec2(-1.0,  0.0);
            dirs[2] = vec2( 0.0,  1.0);
            dirs[3] = vec2( 0.0, -1.0);
            dirs[4] = vec2( 0.7071,  0.7071);
            dirs[5] = vec2(-0.7071,  0.7071);
            dirs[6] = vec2( 0.7071, -0.7071);
            dirs[7] = vec2(-0.7071, -0.7071);

            float scatterSum = 0.0;
            float weightSum = 0.0;
            for (int i = 0; i < 8; i++) {
                vec3 s1 = max(texture(uInputTex, vTexCoord + dirs[i] * ring1).rgb, vec3(0.0));
                float l1 = pow(max(luma(s1), 1e-6), 0.45);
                float e1 = smoothstep(threshold - 0.08, threshold + 0.24, l1) * max(l1 - threshold * 0.85, 0.0);
                scatterSum += e1 * 0.14;
                weightSum += 0.14;

                vec3 s2 = max(texture(uInputTex, vTexCoord + dirs[i] * ring2).rgb, vec3(0.0));
                float l2 = pow(max(luma(s2), 1e-6), 0.45);
                float e2 = smoothstep(threshold - 0.08, threshold + 0.24, l2) * max(l2 - threshold * 0.85, 0.0);
                scatterSum += e2 * 0.08;
                weightSum += 0.08;
            }

            float scatterEnergy = scatterSum / max(weightSum, 0.001);
            // Physical film backscatter glows strongest across bright->dark transitions
            float centerLumP = pow(max(luma(safeRgb), 1e-6), 0.45);
            float receptorMask = mix(1.0, 0.35, smoothstep(threshold, threshold + 0.30, centerLumP));
            vec3 halTint = vec3(1.0, 0.08 + warmth * 0.34, 0.03 + warmth * 0.05);
            vec3 halAdd = halTint * scatterEnergy * receptorMask * (intensity * 1.35);
            return max(safeRgb + halAdd, vec3(0.0));
        }

        vec3 applyChromaticAberration(vec3 rgb, vec4 p) {
            // p: x=redCyanShift (-1..1), y=blueYellowShift (-1..1), z=defringeAmount (0..1)
            vec2 fullUv = uTileUvWindow.xy + vTexCoord * uTileUvWindow.zw;
            vec2 offset = fullUv - vec2(0.5);
            float r2 = dot(offset, offset) * 4.0;
            vec2 radialDir = offset * (0.35 + 0.65 * r2);

            vec2 maxShift = uTexelSize * 5.5;
            vec2 redShift = clamp(radialDir * (p.x * 8.0) * uTexelSize, -maxShift, maxShift);
            vec2 blueShift = clamp(radialDir * (p.y * 8.0) * uTexelSize, -maxShift, maxShift);

            float rSample = (abs(p.x) > 0.0005)
                ? max(texture(uInputTex, clamp(vTexCoord + redShift, vec2(0.0), vec2(1.0))).r, 0.0)
                : max(rgb.r, 0.0);
            float gSample = max(rgb.g, 0.0);
            float bSample = (abs(p.y) > 0.0005)
                ? max(texture(uInputTex, clamp(vTexCoord + blueShift, vec2(0.0), vec2(1.0))).b, 0.0)
                : max(rgb.b, 0.0);

            vec3 outRgb = vec3(rSample, gSample, bSample);

            float defringe = clamp(p.z, 0.0, 1.0);
            if (defringe > 0.0005) {
                vec2 stepUv = uTexelSize * 1.5;
                float lC = pow(max(luma(outRgb), 1e-6), 0.45);
                float lE = samplePercLuma(vTexCoord + vec2(stepUv.x, 0.0));
                float lW = samplePercLuma(vTexCoord - vec2(stepUv.x, 0.0));
                float lN = samplePercLuma(vTexCoord + vec2(0.0, stepUv.y));
                float lS = samplePercLuma(vTexCoord - vec2(0.0, stepUv.y));
                float edgeContrast = max(lC, max(max(lE, lW), max(lN, lS))) - min(lC, min(min(lE, lW), min(lN, lS)));
                float edgeMask = smoothstep(0.08, 0.34, edgeContrast);

                // Purple fringe: R & B both significantly above G; Green fringe: G significantly above R & B
                float purpleExcess = max(min(outRgb.r, outRgb.b) - outRgb.g, 0.0);
                float greenExcess = max(outRgb.g - max(outRgb.r, outRgb.b), 0.0);
                float fringeStrength = smoothstep(0.015, 0.14, max(purpleExcess, greenExcess));
                float desatMix = clamp(defringe * edgeMask * fringeStrength * 0.92, 0.0, 0.95);
                float lum = luma(outRgb);
                outRgb = mix(outRgb, vec3(lum), desatMix);
            }
            return max(outRgb, vec3(0.0));
        }

        vec3 applyLensBlur(vec3 rgb, vec4 p, vec4 p2) {
            // p:  x=amount, y=mode (0=radial,1=linear,2=mask), z=centerX, w=centerY
            // p2: x=radius, y=transition, z=angleDeg, w=bokehBrightness (+10.0 for hexagon aperture)
            vec3 safeRgb = max(rgb, vec3(0.0));
            float amount = clamp(p.x, 0.0, 1.0);
            if (amount <= 0.001) return safeRgb;

            float modeId = p.y;
            vec2 center = clamp(p.zw, vec2(0.0), vec2(1.0));
            float focusR = clamp(p2.x, 0.05, 0.85);
            float trans = max(p2.y, 0.02);
            float rad = radians(p2.z);
            bool isHex = p2.w >= 5.0;
            float bokehBoost = clamp(isHex ? (p2.w - 10.0) : p2.w, 0.0, 1.0);

            float asp = max(uFullImageAspect, 0.1);
            vec2 fullUv = uTileUvWindow.xy + vTexCoord * uTileUvWindow.zw;
            vec2 dVec = vec2((fullUv.x - center.x) * asp, fullUv.y - center.y);

            float focusMask = 1.0;
            if (modeId < 0.5) {
                float dist = length(dVec) / max(1.0, asp * 0.72);
                focusMask = smoothstep(focusR, focusR + trans, dist);
            } else if (modeId < 1.5) {
                vec2 nDir = vec2(-sin(rad), cos(rad));
                float dist = abs(dot(dVec, nDir));
                focusMask = smoothstep(focusR, focusR + trans, dist);
            }

            float effAmt = amount * focusMask;
            if (effAmt <= 0.001) return safeRgb;

            // Compute resolution-independent radius in local tile texels, capped to halo budget
            vec2 fullSizeEst = max(vec2(1.0) / max(uTexelSize * max(uTileUvWindow.zw, vec2(0.0005)), vec2(1e-6)), vec2(1.0));
            float diagPx = length(fullSizeEst);
            float radiusPx = min(diagPx * $MAX_LENS_BLUR_RADIUS_PCT * effAmt, $MAX_LENS_BLUR_RADIUS_PX);
            if (radiusPx <= 0.25) return safeRgb;

            vec2 stepBase = uTexelSize * radiusPx;
            vec3 sumRgb = safeRgb;
            float sumW = 1.0;

            if (isHex) {
                // 2-ring hexagonal aperture (1 + 12 = 13 taps, strictly symmetric)
                const vec2 hexDirs[6] = vec2[6](
                    vec2(1.0, 0.0),
                    vec2(0.5, 0.8660254),
                    vec2(-0.5, 0.8660254),
                    vec2(-1.0, 0.0),
                    vec2(-0.5, -0.8660254),
                    vec2(0.5, -0.8660254)
                );
                for (int ring = 1; ring <= 2; ring++) {
                    float rFrac = float(ring) * 0.5;
                    float rW = 1.0 / (1.0 + float(ring) * 0.15);
                    vec2 ringStep = rFrac * stepBase;
                    for (int i = 0; i < 6; i++) {
                        vec2 off = hexDirs[i] * ringStep;
                        vec3 s = max(texture(uInputTex, clamp(vTexCoord + off, vec2(0.0), vec2(1.0))).rgb, vec3(0.0));
                        float l = luma(s);
                        float w = rW * (1.0 + bokehBoost * l * l * 2.5);
                        sumRgb += s * w;
                        sumW += w;
                    }
                }
            } else {
                // 2-ring circular bokeh disc (1 + 24 = 25 taps, strictly symmetric)
                const vec2 circDirs[12] = vec2[12](
                    vec2(1.0, 0.0),
                    vec2(0.8660254, 0.5),
                    vec2(0.5, 0.8660254),
                    vec2(0.0, 1.0),
                    vec2(-0.5, 0.8660254),
                    vec2(-0.8660254, 0.5),
                    vec2(-1.0, 0.0),
                    vec2(-0.8660254, -0.5),
                    vec2(-0.5, -0.8660254),
                    vec2(0.0, -1.0),
                    vec2(0.5, -0.8660254),
                    vec2(0.8660254, -0.5)
                );
                for (int ring = 1; ring <= 2; ring++) {
                    float rFrac = float(ring) * 0.5;
                    float rW = 1.0 / (1.0 + float(ring) * 0.15);
                    vec2 ringStep = rFrac * stepBase;
                    for (int i = 0; i < 12; i++) {
                        vec2 off = circDirs[i] * ringStep;
                        vec3 s = max(texture(uInputTex, clamp(vTexCoord + off, vec2(0.0), vec2(1.0))).rgb, vec3(0.0));
                        float l = luma(s);
                        float w = rW * (1.0 + bokehBoost * l * l * 2.5);
                        sumRgb += s * w;
                        sumW += w;
                    }
                }
            }
            return max(sumRgb / max(sumW, 0.0001), vec3(0.0));
        }

        vec3 applyMotionBlur(vec3 rgb, vec4 p, vec4 p2) {
            // p:  x=strength, y=mode (0=linear,1=spin,2=zoom), z=distancePct, w=angleDeg
            // p2: x=centerX, y=centerY, z=keepSubject (0/1)
            vec3 safeRgb = max(rgb, vec3(0.0));
            float strength = clamp(p.x, 0.0, 1.0);
            float distPct = clamp(p.z, 0.0, 0.12);
            if (strength <= 0.001 || distPct <= 0.0005) return safeRgb;

            float modeId = p.y;
            float rad = radians(p.w);
            vec2 center = clamp(p2.xy, vec2(0.0), vec2(1.0));
            float keepSubj = p2.z;

            vec2 fullUv = uTileUvWindow.xy + vTexCoord * uTileUvWindow.zw;
            vec2 toCenter = fullUv - center;
            float asp = max(uFullImageAspect, 0.1);
            float centerProtect = 1.0;
            if (keepSubj > 0.5) {
                float rDist = length(vec2(toCenter.x * asp, toCenter.y)) / max(1.0, asp * 0.65);
                centerProtect = smoothstep(0.18, 0.48, rDist);
            }
            float effStr = strength * centerProtect;
            if (effStr <= 0.001) return safeRgb;

            vec2 fullSizeEst = max(vec2(1.0) / max(uTexelSize * max(uTileUvWindow.zw, vec2(0.0005)), vec2(1e-6)), vec2(1.0));
            float diagPx = length(fullSizeEst);
            float spanPx = min(diagPx * distPct * 0.5 * effStr, $MAX_MOTION_BLUR_BASE_SPAN_PX);
            if (spanPx <= 0.25) return safeRgb;

            vec2 dirUv = vec2(cos(rad), sin(rad));
            if (modeId >= 0.5 && modeId < 1.5) {
                // Radial spin blur around center
                float dLen = max(length(toCenter), 0.001);
                dirUv = vec2(-toCenter.y, toCenter.x) / dLen;
                spanPx *= clamp(dLen * 2.2, 0.1, $MAX_MOTION_BLUR_RADIAL_MULTIPLIER);
            } else if (modeId >= 1.5) {
                // Zoom blur radiating from center
                float dLen = max(length(toCenter), 0.001);
                dirUv = toCenter / dLen;
                spanPx *= clamp(dLen * 2.2, 0.1, $MAX_MOTION_BLUR_RADIAL_MULTIPLIER);
            }

            vec2 stepVec = dirUv * uTexelSize * spanPx;
            vec3 sumRgb = vec3(0.0);
            for (int i = -6; i <= 6; i++) {
                float t = float(i) / 6.0;
                vec2 uvS = clamp(vTexCoord + stepVec * t, vec2(0.0), vec2(1.0));
                sumRgb += max(texture(uInputTex, uvS).rgb, vec3(0.0));
            }
            return max(sumRgb / 13.0, vec3(0.0));
        }
    """.trimIndent()
}
