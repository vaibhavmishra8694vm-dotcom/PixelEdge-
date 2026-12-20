package com.example

import com.example.core.ai.AiBackendLoadResult
import com.example.core.ai.AiChannelOrder
import com.example.core.ai.AiDelegateType
import com.example.core.ai.AiInferenceBackend
import com.example.core.ai.AiModelId
import com.example.core.ai.AiModelManifest
import com.example.core.ai.AiModelManifestEntry
import com.example.core.ai.AiModelManifestParser
import com.example.core.ai.AiModelRole
import com.example.core.ai.AiModelSpec
import com.example.core.ai.AiNormalizationSpec
import com.example.core.ai.AiSha256
import com.example.core.ai.AiTensorDtype
import com.example.core.ai.AiTensorLayout
import com.example.core.ai.FloatRgbImage
import com.example.core.ai.MlSubjectSegmentationRunner
import com.example.core.ai.ModelTensorCodec
import com.example.core.ai.TensorAiModelHandle
import com.example.core.common.AppResult
import com.example.core.graph.EditGraph
import com.example.core.graph.PxeMaskCodec
import com.example.core.graph.PxeRecipeCodec
import com.example.core.imaging.MaskComponent
import com.example.core.imaging.MaskRefinementEngine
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

class SubjectSegmentationMlAndRefinementTest {

    private fun resolveAsset(relativePath: String): File {
        val candidates = listOf(
            File("src/main/assets/$relativePath"),
            File("app/src/main/assets/$relativePath")
        )
        return candidates.firstOrNull { it.exists() }
            ?: error("Missing asset: $relativePath (checked ${candidates.map { it.path }})")
    }

    @Test
    fun bundledSelfieSegmenter_matchesManifestChecksumHeaderSizeAndLicense() {
        val manifestFile = resolveAsset("models/models.json")
        val parsed = AiModelManifestParser.parse(manifestFile.readText(Charsets.UTF_8))
        assertTrue("Manifest should parse cleanly: $parsed", parsed is AppResult.Success)
        val manifest = (parsed as AppResult.Success).data

        val segEntry = manifest.entryForRole(AiModelRole.SUBJECT_SEGMENTATION)
        assertNotNull("Manifest must define SUBJECT_SEGMENTATION", segEntry)
        segEntry!!

        assertEquals("selfie_segmenter.tflite", segEntry.fileName)
        assertTrue(segEntry.hasConfiguredChecksum)
        assertEquals(256, segEntry.inputWidth)
        assertEquals(256, segEntry.inputHeight)
        assertEquals(3, segEntry.inputChannels)
        assertEquals(1, segEntry.outputChannels)

        val modelFile = resolveAsset(segEntry.assetPath)
        val bytes = modelFile.readBytes()
        assertTrue("Model exceeds maxBytes", bytes.size <= segEntry.maxBytes)
        assertEquals('T'.code.toByte(), bytes[4])
        assertEquals('F'.code.toByte(), bytes[5])
        assertEquals('L'.code.toByte(), bytes[6])
        assertEquals('3'.code.toByte(), bytes[7])

        val actualSha = AiSha256.computeHex(bytes)
        assertTrue("SHA-256 mismatch: expected ${segEntry.sha256}, actual $actualSha", AiSha256.matches(segEntry.sha256, actualSha))

        val licenseFile = resolveAsset("licenses/mediapipe_selfie_segmenter_LICENSE.txt")
        val licenseText = licenseFile.readText(Charsets.UTF_8)
        assertTrue("License must be Apache 2.0", licenseText.contains("Apache License") && licenseText.contains("Version 2.0"))
    }

    @Test
    fun checksumVerification_rejectsTamperedOrMalformedHashes() {
        val valid = AiSha256.computeHex("pixel-edge-model".toByteArray())
        val tampered = if (valid.first() == '0') "1" + valid.drop(1) else "0" + valid.drop(1)
        assertTrue(AiSha256.matches(valid, valid))
        assertFalse(AiSha256.matches(valid, tampered))
        assertFalse(AiSha256.matches(valid, ""))
        assertFalse(AiSha256.matches(valid, valid.take(32)))
    }

    @Test
    fun delegateFallbackOrder_triesGpuThenCpuAndReturnsNullOnFailure() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val entry = AiModelManifestEntry(
            id = "subject_segmentation",
            role = AiModelRole.SUBJECT_SEGMENTATION,
            displayName = "Test Segmenter",
            fileName = "selfie_segmenter.tflite",
            sha256 = "a".repeat(64),
            inputShape = intArrayOf(1, 32, 32, 3),
            outputShape = intArrayOf(1, 32, 32, 1)
        )

