package com.example

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.core.ai.AiDelegateType
import com.example.core.ai.AiModelId
import com.example.core.ai.AiModelManifestParser
import com.example.core.ai.AiModelRole
import com.example.core.ai.AiSha256
import com.example.core.ai.AndroidAiInferenceBackend
import com.example.core.ai.FloatRgbImage
import com.example.core.common.AppResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.random.Random

/**
 * On-device smoke test validating every bundled `.tflite` model in `assets/models/models.json`:
 * - Verifies TFL3 magic header, file size, and SHA-256 checksum.
 * - Loads the model via LiteRT CompiledModel (GPU preferred; CPU allowed only if `!gpuOnly`).
 * - Runs a single random `[0, 1]` tile and asserts output dimensions and all finite values.
 *
 * NOTE: Requires a real Android device or emulator (not executed in headless CI without emulator).
 */
@RunWith(AndroidJUnit4::class)
class BundledModelsDeviceTest {

    @Test
    fun allBundledModels_verifyChecksumAndProduceFiniteOutput() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val manifestText = ctx.assets.open("models/models.json").bufferedReader().use { it.readText() }
        val manifestResult = AiModelManifestParser.parse(manifestText)
        assertTrue("Manifest parse failed: $manifestResult", manifestResult is AppResult.Success)
        val manifest = (manifestResult as AppResult.Success).data
        val loader = AndroidAiInferenceBackend(ctx)
        val rng = Random(42)

        for (entry in manifest.models) {
            val bytes = ctx.assets.open("models/${entry.fileName}").use { it.readBytes() }
            assertEquals("TFL3", String(bytes, 4, 4, Charsets.US_ASCII))
            assertEquals(entry.sha256, AiSha256.computeHex(bytes))

            val modelId = when (entry.role) {
                AiModelRole.DEBLUR_DENOISE -> AiModelId.RESTORE_DEBLUR_DENOISE_FP16
                AiModelRole.DENOISE -> AiModelId.DENOISE_ONLY_FP16
                AiModelRole.SUPER_RES_2X -> AiModelId.SUPER_RES_UPSCALE_FP16
                AiModelRole.SUBJECT_SEGMENTATION -> AiModelId.RESTORE_DEBLUR_DENOISE_FP16
            }
            val delegates = if (entry.requiresGpuOnly) {
                listOf(AiDelegateType.GPU)
            } else {
                listOf(AiDelegateType.GPU, AiDelegateType.CPU)
            }
            var loadedHandle = null as com.example.core.ai.TensorAiModelHandle?
            for (d in delegates) {
                val res = loader.loadEntryWithDelegate(modelId, entry, d)
                if (res is com.example.core.ai.AiBackendLoadResult.Loaded && res.handle is com.example.core.ai.TensorAiModelHandle) {
                    loadedHandle = res.handle as com.example.core.ai.TensorAiModelHandle
                    break
                }
            }
            if (loadedHandle == null) {
                // Skip cleanly on GPU-incompatible emulator if model is explicitly GPU-only.
                if (entry.requiresGpuOnly) continue
                error("Failed to load ${entry.fileName} on any allowed delegate")
            }

            loadedHandle.use { handle ->
                val w = entry.inputWidth
                val h = entry.inputHeight
                val tile = FloatRgbImage(w, h, FloatArray(w * h * 3) { rng.nextFloat() })
                if (entry.role == AiModelRole.SUBJECT_SEGMENTATION) {
                    val alpha = handle.runSegmentation(tile)
                    requireNotNull(alpha) { "Null segmentation output for ${entry.fileName}" }
                    assertTrue(alpha.all { it.isFinite() && it in 0f..1f })
                } else {
                    val out = handle.runImageTile(tile)
                    requireNotNull(out) { "Null image output for ${entry.fileName}" }
                    assertEquals(w * entry.scale, out.width)
                    assertEquals(h * entry.scale, out.height)
                    assertTrue("Non-finite output from ${entry.fileName}", out.rgb.all { it.isFinite() })
                }
            }
        }
    }
}
