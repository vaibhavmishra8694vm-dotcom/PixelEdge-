package com.example

import com.example.core.common.AppResult
import com.example.core.imaging.raw.ByteArrayRandomAccessReader
import com.example.core.imaging.raw.DngIfdParser
import com.example.core.imaging.raw.DngOpcodeParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

class DngOpcodeParserTest {

    @Test
    fun `parses WarpRectilinear, FixVignetteRadial and GainMap from DNG OpcodeList3`() {
        val warpPayload = encodeWarpRectilinear(
            planes = listOf(
                doubleArrayOf(1.005, 0.08, 0.0, 0.0, 0.0, 0.0), // R
                doubleArrayOf(1.000, 0.08, 0.0, 0.0, 0.0, 0.0), // G
                doubleArrayOf(0.996, 0.08, 0.0, 0.0, 0.0, 0.0)  // B
            ),
            cx = 0.5,
            cy = 0.5
        )
        val vigPayload = encodeFixVignetteRadial(
            k0 = 0.35, k1 = 0.15, k2 = 0.0, k3 = 0.0, k4 = 0.0,
            cx = 0.5, cy = 0.5
        )
        val gainMapPayload = encodeGainMapHeaderAndData(mapPointsV = 2, mapPointsH = 2, mapPlanes = 1)
        val opcodeList3 = encodeOpcodeList(
            listOf(
                DngOpcodeParser.OPCODE_WARP_RECTILINEAR to warpPayload,
                DngOpcodeParser.OPCODE_FIX_VIGNETTE_RADIAL to vigPayload,
                DngOpcodeParser.OPCODE_GAIN_MAP to gainMapPayload
            )
        )

        val dngBytes = RawTestDngBuilder.build(
            RawTestDngBuilder.Spec(width = 16, height = 16, opcodeList3 = opcodeList3)
        )
        val result = DngIfdParser.parse(ByteArrayRandomAccessReader(dngBytes))
        assertTrue("Expected DNG parse success, got $result", result is AppResult.Success)
        val meta = (result as AppResult.Success).data
        val profile = meta.lensProfile
        assertNotNull("Expected embedded DngLensProfile", profile)
        profile!!
        assertTrue(profile.hasApplicableCorrections)
        assertTrue(profile.hasGainMap)
        assertEquals(0, profile.skippedOpcodeCount)
        assertFalse(profile.hadCorruptList)

        val corrections = profile.toOpticsCorrections(imageAspect = 4f / 3f)
        assertTrue("Expected positive distortion correction from kr1=0.08", corrections.lensDistortion > 0f)
        assertTrue("Expected positive vignette lift from FixVignetteRadial", corrections.vignetteAmount > 0f)
        assertTrue("Expected positive R/C shift from R>G plane", corrections.redCyanShift > 0f)
        assertTrue("Expected negative B/Y shift from B<G plane", corrections.blueYellowShift < 0f)

        val summary = profile.opcodeSummaryParts().joinToString(" • ")
        assertTrue("Summary must report GainMap applied: $summary", summary.contains("applied"))
        assertTrue("Expected GainMap float table to be applicable", profile.gainMaps.first().isApplicable)
    }

    @Test
    fun `corrupted or truncated opcode list never crashes and reports corruption honestly`() {
        val truncated = byteArrayOf(0x00, 0x00, 0x00, 0x02, 0x00, 0x00, 0x00, 0x01, 0x01, 0x03)
        val dngBytes = RawTestDngBuilder.build(
            RawTestDngBuilder.Spec(width = 16, height = 16, opcodeList2 = truncated)
        )
        val result = DngIfdParser.parse(ByteArrayRandomAccessReader(dngBytes))
        assertTrue("Expected DNG parse success despite corrupt opcode list", result is AppResult.Success)
        val profile = (result as AppResult.Success).data.lensProfile
        assertNotNull(profile)
        profile!!
        assertTrue("Expected hadCorruptList = true", profile.hadCorruptList)
        assertFalse("No applicable corrections should be reported from truncated list", profile.hasApplicableCorrections)
    }

