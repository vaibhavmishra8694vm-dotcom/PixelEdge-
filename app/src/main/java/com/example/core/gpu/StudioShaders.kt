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
        uniform int uNodeKind;   // 1=Exposure/Tone, 2=WhiteBalance, 3=ColorGrade, 4=Vignette, 5=Clarity
        uniform int uBlendMode;  // 0=Normal, 1=Multiply, 2=Screen, 3=Overlay, 4=SoftLight, 5=Luminosity, 6=Color
        uniform float uOpacity;
        uniform vec4 uParams;
        uniform vec2 uTexelSize;

        float luma(vec3 c) {
            return dot(c, vec3(0.2126, 0.7152, 0.0722));
        }

        vec3 applyExposureTone(vec3 rgb, vec4 p) {
            // p.x = exposureEv [-4..4], p.y = contrast [-1..1], p.z = highlights [-1..1], p.w = shadows [-1..1]
            vec3 outRgb = rgb * exp2(p.x);

            // Scene-referred mid-gray (0.18) S-curve contrast pivot
            float contrastPow = pow(2.0, p.y * 0.85);
            vec3 pivot = vec3(0.18);
            vec3 safePos = max(outRgb, vec3(0.00001));
            outRgb = pivot * pow(safePos / pivot, vec3(contrastPow));

            // Smooth shadow/highlight recovery masks in linear space
            float lum = max(luma(outRgb), 0.0);
            float shadowMask = 1.0 - smoothstep(0.02, 0.35, lum);
            float highlightMask = smoothstep(0.35, 1.35, lum);

            float shadowGain = exp2(p.w * 1.35 * shadowMask);
            float highlightGain = exp2(p.z * 1.15 * highlightMask);
            outRgb = outRgb * shadowGain * highlightGain;
            return max(outRgb, vec3(0.0));
        }

        vec3 applyWhiteBalance(vec3 rgb, vec4 p) {
            // p.x = temperature [-1..1], p.y = tint [-1..1]
            float temp = p.x * 0.32;
            float tint = p.y * 0.24;
            vec3 gains = vec3(
                exp2(temp + tint * 0.35),
                exp2(-tint * 0.65),
                exp2(-temp + tint * 0.35)
            );
            return max(rgb * gains, vec3(0.0));
        }

        vec3 applyColorGrade(vec3 rgb, vec4 p) {
            // p.x = vibrance [-1..1], p.y = saturation [-1..1]
            float lum = luma(rgb);
            float maxC = max(rgb.r, max(rgb.g, rgb.b));
            float minC = min(rgb.r, min(rgb.g, rgb.b));
            float approxSat = (maxC - minC) / max(maxC, 0.0001);
            float vibBoost = p.x * (1.0 - clamp(approxSat, 0.0, 1.0));
            float satFactor = max(0.0, 1.0 + p.y + vibBoost);
            return max(mix(vec3(lum), rgb, satFactor), vec3(0.0));
        }

        vec3 applyVignette(vec3 rgb, vec4 p) {
            // p.x = amount [-1..1] (negative darkens edges, positive brightens), p.y = feather [0.15..1]
            vec2 centered = (vTexCoord - vec2(0.5)) * 2.0;
            float dist = length(centered);
            float inner = max(0.1, 1.05 - p.y * 0.75);
            float mask = smoothstep(inner, 1.45, dist);
            float gain = exp2(p.x * 1.8 * mask);
            return max(rgb * gain, vec3(0.0));
        }

        vec3 applyClarity(vec3 rgb, vec4 p) {
            // Unsharp local micro-contrast in linear space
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

        vec3 applyBlend(vec3 base, vec3 top, int mode) {
            if (mode == 0) return top;
            vec3 b = clamp(base, 0.0, 1.0);
            vec3 t = clamp(top, 0.0, 1.0);
            if (mode == 1) return base * top; // Multiply
            if (mode == 2) return vec3(1.0) - (vec3(1.0) - b) * (vec3(1.0) - t); // Screen
            if (mode == 3) { // Overlay
                vec3 dark = 2.0 * b * t;
                vec3 light = vec3(1.0) - 2.0 * (vec3(1.0) - b) * (vec3(1.0) - t);
                return mix(light, dark, lessThan(b, vec3(0.5)));
            }
            if (mode == 4) { // Soft Light
                return (vec3(1.0) - 2.0 * t) * b * b + 2.0 * t * b;
            }
            if (mode == 5) { // Luminosity
                float baseL = max(luma(base), 0.0001);
                float topL = max(luma(top), 0.0);
                return base * (topL / baseL);
            }
            if (mode == 6) { // Color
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
                processed = applyExposureTone(base, uParams);
            } else if (uNodeKind == 2) {
                processed = applyWhiteBalance(base, uParams);
            } else if (uNodeKind == 3) {
                processed = applyColorGrade(base, uParams);
            } else if (uNodeKind == 4) {
                processed = applyVignette(base, uParams);
            } else if (uNodeKind == 5) {
                processed = applyClarity(base, uParams);
            }

            vec3 blended = applyBlend(base, processed, uBlendMode);
            vec3 finalRgb = mix(base, blended, clamp(uOpacity, 0.0, 1.0));
            fragColor = vec4(finalRgb, src.a);
        }
    """.trimIndent()
}
