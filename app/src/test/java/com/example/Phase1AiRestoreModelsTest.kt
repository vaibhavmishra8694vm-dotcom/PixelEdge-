package com.example

import com.example.core.ai.AiBackendLoadResult
import com.example.core.ai.AiChannelOrder
import com.example.core.ai.AiDelegateType
import com.example.core.ai.AiInferenceBackend
import com.example.core.ai.AiModelBudgetTracker
import com.example.core.ai.AiModelId
import com.example.core.ai.AiModelManifest
import com.example.core.ai.AiModelManifestEntry
import com.example.core.ai.AiModelManifestParser
import com.example.core.ai.AiModelRegistry
import com.example.core.ai.AiModelRole
import com.example.core.ai.AiModelSpec
import com.example.core.ai.AiRestorationParams
import com.example.core.ai.AiRestoreMode
import com.example.core.ai.AiRuntimeManager
import com.example.core.ai.AiRuntimeStatus
import com.example.core.ai.AiSha256
import com.example.core.ai.AiTensorDtype
import com.example.core.ai.AiTensorLayout
import com.example.core.ai.AiThermalState
import com.example.core.ai.DspFallbackModelHandle
import com.example.core.ai.FloatRgbImage
import com.example.core.ai.ModelTensorCodec
import com.example.core.ai.RestoreBenchmarkEstimator
import com.example.core.ai.RestoreCacheKey
import com.example.core.ai.RestoreDerivedAssetStore
import com.example.core.ai.RestoreMaskTileFilter
import com.example.core.ai.RestoreUpscalePolicy
import com.example.core.ai.TensorAiModelHandle
import com.example.core.ai.TiledAiInferenceEngine
import com.example.core.common.AppResult
import com.example.core.graph.EditGraph
import com.example.core.graph.EditNodeKind
import com.example.core.graph.PxeRecipeCodec
import com.example.core.imaging.MaskComponent
import com.example.core.imaging.NodeMaskStack
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import kotlin.math.abs

class Phase1AiRestoreModelsTest {

    private fun candidateAssetPaths(relPath: String): List<File> = listOf(
        File("src/main/assets/$relPath"),
        File("app/src/main/assets/$relPath")
    )

    private fun resolveAssetOrNull(relPath: String): File? =
        candidateAssetPaths(relPath).firstOrNull { it.exists() }

