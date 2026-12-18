package com.example.core.gpu

/**
 * Modular GLSL ES 3.00 16-bit linear scene-referred U-Point selective control-point kernels
 * spliced into [StudioShaders.NODE_EVAL_FRAGMENT_SHADER].
 *
 * Each pin combines aspect-corrected cosine spatial falloff with perceptual OKLab chromatic and
 * luminance affinity so Brightness, Contrast, Saturation, Structure, and Warmth stay isolated
 * inside matching tonal/color regions across preview zoom and tiled 50MP exports.
 */
object StudioSelectiveShaders {

    val SELECTIVE_UNIFORMS_GLSL = """
        uniform int uSelectiveCount;
        uniform vec4 uSelectiveGeom[16];    // xy = centerUv, z = radiusNorm, w = affinityStrength
        uniform vec4 uSelectiveSample[16];  // rgb = sampleLinearRgb, w = warmth
        uniform vec4 uSelectiveAdj[16];     // x = brightnessEv, y = contrast, z = saturation, w = structure
    """.trimIndent()

    val SELECTIVE_FUNCTIONS_GLSL = """
        vec3 selectiveLinearToOkLab(vec3 c) {
            vec3 s = max(c, vec3(0.0));
            float l = max(0.4122214708 * s.r + 0.5363325363 * s.g + 0.0514459929 * s.b, 0.0);
            float m = max(0.2119034982 * s.r + 0.6806995451 * s.g + 0.1073969566 * s.b, 0.0);
            float q = max(0.0883024619 * s.r + 0.2817188376 * s.g + 0.6299787005 * s.b, 0.0);
            vec3 lms = pow(max(vec3(l, m, q), vec3(1e-6)), vec3(1.0 / 3.0));
            return vec3(
                0.2104542553 * lms.x + 0.7936177850 * lms.y - 0.0040720468 * lms.z,
                1.9779984951 * lms.x - 2.4285922050 * lms.y + 0.4505937099 * lms.z,
                0.0259040371 * lms.x + 0.7827717662 * lms.y - 0.8086757660 * lms.z
            );
        }

        vec3 applySelectivePoints(vec3 rgb) {
            vec3 outRgb = max(rgb, vec3(0.0));
            if (uSelectiveCount <= 0) return outRgb;

            float asp = max(uFullImageAspect, 0.01);
            vec2 aspectScale = (asp >= 1.0) ? vec2(asp, 1.0) : vec2(1.0, 1.0 / asp);
            vec2 fullUv = uTileUvWindow.xy + vTexCoord * uTileUvWindow.zw;
            vec2 pM = fullUv * aspectScale;
            bool ringSampled = false;
            float cachedMedBlur = 0.0;

            for (int i = 0; i < 16; i++) {
                if (i >= uSelectiveCount) break;
                vec4 geom = uSelectiveGeom[i];
                vec4 smp = uSelectiveSample[i];
                vec4 adj = uSelectiveAdj[i];

                float radius = max(geom.z, 0.005);
                vec2 deltaM = pM - geom.xy * aspectScale;
                float dist = length(deltaM);
                if (dist >= radius) continue;

                float t = clamp((dist / radius - 0.10) / 0.90, 0.0, 1.0);
                float spatialW = 0.5 + 0.5 * cos(3.14159265359 * t);

                vec3 pixLab = selectiveLinearToOkLab(outRgb);
                vec3 smpLab = selectiveLinearToOkLab(smp.rgb);
                vec3 dLab = pixLab - smpLab;
                float okDistSq = 0.45 * dLab.x * dLab.x + dLab.y * dLab.y + dLab.z * dLab.z;
                float sigma = clamp(0.42 - clamp(geom.w, 0.05, 1.0) * 0.34, 0.06, 0.45);
                float chromaW = clamp(exp(-okDistSq / (2.0 * sigma * sigma)), 0.0, 1.0);
                float w = clamp(spatialW * chromaW, 0.0, 1.0);
                if (w <= 0.0005) continue;

                // 1) Brightness (EV)
                vec3 pinRgb = outRgb * exp2(adj.x * 1.15);

                // 2) Contrast around 0.18 mid-gray pivot
                if (abs(adj.y) > 0.0005) {
                    float cPow = pow(2.0, adj.y * 0.85);
                    vec3 safePos = max(pinRgb, vec3(0.00001));
                    pinRgb = vec3(0.18) * pow(safePos / vec3(0.18), vec3(cPow));
                }

                // 3) Warmth
                if (abs(smp.w) > 0.0005) {
                    pinRgb.r *= exp2(smp.w * 0.22);
                    pinRgb.b *= exp2(-smp.w * 0.22);
                }

                // 4) Saturation
                float lum = luma(pinRgb);
                float satFactor = max(0.0, 1.0 + adj.z);
                pinRgb = max(mix(vec3(lum), pinRgb, satFactor), vec3(0.0));

                // 5) Micro-structure local contrast
                if (abs(adj.w) > 0.0005) {
                    if (!ringSampled) {
                        cachedMedBlur = sampleRing8(vTexCoord, uTexelSize * 2.5);
                        ringSampled = true;
                    }
                    float basePercL = pow(max(luma(max(rgb, vec3(0.0))), 1e-6), 0.45);
                    float pinPercL = pow(max(luma(pinRgb), 1e-6), 0.45);
                    float detail = basePercL - cachedMedBlur;
                    float softDetail = detail / (1.0 + abs(detail) * 2.4);
                    float targetPercL = max(pinPercL + softDetail * adj.w * 0.85, 1e-6);
                    float sGain = clamp(pow(targetPercL / max(pinPercL, 0.0001), 2.2222), 0.35, 2.5);
                    pinRgb = max(pinRgb * sGain, vec3(0.0));
                }

                outRgb = mix(outRgb, pinRgb, w);
            }
            return max(outRgb, vec3(0.0));
        }
    """.trimIndent()
}
