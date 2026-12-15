package com.example.core.gpu

/**
 * GLSL ES 3.00 shaders for PixelEdge's two-pass 16-bit linear scene-referred pipeline.
 * Compatible with OpenGL ES 3.0, 3.1, and 3.2 contexts while preserving FP16 precision.
 */
object StudioShaders {

    /**
     * Pass 1 Vertex Shader: Fullscreen quad rendering source texture into GL_RGBA16F FBO.
     */
    val SCENE_LINEAR_VERTEX_SHADER = """
        #version 300 es
        precision highp float;

        layout(location = 0) in vec2 aPosition;
        layout(location = 1) in vec2 aTexCoord;
        out vec2 vTexCoord;

        void main() {
            vTexCoord = aTexCoord;
            gl_Position = vec4(aPosition, 0.0, 1.0);
        }
    """.trimIndent()

    /**
     * Pass 1 Fragment Shader:
     * Decodes input transfer curve (sRGB/P3, Adobe RGB, or Linear) and converts input
     * primaries into linear scene-referred working space without highlight clipping.
     */
    val SCENE_LINEAR_FRAGMENT_SHADER = """
        #version 300 es
        precision highp float;

        in vec2 vTexCoord;
        out vec4 fragColor;

        uniform sampler2D uSourceTex;
        uniform int uInputTransferId; // 0 = sRGB/P3, 1 = Adobe RGB, 2 = Linear
        uniform mat3 uInputToWorkingMatrix;

        vec3 srgbToLinear(vec3 c) {
            vec3 x = max(c, vec3(0.0));
            vec3 low = x / 12.92;
            vec3 high = pow(max((x + vec3(0.055)) / vec3(1.055), vec3(0.00001)), vec3(2.4));
            return mix(high, low, lessThanEqual(x, vec3(0.04045)));
        }

        vec3 adobeRgbToLinear(vec3 c) {
            vec3 x = max(c, vec3(0.0));
            vec3 gammaVal = pow(max(x, vec3(0.00001)), vec3(2.19921875));
            return mix(gammaVal, vec3(0.0), lessThanEqual(x, vec3(0.0)));
        }

        void main() {
            vec4 sampleColor = texture(uSourceTex, vTexCoord);
            vec3 linearIn;
            if (uInputTransferId == 0) {
                linearIn = srgbToLinear(sampleColor.rgb);
            } else if (uInputTransferId == 1) {
                linearIn = adobeRgbToLinear(sampleColor.rgb);
            } else {
                linearIn = max(sampleColor.rgb, vec3(0.0));
            }

            // Scene-referred linear working space (unclamped in GL_RGBA16F)
            vec3 linearWorking = uInputToWorkingMatrix * linearIn;
            fragColor = vec4(linearWorking, sampleColor.a);
        }
    """.trimIndent()

    /**
     * Pass 2 Vertex Shader:
     * Aspect-fit quad with interactive zoom & normalized pan transform.
     */
    val DISPLAY_VIEWPORT_VERTEX_SHADER = """
        #version 300 es
        precision highp float;

        layout(location = 0) in vec2 aPosition;
        layout(location = 1) in vec2 aTexCoord;
        out vec2 vTexCoord;

        uniform float uImageAspect;
        uniform float uViewportAspect;
        uniform float uScale;
        uniform vec2 uPanNdc;

        void main() {
            vec2 fitScale = vec2(1.0, 1.0);
            if (uImageAspect > uViewportAspect) {
                fitScale.y = uViewportAspect / max(uImageAspect, 0.0001);
            } else {
                fitScale.x = uImageAspect / max(uViewportAspect, 0.0001);
            }

            vec2 pos = aPosition * fitScale * uScale + uPanNdc;
            vTexCoord = aTexCoord;
            gl_Position = vec4(pos, 0.0, 1.0);
        }
    """.trimIndent()