        // Case 1: GPU unavailable -> CPU succeeds
        val gpuFailAttempts = mutableListOf<AiDelegateType>()
        val gpuFailBackend = FakeSegBackend(entry) { delegate ->
            gpuFailAttempts.add(delegate)
            if (delegate == AiDelegateType.GPU) {
                AiBackendLoadResult.Unavailable("GPU unsupported")
            } else {
                AiBackendLoadResult.Loaded(FakeSegHandle(entry, delegate))
            }
        }
        val cpuResult = MlSubjectSegmentationRunner(gpuFailBackend, inferenceDispatcher = dispatcher)
            .segmentOrNull(makeTestImage(16, 16), maxGridEdge = 32)
        assertEquals(listOf(AiDelegateType.GPU, AiDelegateType.CPU), gpuFailAttempts)
        assertNotNull(cpuResult)
        assertEquals(AiDelegateType.CPU, cpuResult!!.delegate)

        // Case 2: Both GPU and CPU fail -> returns null (signals fallback to classic detection)
        val bothFailAttempts = mutableListOf<AiDelegateType>()
        val bothFailBackend = FakeSegBackend(entry) { delegate ->
            bothFailAttempts.add(delegate)
            AiBackendLoadResult.Failed("Checksum mismatch")
        }
        val fallbackResult = MlSubjectSegmentationRunner(bothFailBackend, inferenceDispatcher = dispatcher)
            .segmentOrNull(makeTestImage(16, 16), maxGridEdge = 32)
        assertEquals(listOf(AiDelegateType.GPU, AiDelegateType.CPU), bothFailAttempts)
        assertNull(fallbackResult)
    }

    @Test
    fun guidedEdgeRefinement_preservesHardEdgeAndSnapsCoarseMaskToGuide() {
        val guideW = 64
        val guideH = 64
        val guideRgb = FloatArray(guideW * guideH * 3)
        // Sharp vertical edge at x = 32: dark background on left, bright subject on right
        for (y in 0 until guideH) {
            for (x in 0 until guideW) {
                val v = if (x >= 32) 0.92f else 0.08f
                val i = (y * guideW + x) * 3
                guideRgb[i] = v
                guideRgb[i + 1] = if (x >= 32) 0.85f else 0.12f
                guideRgb[i + 2] = if (x >= 32) 0.78f else 0.18f
            }
        }

        // Coarse blurry 16x16 mask transitioning around the center edge
        val lowW = 16
        val lowH = 16
        val lowAlpha = FloatArray(lowW * lowH)
        for (y in 0 until lowH) {
            for (x in 0 until lowW) {
                lowAlpha[y * lowW + x] = when {
                    x <= 5 -> 0.0f
                    x == 6 -> 0.18f
                    x == 7 -> 0.45f
                    x == 8 -> 0.55f
                    x == 9 -> 0.82f
                    else -> 1.0f
                }
            }
        }

        val refined = MaskRefinementEngine.refineSegmentationMatteWithGuide(
            lowResAlpha = lowAlpha,
            lowW = lowW,
            lowH = lowH,
            guideRgb = guideRgb,
            guideW = guideW,
            guideH = guideH
        )
        assertEquals(guideW * guideH, refined.size)
        assertTrue(refined.all { it.isFinite() && it in 0f..1f })

        val midY = guideH / 2
        val leftInterior = refined[midY * guideW + 6]
        val rightInterior = refined[midY * guideW + 58]
        assertTrue("Expected dark background near 0, got $leftInterior", leftInterior <= 0.05f)
        assertTrue("Expected bright subject near 1, got $rightInterior", rightInterior >= 0.95f)

        // Immediately across the sharp guide edge (x=29 vs x=34) must snap decisively sharper than the coarse input (0.55 - 0.45 = 0.10)
        val justLeft = refined[midY * guideW + 29]
        val justRight = refined[midY * guideW + 34]
        assertTrue(
            "Expected sharp edge across boundary (left=$justLeft, right=$justRight)",
            (justRight - justLeft) > 0.60f
        )

        // A known hard edge aligned with the guide edge must remain razor sharp after refinement
        val hardLow = FloatArray(lowW * lowH) { idx -> if ((idx % lowW) >= 8) 1f else 0f }
        val hardRefined = MaskRefinementEngine.refineSegmentationMatteWithGuide(
            lowResAlpha = hardLow,
            lowW = lowW,
            lowH = lowH,
            guideRgb = guideRgb,
            guideW = guideW,
            guideH = guideH
        )
        val hardLeft = hardRefined[midY * guideW + 29]
        val hardRight = hardRefined[midY * guideW + 34]
        assertTrue("Hard edge left should stay near 0, got $hardLeft", hardLeft <= 0.05f)
        assertTrue("Hard edge right should stay near 1, got $hardRight", hardRight >= 0.95f)
    }

    @Test
    fun guidedEdgeRefinement_handlesNaNAndEmptyInputsSafely() {
        val out = MaskRefinementEngine.refineSegmentationMatteWithGuide(
            lowResAlpha = FloatArray(4) { Float.NaN },
            lowW = 2,
            lowH = 2,
            guideRgb = FloatArray(4 * 4 * 3) { Float.POSITIVE_INFINITY },
            guideW = 4,
            guideH = 4
        )
        assertEquals(16, out.size)
        assertTrue(out.all { it.isFinite() && it in 0f..1f })

        val empty = MaskRefinementEngine.refineSegmentationMatteWithGuide(
            lowResAlpha = FloatArray(0),
            lowW = 0,
            lowH = 0,
            guideRgb = FloatArray(0),
            guideW = 0,
            guideH = 0
        )
        assertEquals(0, empty.size)
    }

    @Test
    fun multiClassSegmentationCodec_unpacks6ChannelProbabilitiesAndLogits() {
        val entry = AiModelManifestEntry(
            id = "multiclass_test",
            role = AiModelRole.SUBJECT_SEGMENTATION,
            displayName = "Multiclass Test",
            fileName = "multiclass.tflite",
            sha256 = "b".repeat(64),
            inputShape = intArrayOf(1, 2, 2, 3),
            outputShape = intArrayOf(1, 2, 2, 6),
            layout = AiTensorLayout.NHWC,
            dtype = AiTensorDtype.FLOAT32,
            normalization = AiNormalizationSpec(),
            channelOrder = AiChannelOrder.RGB
        )
        // Pixel (0,0) = 90% background; Pixel (1,0) = 80% hair; Pixel (0,1) = 70% clothes; Pixel (1,1) = 95% face
        val probs = floatArrayOf(
            0.90f, 0.02f, 0.02f, 0.02f, 0.02f, 0.02f,
            0.05f, 0.80f, 0.05f, 0.05f, 0.03f, 0.02f,
            0.10f, 0.05f, 0.05f, 0.05f, 0.70f, 0.05f,
            0.02f, 0.01f, 0.01f, 0.95f, 0.01f, 0.00f
        )
        val alphaFromProbs = ModelTensorCodec.unpackSegmentationAlpha(probs, entry, 2, 2)
        assertEquals(0.10f, alphaFromProbs[0], 0.01f)
        assertEquals(0.95f, alphaFromProbs[1], 0.01f)
        assertEquals(0.90f, alphaFromProbs[2], 0.01f)
        assertEquals(0.98f, alphaFromProbs[3], 0.01f)

        // Unnormalized logits: background strong at pixel 0, foreground class 3 strong at pixel 1
        val logits = floatArrayOf(
            4.0f, -2.0f, -2.0f, -2.0f, -2.0f, -2.0f,
            -3.0f, -1.0f, -1.0f, 5.0f, -1.0f, -1.0f,
            4.0f, -1.0f, -1.0f, -1.0f, -1.0f, -1.0f,
            -3.0f, -1.0f, -1.0f, 5.0f, -1.0f, -1.0f
        )
        val alphaFromLogits = ModelTensorCodec.unpackSegmentationAlpha(logits, entry, 2, 2)
        assertTrue("Expected bg pixel near 0, got ${alphaFromLogits[0]}", alphaFromLogits[0] < 0.05f)
        assertTrue("Expected fg pixel near 1, got ${alphaFromLogits[1]}", alphaFromLogits[1] > 0.95f)
    }

    @Test
    fun pxeRecipeBackwardCompatibility_decodesLegacySubjectMaskAndPreserves512pxMatte() {
        val w = 32
        val h = 24
        val alpha = FloatArray(w * h) { idx -> if ((idx % w) >= w / 2) 1f else 0f }
        val b64 = SubjectSegmentationEngine.encodeAlphaB64(alpha)

        // Legacy JSON without engineLabel or usedMlModel fields
        val legacyMap = mapOf<String, Any?>(
            "type" to "subject",
            "id" to "legacy_sub_1",
            "label" to "Subject",
            "isEnabled" to true,
            "combineMode" to "ADD",
            "inverted" to false,
            "opacity" to 1.0,
            "target" to "SUBJECT",
            "maskWidth" to w,
            "maskHeight" to h,
            "alphaB64" to b64,
            "confidence" to 0.8,
            "isFallback" to false
        )
        val decodedLegacy = PxeMaskCodec.decodeMaskStack(
            mapOf("components" to listOf(legacyMap))
        )
        assertNotNull(decodedLegacy)
        val legacyComp = decodedLegacy!!.components.single() as MaskComponent.SubjectSegmentation
        assertFalse(legacyComp.usedMlModel)
        assertEquals("", legacyComp.engineLabel)
        assertEquals(SubjectMaskTarget.SUBJECT, legacyComp.target)

        // New 512x384 refined ML matte round-trips cleanly through PxeRecipeCodec without clamping
        val hiW = 512
        val hiH = 384
        val hiAlpha = FloatArray(hiW * hiH) { i -> if ((i % hiW) >= 256) 1f else 0f }
        val hiComp = MaskComponent.SubjectSegmentation(
            id = "ml_sub_512",
            target = SubjectMaskTarget.SUBJECT,
            maskWidth = hiW,
            maskHeight = hiH,
            alphaB64 = SubjectSegmentationEngine.encodeAlphaB64(hiAlpha),
            confidence = 0.93f,
            isFallback = false,
            engineLabel = "AI model",
            usedMlModel = true
        )
        val baseGraph = EditGraph.defaultStudioGraph("content://test/photo.jpg")
        val targetNode = baseGraph.nodes.first()
        val graphWithMask = baseGraph.setNodeMaskStack(targetNode.id, NodeMaskStack(listOf(hiComp)))
        val json = PxeRecipeCodec.encode(graphWithMask)
        val roundTripped = PxeRecipeCodec.decode(json)
        assertTrue("Expected decode success, got $roundTripped", roundTripped is AppResult.Success)
        val decodedDoc = (roundTripped as AppResult.Success).data
        val outComp = decodedDoc.graph.findNode(targetNode.id)!!.effectiveMaskStack()!!.components.single()
            as MaskComponent.SubjectSegmentation
        assertEquals(hiW, outComp.maskWidth)
        assertEquals(hiH, outComp.maskHeight)
        assertTrue(outComp.usedMlModel)
        assertEquals("AI model", outComp.engineLabel)
    }

    private fun makeTestImage(w: Int, h: Int): FloatRgbImage =
        FloatRgbImage(w, h, FloatArray(w * h * 3) { 0.5f })

    private class FakeSegBackend(
        private val entry: AiModelManifestEntry,
        private val loader: (AiDelegateType) -> AiBackendLoadResult
    ) : AiInferenceBackend {
        override val backendName: String = "FakeSegBackend"
        override fun loadedManifest(): AiModelManifest = AiModelManifest(1, models = listOf(entry))
        override fun manifestEntryForRole(role: AiModelRole): AiModelManifestEntry? =
            if (role == AiModelRole.SUBJECT_SEGMENTATION) entry else null
        override fun inspectBundledModelBytes(spec: AiModelSpec): Long? = 1024L
        override suspend fun loadWithDelegate(spec: AiModelSpec, delegate: AiDelegateType): AiBackendLoadResult =
            loader(delegate)
        override suspend fun loadRoleWithDelegate(role: AiModelRole, delegate: AiDelegateType): AiBackendLoadResult =
            loader(delegate)
    }

    private class FakeSegHandle(
        override val manifestEntry: AiModelManifestEntry,
        override val delegate: AiDelegateType
    ) : TensorAiModelHandle {
        override val modelId: AiModelId = AiModelId.RESTORE_DEBLUR_DENOISE_FP16
        override val residentBytes: Long = 1024L
        override fun runImageTile(input: FloatRgbImage): FloatRgbImage? = null
        override fun runSegmentation(input: FloatRgbImage): FloatArray =
            FloatArray(input.width * input.height) { idx ->
                val x = idx % input.width
                if (x in (input.width / 4) until (input.width * 3 / 4)) 0.95f else 0.05f
            }
        override fun close() = Unit
    }
}
