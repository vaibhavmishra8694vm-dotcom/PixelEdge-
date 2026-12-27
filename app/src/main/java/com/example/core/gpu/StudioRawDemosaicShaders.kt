package com.example.core.gpu

/**
 * GLSL ES 3.00 GPU Malvar-He-Cutler (gradient-corrected) RAW Bayer demosaic shader.
 *
 * Reads a single-channel unsigned 16-bit Bayer texture (`GL_R16UI` / `usampler2D`),
 * performs black/white level linearization keeping highlights above `1.0`, applies
 * `AsShotNeutral` white balance, multiplies by the interpolated CameraRGB -> linear
 * working-space 3x3 matrix, and applies `BaselineExposure` EV gain directly into
 * a `GL_RGBA16F` linear scene-referred FBO.
 */
object StudioRawDemosaicShaders {

    val BAYER_DEMOSAIC_FRAGMENT_SHADER = """
        #version 300 es
        precision highp float;
        precision highp usampler2D;

        in vec2 vTexCoord;
        out vec4 fragColor;

        uniform usampler2D uRawBayerTex;
        uniform ivec2 uTexSize;
        uniform ivec2 uCfaOrigin;      // active-area offset modulo 2
        uniform int uCfaPhase;         // 0=RGGB, 1=GRBG, 2=GBRG, 3=BGGR
        uniform vec4 uBlackLevels;     // (bl00, bl10, bl01, bl11)
        uniform vec3 uWhiteLevels;     // (wlR, wlG, wlB)
        uniform vec3 uWbGains;         // (rGain, gGain, bGain)
        uniform float uExposureGain;   // pow(2.0, BaselineExposure)
        uniform mat3 uCameraToWorking; // column-major CameraRGB -> Linear sRGB/Display P3

        // Returns 0=R, 1=G, 2=B for active-area coordinate p
        int cfaColor(ivec2 p) {
            int ix = ((p.y & 1) << 1) | (p.x & 1);
            if (uCfaPhase == 0) { // RGGB
                return (ix == 0) ? 0 : ((ix == 3) ? 2 : 1);
            } else if (uCfaPhase == 1) { // GRBG
                return (ix == 1) ? 0 : ((ix == 2) ? 2 : 1);
            } else if (uCfaPhase == 2) { // GBRG
                return (ix == 2) ? 0 : ((ix == 1) ? 2 : 1);
            } else { // BGGR
                return (ix == 3) ? 0 : ((ix == 0) ? 2 : 1);
            }
        }

        float fetchLinear(ivec2 pos) {
            ivec2 clamped = clamp(pos, ivec2(0), uTexSize - ivec2(1));
            float raw = float(texelFetch(uRawBayerTex, clamped, 0).r);
            ivec2 absP = clamped + uCfaOrigin;
            int blIdx = ((absP.y & 1) << 1) | (absP.x & 1);
            float bl = (blIdx == 0) ? uBlackLevels.x
                : ((blIdx == 1) ? uBlackLevels.y
                : ((blIdx == 2) ? uBlackLevels.z : uBlackLevels.w));
            int ch = cfaColor(absP);
            float wl = (ch == 0) ? uWhiteLevels.x : ((ch == 1) ? uWhiteLevels.y : uWhiteLevels.z);
            float denom = max(wl - bl, 1.0);
            // Keep highlights above 1.0 unclamped in GL_RGBA16F pipeline
            return max((raw - bl) / denom, 0.0);
        }

        void main() {
            ivec2 px = clamp(ivec2(vTexCoord * vec2(uTexSize)), ivec2(0), uTexSize - ivec2(1));
            ivec2 absP = px + uCfaOrigin;
            int color = cfaColor(absP);

            float c  = fetchLinear(px);
            float n1 = fetchLinear(px + ivec2(0, -1));
            float s1 = fetchLinear(px + ivec2(0,  1));
            float w1 = fetchLinear(px + ivec2(-1, 0));
            float e1 = fetchLinear(px + ivec2( 1, 0));
            float n2 = fetchLinear(px + ivec2(0, -2));
            float s2 = fetchLinear(px + ivec2(0,  2));
            float w2 = fetchLinear(px + ivec2(-2, 0));
            float e2 = fetchLinear(px + ivec2( 2, 0));
            float nw = fetchLinear(px + ivec2(-1, -1));
            float ne = fetchLinear(px + ivec2( 1, -1));
            float sw = fetchLinear(px + ivec2(-1,  1));
            float se = fetchLinear(px + ivec2( 1,  1));

            float r;
            float g;
            float b;
            if (color == 0) {
                r = c;
                g = (4.0 * c + 2.0 * (n1 + s1 + w1 + e1) - (n2 + s2 + w2 + e2)) * 0.125;
                b = (6.0 * c + 2.0 * (nw + ne + sw + se) - 1.5 * (n2 + s2 + w2 + e2)) * 0.125;
            } else if (color == 2) {
                b = c;
                g = (4.0 * c + 2.0 * (n1 + s1 + w1 + e1) - (n2 + s2 + w2 + e2)) * 0.125;
                r = (6.0 * c + 2.0 * (nw + ne + sw + se) - 1.5 * (n2 + s2 + w2 + e2)) * 0.125;
            } else {
                g = c;
                int neighborColor = cfaColor(absP ^ ivec2(1, 0));
                float hGrad = (5.0 * c + 4.0 * (w1 + e1) - (w2 + e2 + nw + ne + sw + se) + 0.5 * (n2 + s2)) * 0.125;
                float vGrad = (5.0 * c + 4.0 * (n1 + s1) - (n2 + s2 + nw + ne + sw + se) + 0.5 * (w2 + e2)) * 0.125;
                if (neighborColor == 0) {
                    r = hGrad;
                    b = vGrad;
                } else {
                    r = vGrad;
                    b = hGrad;
                }
            }

            vec3 wbRgb = max(vec3(r, g, b), vec3(0.0)) * uWbGains;
            vec3 working = max(uCameraToWorking * wbRgb * uExposureGain, vec3(0.0));
            fragColor = vec4(working, 1.0);
        }
    """.trimIndent()

