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
import com.example.core.ai.AiNormalizationSpec
import com.example.core.ai.AiRestorationParams
import com.example.core.ai.AiRestoreMode
import com.example.core.ai.AiRuntimeManager
import com.example.core.ai.AiRuntimeStatus
import com.example.core.ai.AiSha256
import com.example.core.ai.AiTensorDtype
import com.example.core.ai.AiTensorLayout
import com.example.core.ai.DspFallbackModelHandle
import com.example.core.ai.DspOnlyAiInferenceBackend
import com.example.core.ai.FloatRgbImage
import com.example.core.ai.MlSubjectSegmentationRunner
import com.example.core.ai.ModelTensorCodec
import com.example.core.ai.TensorAiModelHandle
import com.example.core.ai.TiledAiInferenceEngine
import com.example.core.common.AppResult
import com.example.core.graph.EditGraph
import com.example.core.graph.PxeMaskCodec
import com.example.core.graph.PxeRecipeCodec
import com.example.core.imaging.MaskComponent
import com.example.core.imaging.NodeMaskStack
import com.example.core.imaging.SubjectMaskTarget
import com.example.core.imaging.SubjectSegmentationEngine
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class AiManifestAndLiteRtPipelineTest {

    @Test
    fun bundledModelsJsonManifestParsesValidlyAndExcludesFaceAndSky() {
        val manifestFile = listOf(
            File("src/main/assets/models/models.json"),
            File("app/src/main/assets/models/models.json")
        ).firstOrNull { it.exists() }
        assertNotNull("Expected bundled models.json asset", manifestFile)

        val parsed = AiModelManifestParser.parse(manifestFile!!.readText(Charsets.UTF_8))
        assertTrue("Manifest parse failed: $parsed", parsed is AppResult.Success)
        val manifest = (parsed as AppResult.Success).data

        assertNotNull(manifest.entryForRole(AiModelRole.DEBLUR_DENOISE))
        assertNotNull(manifest.entryForRole(AiModelRole.SUPER_RES_2X))
        assertNotNull(manifest.entryForRole(AiModelRole.SUBJECT_SEGMENTATION))
        // Face Restore must remain unmapped / excluded in this step
        assertNull(manifest.entryForModelId(AiModelId.FACE_DETAIL_RESTORE_FP16))
        assertTrue(manifest.models.sumOf { it.maxBytes } <= AiModelBudgetTracker.DEFAULT_MAX_MODEL_BUDGET_BYTES)
    }

    @Test
    fun manifestParser_rejectsPathTraversalBadChecksumAndBudgetOverflow() {
        val traversal = """
            {"schemaVersion":1,"models":[{"id":"bad","role":"DEBLUR_DENOISE","fileName":"../secret.tflite","inputShape":[1,64,64,3],"outputShape":[1,64,64,3]}]}
        """.trimIndent()
        assertTrue(AiModelManifestParser.parse(traversal) is AppResult.Error)

        val badSha = """
            {"schemaVersion":1,"models":[{"id":"bad","role":"DEBLUR_DENOISE","fileName":"ok.tflite","sha256":"xyz123","inputShape":[1,64,64,3],"outputShape":[1,64,64,3]}]}
        """.trimIndent()
        assertTrue(AiModelManifestParser.parse(badSha) is AppResult.Error)

        val overflow = """
            {"schemaVersion":1,"maxTotalBudgetBytes":104857600,"models":[
              {"id":"a","role":"DEBLUR_DENOISE","fileName":"a.tflite","inputShape":[1,64,64,3],"outputShape":[1,64,64,3],"maxBytes":62914560},
              {"id":"b","role":"SUPER_RES_2X","fileName":"b.tflite","inputShape":[1,64,64,3],"outputShape":[1,128,128,3],"maxBytes":62914560}
            ]}
        """.trimIndent()
        assertTrue(AiModelManifestParser.parse(overflow) is AppResult.Error)
    }

    @Test
    fun manifestDrivenModelSwapChangesSpecsWithoutKotlinChanges() {
        val altJson = """
            {
              "schemaVersion": 1,
              "models": [
                {
                  "id": "custom_sr_nchw_int8",
                  "role": "SUPER_RES_2X",
                  "displayName": "Custom INT8 SR 2x",
                  "fileName": "custom_sr.tflite",
                  "sha256": "${"a".repeat(64)}",
                  "inputShape": [1, 3, 128, 128],
                  "outputShape": [1, 3, 256, 256],
                  "layout": "NCHW",
                  "dtype": "INT8",
                  "quantScale": 0.00392157,
                  "quantZeroPoint": -128,
                  "normalization": {"min": 0.0, "max": 1.0, "mean": [0.5, 0.5, 0.5], "std": [0.5, 0.5, 0.5]},
                  "channelOrder": "BGR",
                  "tileSize": 128,
                  "overlap": 16,
                  "scale": 2,
                  "maxBytes": 16777216,
                  "supportsGpu": false
                }
              ]
            }
        """.trimIndent()
        val parsed = (AiModelManifestParser.parse(altJson) as AppResult.Success).data
        val entry = parsed.entryForRole(AiModelRole.SUPER_RES_2X)!!
        assertEquals(AiTensorLayout.NCHW, entry.layout)
        assertEquals(AiTensorDtype.INT8, entry.dtype)
        assertEquals(AiChannelOrder.BGR, entry.channelOrder)
        assertEquals(128, entry.inputWidth)
        assertEquals(256, entry.outputWidth)
        assertEquals(96, entry.coreTileSize())
        assertEquals(2, entry.scale)
        assertFalse(entry.supportsGpu)
        assertTrue(entry.hasConfiguredChecksum)
    }

    @Test
    fun tensorCodec_roundTripsNhwcNchwRgbBgrQuantAndSegmentation() {
        val src = FloatRgbImage(4, 4, FloatArray(4 * 4 * 3) { i ->
            when (i % 3) {
                0 -> 0.8f // R
                1 -> 0.4f // G
                else -> 0.2f // B
            }
        })

        for (layout in listOf(AiTensorLayout.NHWC, AiTensorLayout.NCHW)) {
            for (order in listOf(AiChannelOrder.RGB, AiChannelOrder.BGR)) {
                val entry = AiModelManifestEntry(
                    id = "t",
                    role = AiModelRole.DEBLUR_DENOISE,
                    displayName = "Test",
                    fileName = "t.tflite",
                    sha256 = "",
                    inputShape = if (layout == AiTensorLayout.NHWC) intArrayOf(1, 4, 4, 3) else intArrayOf(1, 3, 4, 4),
                    outputShape = if (layout == AiTensorLayout.NHWC) intArrayOf(1, 4, 4, 3) else intArrayOf(1, 3, 4, 4),
                    layout = layout,
                    dtype = AiTensorDtype.FLOAT32,
                    channelOrder = order,
                    normalization = AiNormalizationSpec(
                        min = -1f,
                        max = 1f,
                        mean = floatArrayOf(0.1f, 0.2f, 0.3f),
                        std = floatArrayOf(0.5f, 0.5f, 0.5f)
                    ),
                    tileSize = 16,
                    overlap = 0,
                    scale = 1
                )
                val packed = ModelTensorCodec.packImageToFloatTensor(src, entry, edgePadToShape = true)
                val unpacked = ModelTensorCodec.unpackFloatTensorToRgb(packed, entry, 4, 4, cropFromEdgePad = true)
                assertEquals("$layout/$order R", 0.8f, unpacked.rgb[0], 0.002f)
                assertEquals("$layout/$order G", 0.4f, unpacked.rgb[1], 0.002f)
                assertEquals("$layout/$order B", 0.2f, unpacked.rgb[2], 0.002f)

                // INT8 quantization round-trip
                val qEntry = entry.copy(dtype = AiTensorDtype.INT8, quantScale = 1f / 32f, quantZeroPoint = 0)
                val qBytes = ModelTensorCodec.floatToInt8(packed, qEntry)
                val deq = ModelTensorCodec.int8ToFloat(qBytes, qEntry)
                assertEquals("INT8 roundtrip", packed[0], deq[0], 0.04f)

                // UINT8 quantization round-trip
                val uEntry = entry.copy(dtype = AiTensorDtype.UINT8, quantScale = 1f / 255f, quantZeroPoint = 0)
                val uSrc = floatArrayOf(0f, 0.5f, 1f)
                val uBytes = ModelTensorCodec.floatToUint8(uSrc, uEntry)
                val uBack = ModelTensorCodec.uint8ToFloat(uBytes, uEntry)
                assertEquals(0.5f, uBack[1], 0.005f)
            }
        }

        // Segmentation logit unpacking applies sigmoid and resizes bilinearly
        val segEntry = AiModelManifestEntry(
            id = "seg",
            role = AiModelRole.SUBJECT_SEGMENTATION,
            displayName = "Seg",
            fileName = "seg.tflite",
            sha256 = "",
            inputShape = intArrayOf(1, 2, 2, 3),
            outputShape = intArrayOf(1, 2, 2, 1),
            layout = AiTensorLayout.NHWC,
            tileSize = 16,
            overlap = 0,
            scale = 1
        )
        val logits = floatArrayOf(-5f, 5f, -5f, 5f)
        val matte = ModelTensorCodec.unpackSegmentationAlpha(logits, segEntry, targetWidth = 4, targetHeight = 2)
        assertEquals(8, matte.size)
        assertTrue("Left side background expected < 0.1, got ${matte[0]}", matte[0] < 0.1f)
        assertTrue("Right side foreground expected > 0.9, got ${matte[3]}", matte[3] > 0.9f)
    }

    @Test
    fun sha256Verification_rejectsMismatchAndBlankChecksum() {
        val sample = "TFL3_dummy_model_bytes".toByteArray(Charsets.UTF_8)
        val expected = AiSha256.computeHex(sample)
        assertEquals(64, expected.length)
        assertTrue(AiSha256.matches(expected, expected))
        assertTrue(AiSha256.matches(expected.uppercase(), expected))
        assertFalse(AiSha256.matches("", expected))
        assertFalse(AiSha256.matches("0".repeat(64), expected))
    }

    @Test
    fun tiledEngine_runsFakeTensorHandleForRestoreAnd2xUpscaleWithHonestLabels() = runTest {
        val restoreEntry = AiModelManifestEntry(
            id = "r",
            role = AiModelRole.DEBLUR_DENOISE,
            displayName = "Test Denoise ML",
            fileName = "r.tflite",
            sha256 = "a".repeat(64),
            inputShape = intArrayOf(1, 64, 64, 3),
            outputShape = intArrayOf(1, 64, 64, 3),
            tileSize = 64,
            overlap = 8,
            scale = 1
        )
        var restoreCalls = 0
        val fakeRestoreHandle = object : TensorAiModelHandle {
            override val modelId: AiModelId = AiModelId.RESTORE_DEBLUR_DENOISE_FP16
            override val delegate: AiDelegateType = AiDelegateType.GPU
            override val residentBytes: Long = 1024L
            override val manifestEntry: AiModelManifestEntry = restoreEntry
            override fun runImageTile(input: FloatRgbImage): FloatRgbImage {
                restoreCalls++
                return FloatRgbImage(input.width, input.height, FloatArray(input.rgb.size) { 0.6f })
            }
            override fun close() = Unit
        }

        val src = FloatRgbImage(96, 64, FloatArray(96 * 64 * 3) { 0.2f })
        val (restored, stats) = TiledAiInferenceEngine.executeForMode(
            source = src,
            params = AiRestorationParams(mode = AiRestoreMode.DENOISE, strength = 1f, blend = 1f),
            handle = fakeRestoreHandle,
            tileCoreSize = 64,
            haloPx = 8
        )
        assertTrue("Expected multi-tile ML invocation, got $restoreCalls", restoreCalls >= 2)
        assertTrue(stats.usedMlModel)
        assertEquals("Test Denoise ML", stats.engineLabel)
        assertEquals(0.6f, restored.rgb[0], 0.01f)

        // 2x super-resolution ML tile handle
        val srEntry = restoreEntry.copy(
            id = "sr",
            role = AiModelRole.SUPER_RES_2X,
            displayName = "Test SR 2x ML",
            outputShape = intArrayOf(1, 128, 128, 3),
            scale = 2
        )
        val fakeSrHandle = object : TensorAiModelHandle {
            override val modelId: AiModelId = AiModelId.SUPER_RES_UPSCALE_FP16
            override val delegate: AiDelegateType = AiDelegateType.CPU
            override val residentBytes: Long = 2048L
            override val manifestEntry: AiModelManifestEntry = srEntry
            override fun runImageTile(input: FloatRgbImage): FloatRgbImage {
                return FloatRgbImage(input.width * 2, input.height * 2, FloatArray(input.width * input.height * 12) { 0.75f })
            }
            override fun close() = Unit
        }
        val small = FloatRgbImage(32, 32, FloatArray(32 * 32 * 3) { 0.25f })
        val (upscaled, srStats) = TiledAiInferenceEngine.executeForMode(
            source = small,
            params = AiRestorationParams(mode = AiRestoreMode.UPSCALE_2X, strength = 1f, blend = 1f),
            handle = fakeSrHandle,
            tileCoreSize = 64,
            haloPx = 8
        )
        assertEquals(64, upscaled.width)
        assertEquals(64, upscaled.height)
        assertTrue(srStats.usedMlModel)
        assertEquals("Test SR 2x ML", srStats.engineLabel)
        assertEquals(0.75f, upscaled.rgb[0], 0.01f)
    }

    @Test
    fun runtimeManager_reportsHonestClassicFallbackWhenWeightsMissing() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val manager = AiRuntimeManager(
            budgetTracker = AiModelRegistry.createDefaultBudgetTracker(),
            backend = DspOnlyAiInferenceBackend(),
            inferenceDispatcher = dispatcher
        )
        val res = manager.ensureLoaded(AiModelId.RESTORE_DEBLUR_DENOISE_FP16)
        assertTrue(res is AppResult.Success)
        val handle = (res as AppResult.Success).data
        assertFalse(handle.isMlModel)
        assertEquals(AiRuntimeManager.CLASSIC_FALLBACK_LABEL, handle.engineDisplayName)
        val ready = manager.state.value.status as AiRuntimeStatus.Ready
        assertFalse(ready.isMlModel)
        assertEquals(AiRuntimeManager.CLASSIC_MODEL_NOT_INSTALLED, ready.fallbackNotice)
    }

    @Test
    fun mlSubjectSegmentationRunner_fallsBackToNullWhenMissingAndRunsWhenPresent() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val img = FloatRgbImage(16, 16, FloatArray(16 * 16 * 3) { 0.5f })

        // Missing model -> returns null so UI uses classical segmentation
        val missingRunner = MlSubjectSegmentationRunner(
            backend = DspOnlyAiInferenceBackend(),
            inferenceDispatcher = dispatcher
        )
        assertNull(missingRunner.segmentOrNull(img))

        // Present fake ML segmentation model -> produces valid alpha matte & closes handle
        var closed = false
        val segEntry = AiModelManifestEntry(
            id = "seg",
            role = AiModelRole.SUBJECT_SEGMENTATION,
            displayName = "Test Subject ML",
            fileName = "seg.tflite",
            sha256 = "b".repeat(64),
            inputShape = intArrayOf(1, 16, 16, 3),
            outputShape = intArrayOf(1, 16, 16, 1),
            tileSize = 16,
            overlap = 0,
            scale = 1
        )
        val fakeBackend = object : AiInferenceBackend {
            override val backendName: String = "FakeSeg"
            override fun inspectBundledModelBytes(spec: AiModelSpec): Long? = 1024L
            override fun manifestEntryForRole(role: AiModelRole): AiModelManifestEntry? =
                if (role == AiModelRole.SUBJECT_SEGMENTATION) segEntry else null
            override suspend fun loadWithDelegate(spec: AiModelSpec, delegate: AiDelegateType): AiBackendLoadResult =
                AiBackendLoadResult.Loaded(DspFallbackModelHandle(spec.id))
            override suspend fun loadRoleWithDelegate(role: AiModelRole, delegate: AiDelegateType): AiBackendLoadResult {
                return if (delegate == AiDelegateType.GPU) {
                    AiBackendLoadResult.Unavailable("No GPU")
                } else {
                    AiBackendLoadResult.Loaded(object : TensorAiModelHandle {
                        override val modelId: AiModelId = AiModelId.RESTORE_DEBLUR_DENOISE_FP16
                        override val delegate: AiDelegateType = AiDelegateType.CPU
                        override val residentBytes: Long = 1024L
                        override val manifestEntry: AiModelManifestEntry = segEntry
                        override fun runImageTile(input: FloatRgbImage): FloatRgbImage? = null
                        override fun runSegmentation(input: FloatRgbImage): FloatArray =
                            FloatArray(input.width * input.height) { idx ->
                                val x = idx % input.width
                                if (x in 4..11) 0.95f else 0.05f
                            }
                        override fun close() { closed = true }
                    })
                }
            }
        }
        val activeRunner = MlSubjectSegmentationRunner(
            backend = fakeBackend,
            inferenceDispatcher = dispatcher
        )
        val output = activeRunner.segmentOrNull(img)
        assertNotNull(output)
        assertEquals(AiDelegateType.CPU, output!!.delegate)
        assertEquals("Test Subject ML", output.modelDisplayName)
        assertTrue(output.confidence > 0.5f)
        assertTrue("Expected LiteRT handle to close after segmentation", closed)
    }

    @Test
    fun pxeMaskCodec_backwardCompatibleWithLegacyAndNewEngineFields() {
        val alphaB64 = SubjectSegmentationEngine.encodeAlphaB64(FloatArray(64) { if (it in 20..40) 0.9f else 0.1f })
        val stack = NodeMaskStack(
            components = listOf(
                MaskComponent.SubjectSegmentation(
                    id = "s1",
                    label = "Subject",
                    target = SubjectMaskTarget.SUBJECT,
                    maskWidth = 8,
                    maskHeight = 8,
                    alphaB64 = alphaB64,
                    confidence = 0.85f,
                    isFallback = false,
                    engineLabel = "ML",
                    usedMlModel = true
                )
            )
        )
        val encodedMap = PxeMaskCodec.encodeMaskStack(stack)
        val decoded = PxeMaskCodec.decodeMaskStack(encodedMap)
        assertNotNull(decoded)
        val comp = decoded!!.components.first() as MaskComponent.SubjectSegmentation
        assertTrue(comp.usedMlModel)
        assertEquals("ML", comp.engineLabel)

        // Legacy recipe omitting engineLabel & usedMlModel must decode cleanly with false/empty defaults
        @Suppress("UNCHECKED_CAST")
        val legacyComponents = (encodedMap["components"] as List<Map<String, Any?>>).map { entry ->
            entry.filterKeys { it != "engineLabel" && it != "usedMlModel" }
        }
        val legacyMap = encodedMap.toMutableMap().apply {
            put("components", legacyComponents)
        }
        val legacyDecoded = PxeMaskCodec.decodeMaskStack(legacyMap)
        assertNotNull(legacyDecoded)
        val legacyComp = legacyDecoded!!.components.first() as MaskComponent.SubjectSegmentation
        assertFalse(legacyComp.usedMlModel)
        assertEquals("", legacyComp.engineLabel)
    }
}
