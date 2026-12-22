package com.example.core.gpu

/**
 * Modular GLSL ES 3.00 kernels for the 7 Snapseed-style look tools:
 * Drama (21), Vintage (22), Retro Lux (23), Grunge (24), Noir (25),
 * Glamour Glow (26), and Black & White (27).
 *
 * All procedural overlays (scratches, light leaks, grunge texture, grain, vignette)
 * strictly evaluate in normalized full-image UV space (`fullUv`) with a stored seed
 * so tiled full-resolution export matches live preview pixel-for-pixel at tile seams.
 */
object StudioStyleShaders {

    val STYLE_FUNCTIONS_GLSL = """
        float styleHash21(vec2 p, float seed) {
            vec3 p3 = fract(vec3(p.x * 0.1031 + seed * 0.0173, p.y * 0.1031 + seed * 0.0317, p.x * 0.1031 + seed * 0.0471));
            p3 += dot(p3, p3.yzx + 33.33);
            return fract((p3.x + p3.y) * p3.z);
        }

        float styleValueNoise(vec2 coord, float seed) {
            vec2 i = floor(coord);
            vec2 f = fract(coord);
            vec2 u = f * f * (3.0 - 2.0 * f);
            float a = styleHash21(i, seed);
            float b = styleHash21(i + vec2(1.0, 0.0), seed);
            float c = styleHash21(i + vec2(0.0, 1.0), seed);
            float d = styleHash21(i + vec2(1.0, 1.0), seed);
            return mix(mix(a, b, u.x), mix(c, d, u.x), u.y);
        }

        vec3 styleApplySat(vec3 rgb, float satOffset) {
            float l = luma(rgb);
            return max(mix(vec3(l), rgb, max(0.0, 1.0 + satOffset)), vec3(0.0));
        }

        vec3 styleSampleBlur9(vec2 uv, vec2 radiusUv) {
            vec2 d = radiusUv * 0.7071;
            vec3 sum = texture(uInputTex, uv).rgb * 2.0;
            sum += texture(uInputTex, uv + vec2(radiusUv.x, 0.0)).rgb;
            sum += texture(uInputTex, uv - vec2(radiusUv.x, 0.0)).rgb;
            sum += texture(uInputTex, uv + vec2(0.0, radiusUv.y)).rgb;
            sum += texture(uInputTex, uv - vec2(0.0, radiusUv.y)).rgb;
            sum += texture(uInputTex, uv + vec2(d.x, d.y)).rgb;
            sum += texture(uInputTex, uv + vec2(-d.x, d.y)).rgb;
            sum += texture(uInputTex, uv + vec2(d.x, -d.y)).rgb;
            sum += texture(uInputTex, uv + vec2(-d.x, -d.y)).rgb;
            return max(sum / 10.0, vec3(0.0));
        }

        vec3 applyDramaStyle(vec3 rgb, vec2 uv, vec4 p, vec4 p2, vec4 wSh, vec4 wMid) {
            // p: x=strength, y=saturation, z=exposure, w=contrast
            // p2: x=localContrast, y=shadowLift, z=highlightPull, w=presetSat
            // wSh: rgb=tint
            float s = clamp(p.x, 0.0, 1.0);
            if (s < 0.0005 && abs(p.y) < 0.0005) return rgb;
            vec3 safe = max(rgb, vec3(0.0));
            vec3 expRgb = safe * exp2(p.z * s);
            float conPow = pow(2.0, p.w * 0.65 * s);
            vec3 outRgb = vec3(0.18) * pow(max(expRgb, vec3(0.00001)) / vec3(0.18), vec3(conPow));

            // Multi-scale local contrast (halo-safe compact rings)
            float centerL = pow(max(luma(outRgb), 1e-6), 0.45);
            float fineBlur = sampleRing8(uv, uTexelSize * 2.5);
            float broadBlur = sampleRing8(uv, uTexelSize * 7.5);
            float localDelta = (centerL - fineBlur) * 0.45 + (centerL - broadBlur) * 0.55;
            float shMask = 1.0 - smoothstep(0.04, 0.36, centerL);
            float hiMask = smoothstep(0.55, 1.05, centerL);
            float targetL = max(centerL + localDelta * p2.x * 0.85 * s + p2.y * 0.14 * shMask * s + p2.z * 0.18 * hiMask * s, 1e-5);
            outRgb *= clamp(pow(targetL / max(centerL, 0.0001), 2.2222), 0.25, 3.2);

            outRgb *= mix(vec3(1.0), wSh.rgb, s);
            return styleApplySat(outRgb, p2.w * s + p.y);
        }

        vec3 applyVintageStyle(vec3 rgb, vec2 uv, vec2 fullUv, vec4 p, vec4 p2, vec4 wSh, vec4 wMid) {
            // p: x=strength, y=brightness, z=saturation, w=blur
            // p2: x=vignette, y=presetExp, z=presetCon, w=presetSat
            // wSh: rgb=tint, a=fade
            // wMid: rgb=shadowTint
            float s = clamp(p.x, 0.0, 1.0);
            if (s < 0.0005 && abs(p.y) < 0.0005 && abs(p.z) < 0.0005 && p.w < 0.0005 && p2.x < 0.0005) return rgb;
            vec3 base = max(rgb, vec3(0.0));
            if (p.w > 0.001) {
                vec3 soft = styleSampleBlur9(uv, uTexelSize * (1.0 + p.w * 7.5));
                base = mix(base, soft, clamp(p.w * 0.68, 0.0, 0.78));
            }
            vec3 outRgb = base * exp2(p.y * 0.9 + p2.y * s);
            float conPow = pow(2.0, p2.z * 0.65 * s);
            outRgb = vec3(0.18) * pow(max(outRgb, vec3(0.00001)) / vec3(0.18), vec3(conPow));
            outRgb *= mix(vec3(1.0), wSh.rgb, s);
            float fadeAmt = wSh.a * 0.28 * s;
            outRgb += vec3(fadeAmt) * (vec3(1.0) + wMid.rgb);
            outRgb = styleApplySat(outRgb, p2.w * s + p.z);
            if (p2.x > 0.001) {
                float d = length((fullUv - vec2(0.5)) * 2.0);
                float falloff = smoothstep(0.45, 1.35, d);
                outRgb *= max(1.0 - falloff * clamp(p2.x, 0.0, 1.0) * 0.72, 0.08);
            }
            return max(outRgb, vec3(0.0));
        }

        vec3 applyRetroLuxStyle(vec3 rgb, vec2 fullUv, vec4 p, vec4 p2, vec4 wSh, vec4 wMid, vec4 wHi) {
            // p: x=strength, y=brightness, z=contrast, w=saturation
            // p2: x=scratches, y=lightLeaks, z=seed, w=presetExp
            // wSh: x=presetCon, y=presetSat, z=presetFade, w=reserved
            // wMid: rgb=tint; wHi: rgb=leakColor
            float s = clamp(p.x, 0.0, 1.0);
            if (s < 0.0005 && abs(p.y) < 0.0005 && abs(p.z) < 0.0005 && abs(p.w) < 0.0005 && p2.x < 0.0005 && p2.y < 0.0005) return rgb;
            vec3 outRgb = max(rgb, vec3(0.0)) * exp2(p.y * 0.9 + p2.w * s);
            float conPow = pow(2.0, (p.z + wSh.x * s) * 0.7);
            outRgb = vec3(0.18) * pow(max(outRgb, vec3(0.00001)) / vec3(0.18), vec3(conPow));
            outRgb *= mix(vec3(1.0), wMid.rgb, s);
            outRgb += vec3(wSh.z * 0.22 * s);
            outRgb = styleApplySat(outRgb, wSh.y * s + p.w);

            float seed = p2.z;
            if (p2.x > 0.001) {
                float colNoise = styleValueNoise(vec2(fullUv.x * 140.0, seed * 0.1), seed);
                float speck = styleValueNoise(vec2(fullUv.x * 260.0, fullUv.y * 32.0), seed + 19.0);
                float scratch = smoothstep(0.90, 0.99, colNoise) * smoothstep(0.45, 0.90, speck) * clamp(p2.x, 0.0, 1.0);
                outRgb += vec3(scratch * 0.65, scratch * 0.62, scratch * 0.56);
            }
            if (p2.y > 0.001) {
                float lx = styleHash21(vec2(1.3, 2.7), seed);
                float ly = styleHash21(vec2(4.1, 7.9), seed);
                float dist = length(fullUv - vec2(lx, ly));
                float leak = (1.0 - smoothstep(0.05, 0.85, dist)) * clamp(p2.y, 0.0, 1.0) * 0.55;
                outRgb += wHi.rgb * leak;
            }
            return max(outRgb, vec3(0.0));
        }

        vec3 applyGrungeStyle(vec3 rgb, vec2 fullUv, vec4 p, vec4 p2, vec4 wSh, vec4 wMid) {
            // p: x=strength, y=brightness, z=contrast, w=saturation
            // p2: x=texture, y=seed, z=textureScale, w=presetExp
            // wSh: x=presetCon, y=presetSat, z=presetFade
            // wMid: rgb=tint
            float s = clamp(p.x, 0.0, 1.0);
            if (s < 0.0005 && abs(p.y) < 0.0005 && abs(p.z) < 0.0005 && abs(p.w) < 0.0005 && p2.x < 0.0005) return rgb;
            vec3 outRgb = max(rgb, vec3(0.0)) * exp2(p.y * 0.9 + p2.w * s);
            float conPow = pow(2.0, (p.z + wSh.x * s) * 0.72);
            outRgb = vec3(0.18) * pow(max(outRgb, vec3(0.00001)) / vec3(0.18), vec3(conPow));
            outRgb *= mix(vec3(1.0), wMid.rgb, s);
            outRgb += vec3(wSh.z * 0.16 * s);
            outRgb = styleApplySat(outRgb, wSh.y * s + p.w);
            if (p2.x > 0.001) {
                float sc = clamp(p2.z, 0.5, 2.5);
                float n1 = styleValueNoise(fullUv * 14.0 * sc, p2.y);
                float n2 = styleValueNoise(fullUv * 38.0 * sc, p2.y + 13.0);
                float n3 = styleValueNoise(fullUv * 96.0 * sc, p2.y + 29.0);
                float texVal = (n1 * 0.5 + n2 * 0.35 + n3 * 0.15 - 0.5) * 2.0;
                float mult = max(1.0 + texVal * clamp(p2.x, 0.0, 1.0) * 0.48, 0.15);
                outRgb *= mult;
            }
            return max(outRgb, vec3(0.0));
        }

        vec3 applyNoirStyle(vec3 rgb, vec2 fullUv, vec4 p, vec4 p2, vec4 wSh) {
            // p: x=strength, y=brightness, z=fade, w=grain
            // p2: x=presetExp, y=presetCon, z=presetFade, w=presetGrain
            // wSh: rgb=tint, a=seed
            float s = clamp(p.x, 0.0, 1.0);
            if (s < 0.0005 && abs(p.y) < 0.0005 && p.z < 0.0005 && p.w < 0.0005) return rgb;
            vec3 safe = max(rgb, vec3(0.0));
            float mono = max(luma(safe) * exp2(p.y * 0.9 + p2.x * s), 0.00001);
            float conPow = pow(2.0, p2.y * 0.75 * s);
            float shaped = 0.18 * pow(mono / 0.18, conPow);
            float fadeAmt = clamp(p2.z * s + p.z * 0.6, 0.0, 1.0) * 0.25;
            vec3 outRgb = mix(safe, vec3(shaped) * wSh.rgb + vec3(fadeAmt), s);
            float grainAmt = clamp(p2.w * s + p.w, 0.0, 1.0);
            if (grainAmt > 0.001) {
                float gn = (styleValueNoise(fullUv * 512.0, wSh.a) * 2.0 - 1.0) * grainAmt * 0.16;
                outRgb += vec3(gn);
            }
            return max(outRgb, vec3(0.0));
        }

        vec3 applyGlamourGlowStyle(vec3 rgb, vec2 uv, vec4 p, vec4 p2) {
            // p: x=glow, y=saturation, z=warmth, w=presetGlow
            // p2: x=presetSat, y=presetWarmth, z=presetCon
            float gAmt = clamp(p.x * (0.4 + p.w * 0.8), 0.0, 1.0);
            if (p.x < 0.0005 && abs(p.y) < 0.0005 && abs(p.z) < 0.0005) return rgb;
            vec3 safe = max(rgb, vec3(0.0));
            vec3 diffused = styleSampleBlur9(uv, uTexelSize * (2.5 + gAmt * 9.0));
            // Screen-like linear diffusion blend keeping highlights luminous
            vec3 screenGlow = vec3(1.0) - (vec3(1.0) - clamp(safe, 0.0, 1.0)) * (vec3(1.0) - clamp(diffused, 0.0, 1.0));
            vec3 outRgb = mix(safe, max(screenGlow, diffused), gAmt * 0.62);
            float warm = (p.z + p2.y * p.x) * 0.20;
            outRgb *= vec3(exp2(warm), 1.0, exp2(-warm));
            return styleApplySat(outRgb, p.y + p2.x * p.x);
        }

        vec3 applyBlackWhiteStyle(vec3 rgb, vec2 fullUv, vec4 p, vec4 p2) {
            // p: x=brightness, y=contrast, z=grain, w=seed
            // p2: x=mixR, y=mixG, z=mixB, w=presetExp
            vec3 safe = max(rgb, vec3(0.0));
            float mixSum = max(p2.x + p2.y + p2.z, 0.0001);
            float mono = max(dot(safe, p2.xyz) / mixSum, 0.0);
            float expRgb = max(mono * exp2(p.x * 0.9 + p2.w), 0.00001);
            float conPow = pow(2.0, p.y * 0.75);
            float shaped = 0.18 * pow(expRgb / 0.18, conPow);
            if (p.z > 0.001) {
                float gn = (styleValueNoise(fullUv * 512.0, p.w) * 2.0 - 1.0) * clamp(p.z, 0.0, 1.0) * 0.18;
                shaped = max(shaped + gn, 0.0);
            }
            return vec3(shaped);
        }

        vec3 applyTonalContrast(vec3 rgb, vec2 uv, vec4 p, vec4 p2) {
            // p: x=highTones, y=midTones, z=lowTones, w=protectShadows
            // p2: x=protectHighlights
            if (abs(p.x) < 0.0005 && abs(p.y) < 0.0005 && abs(p.z) < 0.0005) return rgb;
            vec3 safe = max(rgb, vec3(0.0));
            float centerLinL = max(luma(safe), 1e-6);
            float centerP = pow(centerLinL, 0.45);
            // Halo-safe downscale-equivalent multi-ring base/detail decomposition
            float ringFine = sampleRing8(uv, uTexelSize * 2.0);
            float ringMed = sampleRing8(uv, uTexelSize * 5.0);
            float ringBroad = sampleRing8(uv, uTexelSize * 10.0);
            float baseP = ringFine * 0.25 + ringMed * 0.40 + ringBroad * 0.35;
            float detail = centerP - baseP;
            float softDetail = detail / (1.0 + abs(detail) * 2.2);

            float wLow = 1.0 - smoothstep(0.08, 0.42, centerP);
            float wHigh = smoothstep(0.54, 0.92, centerP);
            float wMid = clamp(1.0 - wLow - wHigh, 0.0, 1.0);

            float protSh = 1.0 - clamp(p.w, 0.0, 1.0) * (1.0 - smoothstep(0.02, 0.24, centerP));
            float protHi = 1.0 - clamp(p2.x, 0.0, 1.0) * smoothstep(0.76, 1.02, centerP);
            float delta = softDetail * (wLow * p.z + wMid * p.y + wHigh * p.x) * 1.15 * protSh * protHi;
            float targetP = max(centerP + delta, 1e-5);
            float gain = clamp(pow(targetP / max(centerP, 0.0001), 2.2222), 0.25, 3.0);
            return max(safe * gain, vec3(0.0));
        }

        float hdrSkinLikelihood(vec3 rgb) {
            float maxC = max(rgb.r, max(rgb.g, rgb.b));
            float minC = min(rgb.r, min(rgb.g, rgb.b));
            if (maxC < 0.01) return 0.0;
            float chroma = (maxC - minC) / maxC;
            float rgOrder = smoothstep(-0.02, 0.08, rgb.r - rgb.g);
            float gbOrder = smoothstep(-0.02, 0.08, rgb.g - rgb.b);
            float rbSpread = smoothstep(0.03, 0.22, rgb.r - rgb.b);
            float chromaLow = smoothstep(0.08, 0.24, chroma);
            float chromaHigh = 1.0 - smoothstep(0.62, 0.85, chroma);
            return clamp(rgOrder * gbOrder * rbSpread * chromaLow * chromaHigh, 0.0, 1.0);
        }

        vec3 applyHdrScape(vec3 rgb, vec2 uv, vec4 p, vec4 p2, vec4 wSh) {
            // p: x=strength, y=brightness, z=saturation, w=compress
            // p2: x=shadowLift, y=highlightPull, z=presetSat, w=presetBri
            // wSh: x=fineDetail, y=midDetail, z=edgeProtect, w=skinProtect
            if (p.x < 0.0005 && abs(p.y) < 0.0005 && abs(p.z) < 0.0005) return rgb;
            vec3 safe = max(rgb, vec3(0.0));
            float s = clamp(p.x, 0.0, 1.0);
            float centerLinL = max(luma(safe), 1e-6);
            float centerP = pow(centerLinL, 0.45);
            // Halo-safe multi-ring base/detail decomposition equivalent to downscaled base pyramid
            float fineP = sampleRing8(uv, uTexelSize * 1.5);
            float medP = sampleRing8(uv, uTexelSize * 4.5);
            float coarseP = sampleRing8(uv, uTexelSize * 10.5);

            float pivot = 0.72;
            float effComp = (p.w * 0.30 + p2.y * 0.14) * s;
            float gamma = clamp(1.0 - effComp, 0.58, 1.0);
            float compressedBase = pivot * pow(max(coarseP, 1e-6) / pivot, gamma)
                + p2.x * s * 0.06 * (1.0 - exp(-coarseP * 4.5));

            float dFine = centerP - fineP;
            float dMed = fineP - medP;
            float edgeMag = abs(dFine) + abs(dMed) * 0.65;
            float edgeW = exp(-edgeMag * (2.5 + wSh.z * 11.0));
            float skinW = hdrSkinLikelihood(safe);
            float skinAtten = 1.0 - skinW * wSh.w * 0.72;
            float detailDelta = clamp((dFine * wSh.x + dMed * wSh.y) * edgeW * s * skinAtten, -0.08, 0.08);

            float compressedCenter = pivot * pow(max(centerP, 1e-6) / pivot, gamma)
                + p2.x * s * 0.06 * (1.0 - exp(-centerP * 4.5));
            float baseEdgeW = exp(-abs(coarseP - centerP) * (3.0 + wSh.z * 10.0));
            float baseShift = (compressedBase - coarseP) * baseEdgeW + (compressedCenter - centerP) * (1.0 - baseEdgeW);
            float targetP = max(centerP + baseShift + detailDelta, 1e-5);
            float toneGain = clamp(pow(targetP / max(centerP, 0.0001), 2.2222), 0.20, 4.0);
            float expGain = exp2(p.y * 0.85 + p2.w * s);
            vec3 outRgb = safe * (toneGain * expGain);
            float satAmt = max(0.0, 1.0 + p.z + p2.z * s * (1.0 - skinW * wSh.w * 0.5));
            float outL = luma(outRgb);
            return max(vec3(outL) + (outRgb - vec3(outL)) * satAmt, vec3(0.0));
        }
    """.trimIndent()
}