    /**
     * Converts linear scene-referred FP16 FBO values to normalized 16-bit unsigned values
     * encoded in `GL_RGBA16F` (`[0..1]` clamped after display OETF or linear transfer) for
     * true 16-bit TIFF readback via `glReadPixels(GL_HALF_FLOAT)`.
     */
    val LINEAR_TO_TIFF16_FRAGMENT_SHADER = """
        #version 300 es
        precision highp float;

        in vec2 vTexCoord;
        out vec4 fragColor;

        uniform sampler2D uSceneTex;
        uniform mat3 uWorkingToOutputMatrix;
        uniform int uToneMapEnabled;
        uniform float uToneRollOffAmount;

        float softShoulder(float x) {
            if (x <= 0.0) return 0.0;
            const float knee = 0.85;
            if (x <= knee) return x;
            float excess = x - knee;
            float headroom = 1.0 - knee;
            return knee + headroom * (excess / (excess + headroom));
        }

        vec3 sanitizeDisplayLinear(vec3 rawRgb) {
            bvec3 bad = bvec3(
                isnan(rawRgb.r) || isinf(rawRgb.r),
                isnan(rawRgb.g) || isinf(rawRgb.g),
                isnan(rawRgb.b) || isinf(rawRgb.b)
            );
            return mix(max(rawRgb, vec3(0.0)), vec3(0.0), bad);
        }

        vec3 linearToSrgb(vec3 c) {
            vec3 x = clamp(c, 0.0, 1.0);
            vec3 low = x * 12.92;
            vec3 high = vec3(1.055) * pow(max(x, vec3(0.00001)), vec3(1.0 / 2.4)) - vec3(0.055);
            return mix(high, low, lessThanEqual(x, vec3(0.0031308)));
        }

        void main() {
            vec3 working = sanitizeDisplayLinear(texture(uSceneTex, vTexCoord).rgb);
            if (uToneMapEnabled == 1 && uToneRollOffAmount > 0.001) {
                vec3 shoulder = vec3(
                    softShoulder(working.r),
                    softShoulder(working.g),
                    softShoulder(working.b)
                );
                working = mix(working, shoulder, clamp(uToneRollOffAmount, 0.0, 1.0));
            }
            vec3 target = uWorkingToOutputMatrix * working;
            fragColor = vec4(linearToSrgb(target), 1.0);
        }
    """.trimIndent()
}