    /**
     * Pass 2 Fragment Shader:
     * Samples the 16-bit scene-referred FBO, applies smooth scene highlight roll-off,
     * converts working primaries to display target (sRGB or Display P3), and encodes OETF.
     */
    val DISPLAY_VIEWPORT_FRAGMENT_SHADER = """
        #version 300 es
        precision highp float;

        in vec2 vTexCoord;
        out vec4 fragColor;

        uniform sampler2D uSceneTex;
        uniform mat3 uWorkingToOutputMatrix;
        uniform int uToneMapEnabled;

        float softShoulder(float x) {
            if (x <= 0.0) return 0.0;
            const float knee = 0.85;
            if (x <= knee) return x;
            float excess = x - knee;
            float headroom = 1.0 - knee;
            return knee + headroom * (excess / (excess + headroom));
        }

        vec3 linearToSrgb(vec3 c) {
            vec3 x = clamp(c, 0.0, 1.0);
            vec3 low = x * 12.92;
            vec3 high = vec3(1.055) * pow(max(x, vec3(0.00001)), vec3(1.0 / 2.4)) - vec3(0.055);
            return mix(high, low, lessThanEqual(x, vec3(0.0031308)));
        }

        void main() {
            vec4 scene = texture(uSceneTex, vTexCoord);
            vec3 working = scene.rgb;

            if (uToneMapEnabled == 1) {
                working = vec3(
                    softShoulder(working.r),
                    softShoulder(working.g),
                    softShoulder(working.b)
                );
            }

            vec3 linearOut = uWorkingToOutputMatrix * working;
            vec3 displayRgb = linearToSrgb(linearOut);
            fragColor = vec4(displayRgb, scene.a);
        }
    """.trimIndent()

