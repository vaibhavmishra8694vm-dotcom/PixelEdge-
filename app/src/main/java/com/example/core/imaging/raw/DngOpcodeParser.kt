package com.example.core.imaging.raw

import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.max

/**
 * Parsed DNG `WarpRectilinear` (opcode id 1) radial/tangential distortion and chromatic aberration model.
 *
 * Per DNG 1.3-1.6 specification:
 * `r_src = r_dst * (kr0 + kr1*r^2 + kr2*r^4 + kr3*r^6)` for each plane, where `(cx, cy)` is the
 * normalized optical center in `[0..1]` and `r` is normalized by the maximum center-to-corner distance.
 */
data class DngWarpRectilinearPlane(
    val kr0: Double,
    val kr1: Double,
    val kr2: Double,
    val kr3: Double,
    val kt0: Double,
    val kt1: Double
) {
    fun evaluateRadialScale(r2: Double): Double =
        kr0 + r2 * (kr1 + r2 * (kr2 + r2 * kr3))
}

data class DngWarpRectilinear(
    val planes: List<DngWarpRectilinearPlane>,
    val centerX: Double,
    val centerY: Double,
    val sourceTag: Int
)

/**
 * Parsed DNG `FixVignetteRadial` (opcode id 3) radial illumination falloff polynomial.
 *
 * Per DNG 1.3-1.6 specification:
 * `gain(r) = 1 + k0*r^2 + k1*r^4 + k2*r^6 + k3*r^8 + k4*r^10` where `r` is normalized distance
 * from `(cx, cy)` to the farthest corner (`r = 1` at the corner).
 */
data class DngFixVignetteRadial(
    val k0: Double,
    val k1: Double,
    val k2: Double,
    val k3: Double,
    val k4: Double,
    val centerX: Double,
    val centerY: Double,
    val sourceTag: Int
) {
    fun evaluateGain(r: Double): Double {
        val r2 = r * r
        val gain = 1.0 + r2 * (k0 + r2 * (k1 + r2 * (k2 + r2 * (k3 + r2 * k4))))
        return if (gain.isFinite() && gain > 0.05) gain else 1.0
    }
}

/**
 * Parsed header summary for DNG `GainMap` (opcode id 9).
 * GainMap is reported honestly as parsed and not applied in the current post-demosaic pipeline.
 */
data class DngGainMapInfo(
    val top: Int,
    val left: Int,
    val bottom: Int,
    val right: Int,
    val plane: Int,
    val planes: Int,
    val mapPointsV: Int,
    val mapPointsH: Int,
    val mapPlanes: Int,
    val sourceTag: Int
)

/**
 * Deterministic corrections mapped from an embedded [DngLensProfile] onto PixelEdge's existing
 * non-destructive GPU nodes (`CROP_TRANSFORM.lensDistortion`, `CHROMATIC_ABERRATION`, `VIGNETTE_OPTICS`).
 */
data class DngOpticsCorrections(
    val lensDistortion: Float = 0f,
    val redCyanShift: Float = 0f,
    val blueYellowShift: Float = 0f,
    val vignetteAmount: Float = 0f
)

/**
 * Combined embedded lens profile extracted from DNG `OpcodeList1` (51008), `OpcodeList2` (51009),
 * and `OpcodeList3` (51022).
 */
