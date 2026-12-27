package com.example

import com.example.core.gpu.EditGraphGpuBridge
import com.example.core.gpu.OffscreenTileRenderer
import com.example.core.gpu.StudioShaders
import com.example.core.graph.EditGraph
import com.example.core.graph.EditGraphDirtyTracker
import com.example.core.graph.EditNode
import com.example.core.graph.EditNodeId
import com.example.core.graph.EditNodeKind
import com.example.core.imaging.BrushAdjustEngine
import com.example.core.imaging.BrushAdjustMode
import com.example.core.imaging.BrushAdjustParams
import com.example.core.imaging.BrushAdjustPoint
import com.example.core.imaging.BrushAdjustStroke
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Step3aBrushAndEglTest {

    private fun sampleStroke(
        id: String = "s1",
        mode: BrushAdjustMode = BrushAdjustMode.EXPOSURE,
        strength: Float = 0.5f,
        radius: Float = 0.12f,
        softness: Float = 0.5f,
        flow: Float = 1f,
        points: List<BrushAdjustPoint> = listOf(BrushAdjustPoint(0.5f, 0.5f))
    ): BrushAdjustStroke = BrushAdjustStroke(
        id = id,
        mode = mode,
        strength = strength,
        radius = radius,
        softness = softness,
        flow = flow,
        points = points
    )

    // --- BUG-004: Brush Adjust GPU shader, bridge compilation, and rasterizer ---

    @Test
    fun shader_hasBrushAdjustBranchAndMatchingMathConstants() {
        val shader = StudioShaders.NODE_EVAL_FRAGMENT_SHADER
        assertTrue(shader.contains("uNodeKind == 29"))
        assertTrue(shader.contains("applyBrushAdjust(base, fullUv, uParams2)"))
        assertTrue(shader.contains("255.0 / 127.0"))
        assertTrue(shader.contains("expAdj * 1.1 + db * 0.65"))
        assertTrue(shader.contains("temp * 0.25"))
        assertTrue(shader.contains("1.0 + sat"))
        assertTrue(shader.contains("if (p2.x > 0.5)"))
    }

    @Test
    fun encodeDecodeChannel_mapsZeroExactlyAndClampsBounds() {
        assertEquals(0, EditGraphGpuBridge.encodeBrushAdjustChannel(-1f).toInt() and 0xFF)
        assertEquals(0, EditGraphGpuBridge.encodeBrushAdjustChannel(-5f).toInt() and 0xFF)
        assertEquals(127, EditGraphGpuBridge.encodeBrushAdjustChannel(0f).toInt() and 0xFF)
        assertEquals(127, EditGraphGpuBridge.encodeBrushAdjustChannel(Float.NaN).toInt() and 0xFF)
        assertEquals(254, EditGraphGpuBridge.encodeBrushAdjustChannel(1f).toInt() and 0xFF)
        assertEquals(254, EditGraphGpuBridge.encodeBrushAdjustChannel(5f).toInt() and 0xFF)

        assertEquals(0f, EditGraphGpuBridge.decodeBrushAdjustChannel(127.toByte()), 0f)
        assertEquals(-1f, EditGraphGpuBridge.decodeBrushAdjustChannel(0.toByte()), 1e-6f)
        assertEquals(1f, EditGraphGpuBridge.decodeBrushAdjustChannel(254.toByte()), 1e-6f)
    }

    @Test
    fun compile_brushAdjustNodePopulatesBrushParamsAndStableStrokeFingerprint() {
        val stroke = sampleStroke(mode = BrushAdjustMode.DODGE_BURN, strength = 0.6f)
        val bpBase = BrushAdjustParams(strokes = listOf(stroke), inverted = false)
        val bpInverted = BrushAdjustParams(strokes = listOf(stroke), inverted = true)
        val bpDifferent = BrushAdjustParams(
            strokes = listOf(sampleStroke(mode = BrushAdjustMode.TEMPERATURE, strength = -0.5f)),
            inverted = false
        )

        fun compileOne(bp: BrushAdjustParams, opacity: Float = 1f) = EditGraphGpuBridge.compile(
            graph = EditGraph(
                sourceUri = "content://test/photo.jpg",
                nodes = listOf(
                    EditNode(
                        id = EditNodeId("brush_1"),
                        kind = EditNodeKind.BRUSH_ADJUST,
                        opacity = opacity,
                        parameters = bp.toNodeParameters()
                    )
                )
            ),
            showBeforeOriginal = false,
            dirtyTracker = EditGraphDirtyTracker()
        ).activeNodes.singleOrNull()

        val nodeBase = compileOne(bpBase, opacity = 0.8f)
        val nodeInv = compileOne(bpInverted, opacity = 0.4f)
        val nodeDiff = compileOne(bpDifferent)

        assertNotNull(nodeBase)
        assertNotNull(nodeInv)
        assertNotNull(nodeDiff)
        assertEquals(EditGraphGpuBridge.SHADER_KIND_BRUSH_ADJUST, nodeBase!!.shaderKindId)
        assertEquals(29, nodeBase.shaderKindId)
        assertNotNull(nodeBase.brushParams)
        assertTrue(nodeBase.overlayAssetId!!.startsWith("brush:"))
        assertEquals(0f, nodeBase.p4, 0f)
        assertEquals(1f, nodeInv!!.p4, 0f)
        // Same strokes -> same cached map key even when inverted or opacity changes.
        assertEquals(nodeBase.overlayAssetId, nodeInv.overlayAssetId)
        // Different strokes -> different map key.
        assertNotEquals(nodeBase.overlayAssetId, nodeDiff!!.overlayAssetId)
    }

    @Test
    fun rasterizeBrushAdjustMap_matchesEngineAcrossLandscapePortraitAndEraser() {
        val cases = listOf(64 to 32, 32 to 64)
        for ((w, h) in cases) {
            val aspect = w.toFloat() / h.toFloat()
            val params = BrushAdjustParams(
                strokes = listOf(
                    sampleStroke(
                        id = "db",
                        mode = BrushAdjustMode.DODGE_BURN,
                        strength = 0.5f,
                        radius = 0.2f,
                        softness = 0.5f,
                        flow = 0.8f
                    ),
                    sampleStroke(
                        id = "exp",
                        mode = BrushAdjustMode.EXPOSURE,
                        strength = -0.6f,
                        radius = 0.18f,
                        softness = 0.4f,
                        flow = 1f,
                        points = listOf(BrushAdjustPoint(0.4f, 0.5f), BrushAdjustPoint(0.6f, 0.5f))
                    ),
                    sampleStroke(
                        id = "temp",
                        mode = BrushAdjustMode.TEMPERATURE,
                        strength = 0.7f,
                        radius = 0.15f,
                        softness = 0.6f,
                        flow = 0.9f
                    ),
                    sampleStroke(
                        id = "sat",
                        mode = BrushAdjustMode.SATURATION,
                        strength = -0.4f,
                        radius = 0.16f,
                        softness = 0.5f,
                        flow = 1f
                    ),
                    sampleStroke(
                        id = "erase",
                        mode = BrushAdjustMode.ERASER,
                        strength = 1f,
                        radius = 0.08f,
                        softness = 0.5f,
                        flow = 0.5f,
                        points = listOf(BrushAdjustPoint(0.5f, 0.5f))
                    )
                )
            )

            val map = EditGraphGpuBridge.rasterizeBrushAdjustMap(params, w, h)
            assertEquals(w * h * 4, map.size)

            // Untouched corner must encode exact zero (127) on all 4 channels.
            assertEquals(127, map[0].toInt() and 0xFF)
            assertEquals(127, map[1].toInt() and 0xFF)
            assertEquals(127, map[2].toInt() and 0xFF)
            assertEquals(127, map[3].toInt() and 0xFF)

            // Check stroke center and an offset edge point against BrushAdjustEngine.evaluateAtUv.
            val sampleCoords = listOf(
                (w / 2) to (h / 2),
                ((w * 0.4f).toInt()) to (h / 2),
                ((w * 0.55f).toInt()) to (h / 2)
            )
            for ((x, y) in sampleCoords) {
                val u = (x + 0.5f) / w.toFloat()
                val v = (y + 0.5f) / h.toFloat()
                val expected = BrushAdjustEngine.evaluateAtUv(u, v, aspect, params)
                val base = (y * w + x) * 4
                for (c in 0..3) {
                    val actual = EditGraphGpuBridge.decodeBrushAdjustChannel(map[base + c])
                    assertEquals(
                        "Mismatch at ($x,$y) ch=$c for ${w}x$h",
                        expected[c],
                        actual,
                        1f / 127f + 1e-4f
                    )
                }
            }
        }
    }

    @Test
    fun rasterizeBrushAdjustMap_eraserReducesPriorStrokeValue() {
        val w = 32
        val h = 32
        val baseParams = BrushAdjustParams(
            strokes = listOf(
                sampleStroke(
                    id = "exp",
                    mode = BrushAdjustMode.EXPOSURE,
                    strength = 1f,
                    radius = 0.25f,
                    softness = 0f,
                    flow = 1f
                )
            )
        )
        val erasedParams = baseParams.copy(
            strokes = baseParams.strokes + sampleStroke(
                id = "erase",
                mode = BrushAdjustMode.ERASER,
                strength = 1f,
                radius = 0.25f,
                softness = 0f,
                flow = 0.5f
            )
        )
        val centerIdx = ((h / 2) * w + (w / 2)) * 4 + 1 // G = exposure
        val before = EditGraphGpuBridge.decodeBrushAdjustChannel(
            EditGraphGpuBridge.rasterizeBrushAdjustMap(baseParams, w, h)[centerIdx]
        )
        val after = EditGraphGpuBridge.decodeBrushAdjustChannel(
            EditGraphGpuBridge.rasterizeBrushAdjustMap(erasedParams, w, h)[centerIdx]
        )
        assertEquals(1f, before, 1e-5f)
        assertEquals(0.5f, after, 1f / 127f)
    }

    // --- BUG-007: OffscreenTileRenderer EGL cleanup helper ---

    @Test
    fun cleanupEglInitResources_skipsEglCallsWhenDisplayNotInitialized() {
        val calls = mutableListOf<String>()
        OffscreenTileRenderer.cleanupEglInitResources(
            hasDisplay = false,
            eglInitialized = false,
            hasSurface = true,
            hasContext = true,
            releasePrograms = { calls.add("release") },
            clearCurrent = { calls.add("clear") },
            destroySurface = { calls.add("surface") },
            destroyContext = { calls.add("context") },
            terminateDisplay = { calls.add("terminate") }
        )
        assertEquals(listOf("release"), calls)

        calls.clear()
        OffscreenTileRenderer.cleanupEglInitResources(
            hasDisplay = true,
            eglInitialized = false,
            hasSurface = false,
            hasContext = false,
            releasePrograms = { calls.add("release") },
            clearCurrent = { calls.add("clear") },
            destroySurface = { calls.add("surface") },
            destroyContext = { calls.add("context") },
            terminateDisplay = { calls.add("terminate") }
        )
        assertEquals(listOf("release"), calls)
    }

    @Test
    fun cleanupEglInitResources_eglChooseConfigFailureTerminatesWithoutDestroyingMissingObjects() {
        val calls = mutableListOf<String>()
        OffscreenTileRenderer.cleanupEglInitResources(
            hasDisplay = true,
            eglInitialized = true,
            hasSurface = false,
            hasContext = false,
            releasePrograms = { calls.add("release") },
            clearCurrent = { calls.add("clear") },
            destroySurface = { calls.add("surface") },
            destroyContext = { calls.add("context") },
            terminateDisplay = { calls.add("terminate") }
        )
        assertEquals(listOf("release", "clear", "terminate"), calls)
        assertFalse(calls.contains("surface"))
        assertFalse(calls.contains("context"))
    }

    @Test
    fun cleanupEglInitResources_partialObjectFailureDestroysOnlyCreatedHandles() {
        val calls = mutableListOf<String>()
        OffscreenTileRenderer.cleanupEglInitResources(
            hasDisplay = true,
            eglInitialized = true,
            hasSurface = false,
            hasContext = true,
            releasePrograms = { calls.add("release") },
            clearCurrent = { calls.add("clear") },
            destroySurface = { calls.add("surface") },
            destroyContext = { calls.add("context") },
            terminateDisplay = { calls.add("terminate") }
        )
        assertEquals(listOf("release", "clear", "context", "terminate"), calls)
    }

    @Test
    fun cleanupEglInitResources_completesAllStepsEvenWhenEarlierCallbacksThrow() {
        val calls = mutableListOf<String>()
        OffscreenTileRenderer.cleanupEglInitResources(
            hasDisplay = true,
            eglInitialized = true,
            hasSurface = true,
            hasContext = true,
            releasePrograms = {
                calls.add("release")
                throw IllegalStateException("program release failed")
            },
            clearCurrent = { calls.add("clear") },
            destroySurface = {
                calls.add("surface")
                throw IllegalStateException("surface destroy failed")
            },
            destroyContext = { calls.add("context") },
            terminateDisplay = { calls.add("terminate") }
        )
        assertEquals(listOf("release", "clear", "surface", "context", "terminate"), calls)
    }
}
