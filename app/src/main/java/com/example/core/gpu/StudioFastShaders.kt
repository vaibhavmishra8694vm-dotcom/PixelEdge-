package com.example.core.gpu

/**
 * Compact, ultra-low-register GLSL ES 3.00 shader that fuses up to [MAX_FUSED_OPS] consecutive
 * unmasked, Normal-blend point-operation nodes (Exposure/Tone, White Balance, Color Grade, Colour,
 * Vignette) into a single GPU pass.
 *
 * Avoids the VGPR/register pressure and multi-pass RGBA16F bandwidth overhead of the full 32-branch
 * uber-shader [StudioShaders.NODE_EVAL_FRAGMENT_SHADER] during interactive editing and steady preview.
 * Formulas match [StudioShaders] and [StudioOpticalShaders] 1:1 for exact export parity.
 */
object StudioFastShaders {

    const val MAX_FUSED_OPS = 8

    val FAST_POINT_OPS_FRAGMENT_SHADER = """
        #version 300 es
        precision highp float;

        in vec2 vTexCoord;
        out vec4 fragColor;

        uniform sampler2D uInputTex;
        uniform int uOpCount;
        uniform int uOpKinds[$MAX_FUSED_OPS];
        uniform float uOpOpacities[$MAX_FUSED_OPS];
        uniform vec4 uOpParams0[$MAX_FUSED_OPS];
        uniform vec4 uOpParams1[$MAX_FUSED_OPS];
        uniform vec4 uWheelShadows;
        uniform vec4 uWheelMidtones;
        uniform vec4 uWheelHighlights;
        uniform vec4 uTileUvWindow;
        uniform float uFullImageAspect;

        float luma(vec3 c) {
            return dot(c, vec3(0.2126, 0.7152, 0.0722));
        }

        vec3 sanitizeLinearRgb(vec3 rawRgb, vec3 fallbackRgb) {
            bvec3 bad = bvec3(
                isnan(rawRgb.r) || isinf(rawRgb.r),
                isnan(rawRgb.g) || isinf(rawRgb.g),
                isnan(rawRgb.b) || isinf(rawRgb.b)
            );
            return mix(clamp(rawRgb, vec3(0.0), vec3(64.0)), fallbackRgb, bad);
        }

        vec3 fastExposureTone(vec3 rgb, vec4 p, vec4 p2) {
            vec3 outRgb = max(rgb, vec3(0.0));
            if (abs(p.x) > 0.0005) {
                outRgb *= exp2(p.x);
            }
            if (abs(p.y) > 0.0005) {
                float contrastPow = pow(2.0, p.y * 0.85);
                vec3 pivot = vec3(0.18);
                vec3 safePos = max(outRgb, vec3(0.00001));
                outRgb = pivot * pow(safePos / pivot, vec3(contrastPow));
            }
            if (abs(p.w) > 0.0005 || abs(p.z) > 0.0005) {
                float lum = max(luma(outRgb), 0.0);
                float gain = 1.0;
                if (abs(p.w) > 0.0005) {
                    float shadowMask = 1.0 - smoothstep(0.02, 0.35, lum);
                    gain *= exp2(p.w * 1.35 * shadowMask);
                }
                if (abs(p.z) > 0.0005) {
                    float highlightMask = smoothstep(0.35, 1.35, lum);
                    gain *= exp2(p.z * 1.15 * highlightMask);
                }
                outRgb *= gain;
            }
            if (abs(p2.x) > 0.0005) {
                float whiteMask = smoothstep(0.45, 1.15, max(luma(outRgb), 0.0));
                outRgb *= exp2(p2.x * 0.95 * whiteMask);
            }
            if (abs(p2.y) > 0.0005) {
                float blackLift = p2.y * 0.045;
                float toeMask = 1.0 - smoothstep(0.0, 0.28, max(luma(outRgb), 0.0));
                outRgb = max(outRgb + vec3(blackLift * toeMask), vec3(0.0));
            }
            return outRgb;
        }

        vec3 fastWhiteBalance(vec3 rgb, vec4 p) {
            if (abs(p.x) <= 0.0005 && abs(p.y) <= 0.0005) return max(rgb, vec3(0.0));
            float temp = p.x * 0.32;
            float tint = p.y * 0.24;
            vec3 gains = vec3(
                exp2(temp + tint * 0.35),
                exp2(-tint * 0.65),
                exp2(-temp + tint * 0.35)
            );
            return max(rgb * gains, vec3(0.0));
        }

        vec3 fastColorGrade(vec3 rgb, vec4 p, vec4 sh, vec4 mid, vec4 hi) {
            vec3 outRgb = max(rgb, vec3(0.0));
            float t = clamp(pow(max(luma(outRgb), 1e-6), 0.45), 0.0, 1.25);
            float tb = clamp(t - p.z * 0.25, 0.0, 1.25);

            float wShadow = 1.0 - smoothstep(0.08, 0.52, tb);
            float wHigh = smoothstep(0.42, 0.92, tb);
            float wMid = clamp(1.0 - wShadow - wHigh, 0.0, 1.0);

            vec3 wheelTint = sh.rgb * wShadow + mid.rgb * wMid + hi.rgb * wHigh;
            float wheelLum = sh.a * 0.65 * wShadow + mid.a * 0.75 * wMid + hi.a * 0.65 * wHigh;

            outRgb = outRgb * exp2(wheelTint * 0.95 + vec3(wheelLum));
            outRgb = max(outRgb + sh.rgb * (0.016 * wShadow) + vec3(sh.a * 0.014 * wShadow), vec3(0.0));

            if (abs(p.x) > 0.0005 || abs(p.y) > 0.0005) {
                float lum = luma(outRgb);
                float maxC = max(outRgb.r, max(outRgb.g, outRgb.b));
                float minC = min(outRgb.r, min(outRgb.g, outRgb.b));
                float approxSat = (maxC - minC) / max(maxC, 0.0001);
                float vibBoost = p.x * (1.0 - clamp(approxSat, 0.0, 1.0));
                float satFactor = max(0.0, 1.0 + p.y + vibBoost);
                outRgb = max(mix(vec3(lum), outRgb, satFactor), vec3(0.0));
            }
            return outRgb;
        }

        vec3 fastColour(vec3 rgb, vec4 p) {
            vec3 outRgb = max(rgb, vec3(0.0));
            float warm = p.z * 0.24;
            if (abs(warm) > 0.0005) {
                outRgb *= vec3(exp2(warm), 1.0, exp2(-warm));
            }
            if (abs(p.x) > 0.0005 || abs(p.y) > 0.0005) {
                float lum = luma(outRgb);
                float maxC = max(outRgb.r, max(outRgb.g, outRgb.b));
                float minC = min(outRgb.r, min(outRgb.g, outRgb.b));
                float approxSat = (maxC - minC) / max(maxC, 0.0001);
                float vibBoost = p.y * (1.0 - clamp(approxSat, 0.0, 1.0));
                float satFactor = max(0.0, 1.0 + p.x + vibBoost);
                outRgb = max(mix(vec3(lum), outRgb, satFactor), vec3(0.0));
            }
            return outRgb;
        }

        vec3 fastVignette(vec3 rgb, vec2 fullUv, vec4 p, vec4 p2) {
            vec3 safeRgb = max(rgb, vec3(0.0));
            if (abs(p.x) <= 0.0005) return safeRgb;
            float asp = max(uFullImageAspect, 0.1);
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

        void main() {
            vec4 src = texture(uInputTex, vTexCoord);
            vec3 color = sanitizeLinearRgb(src.rgb, vec3(0.0));
            vec2 fullUv = uTileUvWindow.xy + vTexCoord * uTileUvWindow.zw;

            for (int i = 0; i < $MAX_FUSED_OPS; i++) {
                if (i >= uOpCount) break;
                int kind = uOpKinds[i];
                vec4 p0 = uOpParams0[i];
                vec4 p1 = uOpParams1[i];
                vec3 processed = color;
                if (kind == 1) {
                    processed = fastExposureTone(color, p0, p1);
                } else if (kind == 2) {
                    processed = fastWhiteBalance(color, p0);
                } else if (kind == 3) {
                    processed = fastColorGrade(color, p0, uWheelShadows, uWheelMidtones, uWheelHighlights);
                } else if (kind == 4) {
                    processed = fastVignette(color, fullUv, p0, p1);
                } else if (kind == 20) {
                    processed = fastColour(color, p0);
                }
                vec3 safeProcessed = sanitizeLinearRgb(processed, color);
                color = mix(color, safeProcessed, clamp(uOpOpacities[i], 0.0, 1.0));
            }

            fragColor = vec4(sanitizeLinearRgb(color, vec3(0.0)), src.a);
        }
    """.trimIndent()
}
