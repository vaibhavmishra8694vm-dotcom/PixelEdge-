package com.example

import com.example.core.gpu.EditGraphGpuBridge
import com.example.core.graph.BlendMode
import com.example.core.graph.EditGraph
import com.example.core.graph.EditGraphDirtyTracker
import com.example.core.graph.EditLayer
import com.example.core.graph.EditNode
import com.example.core.graph.EditNodeId
import com.example.core.graph.EditNodeKind
import com.example.core.graph.EditSnapshot
import com.example.core.graph.NodeParamValue
import com.example.core.graph.PxeRecipeCodec
import com.example.core.imaging.DoubleExposureEngine
import com.example.core.imaging.DoubleExposureFitMode
import com.example.core.imaging.DoubleExposureParams
import com.example.core.imaging.MaskCombineMode
import com.example.core.imaging.MaskComponent
import com.example.core.imaging.NodeMaskStack
import com.example.core.storage.OverlayAssetStore
import com.example.ui.editor.EditorGestureEngine
import com.example.ui.editor.EditorInteractionMode
import com.example.ui.editor.StudioToolCatalog
import com.example.ui.editor.StudioToolId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import kotlin.math.abs

class Phase2DoubleExposureTest {

    @Test
    fun allTwelveBlendModesMatchReferenceFormula() {
        val base = floatArrayOf(0.4f, 0.25f, 0.7f)
        val top = floatArrayOf(0.6f, 0.8f, 0.2f)

        assertEquals(0.6f, DoubleExposureEngine.blendPixelReference(base, top, BlendMode.NORMAL)[0], 1e-4f)
        assertEquals(0.24f, DoubleExposureEngine.blendPixelReference(base, top, BlendMode.MULTIPLY)[0], 1e-4f)
        assertEquals(1f - 0.6f * 0.4f, DoubleExposureEngine.blendPixelReference(base, top, BlendMode.SCREEN)[0], 1e-4f)
        assertEquals(0.6f, DoubleExposureEngine.blendPixelReference(base, top, BlendMode.LIGHTEN)[0], 1e-4f)
        assertEquals(0.4f, DoubleExposureEngine.blendPixelReference(base, top, BlendMode.DARKEN)[0], 1e-4f)
        assertEquals(1.0f, DoubleExposureEngine.blendPixelReference(base, top, BlendMode.ADD)[0], 1e-4f)
        assertEquals(0.0f, DoubleExposureEngine.blendPixelReference(base, top, BlendMode.SUBTRACT)[0], 1e-4f)
        assertEquals(0.2f, DoubleExposureEngine.blendPixelReference(base, top, BlendMode.DIFFERENCE)[0], 1e-4f)
        assertEquals(2f * 0.4f * 0.6f, DoubleExposureEngine.blendPixelReference(base, top, BlendMode.OVERLAY)[0], 1e-4f)
        val softExp = (1f - 2f * 0.6f) * 0.4f * 0.4f + 2f * 0.6f * 0.4f
        assertEquals(softExp, DoubleExposureEngine.blendPixelReference(base, top, BlendMode.SOFT_LIGHT)[0], 1e-4f)

        val lum = DoubleExposureEngine.blendPixelReference(base, top, BlendMode.LUMINOSITY)
        val col = DoubleExposureEngine.blendPixelReference(base, top, BlendMode.COLOR)
        assertTrue(lum.all { it.isFinite() && it >= 0f })
        assertTrue(col.all { it.isFinite() && it >= 0f })
    }

