package com.example

import com.example.core.gpu.EditGraphGpuBridge
import com.example.core.graph.EditGraph
import com.example.core.graph.EditGraphDirtyTracker
import com.example.core.graph.EditNodeId
import com.example.core.graph.EditNodeKind
import com.example.core.graph.PxeRecipeCodec
import com.example.core.imaging.BlurEffectEngine
import com.example.core.imaging.BokehApertureShape
import com.example.core.imaging.LensBlurMode
import com.example.core.imaging.LensBlurParams
import com.example.core.imaging.MaskCombineMode
import com.example.core.imaging.MaskComponent
import com.example.core.imaging.MotionBlurMode
import com.example.core.imaging.MotionBlurParams
import com.example.core.imaging.NodeMaskStack
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/**
 * Unit tests for Phase 4 Lens Blur & Motion Blur nodes:
 * kernel symmetry, energy preservation, mask scoping, tile-boundary equality,
 * resolution-independent halo budget, GPU bridge compilation, and .pxe v5 round-trip.
 */
class Phase4BlurNodesTest {

    @Test
    fun bokehAndMotionKernelsAreNormalizedAndSymmetric() {
        for (shape in BokehApertureShape.entries) {
            val kernel = BlurEffectEngine.buildSymmetricBokehKernel(shape, ringCount = 2)
            val wSum = kernel.sumOf { it.weight.toDouble() }
            assertEquals("Kernel weights must sum to 1.0", 1.0, wSum, 1e-5)
            val meanDx = kernel.sumOf { (it.dx * it.weight).toDouble() }
            val meanDy = kernel.sumOf { (it.dy * it.weight).toDouble() }
            assertEquals("Kernel X centroid must be 0", 0.0, meanDx, 1e-5)
            assertEquals("Kernel Y centroid must be 0", 0.0, meanDy, 1e-5)
        }
        val motion = BlurEffectEngine.buildSymmetricMotionKernel(angleDeg = 37f, halfTaps = 6)
        assertEquals(1.0, motion.sumOf { it.weight.toDouble() }, 1e-5)
        assertEquals(0.0, motion.sumOf { (it.dx * it.weight).toDouble() }, 1e-5)
        assertEquals(0.0, motion.sumOf { (it.dy * it.weight).toDouble() }, 1e-5)
    }

    @Test
    fun uniformImagePreservesEnergyUnderBothBlurs() {
        val w = 32
        val h = 32
        val flat = FloatArray(w * h * 3) { i ->
            when (i % 3) {
                0 -> 0.42f
                1 -> 0.65f
                else -> 0.28f
            }
        }
        val lensOut = BlurEffectEngine.applyLensBlurTileReference(
            fullImage = flat, fullW = w, fullH = h,
            tileLeft = 0, tileTop = 0, tileW = w, tileH = h,
            params = LensBlurParams(amount = 0.85f, mode = LensBlurMode.MASK, bokehBrightness = 0.6f)
        )
        val motionOut = BlurEffectEngine.applyMotionBlurTileReference(
            fullImage = flat, fullW = w, fullH = h,
            tileLeft = 0, tileTop = 0, tileW = w, tileH = h,
            params = MotionBlurParams(mode = MotionBlurMode.LINEAR, strength = 0.9f, distancePct = 0.06f, angleDeg = 25f)
        )
        for (i in flat.indices) {
            assertEquals(flat[i], lensOut[i], 1e-4f)
            assertEquals(flat[i], motionOut[i], 1e-4f)
        }
    }

    @Test
    fun tiledRenderingMatchesFullFrameAtTileBoundary() {
        val w = 64
        val h = 48
        val img = FloatArray(w * h * 3) { idx ->
            val px = (idx / 3) % w
            val py = (idx / 3) / w
            val checker = if (((px / 4) + (py / 4)) % 2 == 0) 0.9f else 0.1f
            checker * (0.5f + 0.5f * ((idx % 3) / 2f))
        }
        val lensParams = LensBlurParams(amount = 0.7f, mode = LensBlurMode.MASK, shape = BokehApertureShape.HEXAGON)
        val fullLens = BlurEffectEngine.applyLensBlurTileReference(img, w, h, 0, 0, w, h, lensParams)
        val leftLens = BlurEffectEngine.applyLensBlurTileReference(img, w, h, 0, 0, 32, h, lensParams)
        val rightLens = BlurEffectEngine.applyLensBlurTileReference(img, w, h, 32, 0, 32, h, lensParams)
        for (y in 0 until h) {
            for (x in 0 until 32) {
                for (c in 0 until 3) {
                    val fIdx = (y * w + x) * 3 + c
                    val tIdx = (y * 32 + x) * 3 + c
                    assertEquals(fullLens[fIdx], leftLens[tIdx], 1e-5f)
                    val frIdx = (y * w + (x + 32)) * 3 + c
                    assertEquals(fullLens[frIdx], rightLens[tIdx], 1e-5f)
                }
            }
        }

        val motionParams = MotionBlurParams(mode = MotionBlurMode.LINEAR, strength = 0.8f, distancePct = 0.08f, angleDeg = 15f)
        val fullMotion = BlurEffectEngine.applyMotionBlurTileReference(img, w, h, 0, 0, w, h, motionParams)
        val leftMotion = BlurEffectEngine.applyMotionBlurTileReference(img, w, h, 0, 0, 32, h, motionParams)
        val rightMotion = BlurEffectEngine.applyMotionBlurTileReference(img, w, h, 32, 0, 32, h, motionParams)
        for (y in 0 until h) {
            for (x in 0 until 32) {
                for (c in 0 until 3) {
                    assertEquals(fullMotion[(y * w + x) * 3 + c], leftMotion[(y * 32 + x) * 3 + c], 1e-5f)
                    assertEquals(fullMotion[(y * w + x + 32) * 3 + c], rightMotion[(y * 32 + x) * 3 + c], 1e-5f)
                }
            }
        }
    }