    /**
     * Intermediate Node Pass Fragment Shader:
     * Executes a single non-destructive EditNode directly in linear scene-referred GL_RGBA16F space
     * without premature highlight/shadow clipping, then blends via blendMode & opacity.
     */
    val NODE_EVAL_FRAGMENT_SHADER = """
        #version 300 es
        precision highp float;

        in vec2 vTexCoord;
        out vec4 fragColor;

        uniform sampler2D uInputTex;
        uniform sampler2D uCurveLutTex;
        uniform int uNodeKind;   // 1=Exposure/Tone, 2=WhiteBalance, 3=ColorGrade, 4=Vignette, 5=Clarity, 6=Curves/Levels, 7=HSLMixer
        uniform int uBlendMode;  // 0=Normal, 1=Multiply, 2=Screen, 3=Overlay, 4=SoftLight, 5=Luminosity, 6=Color
        uniform float uOpacity;
        uniform vec4 uParams;
        uniform vec4 uParams2;
        uniform vec4 uMaskParams;      // x=maskType, y=inverted, z=feather, w=reserved
        uniform vec4 uWheelShadows;    // rgb=chromatic tint, a=luminance offset
        uniform vec4 uWheelMidtones;
        uniform vec4 uWheelHighlights;
        uniform vec2 uTexelSize;

        float luma(vec3 c) {
            return dot(c, vec3(0.2126, 0.7152, 0.0722));
        }

        vec3 linearToPerceptual(vec3 c) {
            vec3 x = clamp(c, 0.0, 1.0);
            vec3 low = x * 12.92;
            vec3 high = vec3(1.055) * pow(max(x, vec3(0.00001)), vec3(1.0 / 2.4)) - vec3(0.055);
            return mix(high, low, lessThanEqual(x, vec3(0.0031308)));
        }

        vec3 perceptualToLinear(vec3 c) {
            vec3 x = clamp(c, 0.0, 1.0);
            vec3 low = x / 12.92;
            vec3 high = pow(max((x + vec3(0.055)) / vec3(1.055), vec3(0.00001)), vec3(2.4));
            return mix(high, low, lessThanEqual(x, vec3(0.04045)));
        }

        vec3 rgbToHsv(vec3 c) {
            vec4 K = vec4(0.0, -1.0 / 3.0, 2.0 / 3.0, -1.0);
            vec4 p = mix(vec4(c.bg, K.wz), vec4(c.gb, K.xy), step(c.b, c.g));
            vec4 q = mix(vec4(p.xyw, c.r), vec4(c.r, p.yzx), step(p.x, c.r));
            float d = q.x - min(q.w, q.y);
            float e = 1.0e-5;
            return vec3(abs(q.z + (q.w - q.y) / (6.0 * d + e)), d / (q.x + e), q.x);
        }

        vec3 hsvToRgb(vec3 c) {
            vec4 K = vec4(1.0, 2.0 / 3.0, 1.0 / 3.0, 3.0);
            vec3 p = abs(fract(c.xxx + K.xyz) * 6.0 - K.www);
            return c.z * mix(K.xxx, clamp(p - K.xxx, 0.0, 1.0), c.y);
        }

        vec3 applyExposureTone(vec3 rgb, vec4 p, vec4 p2) {
            vec3 outRgb = max(rgb, vec3(0.0)) * exp2(p.x);
            float contrastPow = pow(2.0, p.y * 0.85);
            vec3 pivot = vec3(0.18);
            vec3 safePos = max(outRgb, vec3(0.00001));
            outRgb = pivot * pow(safePos / pivot, vec3(contrastPow));

            float lum = max(luma(outRgb), 0.0);
            float shadowMask = 1.0 - smoothstep(0.02, 0.35, lum);
            float highlightMask = smoothstep(0.35, 1.35, lum);
            outRgb = outRgb * exp2(p.w * 1.35 * shadowMask) * exp2(p.z * 1.15 * highlightMask);

            float whiteMask = smoothstep(0.45, 1.15, max(luma(outRgb), 0.0));
            outRgb = outRgb * exp2(p2.x * 0.95 * whiteMask);

            float blackLift = p2.y * 0.045;
            float toeMask = 1.0 - smoothstep(0.0, 0.28, max(luma(outRgb), 0.0));
            return max(outRgb + vec3(blackLift * toeMask), vec3(0.0));
        }

        vec3 applyCurveLevels(vec3 rgb) {
            vec3 clamped = clamp(rgb, 0.0, 1.0);
            vec3 excess = max(rgb - vec3(1.0), vec3(0.0));
            vec3 perc = linearToPerceptual(clamped);

            float halfTexel = 0.5 / 256.0;
            float scale = 255.0 / 256.0;
            float rOut = texture(uCurveLutTex, vec2(perc.r * scale + halfTexel, 0.5)).r;
            float gOut = texture(uCurveLutTex, vec2(perc.g * scale + halfTexel, 0.5)).g;
            float bOut = texture(uCurveLutTex, vec2(perc.b * scale + halfTexel, 0.5)).b;
            vec3 mappedLinear = perceptualToLinear(vec3(rOut, gOut, bOut));

            vec3 top1 = perceptualToLinear(texture(uCurveLutTex, vec2(1.0 - halfTexel, 0.5)).rgb);
            vec3 top0 = perceptualToLinear(texture(uCurveLutTex, vec2(1.0 - 5.0 / 256.0, 0.5)).rgb);
            vec3 topSlope = clamp((top1 - top0) * 16.0, vec3(0.15), vec3(2.5));
            return max(mappedLinear + excess * topSlope, vec3(0.0));
        }

        vec3 applyWhiteBalance(vec3 rgb, vec4 p) {
            float temp = p.x * 0.32;
            float tint = p.y * 0.24;
            vec3 gains = vec3(
                exp2(temp + tint * 0.35),
                exp2(-tint * 0.65),
                exp2(-temp + tint * 0.35)
            );
            return max(rgb * gains, vec3(0.0));
        }

        vec3 applyColorGrade(vec3 rgb, vec4 p, vec4 sh, vec4 mid, vec4 hi) {
            // 3-way scene-referred color wheels (Shadows, Midtones, Highlights) with balance pivot
            vec3 outRgb = max(rgb, vec3(0.0));
            float t = clamp(pow(max(luma(outRgb), 0.0), 0.45), 0.0, 1.25);
            float tb = clamp(t - p.z * 0.25, 0.0, 1.25);

            float wShadow = 1.0 - smoothstep(0.08, 0.52, tb);
            float wHigh = smoothstep(0.42, 0.92, tb);
            float wMid = clamp(1.0 - wShadow - wHigh, 0.0, 1.0);

            vec3 wheelTint = sh.rgb * wShadow + mid.rgb * wMid + hi.rgb * wHigh;
            float wheelLum = sh.a * 0.65 * wShadow + mid.a * 0.75 * wMid + hi.a * 0.65 * wHigh;

            outRgb = outRgb * exp2(wheelTint * 0.95 + vec3(wheelLum));
            outRgb = max(outRgb + sh.rgb * (0.016 * wShadow) + vec3(sh.a * 0.014 * wShadow), vec3(0.0));

            // Vibrance (chroma-aware) & Saturation in linear space
            float lum = luma(outRgb);
            float maxC = max(outRgb.r, max(outRgb.g, outRgb.b));
            float minC = min(outRgb.r, min(outRgb.g, outRgb.b));
            float approxSat = (maxC - minC) / max(maxC, 0.0001);
            float vibBoost = p.x * (1.0 - clamp(approxSat, 0.0, 1.0));
            float satFactor = max(0.0, 1.0 + p.y + vibBoost);
            return max(mix(vec3(lum), outRgb, satFactor), vec3(0.0));
        }

        vec3 applyHslMixer(vec3 rgb) {
            // HDR-safe selective 8-band HSL via baked 256x1 circular hue LUT
            vec3 safeRgb = max(rgb, vec3(0.0));
            float valScale = max(max(safeRgb.r, max(safeRgb.g, safeRgb.b)), 1.0);
            vec3 normRgb = safeRgb / valScale;
            vec3 hsv = rgbToHsv(normRgb);

            float u = fract(hsv.x) * (255.0 / 256.0) + (0.5 / 256.0);
            vec3 deltas = (texture(uCurveLutTex, vec2(u, 0.5)).rgb - vec3(0.5)) * 2.0;

            // Smoothly attenuate adjustments on low-saturation neutral grays to avoid artifacts
            float chromaWeight = smoothstep(0.02, 0.14, hsv.y);
            float newHue = fract(hsv.x + deltas.x * 0.10 * chromaWeight);
            float newSat = clamp(hsv.y * max(0.0, 1.0 + deltas.y * 0.95), 0.0, 1.0);
            vec3 shifted = hsvToRgb(vec3(newHue, newSat, hsv.z));
            float lumGain = exp2(deltas.z * 0.85 * chromaWeight);
            return max(shifted * valScale * lumGain, vec3(0.0));
        }

        vec3 applyVignette(vec3 rgb, vec4 p) {
            vec2 centered = (vTexCoord - vec2(0.5)) * 2.0;
            float dist = length(centered);
            float inner = max(0.1, 1.05 - p.y * 0.75);
            float mask = smoothstep(inner, 1.45, dist);
            float gain = exp2(p.x * 1.8 * mask);
            return max(rgb * gain, vec3(0.0));
        }

        vec3 applyClarity(vec3 rgb, vec4 p) {
            vec2 off = uTexelSize * 2.0;
            vec3 blur = (
                texture(uInputTex, vTexCoord + vec2(off.x, 0.0)).rgb +
                texture(uInputTex, vTexCoord - vec2(off.x, 0.0)).rgb +
                texture(uInputTex, vTexCoord + vec2(0.0, off.y)).rgb +
                texture(uInputTex, vTexCoord - vec2(0.0, off.y)).rgb
            ) * 0.25;
            vec3 detail = rgb - blur;
            return max(rgb + detail * (p.x * 0.9), vec3(0.0));
        }

        float computeMaskWeight(vec3 baseRgb, vec2 uv, vec4 mp) {
            int maskType = int(mp.x + 0.5);
            if (maskType <= 0) return 1.0;
            float feather = clamp(mp.z, 0.05, 1.0);
            float w = 1.0;
            if (maskType == 1) {
                // Radial Center spotlight
                float dist = length((uv - vec2(0.5)) * 2.0);
                float inner = clamp(0.62 - feather * 0.42, 0.12, 0.65);
                float outer = clamp(0.95 + feather * 0.45, inner + 0.08, 1.45);
                w = 1.0 - smoothstep(inner, outer, dist);
            } else if (maskType == 2) {
                // Top Gradient (in FBO texture space y=0 is image top)
                float startY = clamp(0.32 - feather * 0.28, 0.02, 0.45);
                float endY = clamp(0.55 + feather * 0.40, startY + 0.10, 0.98);
                w = 1.0 - smoothstep(startY, endY, uv.y);
            } else if (maskType == 3) {
                // Highlights luminance range mask
                float percL = pow(clamp(luma(baseRgb), 0.0, 1.5), 1.0 / 2.2);
                float lo = clamp(0.52 - feather * 0.30, 0.15, 0.60);
                float hi = clamp(0.70 + feather * 0.26, lo + 0.08, 1.05);
                w = smoothstep(lo, hi, percL);
            } else if (maskType == 4) {
                // Shadows luminance range mask
                float percL = pow(clamp(luma(baseRgb), 0.0, 1.5), 1.0 / 2.2);
                float lo = clamp(0.24 - feather * 0.18, 0.02, 0.35);
                float hi = clamp(0.42 + feather * 0.32, lo + 0.08, 0.85);
                w = 1.0 - smoothstep(lo, hi, percL);
            }
            return (mp.y > 0.5) ? (1.0 - w) : w;
        }

        vec3 applyBlend(vec3 base, vec3 top, int mode) {
            if (mode == 0) return top;
            vec3 b = clamp(base, 0.0, 1.0);
            vec3 t = clamp(top, 0.0, 1.0);
            if (mode == 1) return base * top;
            if (mode == 2) return vec3(1.0) - (vec3(1.0) - b) * (vec3(1.0) - t);
            if (mode == 3) {
                vec3 dark = 2.0 * b * t;
                vec3 light = vec3(1.0) - 2.0 * (vec3(1.0) - b) * (vec3(1.0) - t);
                return mix(light, dark, lessThan(b, vec3(0.5)));
            }
            if (mode == 4) {
                return (vec3(1.0) - 2.0 * t) * b * b + 2.0 * t * b;
            }
            if (mode == 5) {
                float baseL = max(luma(base), 0.0001);
                float topL = max(luma(top), 0.0);
                return base * (topL / baseL);
            }
            if (mode == 6) {
                float baseL = max(luma(base), 0.0);
                float topL = max(luma(top), 0.0001);
                return top * (baseL / topL);
            }
            return top;
        }

        void main() {
            vec4 src = texture(uInputTex, vTexCoord);
            vec3 base = src.rgb;
            vec3 processed = base;

            if (uNodeKind == 1) {
                processed = applyExposureTone(base, uParams, uParams2);
            } else if (uNodeKind == 2) {
                processed = applyWhiteBalance(base, uParams);
            } else if (uNodeKind == 3) {
                processed = applyColorGrade(base, uParams, uWheelShadows, uWheelMidtones, uWheelHighlights);
            } else if (uNodeKind == 4) {
                processed = applyVignette(base, uParams);
            } else if (uNodeKind == 5) {
                processed = applyClarity(base, uParams);
            } else if (uNodeKind == 6) {
                processed = applyCurveLevels(base);
            } else if (uNodeKind == 7) {
                processed = applyHslMixer(base);
            }

            vec3 blended = applyBlend(base, processed, uBlendMode);
            float maskWeight = computeMaskWeight(base, vTexCoord, uMaskParams);
            vec3 finalRgb = mix(base, blended, clamp(uOpacity * maskWeight, 0.0, 1.0));
            fragColor = vec4(finalRgb, src.a);
        }
    """.trimIndent()
}
