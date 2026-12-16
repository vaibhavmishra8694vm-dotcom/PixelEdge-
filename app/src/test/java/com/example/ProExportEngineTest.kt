package com.example

import com.example.core.gpu.PixelRect
import com.example.core.gpu.TilePyramidScheduler
import com.example.core.graph.EditGraph
import com.example.core.graph.EditGraphDirtyTracker
import com.example.core.graph.EditNodeKind
import com.example.core.graph.PxeRecipeCodec
import com.example.core.imaging.DisplayColorTarget
import com.example.core.imaging.ExifRegionMapper
import com.example.core.imaging.ExportColorProfileOption
import com.example.core.imaging.ExportFormat
import com.example.core.imaging.ExportOptions
import com.example.core.imaging.ExportPhase
import com.example.core.imaging.ExportPlanner
import com.example.core.imaging.ExportProgressState
import com.example.core.imaging.ExportScaleMode
import com.example.core.imaging.GeometryTransformEngine
import com.example.core.imaging.GeometryTransformParams
import com.example.core.imaging.InputColorProfile
import com.example.core.imaging.NormalizedCropRect
import com.example.ui.editor.EditorGraphMutations
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class ProExportEngineTest {

    @Test
    fun exportOptions_clampsQualityAndRestoresEnumsSafely() {
        val low = ExportOptions(quality = 5).sanitized()
        val high = ExportOptions(quality = 150).sanitized()
        assertEquals(ExportOptions.MIN_QUALITY, low.quality)
        assertEquals(ExportOptions.MAX_QUALITY, high.quality)

        assertEquals(ExportFormat.WEBP, ExportFormat.fromStoredName("webp"))
        assertEquals(ExportFormat.JPEG, ExportFormat.fromStoredName("invalid_fmt"))
        assertEquals(ExportScaleMode.MAX_2048, ExportScaleMode.fromStoredName("MAX_2048"))
        assertEquals(ExportScaleMode.ORIGINAL, ExportScaleMode.fromStoredName(null))
        assertEquals(ExportColorProfileOption.DISPLAY_P3, ExportColorProfileOption.fromStoredName("display_p3"))
        assertEquals(ExportColorProfileOption.SRGB, ExportColorProfileOption.fromStoredName("unknown"))
    }

    @Test
    fun computeDimensionPlan_handlesCropRotateAndScalePresetsWithoutUpscaling() {
        val cropNode = EditGraph.defaultNodeForKind(EditNodeKind.CROP_TRANSFORM, com.example.core.graph.EditNodeId("node_crop"))
        val baseGraph = EditGraph.defaultStudioGraph("content://sample/photo.jpg").addNode(cropNode)
        val rotatedCroppedGraph = EditorGraphMutations.updateGeometryParams(baseGraph, cropNode.id) {
            it.copy(
                rotationQuarterTurns = 1, // 6000x4000 -> 4000x6000
                cropRect = NormalizedCropRect(0.1f, 0.1f, 0.9f, 0.9f) // 3200x4800
            )
        }

        val fullPlan = ExportPlanner.computeDimensionPlan(
            sourceWidth = 6000,
            sourceHeight = 4000,
            graph = rotatedCroppedGraph,
            scaleMode = ExportScaleMode.ORIGINAL
        )
        assertEquals(3200, fullPlan.croppedWidth)
        assertEquals(4800, fullPlan.croppedHeight)
        assertEquals(3200, fullPlan.outputWidth)
        assertEquals(4800, fullPlan.outputHeight)
        assertEquals(1f, fullPlan.scaleFactor, 1e-4f)

        val plan4k = ExportPlanner.computeDimensionPlan(
            sourceWidth = 6000,
            sourceHeight = 4000,
            graph = rotatedCroppedGraph,
            scaleMode = ExportScaleMode.MAX_4096
        )
        assertEquals(4096, plan4k.outputHeight)
        assertEquals(2731, plan4k.outputWidth) // 3200 * (4096 / 4800) = 2730.67 -> 2731

        val plan1080 = ExportPlanner.computeDimensionPlan(
            sourceWidth = 6000,
            sourceHeight = 4000,
            graph = rotatedCroppedGraph,
            scaleMode = ExportScaleMode.MAX_1080
        )
        assertEquals(1080, plan1080.outputHeight)
        assertEquals(720, plan1080.outputWidth)

        // Small image must NOT upscale under 4K preset
        val smallPlan = ExportPlanner.computeDimensionPlan(
            sourceWidth = 1600,
            sourceHeight = 1200,
            graph = null,
            scaleMode = ExportScaleMode.MAX_4096
        )
        assertEquals(1600, smallPlan.outputWidth)
        assertEquals(1200, smallPlan.outputHeight)
        assertEquals(1f, smallPlan.scaleFactor, 1e-4f)
    }

    @Test
    fun estimateOutputBytes_andSuggestedFileName_behaveConsistently() {
        val jpegLow = ExportPlanner.estimateOutputBytes(4000, 3000, ExportFormat.JPEG, 50)
        val jpegHigh = ExportPlanner.estimateOutputBytes(4000, 3000, ExportFormat.JPEG, 95)
        val pngBytes = ExportPlanner.estimateOutputBytes(4000, 3000, ExportFormat.PNG, 95)
        assertTrue(jpegHigh > jpegLow)
        assertTrue(pngBytes > jpegHigh)

        assertEquals(
            "DSC_0421_PixelEdge.jpg",
            ExportPlanner.buildSuggestedFileName("DSC_0421.DNG", ExportFormat.JPEG)
        )
        assertEquals(
            "Portrait_Edit_PixelEdge.png",
            ExportPlanner.buildSuggestedFileName("Portrait_Edit_PixelEdge.png", ExportFormat.PNG)
        )
        assertEquals(
            "IMG_01_test_PixelEdge.webp",
            ExportPlanner.buildSuggestedFileName("IMG:01/test?.heic", ExportFormat.WEBP)
        )
    }

    @Test
    fun colorTransformAndProgressFraction_matchExpectedTargets() {
        val p3Transform = ExportPlanner.buildExportColorTransform(
            inputProfile = InputColorProfile.DISPLAY_P3,
            options = ExportOptions(colorProfile = ExportColorProfileOption.DISPLAY_P3)
        )
        assertEquals(DisplayColorTarget.DISPLAY_P3_WIDE, p3Transform.outputTarget)
        assertTrue(p3Transform.enableSceneToneMapping)

        val idle = ExportProgressState(phase = ExportPhase.IDLE)
        val mid = ExportProgressState(phase = ExportPhase.RENDERING_TILES, completedTiles = 4, totalTiles = 8)
        val done = ExportProgressState(phase = ExportPhase.COMPLETE)
        assertEquals(0f, idle.fraction, 1e-4f)
        assertTrue(mid.isRunning)
        assertTrue(mid.fraction in 0.4f..0.6f)
        assertEquals(1f, done.fraction, 1e-4f)
        assertFalse(done.isRunning)
    }

    @Test
    fun exifRegionMapper_preservesAreaAndBoundsAcrossAll8Orientations() {
        val rawW = 4000
        val rawH = 3000
        val sampleRect = PixelRect(left = 250, top = 400, right = 1450, bottom = 1900)

        for (orientation in 1..8) {
            val (ow, oh) = ExifRegionMapper.orientedDimensions(rawW, rawH, orientation)
            if (orientation >= 5) {
                assertEquals(rawH, ow)
                assertEquals(rawW, oh)
            } else {
                assertEquals(rawW, ow)
                assertEquals(rawH, oh)
            }

            val mapped = ExifRegionMapper.orientedRectToRawRect(
                orientedRect = sampleRect,
                rawWidth = rawW,
                rawHeight = rawH,
                exifOrientation = orientation
            )
            assertTrue(mapped.left >= 0 && mapped.right <= rawW)
            assertTrue(mapped.top >= 0 && mapped.bottom <= rawH)
            assertEquals(sampleRect.width.toLong() * sampleRect.height.toLong(), mapped.width.toLong() * mapped.height.toLong())
        }
    }

    @Test
    fun geometrySourceBoundingUvForTile_enclosesAllMappedTilePixels() {
        val params = GeometryTransformParams(
            cropRect = NormalizedCropRect(0.15f, 0.2f, 0.85f, 0.9f),
            rotationQuarterTurns = 1,
            straightenDegrees = 7.5f,
            perspectiveVertical = 0.25f,
            lensDistortion = -0.2f,
            autoCropFraming = true
        )
        val payload = GeometryTransformEngine.compileForGpu(
            params = params,
            inputWidth = 4000,
            inputHeight = 3000,
            applyCropWindow = true
        )
        val grid = TilePyramidScheduler.buildTileGridPlan(
            imageWidth = payload.outputWidth,
            imageHeight = payload.outputHeight,
            tileSizePx = 1024,
            overlapHaloPx = 32
        )
        assertTrue(grid.tileCount > 0)

        for (tile in grid.tiles) {
            val uvL = tile.paddedRect.left.toFloat() / payload.outputWidth.toFloat()
            val uvT = tile.paddedRect.top.toFloat() / payload.outputHeight.toFloat()
            val uvW = tile.paddedRect.width.toFloat() / payload.outputWidth.toFloat()
            val uvH = tile.paddedRect.height.toFloat() / payload.outputHeight.toFloat()

            val roi = GeometryTransformEngine.computeSourceBoundingUvForOutputTile(
                payload = payload,
                outUvLeft = uvL,
                outUvTop = uvT,
                outUvWidth = uvW,
                outUvHeight = uvH,
                marginUvX = 0.01f,
                marginUvY = 0.01f
            )
            assertNotNull("Expected non-null ROI for tile ${tile.tileIndex}", roi)
            roi!!
            // Verify every grid point on that tile falls strictly within the computed ROI
            for (sy in 0..4) {
                for (sx in 0..4) {
                    val uOut = uvL + (sx / 4f) * uvW
                    val vOut = uvT + (sy / 4f) * uvH
                    val mapped = GeometryTransformEngine.mapOutputUvToInputUv(uOut, vOut, payload)
                    if (mapped != null) {
                        assertTrue(mapped.first in roi.left..roi.right)
                        assertTrue(mapped.second in roi.top..roi.bottom)
                    }
                }
            }
        }
    }

    @Test
    fun editGraphDirtyTracker_andPxeRoundTrip_preserveGraphForExport() {
        val cropNode = EditGraph.defaultNodeForKind(EditNodeKind.CROP_TRANSFORM, com.example.core.graph.EditNodeId("node_crop_rt"))
        val graph = EditGraph.defaultStudioGraph("content://sample/export.jpg").addNode(cropNode)
        val tracker = EditGraphDirtyTracker<Unit>()
        val first = tracker.evaluateDiff(graph)
        assertFalse(first.isFullCacheHit)

        val mutated = EditorGraphMutations.updateGeometryParams(graph, cropNode.id) {
            it.copy(rotationQuarterTurns = 2, straightenDegrees = -3.0f)
        }
        val second = tracker.evaluateDiff(mutated)
        assertFalse(second.isFullCacheHit)
        assertTrue(second.dirtyFromIndex >= 0)

        val encoded = PxeRecipeCodec.encode(mutated)
        val decoded = (PxeRecipeCodec.decode(encoded) as com.example.core.common.AppResult.Success).data.graph
        val decodedGeom = GeometryTransformParams.fromNode(decoded.nodes.first { it.kind == EditNodeKind.CROP_TRANSFORM })
        assertEquals(2, decodedGeom.rotationQuarterTurns)
        assertTrue(abs(decodedGeom.straightenDegrees - (-3.0f)) < 1e-3f)
        assertNull(GeometryTransformEngine.computeSourceBoundingUvForOutputTile(
            payload = GeometryTransformEngine.compileForGpu(GeometryTransformParams(), 1000, 1000, false),
            outUvLeft = 3f,
            outUvTop = 3f,
            outUvWidth = 0.5f,
            outUvHeight = 0.5f
        ))
    }
}