data class DngLensProfile(
    val warpRectilinear: DngWarpRectilinear? = null,
    val fixVignetteRadial: DngFixVignetteRadial? = null,
    val gainMaps: List<DngGainMapInfo> = emptyList(),
    val skippedOpcodeCount: Int = 0,
    val hadCorruptList: Boolean = false
) {
    val hasApplicableCorrections: Boolean
        get() = warpRectilinear != null || fixVignetteRadial != null

    val hasGainMap: Boolean
        get() = gainMaps.isNotEmpty()

    /**
     * Converts DNG opcode polynomial coefficients into bounded, deterministic PixelEdge node values.
     *
     * Sign conventions match existing shaders:
     * - `GeometryTransformEngine`: `lensK1 = lensDistortion * 0.34f`, `radialScale = 1 + lensK1 * r2`
     * - `StudioOpticalShaders.applyVignetteOptics`: `gain = exp2(amount * 1.85 * mask)` (positive brightens corners)
     * - `StudioOpticalShaders.applyChromaticAberration`: positive shift samples outward
     */
    fun toOpticsCorrections(imageAspect: Float = 4f / 3f): DngOpticsCorrections {
        var lensDistortion = 0f
        var redCyanShift = 0f
        var blueYellowShift = 0f
        var vignetteAmount = 0f

        warpRectilinear?.let { warp ->
            val refPlane = if (warp.planes.size >= 3) warp.planes[1] else warp.planes.firstOrNull()
            if (refPlane != null && refPlane.kr0.isFinite() && abs(refPlane.kr0) > 1e-6) {
                val safeAspect = if (imageAspect.isFinite() && imageAspect > 0.1f) imageAspect else 1f
                // Convert half-diagonal normalization (DNG) to half-major-axis normalization (shader)
                val maxDiagR2 = if (safeAspect >= 1f) {
                    1.0 + 1.0 / (safeAspect * safeAspect)
                } else {
                    1.0 + safeAspect * safeAspect
                }
                val normKr1 = (refPlane.kr1 / refPlane.kr0) / maxDiagR2
                val normKr2 = (refPlane.kr2 / refPlane.kr0) / (maxDiagR2 * maxDiagR2)
                // Effective cubic term matching the shader's single k1 at r = 0.75 of the major axis
                val rRef2 = 0.5625
                val effectiveK1 = normKr1 + normKr2 * rRef2
                lensDistortion = (effectiveK1 / 0.34).toFloat()
                    .takeIf { it.isFinite() }?.coerceIn(-1f, 1f) ?: 0f
            }

            if (warp.planes.size >= 3) {
                val pR = warp.planes[0]
                val pG = warp.planes[1]
                val pB = warp.planes[2]
                // Differential radial scale at mid-outer field (r = 0.75) mapped to shader shift units
                val r2 = 0.5625
                val gScale = pG.evaluateRadialScale(r2).coerceAtLeast(0.1)
                val dR = (pR.evaluateRadialScale(r2) - gScale) / gScale
                val dB = (pB.evaluateRadialScale(r2) - gScale) / gScale
                redCyanShift = (dR * 80.0).toFloat()
                    .takeIf { it.isFinite() }?.coerceIn(-1f, 1f) ?: 0f
                blueYellowShift = (dB * 80.0).toFloat()
                    .takeIf { it.isFinite() }?.coerceIn(-1f, 1f) ?: 0f
            }
        }

        fixVignetteRadial?.let { vig ->
            val cornerGain = vig.evaluateGain(1.0)
            // StudioOpticalShaders uses gain = exp2(amount * 1.85 * mask)
            val ev = ln(cornerGain) / LN2
            vignetteAmount = (ev / 1.85).toFloat()
                .takeIf { it.isFinite() }?.coerceIn(-1f, 1f) ?: 0f
        }

        return DngOpticsCorrections(
            lensDistortion = lensDistortion,
            redCyanShift = redCyanShift,
            blueYellowShift = blueYellowShift,
            vignetteAmount = vignetteAmount
        )
    }

    /**
     * Concise, honest human-readable breakdown of which embedded opcodes were parsed.
     */
    fun opcodeSummaryParts(): List<String> = buildList {
        if (warpRectilinear != null) {
            if (warpRectilinear.planes.size >= 3) {
                add("WarpRectilinear (distortion + CA)")
            } else {
                add("WarpRectilinear (distortion)")
            }
        }
        if (fixVignetteRadial != null) {
            add("FixVignetteRadial (vignetting)")
        }
        if (gainMaps.isNotEmpty()) {
            add("GainMap (${gainMaps.size}, not applied)")
        }
        if (skippedOpcodeCount > 0) {
            add("$skippedOpcodeCount skipped")
        }
        if (hadCorruptList) {
            add("partial/corrupt list")
        }
    }

    private companion object {
        const val LN2 = 0.6931471805599453
    }
}

/**
 * Pure-Kotlin, strictly bounds-checked big-endian parser for DNG opcode lists:
 * `OpcodeList1` (51008), `OpcodeList2` (51009), and `OpcodeList3` (51022).
 *
 * Unknown or truncated opcodes are skipped safely without throwing exceptions.
 */
object DngOpcodeParser {