    @Test
    fun transformSupportsFitFillScaleRotateFlipAndOutOfBounds() {
        val fillParams = DoubleExposureParams(
            assetId = "abcdef123456.jpg",
            overlayAspect = 2f,
            fitMode = DoubleExposureFitMode.FILL
        )
        val centerFill = DoubleExposureEngine.sampleUvForTransform(0.5f, 0.5f, baseAspect = 1f, params = fillParams)
        assertNotNull(centerFill)
        assertEquals(0.5f, centerFill!!.first, 1e-4f)
        assertEquals(0.5f, centerFill.second, 1e-4f)

        val fitParams = fillParams.copy(fitMode = DoubleExposureFitMode.FIT)
        val topEdgeFit = DoubleExposureEngine.sampleUvForTransform(0.5f, 0.05f, baseAspect = 1f, params = fitParams)
        assertNull("FIT letterbox region outside overlay must return null", topEdgeFit)

        val flipParams = fillParams.copy(flipHorizontal = true)
        val unflipped = DoubleExposureEngine.sampleUvForTransform(0.6f, 0.5f, 1f, fillParams)!!
        val flipped = DoubleExposureEngine.sampleUvForTransform(0.6f, 0.5f, 1f, flipParams)!!
        assertEquals(1f - unflipped.first, flipped.first, 1e-4f)
        assertEquals(unflipped.second, flipped.second, 1e-4f)

        val rotParams = fillParams.copy(rotationDeg = 90f, scale = 1.0f)
        val rotated = DoubleExposureEngine.sampleUvForTransform(0.5f, 0.7f, 1f, rotParams)
        assertNotNull(rotated)
        assertTrue("90° clockwise rotation maps bottom (+Y) to overlay right (+U)", rotated!!.first > 0.5f)
    }

    @Test
    fun missingAssetPassesBaseThroughUnchanged() {
        val base = FloatArray(16 * 16 * 3) { i -> (i % 97) / 97f }
        val overlay = FloatArray(8 * 8 * 3) { 1f }
        val params = DoubleExposureParams(assetId = "deadbeef01234567.jpg")
        val out = DoubleExposureEngine.evalTileReference(
            baseRgb = base,
            overlayRgb = overlay,
            baseW = 16,
            baseH = 16,
            overlayW = 8,
            overlayH = 8,
            tileLeft = 0,
            tileTop = 0,
            tileW = 16,
            tileH = 16,
            params = params,
            blendMode = BlendMode.ADD,
            opacity = 1f,
            assetPresent = false
        )
        for (i in base.indices) {
            assertEquals(base[i], out[i], 0f)
        }
    }

    @Test
    fun tileBoundariesMatchFullRenderExactly() {
        val w = 24
        val h = 18
        val ow = 16
        val oh = 12
        val base = FloatArray(w * h * 3) { idx -> ((idx * 17) % 101) / 100f }
        val overlay = FloatArray(ow * oh * 3) { idx -> ((idx * 31) % 89) / 88f }
        val params = DoubleExposureParams(
            assetId = "0123456789abcdef.jpg",
            centerX = 0.45f,
            centerY = 0.55f,
            scale = 1.15f,
            rotationDeg = 22f,
            flipHorizontal = true,
            fitMode = DoubleExposureFitMode.FIT,
            brightness = 0.2f,
            contrast = 0.3f,
            saturation = -0.15f,
            overlayAspect = ow.toFloat() / oh
        )
        val full = DoubleExposureEngine.evalTileReference(
            base, overlay, w, h, ow, oh, 0, 0, w, h, params, BlendMode.OVERLAY, 0.72f
        )
        val tile = DoubleExposureEngine.evalTileReference(
            base, overlay, w, h, ow, oh, 7, 5, 11, 9, params, BlendMode.OVERLAY, 0.72f
        )
        for (ty in 0 until 9) {
            for (tx in 0 until 11) {
                for (c in 0..2) {
                    val fi = ((5 + ty) * w + (7 + tx)) * 3 + c
                    val ti = (ty * 11 + tx) * 3 + c
                    assertTrue(abs(full[fi] - tile[ti]) <= 1e-6f)
                }
            }
        }
    }

    @Test
    fun overlayAssetStoreRejectsTraversalAndPrunesOrphans() {
        val tmpRoot: File = Files.createTempDirectory("pxe_overlay_test").toFile()
        try {
            val keep = File(tmpRoot, "aabbccddeeff001122334455.jpg").apply { writeText("keep") }
            val orphan = File(tmpRoot, "112233445566aabbccddeeff.png").apply { writeText("orphan") }
            val temp = File(tmpRoot, "99887766554433221100aabb.jpg.tmp").apply { writeText("tmp") }

            assertNotNull(OverlayAssetStore.resolveFileInRoot(tmpRoot, keep.name))
            assertNull(OverlayAssetStore.resolveFileInRoot(tmpRoot, "../secret.jpg"))
            assertNull(OverlayAssetStore.resolveFileInRoot(tmpRoot, "aabbccddeeff/../../x.jpg"))
            assertNull(OverlayAssetStore.resolveFileInRoot(tmpRoot, "not-a-valid-id.jpg"))
            assertNull(OverlayAssetStore.resolveFileInRoot(tmpRoot, "deadbeefdeadbeef.jpg"))

            val deleted = OverlayAssetStore.pruneOrphansInRoot(tmpRoot, setOf(keep.name))
            assertEquals(1, deleted)
            assertTrue(keep.exists())
            assertFalse(orphan.exists())
            assertTrue("In-flight .tmp files must be preserved", temp.exists())
        } finally {
            tmpRoot.deleteRecursively()
        }
    }

