package com.example

import com.example.core.common.AppResult
import com.example.core.gpu.EditGraphGpuBridge
import com.example.core.gpu.GpuCapabilityProfile
import com.example.core.gpu.MemoryPressureTier
import com.example.core.gpu.PixelRect
import com.example.core.gpu.TilePyramidScheduler
import com.example.core.gpu.VulkanSupportInfo
import com.example.core.graph.EditGraph
import com.example.core.graph.EditGraphDirtyTracker
import com.example.core.graph.EditNodeId
import com.example.core.graph.EditNodeKind
import com.example.core.graph.EditSnapshot
import com.example.core.graph.NodeParamValue
import com.example.core.graph.PxeIntegrityEngine
import com.example.core.graph.PxeRecipeCodec
import com.example.core.graph.StudioLookPackCodec
import com.example.core.imaging.ColorWheelZone
import com.example.core.imaging.CropAspectRatio
import com.example.core.imaging.ExifRegionMapper
import com.example.core.imaging.ExportPlanner
import com.example.core.imaging.ExportScaleMode
import com.example.core.imaging.GeometryTransformParams
import com.example.core.imaging.MaskBrushPoint
import com.example.core.imaging.MaskBrushStroke
import com.example.core.imaging.MaskCombineMode
import com.example.core.imaging.MaskComponent
import com.example.core.imaging.NodeMaskStack
import com.example.core.imaging.NormalizedCropRect
import com.example.core.imaging.SelectiveControlPoint
import com.example.core.imaging.SelectiveControlPointEngine
import com.example.core.imaging.StudioLookCatalog
import com.example.core.imaging.StudioLookEngine
import com.example.core.ml.MemoryProfile
import com.example.data.repository.DraftAndSnapshotWriteGuard
import com.example.domain.model.ImageFormat
import com.example.domain.model.PhotoAsset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Phase9ReleaseHardeningAndParityTest {

    @Test
    fun nanAndInfiniteParametersAreSanitizedAcrossGraphAndGpuBridge() {
        val base = EditGraph.defaultStudioGraph("content://release/nan_check")
        val expNode = base.nodes.first { it.kind == EditNodeKind.EXPOSURE_TONE }
        val wbNode = base.nodes.first { it.kind == EditNodeKind.WHITE_BALANCE }
        val gradeNode = base.nodes.first { it.kind == EditNodeKind.COLOR_GRADE_LUT }

        var graph = base
            .setNodeOpacity(expNode.id, Float.NaN)
            .updateParameter(expNode.id, EditGraph.PARAM_EXPOSURE_EV, NodeParamValue.FloatValue(Float.NaN))
            .updateParameter(expNode.id, EditGraph.PARAM_CONTRAST, NodeParamValue.FloatValue(Float.POSITIVE_INFINITY))
            .updateParameter(wbNode.id, EditGraph.PARAM_TEMPERATURE, NodeParamValue.FloatValue(Float.NEGATIVE_INFINITY))
            .updateParameter(gradeNode.id, ColorWheelZone.SHADOWS.satParamKey, NodeParamValue.FloatValue(Float.NaN))
            .updateParameter(gradeNode.id, ColorWheelZone.SHADOWS.hueParamKey, NodeParamValue.FloatValue(Float.POSITIVE_INFINITY))

        val sanitizedExp = graph.findNode(expNode.id)!!
        assertTrue(sanitizedExp.clampedOpacity.isFinite())
        assertEquals(1f, sanitizedExp.clampedOpacity, 0.0001f)
        assertEquals(0f, sanitizedExp.floatParam(EditGraph.PARAM_EXPOSURE_EV, 0f), 0.0001f)

        // Setting a valid non-zero param alongside NaN must compile safely without producing NaNs
        graph = graph.updateParameter(expNode.id, EditGraph.PARAM_HIGHLIGHTS, NodeParamValue.FloatValue(0.45f))
        val plan = EditGraphGpuBridge.compile(
            graph = graph,
            showBeforeOriginal = false,
            dirtyTracker = EditGraphDirtyTracker()
        )
        assertTrue(plan.activeNodes.isNotEmpty())
        plan.activeNodes.forEach { compiled ->
            assertTrue(compiled.opacity.isFinite())
            assertTrue(compiled.p0.isFinite())
            assertTrue(compiled.p1.isFinite())
            assertTrue(compiled.p2.isFinite())
            assertTrue(compiled.p3.isFinite())
            assertTrue(compiled.p4.isFinite())
            assertTrue(compiled.p5.isFinite())
            assertTrue(compiled.p6.isFinite())
            compiled.colorWheels?.let { cw ->
                assertTrue(cw.shadowsRgba.all { it.isFinite() })
                assertTrue(cw.midtonesRgba.all { it.isFinite() })
                assertTrue(cw.highlightsRgba.all { it.isFinite() })
            }
        }
    }

    @Test
    fun draftAndSnapshotWriteGuard_rejectsStaleAndDuplicateWritesCleanly() {
        val guard = DraftAndSnapshotWriteGuard()
        val uri = "content://release/photo/10"
        var latestGen = 5L

        // Stale generation (4 < current 5) rejected
        assertFalse(guard.shouldWriteDraftIfLatest(uri, "{v1}", 4L) { it == latestGen })
        // Current generation 5 accepted
        assertTrue(guard.shouldWriteDraftIfLatest(uri, "{v1}", 5L) { it == latestGen })
        // Advance generation, identical payload skipped
        latestGen = 6L
        assertFalse(guard.shouldWriteDraftIfLatest(uri, "{v1}", 6L) { it == latestGen })
        // Updated payload accepted
        assertTrue(guard.shouldWriteDraftIfLatest(uri, "{v2}", 6L) { it == latestGen })

        // Clear draft resets deduplication memory
        guard.clearDraft(uri)
        assertTrue(guard.shouldWriteDraftIfLatest(uri, "{v2}", 6L) { it == latestGen })

        // Snapshot deduplication & rename tracking
        assertTrue(guard.shouldWriteSnapshot("snap_1", "Clean Base", "{recipeA}"))
        assertFalse(guard.shouldWriteSnapshot("snap_1", "Clean Base", "{recipeA}"))
        guard.markSnapshotRenamed("snap_1", "Warm Master", "{recipeA}")
        assertFalse(guard.shouldWriteSnapshot("snap_1", "Warm Master", "{recipeA}"))
        assertTrue(guard.shouldWriteSnapshot("snap_1", "Warm Master 2", "{recipeA}"))
        guard.clearSnapshot("snap_1")
        assertTrue(guard.shouldWriteSnapshot("snap_1", "Warm Master 2", "{recipeA}"))
    }

    @Test
    fun pxeIntegrityEngine_recoversOrphanedCorruptDraftsAndDetectsMovedAssets() {
        val dngFormat = ImageFormat.detect(mimeType = "image/x-adobe-dng", fileName = "IMG_8842.DNG")
        val base = EditGraph.defaultStudioGraph("content://old/DCIM/IMG_8842.DNG")
        val exp = base.nodes.first { it.kind == EditNodeKind.EXPOSURE_TONE }
        val edited = base.updateParameter(exp.id, EditGraph.PARAM_EXPOSURE_EV, NodeParamValue.FloatValue(0.75f))

        val duplicateSnaps = listOf(
            EditSnapshot(id = "dup", name = "Warm Pass", createdAtMillis = 2000L, graph = edited),
            EditSnapshot(id = "dup", name = "Original Snap", createdAtMillis = 1000L, graph = base)
        )
        val (directDeduped, directFixed) = PxeIntegrityEngine.deduplicateSnapshotIds(duplicateSnaps)
        assertEquals(1, directFixed)
        assertEquals(2, directDeduped.map { it.id }.toSet().size)

        val encodedWithDup = PxeRecipeCodec.encode(edited, duplicateSnaps)
        val repaired = PxeIntegrityEngine.decodeWithIntegrityRecovery(encodedWithDup, "content://fallback/uri")
        val repairedDoc = repaired.document
        assertNotNull(repairedDoc)
        assertEquals(2, repairedDoc!!.snapshots.map { it.id }.toSet().size)

        // Orphan snapshot draft synthesis
        val synthesized = PxeIntegrityEngine.synthesizeDraftFromOrphanSnapshots(
            photoUri = "content://new/DCIM/IMG_8842.DNG",
            snapshots = repairedDoc.snapshots,
            displayNameHint = "IMG_8842.DNG"
        )
        assertNotNull(synthesized)
        assertEquals("IMG_8842.DNG", synthesized!!.displayName)
        assertEquals(dngFormat.name, synthesized.formatName)

        // Rewrite URI & locate moved photo
        val rewrittenJson = PxeIntegrityEngine.rewriteGraphSourceUri(encodedWithDup, "content://relocated/8842")
        assertNotNull(rewrittenJson)
        val decodedRewritten = PxeRecipeCodec.decode(rewrittenJson!!)
        assertTrue(decodedRewritten is AppResult.Success)
        assertEquals("content://relocated/8842", (decodedRewritten as AppResult.Success).data.graph.sourceUri)

        val missing = synthesized.copy(width = 6000, height = 4000)
        val candidate = PhotoAsset(
            id = 77L,
            uriString = "content://relocated/8842",
            displayName = "IMG_8842.DNG",
            mimeType = "image/x-adobe-dng",
            format = dngFormat,
            sizeBytes = 28_000_000L,
            width = 6000,
            height = 4000,
            dateModifiedSeconds = 5_000L,
            dateTakenMillis = 4_900L,
            bucketId = "b1",
            bucketDisplayName = "Raw",
            relativePath = "DCIM/Raw"
        )
        val matched = PxeIntegrityEngine.detectMovedPhotoCandidate(missing, listOf(candidate))
        assertEquals(candidate, matched)
    }

    @Test
    fun pxeAndLookPackCodecs_preserveFullComplexGraphWithMasksSelectiveAndSnapshots() {
        var graph = EditGraph.defaultStudioGraph("content://release/complex")
        val expNode = graph.nodes.first { it.kind == EditNodeKind.EXPOSURE_TONE }
        val radialMask = MaskComponent.RadialGradient(
            id = "mask_rad_1",
            centerX = 0.42f,
            centerY = 0.38f,
            radiusX = 0.30f,
            radiusY = 0.24f,
            feather = 0.45f,
            combineMode = MaskCombineMode.ADD
        )
        val brushMask = MaskComponent.BrushLayer(
            id = "mask_brush_1",
            strokes = listOf(
                MaskBrushStroke(
                    id = "stroke_1",
                    points = listOf(MaskBrushPoint(0.2f, 0.2f), MaskBrushPoint(0.35f, 0.3f)),
                    size = 0.06f,
                    feather = 0.5f,
                    flow = 0.9f,
                    opacity = 0.85f,
                    isEraser = false
                )
            ),
            combineMode = MaskCombineMode.INTERSECT
        )
        val maskStack = NodeMaskStack(components = listOf(radialMask, brushMask), inverted = false)
        graph = graph
            .updateParameter(expNode.id, EditGraph.PARAM_EXPOSURE_EV, NodeParamValue.FloatValue(1.1f))
            .setNodeMaskStack(expNode.id, maskStack)

        val selNode = EditGraph.defaultNodeForKind(EditNodeKind.SELECTIVE_POINTS, EditNodeId("node_selective_points"))
        graph = graph.addNode(selNode)
        val uPoint = SelectiveControlPoint(
            centerX = 0.5f,
            centerY = 0.6f,
            radius = 0.22f,
            brightness = 0.35f,
            contrast = 0.15f,
            saturation = 0.25f,
            sampleR = 0.4f,
            sampleG = 0.3f,
            sampleB = 0.2f
        )
        graph = graph.updateParameter(
            selNode.id,
            EditGraph.PARAM_SELECTIVE_POINTS,
            NodeParamValue.FloatListValue(SelectiveControlPointEngine.encodePoints(listOf(uPoint)))
        )

        val look = StudioLookCatalog.builtInLooks.first()
        graph = StudioLookEngine.applyLook(graph, look, 0.72f)

        val snap = EditSnapshot(id = "s_complex", name = "Full Stack", createdAtMillis = 12_345L, graph = graph)
        val encodedPxe = PxeRecipeCodec.encode(graph, listOf(snap))
        val decodedPxe = PxeRecipeCodec.decode(encodedPxe)
        assertTrue(decodedPxe is AppResult.Success)
        val pxeDoc = (decodedPxe as AppResult.Success).data
        assertEquals(graph, pxeDoc.graph)
        assertEquals(1, pxeDoc.snapshots.size)
        val decodedSnap = pxeDoc.snapshots.first()
        assertEquals(snap.createdAtMillis, decodedSnap.createdAtMillis)
        assertEquals(snap.graph.nodes, decodedSnap.graph.nodes)
        assertEquals(snap.graph.activeLook, decodedSnap.graph.activeLook)

        val customPreset = StudioLookEngine.captureCustomPreset(
            graph = graph,
            id = "custom_release_1",
            name = "Release Crisp Matte",
            subtitle = "Custom Pack",
            timestampMillis = 1_700_000_000_000L
        )
        val packJson = StudioLookPackCodec.encodePack(
            presets = listOf(customPreset),
            packName = "Release Suite"
        )
        val decodedPack = StudioLookPackCodec.decodePackOrSinglePreset(packJson)
        assertTrue(decodedPack is AppResult.Success)
        val packData = (decodedPack as AppResult.Success).data
        assertEquals(1, packData.presets.size)
        assertEquals("Release Crisp Matte", packData.presets.first().name)
    }

    @Test
    fun tileGridAndExportPlanner_maintainGaplessCoverageCropParityAndDirtyTracking() {
        val gpu = GpuCapabilityProfile(
            glEsVersionString = "OpenGL ES 3.2",
            glEsMajorVersion = 3,
            glEsMinorVersion = 2,
            supportsGlEs32 = true,
            maxTextureSize = 4096,
            supportsTextureFloat = true,
            supportsColorBufferHalfFloat = true,
            supportsColorBufferFloat = true,
            glRenderer = "TestGPU",
            glVendor = "TestVendor",
            vulkan = VulkanSupportInfo(false, 0, 0, 0)
        )
        val lowMem = MemoryProfile(
            totalRamBytes = 4L * 1024L * 1024L * 1024L,
            availableRamBytes = 280L * 1024L * 1024L,
            lowMemoryThresholdBytes = 300L * 1024L * 1024L,
            isLowMemory = true,
            recommendedTileSizePx = 512
        )
        val criticalBudget = TilePyramidScheduler.computeBudget(gpu, lowMem, MemoryPressureTier.CRITICAL)
        assertEquals(256, criticalBudget.tileSizePx)
        assertTrue(criticalBudget.tileSizePx + 2 * criticalBudget.overlapHaloPx <= gpu.maxTextureSize)

        // Verify crop + 90-degree rotation parity between ExportPlanner and GeometryTransformEngine
        var graph = EditGraph.defaultStudioGraph("content://release/tile_parity")
        val cropNode = EditGraph.defaultNodeForKind(EditNodeKind.CROP_TRANSFORM, EditNodeId("node_crop_transform"))
        graph = graph.addNode(cropNode, insertAtIndex = 0)
        val geom = GeometryTransformParams(
            cropRect = NormalizedCropRect(0.1f, 0.2f, 0.9f, 0.8f),
            aspectRatio = CropAspectRatio.FREE,
            rotationQuarterTurns = 1
        )
        geom.toNodeParameters().entries.forEach { (k, v) ->
            graph = graph.updateParameter(cropNode.id, k, v)
        }
        val dimPlan = ExportPlanner.computeDimensionPlan(
            sourceWidth = 4000,
            sourceHeight = 3000,
            graph = graph,
            scaleMode = ExportScaleMode.ORIGINAL
        )
        // Rotated 90 deg -> oriented 3000 x 4000; crop width 0.8*3000=2400, crop height 0.6*4000=2400
        assertEquals(2400, dimPlan.outputWidth)
        assertEquals(2400, dimPlan.outputHeight)

        // Build tile grid across full output dimensions and prove gapless / overlap-free coverage
        val grid = TilePyramidScheduler.buildTileGridPlan(
            imageWidth = dimPlan.outputWidth,
            imageHeight = dimPlan.outputHeight,
            tileSizePx = criticalBudget.tileSizePx,
            overlapHaloPx = criticalBudget.overlapHaloPx
        )
        assertTrue(grid.tileCount > 1)
        var coveredPixels = 0L
        for (tile in grid.tiles) {
            assertTrue(tile.coreRect.left >= 0 && tile.coreRect.right <= dimPlan.outputWidth)
            assertTrue(tile.coreRect.top >= 0 && tile.coreRect.bottom <= dimPlan.outputHeight)
            assertTrue(tile.paddedRect.left <= tile.coreRect.left)
            assertTrue(tile.paddedRect.top <= tile.coreRect.top)
            assertTrue(tile.paddedRect.right >= tile.coreRect.right)
            assertTrue(tile.paddedRect.bottom >= tile.coreRect.bottom)
            assertEquals(tile.coreRect.left - tile.paddedRect.left, tile.insetLeft)
            assertEquals(tile.coreRect.top - tile.paddedRect.top, tile.insetTop)
            coveredPixels += tile.coreRect.width.toLong() * tile.coreRect.height.toLong()
        }
        assertEquals(dimPlan.outputWidth.toLong() * dimPlan.outputHeight.toLong(), coveredPixels)

        // Verify EXIF oriented->raw mapping preserves valid sensor region inside bounds
        val (ow, oh) = ExifRegionMapper.orientedDimensions(4000, 3000, ExifRegionMapper.ORIENTATION_ROTATE_90)
        assertEquals(3000, ow)
        assertEquals(4000, oh)
        val rawMapped = ExifRegionMapper.orientedRectToRawRect(
            orientedRect = PixelRect(100, 200, 500, 700),
            rawWidth = 4000,
            rawHeight = 3000,
            exifOrientation = ExifRegionMapper.ORIENTATION_ROTATE_90
        )
        assertTrue(rawMapped.left in 0 until 4000)
        assertTrue(rawMapped.top in 0 until 3000)
        assertTrue(rawMapped.right in (rawMapped.left + 1)..4000)
        assertTrue(rawMapped.bottom in (rawMapped.top + 1)..3000)

        // Verify dirty tracker invalidates appropriately on node reorder
        val tracker = EditGraphDirtyTracker<String>(maxCacheEntries = 32)
        val baseDiff = tracker.evaluateDiff(graph)
        assertEquals(graph.nodes.size, baseDiff.dirtyCount)
        val reordered = graph.reorderNode(1, 3)
        val reorderDiff = tracker.evaluateDiff(reordered)
        assertFalse(reorderDiff.isFullCacheHit)
        assertEquals(1, reorderDiff.dirtyFromIndex)
    }
}