    @Test
    fun bundledModels_matchManifestSha256SizeAndTfl3Magic() {
        val manifestCandidates = candidateAssetPaths("models/models.json")
        val manifestFile = resolveAssetOrNull("models/models.json")
        assertNotNull(
            "Missing model manifest models/models.json. Checked: ${manifestCandidates.map { it.path }}",
            manifestFile
        )
        val parsed = AiModelManifestParser.parse(manifestFile!!.readText(Charsets.UTF_8))
        assertTrue("Manifest parse failed: $parsed", parsed is AppResult.Success)
        val manifest = (parsed as AppResult.Success).data
        assertEquals(2, manifest.schemaVersion)

        val nafnet = manifest.entryForRole(AiModelRole.DEBLUR_DENOISE)
        assertNotNull(nafnet)
        assertEquals(AiTensorLayout.NCHW, nafnet!!.inputLayout)
        assertEquals(AiTensorLayout.NCHW, nafnet.outputLayout)
        assertTrue(nafnet.gpuOnly)
        assertFalse(nafnet.supportsCpu)

        val esrgan = manifest.entryForRole(AiModelRole.SUPER_RES_2X)
        assertNotNull(esrgan)
        assertEquals(AiTensorLayout.NHWC, esrgan!!.inputLayout)
        assertEquals(AiTensorLayout.NCHW, esrgan.outputLayout)
        assertEquals(4, esrgan.scale)

        val missingModels = mutableListOf<String>()
        val presentModels = mutableListOf<Pair<AiModelManifestEntry, File>>()
        for (entry in manifest.models) {
            val relPath = "models/${entry.fileName}"
            val file = resolveAssetOrNull(relPath)
            if (file == null || !file.isFile) {
                missingModels += "- ${entry.fileName} (role=${entry.role}, maxBytes=${entry.maxBytes}, " +
                    "sha256=${entry.sha256.take(12)}..., checked=${candidateAssetPaths(relPath).map { it.path }})"
            } else {
                presentModels += entry to file
            }
        }
        assertTrue(
            buildString {
                appendLine("Missing bundled ML model asset(s) declared in assets/models/models.json:")
                missingModels.forEach { appendLine(it) }
                append(
                    "Ensure these files are present in app/src/main/assets/models/ on CI " +
                        "(note: nafnet_fp16.tflite is ~36.5 MB, which exceeds GitHub's 25 MB browser upload limit; " +
                        "commit via git CLI / Git LFS or provision it before running tests)."
                )
            },
            missingModels.isEmpty()
        )

        for ((entry, file) in presentModels) {
            val bytes = file.readBytes()
            assertTrue("File ${entry.fileName} is too small (${bytes.size} bytes) to contain a TFL3 header", bytes.size >= 8)
            assertTrue("File ${entry.fileName} exceeds maxBytes (${bytes.size} > ${entry.maxBytes})", bytes.size <= entry.maxBytes)
            assertEquals(
                "Expected TFL3 magic header in ${entry.fileName}",
                "TFL3",
                String(bytes, 4, 4, Charsets.US_ASCII)
            )
            assertEquals(
                "SHA-256 mismatch for ${entry.fileName}",
                entry.sha256,
                AiSha256.computeHex(bytes)
            )
        }
    }

    @Test
    fun modelTensorCodec_handlesMixedNhwcToNchwRoundTrip() {
        val entry = AiModelManifestEntry(
            id = "mixed_sr",
            role = AiModelRole.SUPER_RES_2X,
            displayName = "Mixed SR",
            fileName = "mixed.tflite",
            sha256 = "",
            inputShape = intArrayOf(1, 2, 2, 3),
            outputShape = intArrayOf(1, 3, 2, 2),
            inputLayout = AiTensorLayout.NHWC,
            outputLayout = AiTensorLayout.NCHW,
            dtype = AiTensorDtype.FLOAT32,
            channelOrder = AiChannelOrder.RGB,
            tileSize = 2,
            overlap = 0,
            scale = 1,
            maxBytes = 1024L * 1024L
        )
        val src = FloatRgbImage(
            width = 2,
            height = 2,
            rgb = floatArrayOf(
                0.1f, 0.2f, 0.3f,
                0.4f, 0.5f, 0.6f,
                0.7f, 0.8f, 0.9f,
                0.2f, 0.4f, 0.6f
            )
        )
        val packed = ModelTensorCodec.packImageToFloatTensor(src, entry)
        assertEquals(0.1f, packed[0], 1e-5f) // NHWC pixel 0 R
        assertEquals(0.2f, packed[1], 1e-5f) // NHWC pixel 0 G
        assertEquals(0.6f, packed[5], 1e-5f) // NHWC pixel 1 B

        val nchw = FloatArray(12)
        for (p in 0 until 4) {
            nchw[p] = src.rgb[p * 3]
            nchw[4 + p] = src.rgb[p * 3 + 1]
            nchw[8 + p] = src.rgb[p * 3 + 2]
        }
        val unpacked = ModelTensorCodec.unpackFloatTensorToRgb(nchw, entry, targetWidth = 2, targetHeight = 2)
        for (i in src.rgb.indices) {
            assertEquals(src.rgb[i], unpacked.rgb[i], 1e-5f)
        }
    }