    const val OPCODE_WARP_RECTILINEAR = 1
    const val OPCODE_FIX_VIGNETTE_RADIAL = 3
    const val OPCODE_GAIN_MAP = 9

    private const val MAX_OPCODE_COUNT = 256
    private const val MAX_WARP_PLANES = 4
    private const val WARP_PLANE_BYTES = 6 * 8 // 6 IEEE-754 doubles
    private const val VIGNETTE_PAYLOAD_BYTES = 7 * 8 // 5 coeffs + cx + cy
    private const val GAIN_MAP_HEADER_BYTES = 10 * 4 + 4 * 8 + 4 // 76 bytes

    /**
     * Parses zero or more raw big-endian opcode list buffers (keyed by their TIFF tag ID).
     * Returns `null` if no opcode lists were present.
     */
    fun parseLists(listsByTag: List<Pair<Int, ByteArray>>): DngLensProfile? {
        if (listsByTag.isEmpty()) return null

        var warp: DngWarpRectilinear? = null
        var vignette: DngFixVignetteRadial? = null
        val gainMaps = ArrayList<DngGainMapInfo>()
        var skipped = 0
        var hadCorrupt = false

        for ((tag, bytes) in listsByTag) {
            if (bytes.size < 4) {
                hadCorrupt = true
                continue
            }
            val countLong = readBeU32(bytes, 0)
            if (countLong > MAX_OPCODE_COUNT.toLong()) {
                hadCorrupt = true
                continue
            }
            val count = countLong.toInt()
            var offset = 4

            for (i in 0 until count) {
                if (offset + 16 > bytes.size) {
                    hadCorrupt = true
                    break
                }
                val opcodeId = readBeU32(bytes, offset).toInt()
                // dngSpecVersion = readBeU32(bytes, offset + 4)
                // flags = readBeU32(bytes, offset + 8)
                val byteCountLong = readBeU32(bytes, offset + 12)
                offset += 16

                if (byteCountLong < 0L || byteCountLong > (bytes.size - offset).toLong()) {
                    hadCorrupt = true
                    break
                }
                val byteCount = byteCountLong.toInt()
                val payloadStart = offset
                val payloadEnd = offset + byteCount
                offset = payloadEnd

                when (opcodeId) {
                    OPCODE_WARP_RECTILINEAR -> {
                        val parsed = parseWarpRectilinear(bytes, payloadStart, byteCount, tag)
                        if (parsed != null) {
                            warp = parsed
                        } else {
                            skipped++
                        }
                    }
                    OPCODE_FIX_VIGNETTE_RADIAL -> {
                        val parsed = parseFixVignetteRadial(bytes, payloadStart, byteCount, tag)
                        if (parsed != null) {
                            vignette = parsed
                        } else {
                            skipped++
                        }
                    }
                    OPCODE_GAIN_MAP -> {
                        val parsed = parseGainMap(bytes, payloadStart, byteCount, tag)
                        if (parsed != null) {
                            gainMaps.add(parsed)
                        } else {
                            skipped++
                        }
                    }
                    else -> skipped++
                }
            }
        }

        if (warp == null && vignette == null && gainMaps.isEmpty() && skipped == 0 && !hadCorrupt) {
            return null
        }
        return DngLensProfile(
            warpRectilinear = warp,
            fixVignetteRadial = vignette,
            gainMaps = gainMaps,
            skippedOpcodeCount = skipped,
            hadCorruptList = hadCorrupt
        )
    }

