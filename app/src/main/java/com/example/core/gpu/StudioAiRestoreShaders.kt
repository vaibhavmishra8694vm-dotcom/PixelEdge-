package com.example.core.gpu

/**
 * Modular GLSL ES 3.00 fragment functions for PixelEdge's non-destructive AI Restore node
 * (`uNodeKind == 17`). Mirrors `DspFallbackRestorationKernel`, `SuperResUpscaleKernel`, and
 * `FaceDetailRestoreKernel` mathematically in 16-bit linear scene-referred space with a 1-texel
 * (3x3) kernel so preview, zoom, and tiled full-res export stay strictly 1:1 seam-free with
 * zero NaN/Inf.
 */
object StudioAiRestoreShaders {

    val AI_RESTORE_FUNCTIONS_GLSL: String = """
        float computeSkinAffinityMask(vec3 rgb) {
            float lum = max(luma(rgb), 0.0);
            float midtoneWeight = smoothstep(0.06, 0.22, lum) * (1.0 - smoothstep(0.80, 1.05, lum));
            float rgDiff = rgb.r - rgb.g;
            float gbDiff = rgb.g - rgb.b;
            float warmth = smoothstep(-0.02, 0.08, rgDiff) * smoothstep(-0.06, 0.06, gbDiff);
            return clamp(midtoneWeight * warmth, 0.0, 1.0);
        }

        vec3 applyAiRestore(vec3 rgb, vec4 p, vec4 p2) {
            // p:  x = effectiveDeblurGain [0..1], y = effectiveDenoiseGain [0..1], z = detailPreserve [0..1], w = modeId (0..5)
            // p2: x = effectiveBlend [0..1], y = scaleFactor (1, 2, 4)
            vec3 safeCenter = max(rgb, vec3(0.0));
            float deblurGain = clamp(p.x, 0.0, 1.0);
            float denoiseGain = clamp(p.y, 0.0, 1.0);
            float detailPreserve = clamp(p.z, 0.0, 1.0);
            int modeId = int(p.w + 0.5);
            float blend = clamp(p2.x, 0.0, 1.0);
            float scaleFactor = max(p2.y, 1.0);

            if (blend < 0.001 || (deblurGain < 0.001 && denoiseGain < 0.001)) {
                return safeCenter;
            }

            // Guarded face/detail anti-plastic limits
            if (modeId == 5) {
                blend = min(blend, 0.85);
                denoiseGain = min(denoiseGain, 0.68);
                detailPreserve = max(detailPreserve, 0.40);
            }

            float sigmaRange = max(0.04 + (1.0 - detailPreserve) * 0.14, 0.02);
            float invTwoSigmaSq = 1.0 / (2.0 * sigmaRange * sigmaRange);
            float cLum = max(luma(safeCenter), 0.0);

            vec3 sumRgb = safeCenter;
            float sumW = 1.0;
            vec3 blurRgb = vec3(0.0);
            float minLum = cLum;
            float maxLum = cLum;

            // 8-neighbor 3x3 ring matching DspFallbackRestorationKernel weights
            vec2 offsets[8];
            offsets[0] = vec2(-1.0, -1.0);
            offsets[1] = vec2( 0.0, -1.0);
            offsets[2] = vec2( 1.0, -1.0);
            offsets[3] = vec2(-1.0,  0.0);
            offsets[4] = vec2( 1.0,  0.0);
            offsets[5] = vec2(-1.0,  1.0);
            offsets[6] = vec2( 0.0,  1.0);
            offsets[7] = vec2( 1.0,  1.0);

            for (int i = 0; i < 8; i++) {
                vec2 off = offsets[i];
                vec2 uvN = clamp(vTexCoord + off * uTexelSize, vec2(0.0), vec2(1.0));
                vec3 nRaw = texture(uInputTex, uvN).rgb;
                bvec3 badN = bvec3(
                    isnan(nRaw.r) || isinf(nRaw.r),
                    isnan(nRaw.g) || isinf(nRaw.g),
                    isnan(nRaw.b) || isinf(nRaw.b)
                );
                vec3 nRgb = mix(clamp(nRaw, vec3(0.0), vec3(64.0)), safeCenter, badN);
                float nLum = max(luma(nRgb), 0.0);

                bool isAxial = (abs(off.x) < 0.5 || abs(off.y) < 0.5);
                float spatialW = isAxial ? 0.72 : 0.45;
                float dLum = nLum - cLum;
                float rangeW = exp(-(dLum * dLum) * invTwoSigmaSq);
                float bw = spatialW * rangeW;

                sumRgb += nRgb * bw;
                sumW += bw;

                float boxW = isAxial ? 0.15 : 0.10;
                blurRgb += nRgb * boxW;

                minLum = min(minLum, nLum);
                maxLum = max(maxLum, nLum);
            }

            vec3 denoised = mix(safeCenter, sumRgb / max(sumW, 0.00001), denoiseGain);
            vec3 result = denoised;

            if (deblurGain > 0.001) {
                float modeBoost = 1.15;
                if (modeId == 3 || modeId == 4) {
                    // Super-resolution preview parity: crisp edge recovery scaled smoothly with 2x/4x
                    modeBoost = mix(1.22, 1.38, clamp((scaleFactor - 2.0) * 0.5, 0.0, 1.0));
                }
                float sharpAmount = deblurGain * modeBoost;
                float edgeSpan = max(maxLum - minLum, 0.01);
                float noiseGate = smoothstep(0.006, 0.032, edgeSpan);
                float gain = sharpAmount * noiseGate;
                float margin = 0.04 + (1.0 - detailPreserve) * 0.08;

                vec3 sharpened = denoised + (denoised - blurRgb) * gain;
                float rawLum = max(luma(sharpened), 0.0);
                float clampedLum = clamp(rawLum, max(minLum - margin, 0.0), maxLum + margin);
                float lumScale = (rawLum > 0.0001) ? clamp(clampedLum / rawLum, 0.4, 2.2) : 1.0;
                result = clamp(sharpened * lumScale, vec3(0.0), vec3(64.0));
            }

            float finalMix = blend;
            if (modeId == 5) {
                float skinMask = computeSkinAffinityMask(safeCenter);
                float textureKeep = 1.0 - (detailPreserve - 0.4) * 0.28;
                finalMix = clamp(blend * (0.35 + 0.65 * skinMask) * textureKeep, 0.0, 0.85);
            }
            return clamp(mix(safeCenter, result, finalMix), vec3(0.0), vec3(64.0));
        }
    """.trimIndent()
}
