package com.example.core.gpu

/**
 * GLSL ES 3.00 fragment shader for PixelEdge's multi-component selective masking engine.
 * Evaluates Radial Gradient, Linear Gradient, anti-aliased Brush/Eraser texture, Luminance
 * Range, Color Range, and edge-aware mask refinement (Edge Snap, Feather, Shift Edge, Density)
 * in isotropic image space with tile UV window support for 1:1 preview/export parity.
 */
object StudioMaskShaders {

    const val COMP_TYPE_RADIAL = 1
    const val COMP_TYPE_LINEAR = 2
    const val COMP_TYPE_BRUSH = 3
    const val COMP_TYPE_FINALIZE = 4
    const val COMP_TYPE_LUMA = 5
    const val COMP_TYPE_COLOR_RANGE = 6
    const val COMP_TYPE_REFINE = 7

    val MASK_COMPOSE_FRAGMENT_SHADER = """
        #version 300 es
        precision highp float;

        in vec2 vTexCoord;
        out vec4 fragColor;

        uniform sampler2D uPrevMaskTex;
        uniform sampler2D uBrushMaskTex;
        uniform sampler2D uSceneInputTex;

        uniform vec4 uTileUvWindow;   // xy = uv origin, zw = uv span (0,0,1,1 on full frame)
        uniform vec2 uTexelSize;      // 1 / targetWidth, 1 / targetHeight
        uniform int uCompType;        // 1=Radial, 2=Linear, 3=BrushTex, 4=Finalize, 5=LumaRange, 6=ColorRange, 7=Refine
        uniform int uCombineMode;     // 0=Add, 1=Subtract, 2=Intersect
        uniform vec4 uCompParams0;    // Radial:(cx,cy,rx,ry) | Linear:(x1,y1,x2,y2) | Finalize:(inv,op,density,0) | Luma:(minL,maxL,lowF,highF) | Color:(r,g,b,tol) | Refine:(edgeSnap,feather,shiftEdge,density)
        uniform vec4 uCompParams1;    // (rotRad|smoothness, feather|lumaWeight, fullImageAspect, compInverted)
        uniform vec4 uCompMeta;       // (compOpacity, isFirst, 0, 0)

        const float PI = 3.14159265359;

        vec2 metricScaleForAspect(float asp) {
            float safeAsp = max(asp, 0.01);
            return (safeAsp >= 1.0) ? vec2(safeAsp, 1.0) : vec2(1.0, 1.0 / safeAsp);
        }

        float cosineFalloff(float t) {
            return 0.5 + 0.5 * cos(PI * clamp(t, 0.0, 1.0));
        }

        float luma(vec3 c) {
            return dot(c, vec3(0.2126, 0.7152, 0.0722));
        }

        float evaluateRadial(vec2 uv, vec4 p0, vec4 p1) {
            vec2 mScale = metricScaleForAspect(p1.z);
            vec2 delta = (uv - p0.xy) * mScale;
            float cosR = cos(p1.x);
            float sinR = sin(p1.x);
            vec2 localP = vec2(
                delta.x * cosR + delta.y * sinR,
                -delta.x * sinR + delta.y * cosR
            );
            float rx = max(p0.z, 0.005);
            float ry = max(p0.w, 0.005);
            float d = length(vec2(localP.x / rx, localP.y / ry));
            float inner = clamp(1.0 - p1.y, 0.0, 0.98);
            float t = clamp((d - inner) / max(1.0 - inner, 0.001), 0.0, 1.0);
            float w = cosineFalloff(t);
            return (p1.w > 0.5) ? (1.0 - w) : w;
        }

        float evaluateLinear(vec2 uv, vec4 p0, vec4 p1) {
            vec2 mScale = metricScaleForAspect(p1.z);
            vec2 p = uv * mScale;
            vec2 a = p0.xy * mScale;
            vec2 b = p0.zw * mScale;
            vec2 ab = b - a;
            float len2 = max(dot(ab, ab), 1e-6);
            float proj = dot(p - a, ab) / len2;
            float halfBand = 0.5 * clamp(p1.y, 0.02, 1.0);
            float lo = 0.5 - halfBand;
            float hi = 0.5 + halfBand;
            float t = clamp((proj - lo) / max(hi - lo, 0.001), 0.0, 1.0);
            float w = cosineFalloff(t);
            return (p1.w > 0.5) ? (1.0 - w) : w;
        }

        vec3 linearRgbToOkLab(vec3 c) {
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

        float evaluateLumaRange(vec2 localUv, vec4 p0, vec4 p1) {
            vec3 rgb = max(texture(uSceneInputTex, localUv).rgb, vec3(0.0));
            float percL = pow(clamp(luma(rgb), 1e-6, 1.5), 1.0 / 2.2);
            float minL = clamp(p0.x, 0.0, 0.98);
            float maxL = clamp(p0.y, minL + 0.02, 1.0);
            float lowF = clamp(p0.z, 0.0, 0.65);
            float highF = clamp(p0.w, 0.0, 0.65);

            float lower = (minL <= 0.001 && lowF <= 0.001)
                ? 1.0
                : smoothstep(max(minL - lowF, 0.0), max(minL, 0.001), percL);
            float upper = (maxL >= 0.999 && highF <= 0.001)
                ? 1.0
                : (1.0 - smoothstep(maxL, max(maxL + highF, maxL + 0.001), percL));
            float w = clamp(lower * upper, 0.0, 1.0);
            return (p1.w > 0.5) ? (1.0 - w) : w;
        }

        float evaluateColorRange(vec2 localUv, vec4 p0, vec4 p1) {
            vec3 rgb = max(texture(uSceneInputTex, localUv).rgb, vec3(0.0));
            vec3 pixLab = linearRgbToOkLab(rgb);
            vec3 tgtLab = linearRgbToOkLab(p0.rgb);
            vec3 d = pixLab - tgtLab;
            float lumaW = clamp(p1.y, 0.0, 1.0);
            float dist = sqrt(lumaW * d.x * d.x + d.y * d.y + d.z * d.z);
            float tol = clamp(p0.w, 0.02, 0.65);
            float smoothAmt = clamp(p1.x, 0.02, 1.0);
            float inner = clamp(tol * (1.0 - smoothAmt * 0.65), 0.005, tol);
            float outer = max(tol * (1.0 + smoothAmt * 0.85), inner + 0.015);
            float t = clamp((dist - inner) / (outer - inner), 0.0, 1.0);
            float w = cosineFalloff(t);
            return (p1.w > 0.5) ? (1.0 - w) : w;
        }

        vec3 sanitizePerceptualFeature(vec3 rawRgb) {
            bvec3 bad = bvec3(
                isnan(rawRgb.r) || isinf(rawRgb.r),
                isnan(rawRgb.g) || isinf(rawRgb.g),
                isnan(rawRgb.b) || isinf(rawRgb.b)
            );
            vec3 safeLin = mix(clamp(rawRgb, vec3(1e-6), vec3(8.0)), vec3(1e-6), bad);
            return pow(safeLin, vec3(0.45));
        }

        vec3 sampleScenePerceptualFeature(vec2 uv) {
            vec3 rgb = texture(uSceneInputTex, clamp(uv, vec2(0.0), vec2(1.0))).rgb;
            return sanitizePerceptualFeature(rgb);
        }

        float perceptualFeatureDistSq(vec3 a, vec3 b) {
            float lA = dot(a, vec3(0.299, 0.587, 0.114));
            float lB = dot(b, vec3(0.299, 0.587, 0.114));
            float dl = lA - lB;
            vec3 da = (a - vec3(lA)) - (b - vec3(lB));
            return dl * dl + 1.45 * dot(da, da);
        }

        float contrastSnap(float v, float pwr) {
            float safeV = (isnan(v) || isinf(v)) ? 0.0 : v;
            float c = clamp(safeV, 0.0, 1.0);
            if (pwr <= 1.001) return c;
            return (c < 0.5)
                ? (0.5 * pow(max(2.0 * c, 1e-6), pwr))
                : (1.0 - 0.5 * pow(max(2.0 * (1.0 - c), 1e-6), pwr));
        }

        float refineMaskPass(vec2 uv, float centerMask, vec4 p0) {
            float safeCenter = (isnan(centerMask) || isinf(centerMask)) ? 0.0 : clamp(centerMask, 0.0, 1.0);
            float edgeSnap = clamp(p0.x, 0.0, 1.0);
            float feather = clamp(p0.y, 0.0, 1.0);
            float shiftEdge = clamp(p0.z, -1.0, 1.0);

            if (edgeSnap <= 0.001 && feather <= 0.001 && abs(shiftEdge) <= 0.001) {
                return safeCenter;
            }

            vec3 featC = sampleScenePerceptualFeature(uv);
            float sigmaF = mix(0.46, 0.034, edgeSnap);
            float inv2Sigma2 = 1.0 / max(2.0 * sigmaF * sigmaF, 0.0001);

            // Strictly bounded within <= 13.5 texels (safe inside 16px tile halo padding)
            float baseRadiusPx = clamp(2.0 + feather * 8.5 + abs(shiftEdge) * 6.0 + edgeSnap * 2.0, 1.5, 13.5);
            vec2 ring1 = uTexelSize * (baseRadiusPx * 0.48);
            vec2 ring2 = uTexelSize * baseRadiusPx;

            vec2 dirs[8];
            dirs[0] = vec2( 1.0,  0.0);
            dirs[1] = vec2(-1.0,  0.0);
            dirs[2] = vec2( 0.0,  1.0);
            dirs[3] = vec2( 0.0, -1.0);
            dirs[4] = vec2( 0.7071,  0.7071);
            dirs[5] = vec2(-0.7071,  0.7071);
            dirs[6] = vec2( 0.7071, -0.7071);
            dirs[7] = vec2(-0.7071, -0.7071);

            float sumW = 1.0;
            float sumM = safeCenter;
            float dilated = safeCenter;
            float eroded = safeCenter;

            for (int i = 0; i < 8; i++) {
                vec2 uv1 = clamp(uv + dirs[i] * ring1, vec2(0.0), vec2(1.0));
                float rawM1 = texture(uPrevMaskTex, uv1).r;
                float m1 = (isnan(rawM1) || isinf(rawM1)) ? safeCenter : clamp(rawM1, 0.0, 1.0);
                float d2_1 = perceptualFeatureDistSq(sampleScenePerceptualFeature(uv1), featC);
                float w1 = clamp(exp(-d2_1 * inv2Sigma2), 0.0, 1.0);
                sumW += w1;
                sumM += m1 * w1;
                float gm1 = safeCenter + (m1 - safeCenter) * w1;
                dilated = max(dilated, gm1);
                eroded = min(eroded, gm1);

                vec2 uv2 = clamp(uv + dirs[i] * ring2, vec2(0.0), vec2(1.0));
                float rawM2 = texture(uPrevMaskTex, uv2).r;
                float m2 = (isnan(rawM2) || isinf(rawM2)) ? safeCenter : clamp(rawM2, 0.0, 1.0);
                float d2_2 = perceptualFeatureDistSq(sampleScenePerceptualFeature(uv2), featC);
                float w2 = clamp(exp(-d2_2 * inv2Sigma2), 0.0, 1.0) * 0.72;
                sumW += w2;
                sumM += m2 * w2;
                float gm2 = safeCenter + (m2 - safeCenter) * w2;
                dilated = max(dilated, gm2);
                eroded = min(eroded, gm2);
            }

            float guidedMean = clamp(sumM / max(sumW, 0.0001), 0.0, 1.0);
            float shifted = (shiftEdge >= 0.0)
                ? mix(safeCenter, dilated, shiftEdge)
                : mix(safeCenter, eroded, -shiftEdge);

            float featherMix = clamp(max(feather * 0.90, edgeSnap * 0.45), 0.0, 0.95);
            float blended = mix(shifted, guidedMean, featherMix);

            float snapStrength = clamp(edgeSnap * (1.0 - feather * 0.65), 0.0, 1.0);
            float snapPower = 1.0 + snapStrength * 2.2;
            return contrastSnap(blended, snapPower);
        }

        float combineMask(float prevVal, float compVal, int mode, bool isFirst) {
            float v = clamp(compVal, 0.0, 1.0);
            if (isFirst) {
                return (mode == 1) ? clamp(1.0 - v, 0.0, 1.0) : v;
            }
            float a = clamp(prevVal, 0.0, 1.0);
            if (mode == 1) return clamp(a - v, 0.0, 1.0);
            if (mode == 2) return clamp(a * v, 0.0, 1.0);
            return clamp(a + v, 0.0, 1.0);
        }

        void main() {
            float prev = clamp(texture(uPrevMaskTex, vTexCoord).r, 0.0, 1.0);
            if (uCompType == 4) {
                float afterInv = (uCompParams0.x > 0.5) ? (1.0 - prev) : prev;
                float density = clamp(uCompParams0.z, 0.0, 1.0);
                float afterDensity = mix(1.0 - density, 1.0, afterInv);
                float outVal = clamp(afterDensity * clamp(uCompParams0.y, 0.0, 1.0), 0.0, 1.0);
                fragColor = vec4(outVal, outVal, outVal, 1.0);
                return;
            }
            if (uCompType == 7) {
                float refined = refineMaskPass(vTexCoord, prev, uCompParams0);
                fragColor = vec4(refined, refined, refined, 1.0);
                return;
            }

            vec2 fullUv = uTileUvWindow.xy + vTexCoord * uTileUvWindow.zw;
            float raw = 0.0;
            if (uCompType == 1) {
                raw = evaluateRadial(fullUv, uCompParams0, uCompParams1);
            } else if (uCompType == 2) {
                raw = evaluateLinear(fullUv, uCompParams0, uCompParams1);
            } else if (uCompType == 3) {
                float b = clamp(texture(uBrushMaskTex, vTexCoord).r, 0.0, 1.0);
                raw = (uCompParams1.w > 0.5) ? (1.0 - b) : b;
            } else if (uCompType == 5) {
                raw = evaluateLumaRange(vTexCoord, uCompParams0, uCompParams1);
            } else if (uCompType == 6) {
                raw = evaluateColorRange(vTexCoord, uCompParams0, uCompParams1);
            }

            float scaled = clamp(raw * clamp(uCompMeta.x, 0.0, 1.0), 0.0, 1.0);
            bool isFirst = uCompMeta.y > 0.5;
            float outVal = combineMask(prev, scaled, uCombineMode, isFirst);
            fragColor = vec4(outVal, outVal, outVal, 1.0);
        }
    """.trimIndent()
}
