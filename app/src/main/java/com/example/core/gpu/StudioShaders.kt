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
        uniform vec4 uSourceCropUv; // (left, top, width, height) in source texture UV space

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
            vec2 srcUv = uSourceCropUv.xy + vTexCoord * uSourceCropUv.zw;
            vec4 sampleColor = texture(uSourceTex, srcUv);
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
        uniform sampler2D uMaskOverlayTex;
        uniform mat3 uWorkingToOutputMatrix;
        uniform int uToneMapEnabled;
        uniform float uToneRollOffAmount;
        uniform float uMaskOverlayAlpha;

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

        vec3 sanitizeDisplayLinear(vec3 rawRgb) {
            bvec3 bad = bvec3(
                isnan(rawRgb.r) || isinf(rawRgb.r),
                isnan(rawRgb.g) || isinf(rawRgb.g),
                isnan(rawRgb.b) || isinf(rawRgb.b)
            );
            return mix(max(rawRgb, vec3(0.0)), vec3(0.0), bad);
        }

        void main() {
            vec4 scene = texture(uSceneTex, vTexCoord);
            vec3 working = sanitizeDisplayLinear(scene.rgb);

            if (uToneMapEnabled == 1 && uToneRollOffAmount > 0.001) {
                vec3 shoulder = vec3(
                    softShoulder(working.r),
                    softShoulder(working.g),
                    softShoulder(working.b)
                );
                working = mix(working, shoulder, clamp(uToneRollOffAmount, 0.0, 1.0));
            }

            vec3 linearOut = uWorkingToOutputMatrix * working;
            vec3 displayRgb = linearToSrgb(linearOut);

            if (uMaskOverlayAlpha > 0.001) {
                float rawMask = texture(uMaskOverlayTex, vTexCoord).r;
                float maskCov = (isnan(rawMask) || isinf(rawMask)) ? 0.0 : clamp(rawMask, 0.0, 1.0);
                vec3 rubyTint = mix(vec3(0.92, 0.16, 0.26), vec3(0.98, 0.42, 0.20), maskCov * 0.35);
                displayRgb = mix(displayRgb, rubyTint, maskCov * clamp(uMaskOverlayAlpha, 0.0, 0.85));
            }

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
        uniform sampler2D uNodeMaskTex;
        uniform int uHasNodeMaskTex;
        uniform int uNodeKind;   // 1=Exposure/Tone, 2=WhiteBalance, 3=ColorGrade, 4=Vignette, 5=Detail/Structure/Sharpen, 6=Curves/Levels, 7=HSLMixer, 8=FilmGrain, 9=GeometryTransform, 10=NoiseReduction, 11=Dehaze, 12=BloomGlow, 13=Halation, 14=ChromaticAberration, 15=HealRetouch, 16=SelectivePoints, 17=AiRestore
        uniform int uBlendMode;  // 0=Normal, 1=Multiply, 2=Screen, 3=Overlay, 4=SoftLight, 5=Luminosity, 6=Color
        uniform float uOpacity;
        uniform vec4 uParams;
        uniform vec4 uParams2;
        uniform vec4 uMaskParams;      // x=maskType, y=inverted, z=feather, w=reserved
        uniform vec4 uWheelShadows;    // rgb=chromatic tint, a=luminance offset
        uniform vec4 uWheelMidtones;
        uniform vec4 uWheelHighlights;
        uniform mat3 uGeomMatrix;
        uniform vec4 uGeomSourceWindow; // xy=srcLeft,srcTop; zw=srcWidth,srcHeight (0,0,1,1 full-frame)
        uniform vec2 uTexelSize;
        uniform vec4 uTileUvWindow;
        uniform float uFullImageAspect;
${StudioHealingShaders.HEALING_UNIFORMS_GLSL}
${StudioSelectiveShaders.SELECTIVE_UNIFORMS_GLSL}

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
            float t = clamp(pow(max(luma(outRgb), 1e-6), 0.45), 0.0, 1.25);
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

        vec3 applyColour(vec3 rgb, vec4 p) {
            // p: x=saturation, y=vibrance, z=warmth
            vec3 outRgb = max(rgb, vec3(0.0));
            float warm = p.z * 0.24;
            if (abs(warm) > 0.0005) {
                outRgb *= vec3(exp2(warm), 1.0, exp2(-warm));
            }
            float lum = luma(outRgb);
            float maxC = max(outRgb.r, max(outRgb.g, outRgb.b));
            float minC = min(outRgb.r, min(outRgb.g, outRgb.b));
            float approxSat = (maxC - minC) / max(maxC, 0.0001);
            float vibBoost = p.y * (1.0 - clamp(approxSat, 0.0, 1.0));
            float satFactor = max(0.0, 1.0 + p.x + vibBoost);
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

        float samplePercLuma(vec2 uv) {
            return pow(max(luma(max(texture(uInputTex, uv).rgb, vec3(0.0))), 1e-6), 0.45);
        }

        float sampleRing8(vec2 uv, vec2 radiusUv) {
            vec2 diag = radiusUv * 0.7071;
            float sum =
                samplePercLuma(uv + vec2(radiusUv.x, 0.0)) +
                samplePercLuma(uv - vec2(radiusUv.x, 0.0)) +
                samplePercLuma(uv + vec2(0.0, radiusUv.y)) +
                samplePercLuma(uv - vec2(0.0, radiusUv.y)) +
                samplePercLuma(uv + vec2(diag.x, diag.y)) +
                samplePercLuma(uv + vec2(-diag.x, diag.y)) +
                samplePercLuma(uv + vec2(diag.x, -diag.y)) +
                samplePercLuma(uv + vec2(-diag.x, -diag.y));
            return sum * 0.125;
        }

        vec3 applyDetailAndStructure(vec3 rgb, vec4 p, vec4 p2) {
            // p: x=clarity, y=structure, z=sharpenAmount, w=sharpenRadius; p2: x=haloControl
            vec3 safeRgb = max(rgb, vec3(0.0));
            float baseLinLuma = max(luma(safeRgb), 1e-6);
            float centerL = pow(baseLinLuma, 0.45);
            float targetL = centerL;

            // 1) Edge-aware sharpening with anti-ringing neighborhood clamp & halo control
            if (p.z > 0.0005) {
                vec2 r = clamp(p.w, 0.5, 3.0) * uTexelSize;
                float nE = samplePercLuma(vTexCoord + vec2(r.x, 0.0));
                float nW = samplePercLuma(vTexCoord - vec2(r.x, 0.0));
                float nN = samplePercLuma(vTexCoord + vec2(0.0, r.y));
                float nS = samplePercLuma(vTexCoord - vec2(0.0, r.y));
                float fineBlur = (nE + nW + nN + nS + sampleRing8(vTexCoord, r) * 4.0) * 0.125;

                float minL = min(centerL, min(min(nE, nW), min(nN, nS)));
                float maxL = max(centerL, max(max(nE, nW), max(nN, nS)));
                float edgeSpan = maxL - minL;
                float noiseGate = smoothstep(0.004, 0.025, edgeSpan);
                float highlightProtect = 1.0 - smoothstep(0.88, 1.40, baseLinLuma);

                float rawSharp = (centerL - fineBlur) * (p.z * 2.15) * noiseGate * highlightProtect;
                float margin = mix(0.16, 0.018, clamp(p2.x, 0.0, 1.0)) * max(edgeSpan + 0.04, 0.05);
                float sharpClamped = clamp(centerL + rawSharp, max(0.0, minL - margin), maxL + margin);
                targetL += (sharpClamped - centerL);
            }

            // 2) Structure: medium-radius micro-detail enhancement with soft compression
            if (abs(p.y) > 0.0005) {
                float medBlur = sampleRing8(vTexCoord, uTexelSize * 3.0);
                float detail = centerL - medBlur;
                float softDetail = detail / (1.0 + abs(detail) * 2.8);
                float midWeight = smoothstep(0.02, 0.16, centerL) * (1.0 - smoothstep(0.85, 1.25, centerL));
                targetL += softDetail * (p.y * 0.95) * midWeight;
            }

            // 3) Clarity: broader midtone local contrast without crushing blacks or blowing highlights
            if (abs(p.x) > 0.0005) {
                float broadBlur = sampleRing8(vTexCoord, uTexelSize * 6.5);
                float localDelta = centerL - broadBlur;
                float midBell = smoothstep(0.03, 0.22, centerL) * (1.0 - smoothstep(0.76, 1.08, centerL));
                targetL += (localDelta / (1.0 + abs(localDelta) * 1.8)) * (p.x * 0.72) * midBell;
            }

            float newPercL = max(targetL, 1e-6);
            float gain = clamp(pow(newPercL / max(centerL, 0.0001), 2.2222), 0.25, 3.0);
            return max(safeRgb * gain, vec3(0.0));
        }

        float grainHash21(vec2 p, float seed) {
            vec3 p3 = fract(vec3(p.xyx + vec3(seed * 0.1031, seed * 0.11369, seed * 0.13787)) * 0.1031);
            p3 += dot(p3, p3.yzx + 33.33);
            return fract((p3.x + p3.y) * p3.z);
        }

        float grainValueNoise(vec2 coord, float seed) {
            vec2 i = floor(coord);
            vec2 f = fract(coord);
            vec2 u = f * f * (3.0 - 2.0 * f);
            float a = grainHash21(i, seed);
            float b = grainHash21(i + vec2(1.0, 0.0), seed);
            float c = grainHash21(i + vec2(0.0, 1.0), seed);
            float d = grainHash21(i + vec2(1.0, 1.0), seed);
            return mix(mix(a, b, u.x), mix(c, d, u.x), u.y);
        }

        vec3 applyFilmGrain(vec3 rgb, vec4 p, vec4 p2) {
            // p: x=amount, y=size, z=roughness, w=shadowWeight; p2: x=midtoneWeight, y=highlightWeight, z=seed
            vec3 safeRgb = max(rgb, vec3(0.0));
            float aspect = max(uFullImageAspect, 0.1);
            vec2 canonGrid = (aspect >= 1.0)
                ? vec2(2048.0, 2048.0 / aspect)
                : vec2(2048.0 * aspect, 2048.0);
            float grainScale = clamp(p.y, 0.5, 3.0) * 1.35;
            vec2 fullUv = uTileUvWindow.xy + vTexCoord * uTileUvWindow.zw;
            vec2 gCoord = (fullUv * canonGrid) / grainScale;

            float seed = p2.z;
            float oct1 = grainValueNoise(gCoord, seed);
            float oct2 = grainValueNoise(gCoord * 2.13 + vec2(19.7, 37.3), seed + 17.0);
            float rawNoise = mix(oct1, oct1 * 0.45 + oct2 * 0.55, clamp(p.z, 0.0, 1.0)) * 2.0 - 1.0;
            float chromaNoise = grainValueNoise(gCoord * 0.85 + vec2(7.3, 11.9), seed + 53.0) * 2.0 - 1.0;

            float t = clamp(pow(max(luma(safeRgb), 1e-6), 0.45), 0.0, 1.2);
            float wSh = 1.0 - smoothstep(0.06, 0.42, t);
            float wHi = smoothstep(0.55, 0.96, t);
            float wMid = clamp(1.0 - wSh - wHi, 0.0, 1.0);
            float toneWeight = clamp(wSh * p.w + wMid * p2.x + wHi * p2.y, 0.0, 1.5);

            float strength = p.x * toneWeight;
            vec3 grainVec = vec3(
                rawNoise + chromaNoise * 0.08,
                rawNoise,
                rawNoise - chromaNoise * 0.09
            ) * strength;

            vec3 outRgb = safeRgb * (vec3(1.0) + grainVec * 0.34) + grainVec * (0.015 * wSh);
            return max(outRgb, vec3(0.0));
        }

        vec4 applyGeometryTransform(vec4 cropWindow, vec4 lensInfo) {
            // cropWindow: x=left, y=top, z=width, w=height
            // lensInfo: x=lensK1, y=sourceAspect
            vec2 frameUv = vec2(
                cropWindow.x + vTexCoord.x * cropWindow.z,
                cropWindow.y + vTexCoord.y * cropWindow.w
            );
            vec2 centered = frameUv * 2.0 - vec2(1.0);
            vec3 h = uGeomMatrix * vec3(centered, 1.0);
            if (abs(h.z) < 0.05) {
                return vec4(0.0, 0.0, 0.0, 1.0);
            }
            vec2 n = h.xy / h.z;

            // Aspect-normalized Brown-Conrady radial lens distortion
            float k1 = lensInfo.x;
            if (abs(k1) > 0.0001) {
                float asp = max(lensInfo.y, 0.05);
                vec2 metric = (asp >= 1.0) ? vec2(n.x, n.y / asp) : vec2(n.x * asp, n.y);
                float r2 = min(dot(metric, metric), 4.0);
                float radialScale = max(1.0 + k1 * r2, 0.25);
                n *= radialScale;
            }

            vec2 uvIn = n * 0.5 + vec2(0.5);
            if (uvIn.x < 0.0 || uvIn.x > 1.0 || uvIn.y < 0.0 || uvIn.y > 1.0) {
                return vec4(0.0, 0.0, 0.0, 1.0);
            }
            vec2 edgeDist = min(uvIn, vec2(1.0) - uvIn);
            vec2 srcSpan = max(uGeomSourceWindow.zw, vec2(0.0001));
            vec2 localSrcUv = clamp((uvIn - uGeomSourceWindow.xy) / srcSpan, vec2(0.0), vec2(1.0));
            float aaEdge = smoothstep(0.0, max(uTexelSize.x, uTexelSize.y) * 1.25, min(edgeDist.x, edgeDist.y));
            vec4 sampled = texture(uInputTex, localSrcUv);
            return vec4(max(sampled.rgb, vec3(0.0)) * aaEdge, sampled.a);
        }

${StudioOpticalShaders.OPTICAL_FUNCTIONS_GLSL}

${StudioHealingShaders.HEALING_FUNCTIONS_GLSL}

${StudioSelectiveShaders.SELECTIVE_FUNCTIONS_GLSL}

${StudioAiRestoreShaders.AI_RESTORE_FUNCTIONS_GLSL}

${StudioStyleShaders.STYLE_FUNCTIONS_GLSL}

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
                float percL = pow(clamp(luma(baseRgb), 1e-6, 1.5), 1.0 / 2.2);
                float lo = clamp(0.52 - feather * 0.30, 0.15, 0.60);
                float hi = clamp(0.70 + feather * 0.26, lo + 0.08, 1.05);
                w = smoothstep(lo, hi, percL);
            } else if (maskType == 4) {
                // Shadows luminance range mask
                float percL = pow(clamp(luma(baseRgb), 1e-6, 1.5), 1.0 / 2.2);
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
                float baseL = max(luma(base), 0.0005);
                float topL = max(luma(top), 0.0);
                float ratio = clamp(topL / baseL, 0.0, 8.0);
                return base * ratio;
            }
            if (mode == 6) {
                float baseL = max(luma(base), 0.0);
                float topL = max(luma(top), 0.0005);
                float ratio = clamp(baseL / topL, 0.0, 8.0);
                return top * ratio;
            }
            return top;
        }

        vec3 sanitizeLinearRgb(vec3 rawRgb, vec3 fallbackRgb) {
            bvec3 bad = bvec3(
                isnan(rawRgb.r) || isinf(rawRgb.r),
                isnan(rawRgb.g) || isinf(rawRgb.g),
                isnan(rawRgb.b) || isinf(rawRgb.b)
            );
            return mix(clamp(rawRgb, vec3(0.0), vec3(64.0)), fallbackRgb, bad);
        }

        void main() {
            if (uNodeKind == 9) {
                fragColor = applyGeometryTransform(uParams, uParams2);
                return;
            }

            vec4 src = texture(uInputTex, vTexCoord);
            vec3 base = sanitizeLinearRgb(src.rgb, vec3(0.0));
            vec3 processed = base;

            vec2 fullUv = uTileUvWindow.xy + vTexCoord * uTileUvWindow.zw;
            if (uNodeKind == 1) {
                processed = applyExposureTone(base, uParams, uParams2);
            } else if (uNodeKind == 2) {
                processed = applyWhiteBalance(base, uParams);
            } else if (uNodeKind == 3) {
                processed = applyColorGrade(base, uParams, uWheelShadows, uWheelMidtones, uWheelHighlights);
            } else if (uNodeKind == 4) {
                processed = applyVignetteOptics(base, uParams, uParams2);
            } else if (uNodeKind == 5) {
                processed = applyDetailAndStructure(base, uParams, uParams2);
            } else if (uNodeKind == 6) {
                processed = applyCurveLevels(base);
            } else if (uNodeKind == 7) {
                processed = applyHslMixer(base);
            } else if (uNodeKind == 8) {
                processed = applyFilmGrain(base, uParams, uParams2);
            } else if (uNodeKind == 10) {
                processed = applyNoiseReduction(base, uParams);
            } else if (uNodeKind == 11) {
                processed = applyDehaze(base, uParams);
            } else if (uNodeKind == 12) {
                processed = applyBloomGlow(base, uParams);
            } else if (uNodeKind == 13) {
                processed = applyHalation(base, uParams);
            } else if (uNodeKind == 14) {
                processed = applyChromaticAberration(base, uParams);
            } else if (uNodeKind == 15) {
                processed = applyHealRetouch(base);
            } else if (uNodeKind == 16) {
                processed = applySelectivePoints(base);
            } else if (uNodeKind == 17) {
                processed = applyAiRestore(base, uParams, uParams2);
            } else if (uNodeKind == 18) {
                processed = applyLensBlur(base, uParams, uParams2);
            } else if (uNodeKind == 19) {
                processed = applyMotionBlur(base, uParams, uParams2);
            } else if (uNodeKind == 20) {
                processed = applyColour(base, uParams);
            } else if (uNodeKind == 21) {
                processed = applyDramaStyle(base, vTexCoord, uParams, uParams2, uWheelShadows, uWheelMidtones);
            } else if (uNodeKind == 22) {
                processed = applyVintageStyle(base, vTexCoord, fullUv, uParams, uParams2, uWheelShadows, uWheelMidtones);
            } else if (uNodeKind == 23) {
                processed = applyRetroLuxStyle(base, fullUv, uParams, uParams2, uWheelShadows, uWheelMidtones, uWheelHighlights);
            } else if (uNodeKind == 24) {
                processed = applyGrungeStyle(base, fullUv, uParams, uParams2, uWheelShadows, uWheelMidtones);
            } else if (uNodeKind == 25) {
                processed = applyNoirStyle(base, fullUv, uParams, uParams2, uWheelShadows);
            } else if (uNodeKind == 26) {
                processed = applyGlamourGlowStyle(base, vTexCoord, uParams, uParams2);
            } else if (uNodeKind == 27) {
                processed = applyBlackWhiteStyle(base, fullUv, uParams, uParams2);
            } else if (uNodeKind == 28) {
                processed = applyTonalContrast(base, vTexCoord, uParams, uParams2);
            }

            vec3 safeProcessed = sanitizeLinearRgb(processed, base);
            vec3 blended = sanitizeLinearRgb(applyBlend(base, safeProcessed, uBlendMode), base);
            float rawMask = (uHasNodeMaskTex == 1)
                ? texture(uNodeMaskTex, vTexCoord).r
                : computeMaskWeight(base, fullUv, uMaskParams);
            float maskWeight = (isnan(rawMask) || isinf(rawMask)) ? 0.0 : clamp(rawMask, 0.0, 1.0);
            vec3 finalRgb = mix(base, blended, clamp(uOpacity * maskWeight, 0.0, 1.0));
            fragColor = vec4(sanitizeLinearRgb(finalRgb, base), src.a);
        }
    """.trimIndent()
}
