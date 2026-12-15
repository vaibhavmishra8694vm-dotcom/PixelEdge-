package com.example

import com.example.core.common.AppResult
import com.example.core.gpu.EditGraphGpuBridge
import com.example.core.graph.EditGraph
import com.example.core.graph.EditGraphDirtyTracker
import com.example.core.graph.EditNodeId
import com.example.core.graph.EditNodeKind
import com.example.core.graph.NodeParamValue
import com.example.core.graph.PxeRecipeCodec
import com.example.core.imaging.CropAspectRatio
import com.example.core.imaging.CropDragHandle
import com.example.core.imaging.CurveChannel
import com.example.core.imaging.GeometryTransformEngine
import com.example.core.imaging.GeometryTransformParams
import com.example.core.imaging.NormalizedCropRect
import com.example.ui.editor.EditorGestureEngine
import com.example.ui.editor.EditorGraphMutations
import com.example.ui.editor.StudioToolCatalog
import com.example.ui.editor.ToolHubCategory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class GeometryTransformEngineTest {

    @Test
    fun cropCoordinatesSanitizeClampAndRespectAspectRatioLocksAndSwap() {
        // Reversed, out-of-range, and NaN coordinates sanitize safely inside [0..1]
        val messy = NormalizedCropRect(left = 1.4f, top = Float.NaN, right = -0.3f, bottom = 0.01f).sanitized()
        assertTrue(messy.left in 0f..1f && messy.right in 0f..1f)
        assertTrue(messy.top in 0f..1f && messy.bottom in 0f..1f)
        assertTrue(messy.right - messy.left >= NormalizedCropRect.MIN_CROP_EXTENT - 1e-4f)
        assertTrue(messy.bottom - messy.top >= NormalizedCropRect.MIN_CROP_EXTENT - 1e-4f)

        // Fit 1:1 square inside a 3:2 (1.5) landscape photo -> pixel aspect = (normW * 1.5) / normH == 1.0
        val orientedAspect = 3f / 2f
        val square = GeometryTransformEngine.fitCropToAspectRatio(
            current = NormalizedCropRect.FULL,
            aspectRatio = CropAspectRatio.SQUARE_1_1,
            swapped = false,
            orientedAspect = orientedAspect
        )
        val sqPixelAspect = (square.width * orientedAspect) / square.height
        assertEquals(1f, sqPixelAspect, 0.01f)

        // Swapped 16:9 -> 9:16 portrait crop inside a 4:3 photo
        val portrait169 = GeometryTransformEngine.fitCropToAspectRatio(
            current = NormalizedCropRect.FULL,
            aspectRatio = CropAspectRatio.RATIO_16_9,
            swapped = true,
            orientedAspect = 4f / 3f
        )
        assertEquals("9:16", CropAspectRatio.RATIO_16_9.label(swapped = true))
        val p169Aspect = (portrait169.width * (4f / 3f)) / portrait169.height
        assertEquals(9f / 16f, p169Aspect, 0.01f)

        // Dragging bottom-right corner under locked 4:3 maintains exact pixel aspect ratio and bounds
        val base43 = GeometryTransformEngine.fitCropToAspectRatio(
            current = NormalizedCropRect(0.1f, 0.1f, 0.8f, 0.8f),
            aspectRatio = CropAspectRatio.RATIO_4_3,
            swapped = false,
            orientedAspect = orientedAspect
        )
        val dragged = GeometryTransformEngine.applyCropHandleDrag(
            startRect = base43,
            handle = CropDragHandle.BOTTOM_RIGHT,
            deltaNormX = -0.25f,
            deltaNormY = -0.10f,
            aspectRatio = CropAspectRatio.RATIO_4_3,
            swapped = false,
            orientedAspect = orientedAspect
        )
        val draggedPixelAspect = (dragged.width * orientedAspect) / dragged.height
        assertEquals(4f / 3f, draggedPixelAspect, 0.015f)
        assertTrue(dragged.left >= 0f && dragged.top >= 0f && dragged.right <= 1f && dragged.bottom <= 1f)

        // Moving cropped frame clamps strictly inside [0..1] without changing width/height
        val moved = GeometryTransformEngine.applyCropHandleDrag(
            startRect = dragged,
            handle = CropDragHandle.MOVE_CENTER,
            deltaNormX = 2.0f,
            deltaNormY = -2.0f,
            aspectRatio = CropAspectRatio.RATIO_4_3,
            swapped = false,
            orientedAspect = orientedAspect
        )
        assertEquals(1f, moved.right, 1e-5f)
        assertEquals(0f, moved.top, 1e-5f)
        assertEquals(dragged.width, moved.width, 1e-4f)
        assertEquals(dragged.height, moved.height, 1e-4f)
    }

    @Test
    fun rotationFlipStraightenPerspectiveAndLensMatricesMapAccuratelyWithAutoFitSafety() {
        // 90-degree CW rotation swaps dimensions and maps output top-right (1, 0) -> input top-left (0, 0)
        val rot90 = GeometryTransformEngine.compileForGpu(
            params = GeometryTransformParams(rotationQuarterTurns = 1, autoCropFraming = false),
            inputWidth = 4000,
            inputHeight = 3000,
            applyCropWindow = true
        )
        assertEquals(3000, rot90.outputWidth)
        assertEquals(4000, rot90.outputHeight)
        val topRightSample = GeometryTransformEngine.mapOutputUvToInputUv(1f, 0f, rot90)
        assertNotNull(topRightSample)
        assertEquals(0f, topRightSample!!.first, 1e-4f)
        assertEquals(0f, topRightSample.second, 1e-4f)

        // Horizontal flip maps left edge (0, 0.5) -> input right edge (1, 0.5)
        val flipH = GeometryTransformEngine.compileForGpu(
            params = GeometryTransformParams(flipHorizontal = true, autoCropFraming = false),
            inputWidth = 2000,
            inputHeight = 1000,
            applyCropWindow = true
        )
        val leftSample = GeometryTransformEngine.mapOutputUvToInputUv(0f, 0.5f, flipH)
        assertNotNull(leftSample)
        assertEquals(1f, leftSample!!.first, 1e-4f)
        assertEquals(0.5f, leftSample.second, 1e-4f)

        // Combined Straighten + Vertical/Horizontal Perspective + Lens Distortion with autoCropFraming=true
        // must keep ALL four output corners strictly inside input [0..1]² with finite matrix values
        val complex = GeometryTransformParams(
            straightenDegrees = 14.5f,
            perspectiveVertical = 0.50f,
            perspectiveHorizontal = -0.35f,
            lensDistortion = -0.45f,
            autoCropFraming = true
        )
        val compiledComplex = GeometryTransformEngine.compileForGpu(
            params = complex,
            inputWidth = 3000,
            inputHeight = 2000,
            applyCropWindow = true
        )
        assertTrue(compiledComplex.inverseHomographyColMajor3x3.all { it.isFinite() })
        assertTrue("Auto-inscribe zoom > 1.0", compiledComplex.autoInscribeScale > 1.15f)
        assertTrue(
            "Auto-inscribe zoom capped to prevent severe pixelation",
            compiledComplex.autoInscribeScale <= GeometryTransformParams.MAX_AUTO_INSCRIBE_SCALE
        )
        for ((u, v) in listOf(0f to 0f, 1f to 0f, 0f to 1f, 1f to 1f, 0.5f to 0.5f)) {
            val mapped = GeometryTransformEngine.mapOutputUvToInputUv(u, v, compiledComplex)
            assertNotNull("Corner ($u,$v) must stay edge-safe inside source bounds", mapped)
            assertTrue(mapped!!.first in 0f..1f && mapped.second in 0f..1f)
        }

        // Disabling autoCropFraming exposes out-of-bounds corners cleanly as null rather than NaN
        val unframed = GeometryTransformEngine.compileForGpu(
            params = GeometryTransformParams(straightenDegrees = 25f, autoCropFraming = false),
            inputWidth = 2000,
            inputHeight = 2000,
            applyCropWindow = true
        )
        assertNull(GeometryTransformEngine.mapOutputUvToInputUv(0f, 0f, unframed))
    }

    @Test
    fun gpuBridgeCompilesGeometryNodeWithDirtyTrackingDownstreamDimensionsAndPxeRoundTrip() {
        val tracker = EditGraphDirtyTracker<Unit>()
        val base = EditGraph.defaultStudioGraph("content://photo/geom_pxe")

        // Selecting Crop & Transform inserts it cleanly at index 0 ahead of downstream nodes
        val (withGeom, geomId) = EditorGraphMutations.selectOrInsertToolNode(base, EditNodeKind.CROP_TRANSFORM)
        assertEquals(0, withGeom.indexOfNode(geomId))

        // Neutral newly inserted geometry node is skipped by GPU bridge
        val neutralPlan = EditGraphGpuBridge.compile(
            graph = withGeom,
            showBeforeOriginal = false,
            dirtyTracker = tracker,
            sourceWidth = 2400,
            sourceHeight = 1600,
            applyCropWindow = true
        )
        assertTrue(neutralPlan.activeNodes.isEmpty())

        // Apply 90° rotation + 1:1 crop + straighten + vertical perspective + lens distortion + downstream exposure
        val edited = EditorGraphMutations.updateGeometryParams(withGeom, geomId) { current ->
            val orientedAsp = GeometryTransformEngine.computeOrientedAspect(2400, 1600, 1)
            val squareCrop = GeometryTransformEngine.fitCropToAspectRatio(
                current = NormalizedCropRect.FULL,
                aspectRatio = CropAspectRatio.SQUARE_1_1,
                swapped = false,
                orientedAspect = orientedAsp
            )
            current.copy(
                cropRect = squareCrop,
                aspectRatio = CropAspectRatio.SQUARE_1_1,
                rotationQuarterTurns = 1,
                flipHorizontal = true,
                straightenDegrees = -3.2f,
                perspectiveVertical = 0.30f,
                perspectiveHorizontal = 0.15f,
                lensDistortion = -0.25f,
                autoCropFraming = true
            )
        }.updateParameter(EditNodeId("node_exposure"), EditGraph.PARAM_EXPOSURE_EV, NodeParamValue.FloatValue(0.6f))

        // When applyCropWindow = true, output FBO is 1:1 square (~1600x1600)
        val croppedPlan = EditGraphGpuBridge.compile(
            graph = edited,
            showBeforeOriginal = false,
            dirtyTracker = tracker,
            sourceWidth = 2400,
            sourceHeight = 1600,
            applyCropWindow = true
        )
        assertEquals(2, croppedPlan.activeNodes.size)
        val geomNode = croppedPlan.activeNodes[0]
        assertEquals(EditGraphGpuBridge.SHADER_KIND_GEOMETRY_TRANSFORM, geomNode.shaderKindId)
        assertNotNull(geomNode.geometry)
        assertEquals(1600, geomNode.geometry!!.outputWidth)
        assertEquals(1600, geomNode.geometry!!.outputHeight)

        // When applyCropWindow = false (editing crop overlay), output FBO preserves full oriented 1600x2400 frame
        val overlayPlan = EditGraphGpuBridge.compile(
            graph = edited,
            showBeforeOriginal = false,
            dirtyTracker = tracker,
            sourceWidth = 2400,
            sourceHeight = 1600,
            applyCropWindow = false
        )
        assertEquals(1600, overlayPlan.activeNodes[0].geometry!!.outputWidth)
        assertEquals(2400, overlayPlan.activeNodes[0].geometry!!.outputHeight)

        // Modifying ONLY downstream Exposure keeps CROP_TRANSFORM clean in dirty-node diff
        val exposureOnly = edited.updateParameter(
            EditNodeId("node_exposure"),
            EditGraph.PARAM_EXPOSURE_EV,
            NodeParamValue.FloatValue(0.9f)
        )
        val diffPlan = EditGraphGpuBridge.compile(
            graph = exposureOnly,
            showBeforeOriginal = false,
            dirtyTracker = tracker,
            sourceWidth = 2400,
            sourceHeight = 1600,
            applyCropWindow = true
        )
        assertTrue(geomId in diffPlan.dirtyDiff.cleanNodeIds)
        assertTrue(EditNodeId("node_exposure") in diffPlan.dirtyDiff.dirtyNodeIds)

        // Full .pxe serialization round-trip preserves all geometry parameters cleanly
        val json = PxeRecipeCodec.encode(exposureOnly)
        val decoded = PxeRecipeCodec.decode(json)
        assertTrue(decoded is AppResult.Success)
        val restoredNode = (decoded as AppResult.Success).data.graph.findNode(geomId)
        assertNotNull(restoredNode)
        val restoredParams = GeometryTransformParams.fromNode(restoredNode!!)
        assertEquals(CropAspectRatio.SQUARE_1_1, restoredParams.aspectRatio)
        assertEquals(1, restoredParams.rotationQuarterTurns)
        assertTrue(restoredParams.flipHorizontal)
        assertFalse(restoredParams.flipVertical)
        assertEquals(-3.2f, restoredParams.straightenDegrees, 1e-4f)
        assertEquals(0.30f, restoredParams.perspectiveVertical, 1e-4f)
        assertEquals(0.15f, restoredParams.perspectiveHorizontal, 1e-4f)
        assertEquals(-0.25f, restoredParams.lensDistortion, 1e-4f)
        assertTrue(restoredParams.autoCropFraming)
        assertEquals(
            GeometryTransformParams.fromNode(edited.findNode(geomId)!!).cropRect.top,
            restoredParams.cropRect.top,
            1e-4f
        )
    }

    @Test
    fun toolHubSearchGestureSpecsAndAutoStraightenIntegrateCleanly() {
        assertEquals(
            listOf(EditNodeKind.CROP_TRANSFORM),
            StudioToolCatalog.filter(ToolHubCategory.ALL, "perspective").map { it.kind }
        )
        assertTrue(StudioToolCatalog.filter(ToolHubCategory.FIX, "").any { it.kind == EditNodeKind.CROP_TRANSFORM })

        val base = EditGraph.defaultStudioGraph("content://photo/geom_gestures")
        val (withGeom, geomId) = EditorGraphMutations.selectOrInsertToolNode(base, EditNodeKind.CROP_TRANSFORM)
        val geomNode = withGeom.findNode(geomId)!!
        val specs = EditorGestureEngine.paramsForNode(geomNode)
        assertEquals(4, specs.size)
        assertEquals("Straighten", specs[0].label)
        assertEquals("+2.5°", EditorGestureEngine.formatParamValue(specs[0], 2.5f))
        assertEquals("0.0°", EditorGestureEngine.formatParamValue(specs[0], 0.01f))

        // Swipe parameter mutation updates straighten angle cleanly
        val afterSwipe = EditorGraphMutations.applyParamValue(
            graph = withGeom,
            node = geomNode,
            spec = specs[0],
            curveChannel = CurveChannel.MASTER,
            value = -4.2f
        )
        assertTrue(abs(EditorGestureEngine.readParamValue(afterSwipe.findNode(geomId)!!, specs[0]) - (-4.2f)) < 1e-4f)

        // Auto action applies deterministic auto-straighten and ensures auto-fit is enabled
        val (afterAuto, msg) = EditorGraphMutations.applyAutoForNode(
            graph = afterSwipe,
            node = afterSwipe.findNode(geomId)!!,
            histogram = null,
            wbSuggestion = null,
            autoStraightenDeg = 2.4f
        )
        assertTrue(msg.contains("Auto-Straighten"))
        val autoParams = GeometryTransformParams.fromNode(afterAuto.findNode(geomId)!!)
        assertEquals(2.4f, autoParams.straightenDegrees, 1e-4f)
        assertTrue(autoParams.autoCropFraming)
    }
}
