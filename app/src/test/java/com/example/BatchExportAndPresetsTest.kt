package com.example

import com.example.core.common.AppResult
import com.example.core.common.DispatcherProvider
import com.example.core.gpu.GpuCapabilityProfile
import com.example.core.gpu.VulkanSupportInfo
import com.example.core.graph.EditGraph
import com.example.core.graph.EditGraphDirtyTracker
import com.example.core.graph.EditNodeId
import com.example.core.graph.NodeParamValue
import com.example.core.graph.PxeRecipeCodec
import com.example.core.imaging.BatchExportEngine
import com.example.core.imaging.BatchExportItemInput
import com.example.core.imaging.BatchExportItemResult
import com.example.core.imaging.BatchExportItemStatus
import com.example.core.imaging.BatchExportProgressState
import com.example.core.imaging.BatchSingleItemExporter
import com.example.core.imaging.ExportColorProfileOption
import com.example.core.imaging.ExportDestinationMode
import com.example.core.imaging.ExportFormat
import com.example.core.imaging.ExportMetadataMode
import com.example.core.imaging.ExportOptions
import com.example.core.imaging.ExportPhase
import com.example.core.imaging.ExportPresetProfile
import com.example.core.imaging.ExportProgressState
import com.example.core.imaging.ExportScaleMode
import com.example.core.imaging.ExportSuccessResult
import com.example.core.ml.DeviceHardwareProfile
import com.example.core.ml.MemoryProfile
import com.example.core.ml.MlAccelerationDelegate
import com.example.core.ml.MlCapabilityProfile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BatchExportAndPresetsTest {

    private val testDispatchers = object : DispatcherProvider {
        override val main: CoroutineDispatcher = Dispatchers.Unconfined
        override val io: CoroutineDispatcher = Dispatchers.Unconfined
        override val default: CoroutineDispatcher = Dispatchers.Unconfined
        override val unconfined: CoroutineDispatcher = Dispatchers.Unconfined
    }

    private fun testHardwareProfile(): DeviceHardwareProfile = DeviceHardwareProfile(
        gpu = GpuCapabilityProfile(
            glEsVersionString = "OpenGL ES 3.2",
            glEsMajorVersion = 3,
            glEsMinorVersion = 2,
            supportsGlEs32 = true,
            maxTextureSize = 8192,
            supportsTextureFloat = true,
            supportsColorBufferHalfFloat = true,
            supportsColorBufferFloat = true,
            glRenderer = "TestGPU",
            glVendor = "TestVendor",
            vulkan = VulkanSupportInfo(true, 1, 1, 3)
        ),
        memory = MemoryProfile(
            totalRamBytes = 8L * 1024L * 1024L * 1024L,
            availableRamBytes = 4L * 1024L * 1024L * 1024L,
            lowMemoryThresholdBytes = 256L * 1024L * 1024L,
            isLowMemory = false,
            recommendedTileSizePx = 1024
        ),
        cpuCoreCount = 8,
        ml = MlCapabilityProfile(
            nnapiAvailable = true,
            gpuDelegateCandidate = true,
            recommendedDelegate = MlAccelerationDelegate.GPU_DELEGATE,
            summary = "NNAPI • GPU • CPU"
        ),
        probedAtMillis = 0L
    )

    @Test
    fun exportPresetsAndMetadataModes_matchBuiltInAndFallbackToCustomOnManualEdit() {
        val archival = ExportPresetProfile.ARCHIVAL_HIGH_QUALITY.toExportOptions()
        assertEquals(ExportPresetProfile.ARCHIVAL_HIGH_QUALITY, ExportPresetProfile.matchBuiltIn(archival))
        assertEquals(ExportMetadataMode.PRESERVE_ESSENTIAL, archival.effectiveMetadataMode)
        assertTrue(archival.preserveExif)

        val social = ExportPresetProfile.SOCIAL_WEB_BALANCED.toExportOptions()
        assertEquals(ExportPresetProfile.SOCIAL_WEB_BALANCED, ExportPresetProfile.matchBuiltIn(social))
        assertEquals(ExportScaleMode.MAX_2048, social.scaleMode)
        assertEquals(ExportMetadataMode.STRIP_PRIVACY, social.effectiveMetadataMode)
        assertTrue(social.preserveExif)

        val compact = ExportPresetProfile.COMPACT_SHARE.toExportOptions()
        assertEquals(ExportPresetProfile.COMPACT_SHARE, ExportPresetProfile.matchBuiltIn(compact))
        assertEquals(ExportFormat.WEBP, compact.format)
        assertEquals(ExportMetadataMode.STRIP_ALL, compact.effectiveMetadataMode)
        assertFalse(compact.preserveExif)

        val png = ExportPresetProfile.LOSSLESS_PNG.toExportOptions()
        assertEquals(ExportPresetProfile.LOSSLESS_PNG, ExportPresetProfile.matchBuiltIn(png))
        assertEquals(ExportFormat.PNG, png.format)

        // Manual mutation drops preset match -> Custom (activePresetId == null)
        val customized = archival.withManualMutation { it.copy(quality = 85) }
        assertNull(customized.activePresetId)
        assertNull(ExportPresetProfile.matchBuiltIn(customized))

        // Manual change back to archival preset auto-matches again
        val rematched = customized.withManualMutation { it.copy(quality = 98) }
        assertEquals(ExportPresetProfile.ARCHIVAL_HIGH_QUALITY.id, rematched.activePresetId)

        // Metadata mutation updates preserveExif cleanly
        val stripped = archival.withMetadataMode(ExportMetadataMode.STRIP_ALL)
        assertFalse(stripped.preserveExif)
        assertEquals(ExportMetadataMode.STRIP_ALL, stripped.effectiveMetadataMode)
        assertNull(stripped.activePresetId)
    }

    @Test
    fun batchExportEngine_runsSequentiallyDecodesPxeRecipesAndTracksFractionalProgress() = runBlocking {
        val capturedGraphs = mutableListOf<Pair<String, EditGraph>>()
        val exporter = object : BatchSingleItemExporter {
            override suspend fun exportPhoto(
                sourceUriString: String,
                sourceDisplayName: String,
                graph: EditGraph,
                options: ExportOptions,
                hardwareProfile: DeviceHardwareProfile,
                onProgress: (ExportProgressState) -> Unit
            ): AppResult<ExportSuccessResult> {
                capturedGraphs += sourceUriString to graph
                onProgress(ExportProgressState(phase = ExportPhase.RENDERING_TILES, completedTiles = 1, totalTiles = 2, statusMessage = "Rendering tile 1/2"))
                onProgress(ExportProgressState(phase = ExportPhase.ENCODING, completedTiles = 2, totalTiles = 2, statusMessage = "Encoding"))
                return AppResult.Success(
                    ExportSuccessResult(
                        uriString = "content://media/external/images/media/out_${sourceDisplayName}",
                        displayName = "${sourceDisplayName.substringBeforeLast('.')}_PixelEdge.jpg",
                        format = options.format,
                        outputWidth = 2048,
                        outputHeight = 1365,
                        fileSizeBytes = 512_000L,
                        colorProfile = options.colorProfile,
                        durationMs = 42L,
                        destinationMode = ExportDestinationMode.MEDIA_STORE_GALLERY
                    )
                )
            }
        }

        val engine = BatchExportEngine(testDispatchers, exporter)
        val baseRecipeGraph = EditGraph.defaultStudioGraph("content://template/base.jpg")
            .updateParameter(EditNodeId("node_exposure"), EditGraph.PARAM_EXPOSURE_EV, NodeParamValue.FloatValue(0.85f))
        val pxeJson = PxeRecipeCodec.encode(baseRecipeGraph, snapshots = emptyList(), pretty = false)

        val items = listOf(
            BatchExportItemInput(
                itemId = "item_1",
                sourceUriString = "content://media/1",
                displayName = "IMG_001.jpg",
                overrideRecipePxeJson = pxeJson
            ),
            BatchExportItemInput(
                itemId = "item_2",
                sourceUriString = "content://media/2",
                displayName = "IMG_002.dng"
            )
        )

        val progressSnapshots = mutableListOf<BatchExportProgressState>()
        val completedCallbacks = mutableListOf<BatchExportItemResult>()

        val summary = engine.runBatch(
            items = items,
            options = ExportPresetProfile.SOCIAL_WEB_BALANCED.toExportOptions(),
            hardwareProfile = testHardwareProfile(),
            batchId = "batch_test_01",
            defaultGraphProvider = { input ->
                EditGraph.defaultStudioGraph(input.sourceUriString)
                    .updateParameter(EditNodeId("node_exposure"), EditGraph.PARAM_EXPOSURE_EV, NodeParamValue.FloatValue(-0.4f))
            },
            onProgress = { progressSnapshots += it },
            onItemCompleted = { completedCallbacks += it }
        )

        assertEquals(2, summary.totalCount)
        assertEquals(2, summary.succeededCount)
        assertEquals(0, summary.failedCount)
        assertEquals(0, summary.cancelledCount)
        assertFalse(summary.wasCancelled)
        assertEquals(1_024_000L, summary.totalOutputBytes)
        assertEquals(2, completedCallbacks.size)

        // Item 1 used decoded .pxe exposure +0.85 EV and rewritten sourceUri; Item 2 used defaultGraphProvider -0.4 EV
        assertEquals("content://media/1", capturedGraphs[0].second.sourceUri)
        assertEquals(0.85f, capturedGraphs[0].second.findNode(EditNodeId("node_exposure"))!!.floatParam(EditGraph.PARAM_EXPOSURE_EV), 1e-5f)
        assertEquals("content://media/2", capturedGraphs[1].second.sourceUri)
        assertEquals(-0.4f, capturedGraphs[1].second.findNode(EditNodeId("node_exposure"))!!.floatParam(EditGraph.PARAM_EXPOSURE_EV), 1e-5f)

        // Verify monotonic fractional progression ending at 1f
        assertTrue(progressSnapshots.any { it.isRunning && it.overallFraction in 0.01f..0.95f })
        assertEquals(1f, progressSnapshots.last().overallFraction, 1e-5f)
        assertFalse(progressSnapshots.last().isRunning)
    }

    @Test
    fun batchExportEngine_isolatesPerItemFailuresWithoutAbortingQueue() = runBlocking {
        val exporter = object : BatchSingleItemExporter {
            override suspend fun exportPhoto(
                sourceUriString: String,
                sourceDisplayName: String,
                graph: EditGraph,
                options: ExportOptions,
                hardwareProfile: DeviceHardwareProfile,
                onProgress: (ExportProgressState) -> Unit
            ): AppResult<ExportSuccessResult> {
                return if (sourceUriString.endsWith("/2")) {
                    AppResult.Error("Simulated decode failure for item 2")
                } else {
                    AppResult.Success(
                        ExportSuccessResult(
                            uriString = "content://out/$sourceDisplayName",
                            displayName = sourceDisplayName,
                            format = options.format,
                            outputWidth = 1080,
                            outputHeight = 720,
                            fileSizeBytes = 100_000L,
                            colorProfile = ExportColorProfileOption.SRGB,
                            durationMs = 15L,
                            destinationMode = ExportDestinationMode.MEDIA_STORE_GALLERY
                        )
                    )
                }
            }
        }

        val engine = BatchExportEngine(testDispatchers, exporter)
        val items = listOf(
            BatchExportItemInput(itemId = "i1", sourceUriString = "content://in/1", displayName = "A.jpg"),
            BatchExportItemInput(itemId = "i2", sourceUriString = "content://in/2", displayName = "B.jpg"),
            BatchExportItemInput(itemId = "i3", sourceUriString = "content://in/3", displayName = "C.jpg", overrideRecipePxeJson = "{not_valid_pxe"),
            BatchExportItemInput(itemId = "i4", sourceUriString = "content://in/4", displayName = "D.jpg")
        )

        val summary = engine.runBatch(
            items = items,
            options = ExportOptions(),
            hardwareProfile = testHardwareProfile()
        )

        assertEquals(4, summary.totalCount)
        assertEquals(2, summary.succeededCount)
        assertEquals(2, summary.failedCount)
        assertEquals(0, summary.cancelledCount)
        assertEquals(BatchExportItemStatus.SUCCEEDED, summary.items[0].status)
        assertEquals(BatchExportItemStatus.FAILED, summary.items[1].status)
        assertEquals(BatchExportItemStatus.FAILED, summary.items[2].status)
        assertEquals(BatchExportItemStatus.SUCCEEDED, summary.items[3].status)
        assertEquals(200_000L, summary.totalOutputBytes)
    }

    @Test
    fun batchExportEngine_marksActiveAndQueuedItemsCancelledOnStructuredCancellation() = runBlocking {
        val secondItemStarted = kotlinx.coroutines.CompletableDeferred<Unit>()
        val exporter = object : BatchSingleItemExporter {
            override suspend fun exportPhoto(
                sourceUriString: String,
                sourceDisplayName: String,
                graph: EditGraph,
                options: ExportOptions,
                hardwareProfile: DeviceHardwareProfile,
                onProgress: (ExportProgressState) -> Unit
            ): AppResult<ExportSuccessResult> {
                if (sourceUriString.endsWith("/2")) {
                    secondItemStarted.complete(Unit)
                    delay(5_000L)
                }
                return AppResult.Success(
                    ExportSuccessResult(
                        uriString = "content://out/$sourceDisplayName",
                        displayName = sourceDisplayName,
                        format = options.format,
                        outputWidth = 1000,
                        outputHeight = 1000,
                        fileSizeBytes = 80_000L,
                        colorProfile = options.colorProfile,
                        durationMs = 15L,
                        destinationMode = ExportDestinationMode.MEDIA_STORE_GALLERY
                    )
                )
            }
        }

        val engine = BatchExportEngine(testDispatchers, exporter)
        val items = listOf(
            BatchExportItemInput(itemId = "c1", sourceUriString = "content://in/1", displayName = "One.jpg"),
            BatchExportItemInput(itemId = "c2", sourceUriString = "content://in/2", displayName = "Two.jpg"),
            BatchExportItemInput(itemId = "c3", sourceUriString = "content://in/3", displayName = "Three.jpg")
        )

        var lastProgress = BatchExportProgressState()
        val recordedItems = mutableListOf<BatchExportItemResult>()
        val job = launch(Dispatchers.Default) {
            engine.runBatch(
                items = items,
                options = ExportOptions(),
                hardwareProfile = testHardwareProfile(),
                onProgress = { lastProgress = it },
                onItemCompleted = { recordedItems += it }
            )
        }

        secondItemStarted.await()
        job.cancel()
        job.join()

        assertTrue(lastProgress.isCancelled)
        assertFalse(lastProgress.isRunning)
        val summary = lastProgress.summary
        assertNotNull(summary)
        assertTrue(summary!!.wasCancelled)
        assertEquals(1, summary.succeededCount)
        assertEquals(2, summary.cancelledCount)
        assertEquals(3, recordedItems.size)
        assertEquals(1, recordedItems.count { it.status == BatchExportItemStatus.SUCCEEDED })
        assertEquals(2, recordedItems.count { it.status == BatchExportItemStatus.CANCELLED })
    }

    @Test
    fun editGraphDirtyTracker_and_pxeRecipeCodec_remainCompatibleAcrossBatchEdits() {
        val tracker = EditGraphDirtyTracker<Unit>()
        val g1 = EditGraph.defaultStudioGraph("content://photo/a")
        val diff1 = tracker.evaluateDiff(g1)
        assertEquals(g1.nodes.size, diff1.dirtyNodeIds.size)

        val g2 = g1.updateParameter(EditNodeId("node_color_grade"), EditGraph.PARAM_VIBRANCE, NodeParamValue.FloatValue(0.35f))
        val diff2 = tracker.evaluateDiff(g2)
        assertTrue(EditNodeId("node_color_grade") in diff2.dirtyNodeIds)
        assertFalse(EditNodeId("node_exposure") in diff2.dirtyNodeIds)

        val encoded = PxeRecipeCodec.encode(g2, snapshots = emptyList(), pretty = false)
        val decoded = PxeRecipeCodec.decode(encoded) as AppResult.Success
        assertEquals(
            0.35f,
            decoded.data.graph.findNode(EditNodeId("node_color_grade"))!!.floatParam(EditGraph.PARAM_VIBRANCE),
            1e-5f
        )
    }
}
