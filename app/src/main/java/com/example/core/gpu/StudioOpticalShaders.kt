package com.example.core.gpu

/**
 * Modular GLSL ES 3.00 optical, atmospheric, and noise-reduction shader kernels
 * spliced into [StudioShaders.NODE_EVAL_FRAGMENT_SHADER].
 *
 * All kernels operate directly inside the 16-bit linear scene-referred GL_RGBA16F
 * FBO pipeline and stay strictly within an 8-texel spatial halo so tiled 50MP+
 * processing never exhibits seam artifacts.
 */
object StudioOpticalShaders {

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
    """.trimIndent()
}
