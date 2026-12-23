package com.example

import com.example.core.gpu.MemoryPressureTier
import com.example.core.imaging.ExportFormat
import com.example.core.imaging.ExportPlanner
import com.example.core.imaging.UltraHdrEligibility
import com.example.core.imaging.UltraHdrGainMapEngine
import com.example.core.imaging.raw.HalfFloatCodec
import com.example.core.imaging.raw.LinearRgba16FBuffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ShortBuffer

class Phase4UltraHdrTest {

    @Test
    fun eligibilityGateRefusesOldApiAndSdrSourcesHonestly() {
        val oldApi = UltraHdrEligibility.evaluate(
            sdkInt = 33,
            isLinearRawSource = true,
            hasMeaningfulHighlights = true,
            maxHighlightRatio = 3.2f
        )
        assertFalse(oldApi.supported)
        assertFalse(oldApi.hasApiSupport)
        assertTrue(oldApi.unavailableReason!!.contains("Android 14"))

        val sdrSource = UltraHdrEligibility.evaluate(
            sdkInt = 34,
            isLinearRawSource = false,
            hasMeaningfulHighlights = false,
            maxHighlightRatio = 1f
        )
        assertFalse(sdrSource.supported)
        assertTrue(sdrSource.hasApiSupport)
        assertFalse(sdrSource.hasRealHdrSource)
        assertEquals("Needs a RAW photo with highlight detail.", sdrSource.unavailableReason)

        val flatRaw = UltraHdrEligibility.evaluate(
            sdkInt = 35,
            isLinearRawSource = true,
            hasMeaningfulHighlights = false,
            maxHighlightRatio = 1.0f
        )
        assertFalse(flatRaw.supported)
        assertEquals("Needs a RAW photo with highlight detail.", flatRaw.unavailableReason)

        val validHdr = UltraHdrEligibility.evaluate(
            sdkInt = 35,
            isLinearRawSource = true,
            hasMeaningfulHighlights = true,
            maxHighlightRatio = 4.5f
        )
        assertTrue(validHdr.supported)
        assertNotNull(validHdr.maxHighlightRatio)
    }

    @Test
    fun gainMapMathIsMonotonicAndRoundTripsAccurately() {
        assertEquals(0, UltraHdrGainMapEngine.computeGainByte(0.5f, 0.5f))
        assertEquals(0, UltraHdrGainMapEngine.computeGainByte(0.0f, 0.0f))

        var prev = -1
        for (hdr in listOf(0.5f, 1.0f, 1.5f, 2.0f, 4.0f, 8.0f)) {
            val g = UltraHdrGainMapEngine.computeGainByte(hdr, 0.9f)
            assertTrue("Expected monotonic gain byte for hdr=$hdr ($g >= $prev)", g >= prev)
            prev = g
        }

        val sdr = 0.85f
        for (hdr in listOf(0.85f, 1.5f, 2.5f, 4.0f, 6.5f)) {
            val gByte = UltraHdrGainMapEngine.computeGainByte(hdr, sdr)
            val reconstructed = UltraHdrGainMapEngine.reconstructHdrPeak(sdr, gByte)
            assertEquals("Round-trip mismatch for hdr=$hdr", hdr, reconstructed, 0.12f)
        }
    }

    @Test
    fun highlightDetectorDistinguishesClippedSdrFromTrueLinearHdr() {
        val w = 32
        val h = 32
        val sdrShorts = ShortArray(w * h * 4)
        for (i in 0 until w * h) {
            sdrShorts[i * 4] = HalfFloatCodec.floatToHalf(0.95f)
            sdrShorts[i * 4 + 1] = HalfFloatCodec.floatToHalf(0.95f)
            sdrShorts[i * 4 + 2] = HalfFloatCodec.floatToHalf(0.95f)
            sdrShorts[i * 4 + 3] = HalfFloatCodec.floatToHalf(1f)
        }
        val (sdrHasHdr, _) = UltraHdrGainMapEngine.analyzeHdrHighlights(
            LinearRgba16FBuffer(w, h, ShortBuffer.wrap(sdrShorts))
        )
        assertFalse("SDR buffer <= 1.0 must not claim HDR highlights", sdrHasHdr)

        val hdrShorts = sdrShorts.copyOf()
        for (i in 0 until 64) {
            hdrShorts[i * 4] = HalfFloatCodec.floatToHalf(3.2f)
            hdrShorts[i * 4 + 1] = HalfFloatCodec.floatToHalf(3.0f)
            hdrShorts[i * 4 + 2] = HalfFloatCodec.floatToHalf(2.8f)
        }
        val (hdrHasHdr, peak) = UltraHdrGainMapEngine.analyzeHdrHighlights(
            LinearRgba16FBuffer(w, h, ShortBuffer.wrap(hdrShorts))
        )
        assertTrue("Linear buffer with highlights > 1.05 must qualify", hdrHasHdr)
        assertEquals(3.2f, peak, 0.05f)
    }

    @Test
    fun memoryPressureCapsAndSizeEstimatesMatchSpec() {
        assertEquals(4096, UltraHdrGainMapEngine.maxLongEdgeForMemoryTier(MemoryPressureTier.NONE))
        assertEquals(2048, UltraHdrGainMapEngine.maxLongEdgeForMemoryTier(MemoryPressureTier.LOW_MEMORY))
        assertEquals(2048, UltraHdrGainMapEngine.maxLongEdgeForMemoryTier(MemoryPressureTier.CRITICAL))
        assertEquals(2, UltraHdrGainMapEngine.gainMapDownscaleForMemoryTier(MemoryPressureTier.NONE))
        assertEquals(4, UltraHdrGainMapEngine.gainMapDownscaleForMemoryTier(MemoryPressureTier.LOW_MEMORY))

        val jpegBytes = ExportPlanner.estimateOutputBytes(4000, 3000, ExportFormat.JPEG, 92)
        val uhdrBytes = ExportPlanner.estimateOutputBytes(4000, 3000, ExportFormat.ULTRA_HDR_JPEG, 92)
        assertTrue("Ultra HDR estimate should exceed plain JPEG due to gain map", uhdrBytes > jpegBytes)
    }
}