    private fun parseWarpRectilinear(
        bytes: ByteArray,
        start: Int,
        length: Int,
        sourceTag: Int
    ): DngWarpRectilinear? {
        if (length < 4 + WARP_PLANE_BYTES + 16) return null
        val numPlanesLong = readBeU32(bytes, start)
        if (numPlanesLong !in 1L..MAX_WARP_PLANES.toLong()) return null
        val numPlanes = numPlanesLong.toInt()
        val required = 4 + numPlanes * WARP_PLANE_BYTES + 16
        if (length < required) return null

        var pos = start + 4
        val planes = ArrayList<DngWarpRectilinearPlane>(numPlanes)
        for (p in 0 until numPlanes) {
            val kr0 = readBeDouble(bytes, pos)
            val kr1 = readBeDouble(bytes, pos + 8)
            val kr2 = readBeDouble(bytes, pos + 16)
            val kr3 = readBeDouble(bytes, pos + 24)
            val kt0 = readBeDouble(bytes, pos + 32)
            val kt1 = readBeDouble(bytes, pos + 40)
            pos += WARP_PLANE_BYTES
            if (!kr0.isFinite() || !kr1.isFinite() || !kr2.isFinite() ||
                !kr3.isFinite() || !kt0.isFinite() || !kt1.isFinite()
            ) {
                return null
            }
            planes.add(DngWarpRectilinearPlane(kr0, kr1, kr2, kr3, kt0, kt1))
        }
        val cx = readBeDouble(bytes, pos)
        val cy = readBeDouble(bytes, pos + 8)
        if (!cx.isFinite() || !cy.isFinite()) return null
        return DngWarpRectilinear(
            planes = planes,
            centerX = cx.coerceIn(0.0, 1.0),
            centerY = cy.coerceIn(0.0, 1.0),
            sourceTag = sourceTag
        )
    }

    private fun parseFixVignetteRadial(
        bytes: ByteArray,
        start: Int,
        length: Int,
        sourceTag: Int
    ): DngFixVignetteRadial? {
        if (length < VIGNETTE_PAYLOAD_BYTES) return null
        val k0 = readBeDouble(bytes, start)
        val k1 = readBeDouble(bytes, start + 8)
        val k2 = readBeDouble(bytes, start + 16)
        val k3 = readBeDouble(bytes, start + 24)
        val k4 = readBeDouble(bytes, start + 32)
        val cx = readBeDouble(bytes, start + 40)
        val cy = readBeDouble(bytes, start + 48)
        if (!k0.isFinite() || !k1.isFinite() || !k2.isFinite() ||
            !k3.isFinite() || !k4.isFinite() || !cx.isFinite() || !cy.isFinite()
        ) {
            return null
        }
        return DngFixVignetteRadial(
            k0 = k0,
            k1 = k1,
            k2 = k2,
            k3 = k3,
            k4 = k4,
            centerX = cx.coerceIn(0.0, 1.0),
            centerY = cy.coerceIn(0.0, 1.0),
            sourceTag = sourceTag
        )
    }

    private fun parseGainMap(
        bytes: ByteArray,
        start: Int,
        length: Int,
        sourceTag: Int
    ): DngGainMapInfo? {
        if (length < GAIN_MAP_HEADER_BYTES) return null
        val top = readBeU32(bytes, start).toInt()
        val left = readBeU32(bytes, start + 4).toInt()
        val bottom = readBeU32(bytes, start + 8).toInt()
        val right = readBeU32(bytes, start + 12).toInt()
        val plane = readBeU32(bytes, start + 16).toInt()
        val planes = readBeU32(bytes, start + 20).toInt()
        val mapPointsV = readBeU32(bytes, start + 32).toInt()
        val mapPointsH = readBeU32(bytes, start + 36).toInt()
        val mapPlanes = readBeU32(bytes, start + 72).toInt()
        if (mapPointsV <= 0 || mapPointsH <= 0 || mapPlanes <= 0) return null

        val floatCount = mapPointsV.toLong() * mapPointsH.toLong() * mapPlanes.toLong()
        if (floatCount > (length - GAIN_MAP_HEADER_BYTES).toLong() / 4L) {
            return null
        }
        return DngGainMapInfo(
            top = max(0, top),
            left = max(0, left),
            bottom = max(0, bottom),
            right = max(0, right),
            plane = plane,
            planes = planes,
            mapPointsV = mapPointsV,
            mapPointsH = mapPointsH,
            mapPlanes = mapPlanes,
            sourceTag = sourceTag
        )
    }

    private fun readBeU32(b: ByteArray, off: Int): Long =
        ((b[off].toLong() and 0xFFL) shl 24) or
            ((b[off + 1].toLong() and 0xFFL) shl 16) or
            ((b[off + 2].toLong() and 0xFFL) shl 8) or
            (b[off + 3].toLong() and 0xFFL)

    private fun readBeDouble(b: ByteArray, off: Int): Double {
        val hi = readBeU32(b, off)
        val lo = readBeU32(b, off + 4)
        return java.lang.Double.longBitsToDouble((hi shl 32) or lo)
    }
}