    @Test
    fun `unknown opcode id is skipped cleanly while subsequent valid opcode still parses`() {
        val unknownPayload = byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8)
        val vigPayload = encodeFixVignetteRadial(
            k0 = 0.25, k1 = 0.0, k2 = 0.0, k3 = 0.0, k4 = 0.0,
            cx = 0.5, cy = 0.5
        )
        val opcodeList = encodeOpcodeList(
            listOf(
                999 to unknownPayload,
                DngOpcodeParser.OPCODE_FIX_VIGNETTE_RADIAL to vigPayload
            )
        )
        val profile = DngOpcodeParser.parseLists(listOf(DngIfdParser.TAG_OPCODE_LIST_3 to opcodeList))
        assertNotNull(profile)
        profile!!
        assertEquals(1, profile.skippedOpcodeCount)
        assertFalse(profile.hadCorruptList)
        assertNotNull(profile.fixVignetteRadial)
        assertNull(profile.warpRectilinear)
        assertTrue(profile.hasApplicableCorrections)
    }

    @Test
    fun `dng without opcode lists yields null lensProfile`() {
        val dngBytes = RawTestDngBuilder.build(RawTestDngBuilder.Spec(width = 16, height = 16))
        val result = DngIfdParser.parse(ByteArrayRandomAccessReader(dngBytes))
        assertTrue(result is AppResult.Success)
        assertNull((result as AppResult.Success).data.lensProfile)
    }

    private fun encodeOpcodeList(items: List<Pair<Int, ByteArray>>): ByteArray {
        val out = ByteArrayOutputStream()
        val hdr = ByteBuffer.allocate(4).order(ByteOrder.BIG_ENDIAN).putInt(items.size).array()
        out.write(hdr)
        for ((id, payload) in items) {
            val e = ByteBuffer.allocate(16).order(ByteOrder.BIG_ENDIAN)
                .putInt(id)
                .putInt(0x01030000) // DNG 1.3.0.0
                .putInt(0)
                .putInt(payload.size)
                .array()
            out.write(e)
            out.write(payload)
        }
        return out.toByteArray()
    }

    private fun encodeWarpRectilinear(
        planes: List<DoubleArray>,
        cx: Double,
        cy: Double
    ): ByteArray {
        val bb = ByteBuffer.allocate(4 + planes.size * 48 + 16).order(ByteOrder.BIG_ENDIAN)
        bb.putInt(planes.size)
        for (p in planes) {
            for (v in p) bb.putDouble(v)
        }
        bb.putDouble(cx)
        bb.putDouble(cy)
        return bb.array()
    }

    private fun encodeFixVignetteRadial(
        k0: Double, k1: Double, k2: Double, k3: Double, k4: Double,
        cx: Double, cy: Double
    ): ByteArray {
        val bb = ByteBuffer.allocate(56).order(ByteOrder.BIG_ENDIAN)
        bb.putDouble(k0).putDouble(k1).putDouble(k2).putDouble(k3).putDouble(k4)
        bb.putDouble(cx).putDouble(cy)
        return bb.array()
    }

    private fun encodeGainMapHeaderAndData(
        mapPointsV: Int,
        mapPointsH: Int,
        mapPlanes: Int
    ): ByteArray {
        val floats = mapPointsV * mapPointsH * mapPlanes
        val bb = ByteBuffer.allocate(76 + floats * 4).order(ByteOrder.BIG_ENDIAN)
        bb.putInt(0).putInt(0).putInt(16).putInt(16) // Top, Left, Bottom, Right
        bb.putInt(0).putInt(1) // Plane, Planes
        bb.putInt(1).putInt(1) // RowPitch, ColPitch
        bb.putInt(mapPointsV).putInt(mapPointsH)
        bb.putDouble(1.0).putDouble(1.0).putDouble(0.0).putDouble(0.0)
        bb.putInt(mapPlanes)
        repeat(floats) { bb.putFloat(1.1f) }
        return bb.array()
    }
}