    @Test
    fun gpuOnlyDeblur_skipsCpuDelegateAndReportsUnavailableHonestly() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val tried = mutableListOf<AiDelegateType>()
        val backend = object : AiInferenceBackend {
            override val backendName: String = "GpuFailBackend"
            override fun inspectBundledModelBytes(spec: AiModelSpec): Long = 38L * AiModelBudgetTracker.BYTES_PER_MB
            override suspend fun loadWithDelegate(spec: AiModelSpec, delegate: AiDelegateType): AiBackendLoadResult {
                tried.add(delegate)
                return when (delegate) {
                    AiDelegateType.GPU -> AiBackendLoadResult.Failed("GPU delegate unsupported")
                    AiDelegateType.CPU -> error("CPU delegate must NEVER be attempted for GPU-only NAFNet!")
                    AiDelegateType.FALLBACK_DSP -> AiBackendLoadResult.Loaded(DspFallbackModelHandle(spec.id))
                    else -> AiBackendLoadResult.Unavailable("N/A")
                }
            }
        }
        val manager = AiRuntimeManager(AiModelRegistry.createDefaultBudgetTracker(), backend, inferenceDispatcher = dispatcher)
        val res = manager.ensureLoaded(AiModelId.RESTORE_DEBLUR_DENOISE_FP16)
        assertTrue(res is AppResult.Success)
        assertFalse(tried.contains(AiDelegateType.CPU))
        assertEquals(listOf(AiDelegateType.GPU, AiDelegateType.FALLBACK_DSP), tried)
        val ready = manager.state.value.status as AiRuntimeStatus.Ready
        assertEquals(AiRuntimeManager.CLASSIC_MODEL_UNAVAILABLE_ON_PHONE, ready.fallbackNotice)
        assertFalse(ready.isMlModel)
    }

    @Test
    fun denoiseMode_reportsClassicModelNotInstalled() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val backend = object : AiInferenceBackend {
            override val backendName: String = "NoDenoiseBackend"
            override fun inspectBundledModelBytes(spec: AiModelSpec): Long = 0L
            override suspend fun loadWithDelegate(spec: AiModelSpec, delegate: AiDelegateType): AiBackendLoadResult =
                if (delegate == AiDelegateType.FALLBACK_DSP) {
                    AiBackendLoadResult.Loaded(DspFallbackModelHandle(spec.id))
                } else {
                    AiBackendLoadResult.Unavailable(AiRuntimeManager.CLASSIC_MODEL_NOT_INSTALLED)
                }
        }
        val manager = AiRuntimeManager(AiModelRegistry.createDefaultBudgetTracker(), backend, inferenceDispatcher = dispatcher)
        val res = manager.ensureLoaded(AiRestoreMode.DENOISE.modelId)
        assertTrue(res is AppResult.Success)
        val ready = manager.state.value.status as AiRuntimeStatus.Ready
        assertEquals(AiRuntimeManager.CLASSIC_MODEL_NOT_INSTALLED, ready.fallbackNotice)
        assertFalse(ready.isMlModel)
    }

    @Test
    fun maskTileFilter_thermalAbort_andNative4xIdentityUpscale_workCleanly() = runTest {
        val src = FloatRgbImage(64, 64, FloatArray(64 * 64 * 3) { 0.5f })
        val maskStack = NodeMaskStack(
            components = listOf(
                MaskComponent.RadialGradient(centerX = 0.1f, centerY = 0.1f, radiusX = 0.1f, radiusY = 0.1f, feather = 0.1f)
            )
        )
        val bounds = RestoreMaskTileFilter.computeActiveBounds(maskStack)
        assertNotNull(bounds)
        val pred = RestoreMaskTileFilter.predicateForBounds(bounds, src.width, src.height)

        val (_, maskedStats) = TiledAiInferenceEngine.restoreImage(
            source = src,
            params = AiRestorationParams.presetForMode(AiRestoreMode.DEBLUR),
            handle = DspFallbackModelHandle(AiModelId.RESTORE_DEBLUR_DENOISE_FP16),
            tileCoreSize = 32,
            haloPx = 4,
            tileMaskPredicate = pred
        )
        assertTrue("Expected non-intersecting tiles to be skipped", maskedStats.skippedTiles > 0)
        assertTrue(maskedStats.processedTiles > 0)

        // Thermal abort stops cleanly mid-run
        var callCount = 0
        val (_, thermalStats) = TiledAiInferenceEngine.restoreImage(
            source = src,
            params = AiRestorationParams.presetForMode(AiRestoreMode.DEBLUR),
            handle = DspFallbackModelHandle(AiModelId.RESTORE_DEBLUR_DENOISE_FP16),
            tileCoreSize = 32,
            haloPx = 4,
            thermalCheckProvider = {
                callCount++
                if (callCount >= 2) AiThermalState.SEVERE else AiThermalState.NOMINAL
            }
        )
        assertTrue(thermalStats.abortedForThermal)
        assertNotNull(thermalStats.thermalNotice)

        // Native 4x model handle produces exact 2x target via single-stage per-tile downscale
        val srEntry = AiModelManifestEntry(
            id = "fake_sr4",
            role = AiModelRole.SUPER_RES_2X,
            displayName = "Fake SR x4",
            fileName = "fake.tflite",
            sha256 = "",
            inputShape = intArrayOf(1, 32, 32, 3),
            outputShape = intArrayOf(1, 3, 128, 128),
            inputLayout = AiTensorLayout.NHWC,
            outputLayout = AiTensorLayout.NCHW,
            tileSize = 32,
            overlap = 0,
            scale = 4,
            maxBytes = 1024L * 1024L
        )
        val srHandle = object : TensorAiModelHandle {
            override val modelId: AiModelId = AiModelId.SUPER_RES_UPSCALE_FP16
            override val delegate: AiDelegateType = AiDelegateType.CPU
            override val residentBytes: Long = 1024L
            override val manifestEntry: AiModelManifestEntry = srEntry
            override fun runImageTile(input: FloatRgbImage): FloatRgbImage =
                FloatRgbImage(input.width * 4, input.height * 4, FloatArray(input.width * input.height * 16 * 3) { 0.4f })
            override fun runSegmentation(input: FloatRgbImage): FloatArray? = null
            override fun close() = Unit
        }
        val (upImg, upStats) = TiledAiInferenceEngine.upscaleImage(
            source = FloatRgbImage(32, 32, FloatArray(32 * 32 * 3) { 0.4f }),
            params = AiRestorationParams.presetForMode(AiRestoreMode.UPSCALE_2X),
            handle = srHandle,
            tileCoreSize = 32,
            haloPx = 0
        )
        assertEquals(64, upImg.width)
        assertEquals(64, upImg.height)
        assertTrue(upStats.usedMlModel)
        assertTrue(upImg.rgb.all { abs(it - 0.4f) < 0.01f })
    }

    @Test
    fun benchmarkEstimator_24MpCap_andDerivedAssetStore_behaveDeterministically() {
        val etaMs = RestoreBenchmarkEstimator.estimateDurationMs(singleTileMs = 5000L, totalTilesToRun = 18)
        assertTrue(RestoreBenchmarkEstimator.shouldPromptForBenchmark(etaMs, 18))
        assertEquals("About 2 min. Continue?", RestoreBenchmarkEstimator.formatEtaPrompt(etaMs))
        assertEquals("About 15 sec. Continue?", RestoreBenchmarkEstimator.formatEtaPrompt(14_200L))

        val plan = RestoreUpscalePolicy.computePlan(sourceWidth = 4000, sourceHeight = 3000, requestedScale = 4)
        assertTrue(plan.wasCapped)
        assertTrue(plan.outputPixels <= RestoreUpscalePolicy.MAX_UPSCALE_OUTPUT_PIXELS)

        val tmpRoot = Files.createTempDirectory("restore_cache_test").toFile()
        try {
            val store = RestoreDerivedAssetStore(tmpRoot)
            val key = RestoreCacheKey.compute("src:10x10", "a".repeat(64), AiRestoreMode.DEBLUR, 1, "full")
            assertFalse(store.exists(key))
            val img = FloatRgbImage(8, 8, FloatArray(8 * 8 * 3) { 0.7f })
            val written = store.writeImage(key, img, scaleFactor = 1, usedMlModel = true, engineLabel = "AI model: NAFNet")
            assertTrue(written.isSuccess)
            assertTrue(store.exists(key))
            val read = store.readImage(key)
            assertNotNull(read)
            assertEquals("AI model: NAFNet", read!!.first.engineLabel)
            assertTrue(read.first.usedMlModel)
            assertEquals(0.7f, read.second.rgb[0], 1e-5f)

            val orphanKey = RestoreCacheKey.compute("other:1x1", "b".repeat(64), AiRestoreMode.DEBLUR, 1, "full")
            store.writeImage(orphanKey, img, 1, false, "Classic filter")
            val pruned = store.pruneOrphans(activeKeys = setOf(key))
            assertEquals(1, pruned)
            assertTrue(store.exists(key))
            assertFalse(store.exists(orphanKey))
        } finally {
            tmpRoot.deleteRecursively()
        }
    }

    @Test
    fun pxeSchemaV8_roundTripsAiRestoreMetadataAndLoadsLegacyV1ToV7() {
        assertEquals(8, EditGraph.CURRENT_SCHEMA_VERSION)
        val base = EditGraph.defaultStudioGraph("content://test/photo.jpg")
        val aiNodeId = com.example.core.graph.EditNodeId("ai_restore_test")
        val withRestore = base.addNode(
            EditGraph.defaultNodeForKind(EditNodeKind.AI_RESTORE, aiNodeId).copy(
                parameters = AiRestorationParams.presetForMode(AiRestoreMode.DEBLUR).copy(
                    assetKey = "abc123def456",
                    modelSha256 = "8e749782f7c8a6e462ba7b457724edd089216fa3a25f9d5f83d0caaae7158507",
                    engineLabel = "AI model: Motion deblur (NAFNet-GoPro)",
                    usedMlModel = true
                ).toNodeParameters()
            )
        )
        val json = PxeRecipeCodec.encode(withRestore)
        val decoded = (PxeRecipeCodec.decode(json) as AppResult.Success).data
        assertEquals(8, decoded.schemaVersion)
        val rp = AiRestorationParams.fromNode(decoded.graph.nodes.first { it.kind == EditNodeKind.AI_RESTORE })
        assertEquals("abc123def456", rp.assetKey)
        assertTrue(rp.usedMlModel)
        assertEquals("AI model: Motion deblur (NAFNet-GoPro)", rp.engineLabel)

        // Legacy v1..v7 recipes without new fields still decode cleanly
        for (oldVer in 1..7) {
            val legacyJson = """
                {
                  "format": "pixeledge.pxe",
                  "schemaVersion": $oldVer,
                  "graphId": "legacy_$oldVer",
                  "sourceUri": "content://legacy/$oldVer.jpg",
                  "updatedAtMillis": 1000,
                  "nodes": [
                    {
                      "id": "ai_restore",
                      "kind": "AI_RESTORE",
                      "label": "Restore",
                      "isEnabled": true,
                      "opacity": 1.0,
                      "blendMode": "NORMAL",
                      "parameters": {
                        "aiRestoreMode": {"type":"string","v":"DEBLUR"},
                        "aiRestoreStrength": {"type":"float","v":0.5}
                      }
                    }
                  ],
                  "snapshots": []
                }
            """.trimIndent()
            val res = PxeRecipeCodec.decode(legacyJson)
            assertTrue("Legacy v$oldVer failed to decode: $res", res is AppResult.Success)
            val node = (res as AppResult.Success).data.graph.nodes.first()
            val p = AiRestorationParams.fromNode(node)
            assertEquals(AiRestoreMode.DEBLUR, p.mode)
            assertEquals("", p.assetKey)
            assertFalse(p.usedMlModel)
        }
    }
}