    @Test
    fun haloBudgetScalesWithImageResolutionAndClamps() {
        val smallHalo = BlurEffectEngine.computeRequiredHaloPx(
            width = 500, height = 500,
            lensBlur = LensBlurParams(amount = 1f)
        )
        val largeHalo = BlurEffectEngine.computeRequiredHaloPx(
            width = 4000, height = 3000,
            lensBlur = LensBlurParams(amount = 1f)
        )
        assertTrue(largeHalo >= smallHalo)
        assertTrue(largeHalo <= BlurEffectEngine.MAX_TILE_HALO_PX)
    }

    @Test
    fun gpuBridgeCompilesBothBlurNodesWithMaskScopingAndPxeRoundTrip() {
        val mask = NodeMaskStack(
            components = listOf(
                MaskComponent.RadialGradient(
                    id = "m_blur",
                    combineMode = MaskCombineMode.ADD,
                    centerX = 0.5f, centerY = 0.5f, radiusX = 0.3f, radiusY = 0.3f
                )
            )
        )
        val lensNode = EditGraph.defaultNodeForKind(EditNodeKind.LENS_BLUR, EditNodeId("node_lb")).copy(
            isEnabled = true,
            parameters = LensBlurParams(
                amount = 0.65f,
                mode = LensBlurMode.MASK,
                shape = BokehApertureShape.HEXAGON,
                bokehBrightness = 0.45f
            ).toParameters(),
            maskStack = mask
        )
        val motionNode = EditGraph.defaultNodeForKind(EditNodeKind.MOTION_BLUR, EditNodeId("node_mb")).copy(
            isEnabled = true,
            parameters = MotionBlurParams(
                mode = MotionBlurMode.ZOOM,
                strength = 0.5f,
                distancePct = 0.05f,
                keepSubject = true
            ).toParameters()
        )
        val graph = EditGraph.defaultStudioGraph("content://sample/blur.jpg")
            .addNode(lensNode)
            .addNode(motionNode)

        val plan = EditGraphGpuBridge.compile(graph, showBeforeOriginal = false, dirtyTracker = EditGraphDirtyTracker())
        val compiledLens = plan.activeNodes.firstOrNull { it.shaderKindId == EditGraphGpuBridge.SHADER_KIND_LENS_BLUR }
        val compiledMotion = plan.activeNodes.firstOrNull { it.shaderKindId == EditGraphGpuBridge.SHADER_KIND_MOTION_BLUR }
        assertNotNull(compiledLens)
        assertNotNull(compiledMotion)
        assertTrue("LensBlur should preserve attached maskStack", compiledLens!!.mask.hasMaskStack)
        assertTrue("Hexagon flag packed into p7", compiledLens.p7 >= 10f)
        assertTrue(abs(compiledLens.p7 - 10.45f) < 1e-4f)
        assertEquals(1f, compiledMotion!!.p6, 1e-4f)

        val encoded = PxeRecipeCodec.encode(graph)
        val decodedRes = PxeRecipeCodec.decode(encoded)
        assertTrue(decodedRes is com.example.core.common.AppResult.Success)
        val decoded = (decodedRes as com.example.core.common.AppResult.Success).data
        assertEquals(7, decoded.schemaVersion)
        val dLb = LensBlurParams.fromNode(decoded.graph.nodes.first { it.kind == EditNodeKind.LENS_BLUR })
        val dMb = MotionBlurParams.fromNode(decoded.graph.nodes.first { it.kind == EditNodeKind.MOTION_BLUR })
        assertEquals(BokehApertureShape.HEXAGON, dLb.shape)
        assertEquals(0.65f, dLb.amount, 1e-4f)
        assertEquals(MotionBlurMode.ZOOM, dMb.mode)
        assertTrue(dMb.keepSubject)
    }
}