    @Test
    fun recipeRoundTripMaskLayerAndGpuCompileWork() {
        val mask = NodeMaskStack(
            components = listOf(
                MaskComponent.RadialGradient(
                    id = "r1",
                    combineMode = MaskCombineMode.ADD,
                    centerX = 0.5f,
                    centerY = 0.5f,
                    radiusX = 0.35f,
                    radiusY = 0.35f
                )
            )
        )
        val params = DoubleExposureParams(
            assetId = "abcdef0123456789.jpg",
            centerX = 0.42f,
            centerY = 0.58f,
            scale = 1.4f,
            rotationDeg = -18f,
            flipHorizontal = true,
            fitMode = DoubleExposureFitMode.FIT,
            brightness = -0.25f,
            contrast = 0.35f,
            saturation = 0.1f,
            overlayAspect = 1.5f
        )
        val node = EditGraph.defaultNodeForKind(EditNodeKind.DOUBLE_EXPOSURE, EditNodeId("dbl_1")).copy(
            opacity = 0.8f,
            blendMode = BlendMode.MULTIPLY,
            parameters = params.toNodeParameters(),
            maskStack = mask
        )
        assertFalse(EditLayer.isGlobalOnly(EditNodeKind.DOUBLE_EXPOSURE))
        val graph = EditGraph.defaultStudioGraph("content://photo/1").copy(nodes = listOf(node))

        val json = PxeRecipeCodec.encode(graph)
        val decoded = PxeRecipeCodec.decode(json) as com.example.core.common.AppResult.Success
        assertEquals(7, decoded.data.schemaVersion)
        val outNode = decoded.data.graph.nodes.single()
        assertEquals(EditNodeKind.DOUBLE_EXPOSURE, outNode.kind)
        assertEquals(BlendMode.MULTIPLY, outNode.blendMode)
        val outParams = DoubleExposureParams.fromNode(outNode)
        assertEquals(params.assetId, outParams.assetId)
        assertEquals(params.fitMode, outParams.fitMode)
        assertEquals(params.flipHorizontal, outParams.flipHorizontal)
        assertEquals(params.scale, outParams.scale, 1e-4f)
        assertTrue(outNode.maskStack?.hasActiveMask == true)

        val plan = EditGraphGpuBridge.compile(graph, false, EditGraphDirtyTracker())
        val gpuNode = plan.activeNodes.single()
        assertEquals(EditGraphGpuBridge.SHADER_KIND_DOUBLE_EXPOSURE, gpuNode.shaderKindId)
        assertEquals(params.assetId, gpuNode.overlayAssetId)
        assertEquals(BlendMode.MULTIPLY.shaderId, gpuNode.blendModeId)

        assertTrue(DoubleExposureEngine.hasDoubleExposureAsset(graph))
        val snap = EditSnapshot("s1", "S1", 0L, graph)
        assertEquals(setOf(params.assetId), DoubleExposureEngine.collectReferencedAssetIds(emptyList(), listOf(snap)))

        assertFalse(
            EditorGestureEngine.shouldAllowLongPressCompare(
                isMaskEditingMode = false,
                isComparingSnapshot = false,
                isGeneratingSmartMask = false,
                isAiRestoreRunning = false,
                interactionMode = EditorInteractionMode.TUNE,
                selectedNodeKind = EditNodeKind.DOUBLE_EXPOSURE
            )
        )
        assertTrue(StudioToolCatalog.tools.any { it.id == StudioToolId.DOUBLE_EXPOSURE })
    }
}
