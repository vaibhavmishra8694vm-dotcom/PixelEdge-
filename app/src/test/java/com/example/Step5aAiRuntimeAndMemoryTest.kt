package com.example

import com.example.core.ai.AiBackendLoadResult
import com.example.core.ai.AiDelegateType
import com.example.core.ai.AiInferenceBackend
import com.example.core.ai.AiModelBudgetTracker
import com.example.core.ai.AiModelHandle
import com.example.core.ai.AiModelId
import com.example.core.ai.AiModelManifestEntry
import com.example.core.ai.AiModelRegistry
import com.example.core.ai.AiModelRole
import com.example.core.ai.AiModelSpec
import com.example.core.ai.AiRestorationParams
import com.example.core.ai.AiRestoreMode
import com.example.core.ai.AiRuntimeManager
import com.example.core.ai.AiRuntimeStatus
import com.example.core.ai.AndroidAiInferenceBackend
import com.example.core.ai.DspFallbackModelHandle
import com.example.core.ai.FloatRgbImage
import com.example.core.ai.RowBandAccumulator
import com.example.core.ai.TensorAiModelHandle
import com.example.core.ai.TiledAiInferenceEngine
import com.example.core.common.AppResult
import com.example.core.gpu.MemoryPressureTier
import com.example.core.imaging.CompletionResourceReleaser
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs

class Step5aAiRuntimeAndMemoryTest {

    // ------------------------------------------------------------------------
    // BUG-021: CompletionResourceReleaser single-release after task completion
    // ------------------------------------------------------------------------

    @Test
    fun bug021_completionResourceReleaser_releasesExactlyOnceAcrossCallsAndThreads() {
        val releaseCount = AtomicInteger(0)
        val releaser = CompletionResourceReleaser {
            releaseCount.incrementAndGet()
        }

        val threads = 8
        val start = CountDownLatch(1)
        val done = CountDownLatch(threads)
        repeat(threads) {
            Thread {
                start.await(2, TimeUnit.SECONDS)
                releaser.releaseOnce()
                releaser.releaseOnce()
                done.countDown()
            }.start()
        }
        start.countDown()
        assertTrue(done.await(5, TimeUnit.SECONDS))
        assertEquals(1, releaseCount.get())
    }

    // ------------------------------------------------------------------------
    // BUG-022: resolveTileAndHalo keeps core + 2*halo <= manifest tileSize
    // ------------------------------------------------------------------------

    @Test
    fun bug022_resolveTileAndHalo_neverExceedsManifestTileSize() {
        val smallManifest = AiModelManifestEntry(
            id = "sr_128",
            role = AiModelRole.SUPER_RES_2X,
            displayName = "SR 128",
            fileName = "sr_128.tflite",
            sha256 = "0".repeat(64),
            inputShape = intArrayOf(1, 128, 128, 3),
            outputShape = intArrayOf(1, 256, 256, 3),
            tileSize = 128,
            overlap = 8,
            scale = 2
        )

        val (core1, halo1) = TiledAiInferenceEngine.resolveTileAndHalo(
            requestedCore = 192,
            requestedHalo = 16,
            manifestEntry = smallManifest
        )
        assertTrue("Expected core+2*halo <= 128, got $core1 + 2*$halo1", core1 + 2 * halo1 <= 128)
        assertTrue(halo1 in 0..(core1 / 2))

        val (core2, halo2) = TiledAiInferenceEngine.resolveTileAndHalo(
            requestedCore = 256,
            requestedHalo = 100,
            manifestEntry = smallManifest
        )
        assertTrue("Expected core+2*halo <= 128, got $core2 + 2*$halo2", core2 + 2 * halo2 <= 128)
        assertTrue(halo2 in 0..(core2 / 2))

        val hugeOverlapManifest = smallManifest.copy(tileSize = 96, overlap = 60)
        val (core3, halo3) = TiledAiInferenceEngine.resolveTileAndHalo(
            requestedCore = 96,
            requestedHalo = 20,
            manifestEntry = hugeOverlapManifest
        )
        assertTrue("Expected core+2*halo <= 96, got $core3 + 2*$halo3", core3 + 2 * halo3 <= 96)
        assertTrue(halo3 in 0..(core3 / 2))

        val (coreNull, haloNull) = TiledAiInferenceEngine.resolveTileAndHalo(
            requestedCore = 48,
            requestedHalo = 40,
            manifestEntry = null
        )
        assertEquals(48, coreNull)
        assertEquals(24, haloNull)
    }

    // ------------------------------------------------------------------------
    // BUG-023: RowBandAccumulator bounds memory and preserves seam-free parity
    // ------------------------------------------------------------------------

    @Test
    fun bug023_rowBandAccumulator_allocatesOnlyBandSizeNotFullImage() {
        val width = 8192
        val height = 6144 // ~50 MP
        val bandH = 224
        val acc = RowBandAccumulator(width = width, height = height, requestedBandHeight = bandH)
        val expectedFloats = width.toLong() * bandH.toLong() * 4L
        assertEquals(expectedFloats, acc.allocatedFloats)
        assertTrue(
            "Band should be far smaller than full 50 MP accumulator",
            acc.allocatedFloats < width.toLong() * height.toLong()
        )
    }

    @Test
    fun bug023_tiledRestore_multiRowOutputMatchesSingleTileWithNoSeams() = runTest {
        val w = 113
        val h = 97
        val rgb = FloatArray(w * h * 3)
        for (y in 0 until h) {
            for (x in 0 until w) {
                val i = (y * w + x) * 3
                rgb[i] = (x.toFloat() / w).coerceIn(0f, 1f)
                rgb[i + 1] = (y.toFloat() / h).coerceIn(0f, 1f)
                rgb[i + 2] = if (((x / 7) + (y / 7)) % 2 == 0) 0.75f else 0.25f
            }
        }
        val source = FloatRgbImage(w, h, rgb)
        val identityEntry = AiModelManifestEntry(
            id = "affine_test",
            role = AiModelRole.DEBLUR_DENOISE,
            displayName = "Affine Test",
            fileName = "affine.tflite",
            sha256 = "a".repeat(64),
            inputShape = intArrayOf(1, 64, 64, 3),
            outputShape = intArrayOf(1, 64, 64, 3),
            tileSize = 64,
            overlap = 8,
            scale = 1
        )
        // Pure point-wise transform so tiled vs single-tile must match identically with zero seams.
        val handle = object : TensorAiModelHandle {
            override val modelId: AiModelId = AiModelId.RESTORE_DEBLUR_DENOISE_FP16
            override val delegate: AiDelegateType = AiDelegateType.CPU
            override val residentBytes: Long = 1024L
            override val manifestEntry: AiModelManifestEntry = identityEntry
            override fun close() = Unit
            override fun runImageTile(input: FloatRgbImage): FloatRgbImage {
                val out = FloatArray(input.rgb.size)
                for (i in input.rgb.indices) {
                    out[i] = (input.rgb[i] * 0.85f + 0.08f).coerceIn(0f, 1f)
                }
                return FloatRgbImage(input.width, input.height, out)
            }
        }
        val params = AiRestorationParams(mode = AiRestoreMode.BALANCED, strength = 1f)

        val (tiledOut, tiledStats) = TiledAiInferenceEngine.restoreImage(
            source = source,
            params = params,
            handle = handle,
            tileCoreSize = 32,
            haloPx = 8
        )
        assertTrue("Expected multi-row multi-tile run, got ${tiledStats.totalTiles}", tiledStats.totalTiles > 4)

        val (singleOut, _) = TiledAiInferenceEngine.restoreImage(
            source = source,
            params = params,
            handle = DspFallbackModelHandle(AiModelId.RESTORE_DEBLUR_DENOISE_FP16).let {
                object : TensorAiModelHandle by handle {
                    override val manifestEntry: AiModelManifestEntry = identityEntry.copy(tileSize = 256, overlap = 0)
                }
            },
            tileCoreSize = 256,
            haloPx = 0
        )

        var maxErr = 0f
        for (i in tiledOut.rgb.indices) {
            maxErr = maxOf(maxErr, abs(tiledOut.rgb[i] - singleOut.rgb[i]))
        }
        assertTrue("Expected zero-seam parity (maxErr <= 1e-5), got $maxErr", maxErr <= 1e-5f)
    }

    @Test
    fun bug023_tiledUpscale_2xMultiRowHasZeroSeamsAndFinitePixels() = runTest {
        val w = 75
        val h = 69
        val rgb = FloatArray(w * h * 3) { idx ->
            val p = idx / 3
            val c = idx % 3
            val x = p % w
            val y = p / w
            when (c) {
                0 -> 0.5f
                1 -> (x.toFloat() / w) * 0.6f + 0.2f
                else -> (y.toFloat() / h) * 0.6f + 0.2f
            }
        }
        val source = FloatRgbImage(w, h, rgb)
        val params = AiRestorationParams(mode = AiRestoreMode.UPSCALE_2X, strength = 0.7f, scaleFactor = 2)
        val handle = DspFallbackModelHandle(AiModelId.SUPER_RES_UPSCALE_FP16)

        val (out, stats) = TiledAiInferenceEngine.upscaleImage(
            source = source,
            params = params,
            handle = handle,
            tileCoreSize = 24,
            haloPx = 6
        )
        assertEquals(w * 2, out.width)
        assertEquals(h * 2, out.height)
        assertTrue(stats.totalTiles > 4)
        for (v in out.rgb) {
            assertTrue("Expected finite pixel, got $v", v.isFinite())
        }
        // Check horizontal and vertical tile seam continuity across red channel (constant 0.5).
        var maxRedDiff = 0f
        for (i in 0 until out.width * out.height) {
            maxRedDiff = maxOf(maxRedDiff, abs(out.rgb[i * 3] - 0.5f))
        }
        assertTrue("Expected flat red channel with no seams, got maxDiff=$maxRedDiff", maxRedDiff <= 0.02f)
    }

    @Test
    fun bug023_tiledUpscale_native4xUsesRowBandAndProducesValidOutput() = runTest {
        val w = 52
        val h = 48
        val rgb = FloatArray(w * h * 3) { 0.4f }
        val source = FloatRgbImage(w, h, rgb)
        val entry4x = AiModelManifestEntry(
            id = "esr_4x",
            role = AiModelRole.SUPER_RES_2X,
            displayName = "ESR 4x Test",
            fileName = "esr_4x.tflite",
            sha256 = "b".repeat(64),
            inputShape = intArrayOf(1, 32, 32, 3),
            outputShape = intArrayOf(1, 128, 128, 3),
            tileSize = 32,
            overlap = 4,
            scale = 4
        )
        val handle4x = object : TensorAiModelHandle {
            override val modelId: AiModelId = AiModelId.SUPER_RES_UPSCALE_FP16
            override val delegate: AiDelegateType = AiDelegateType.GPU
            override val residentBytes: Long = 2048L
            override val manifestEntry: AiModelManifestEntry = entry4x
            override fun close() = Unit
            override fun runImageTile(input: FloatRgbImage): FloatRgbImage {
                val outW = input.width * 4
                val outH = input.height * 4
                return FloatRgbImage(outW, outH, FloatArray(outW * outH * 3) { 0.6f })
            }
        }
        val params = AiRestorationParams(mode = AiRestoreMode.UPSCALE_4X, strength = 1f, scaleFactor = 4)
        val (out, stats) = TiledAiInferenceEngine.upscaleImage(
            source = source,
            params = params,
            handle = handle4x,
            tileCoreSize = 24,
            haloPx = 8,
            maxOutputEdgePx = 512
        )
        assertTrue(stats.usedMlModel)
        assertTrue(stats.totalTiles > 1)
        assertEquals(w * 4, out.width)
        assertEquals(h * 4, out.height)
        for (v in out.rgb) {
            assertEquals(0.6f, v, 1e-4f)
        }
    }

    // ------------------------------------------------------------------------
    // BUG-029: Partial init cleanup and truthful AiRuntimeManager release state
    // ------------------------------------------------------------------------

    @Test
    fun bug029_releasePartialInitResources_closesAllEvenWhenEarlierClosesThrow() {
        val log = mutableListOf<String>()
        AndroidAiInferenceBackend.releasePartialInitResources(
            compiledClose = { log.add("model") },
            inputBufferCloses = listOf(
                {
                    log.add("in0_throw")
                    throw IllegalStateException("close boom")
                },
                { log.add("in1") }
            ),
            outputBufferCloses = listOf(
                { log.add("out0") },
                {
                    log.add("out1_throw")
                    throw RuntimeException("out boom")
                }
            )
        )
        assertEquals(listOf("in0_throw", "in1", "out0", "out1_throw", "model"), log)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun bug029_onTrimMemoryWhileMutexHeld_doesNotReportIdleOrClearBudgetPrematurely() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val tracker = AiModelRegistry.createDefaultBudgetTracker()
        val loadStarted = CompletableDeferred<Unit>()
        val allowLoadFinish = CompletableDeferred<Unit>()
        val handleClosed = AtomicBoolean(false)
        val residentSize = 8L * AiModelBudgetTracker.BYTES_PER_MB

        val backend = object : AiInferenceBackend {
            override val backendName: String = "BlockingFakeBackend"
            override fun inspectBundledModelBytes(spec: AiModelSpec): Long = residentSize
            override suspend fun loadWithDelegate(
                spec: AiModelSpec,
                delegate: AiDelegateType
            ): AiBackendLoadResult {
                if (delegate != AiDelegateType.CPU) {
                    return AiBackendLoadResult.Unavailable("Skip $delegate")
                }
                loadStarted.complete(Unit)
                allowLoadFinish.await()
                return AiBackendLoadResult.Loaded(
                    object : AiModelHandle {
                        override val modelId: AiModelId = spec.id
                        override val delegate: AiDelegateType = delegate
                        override val residentBytes: Long = residentSize
                        override fun close() {
                            handleClosed.set(true)
                        }
                    }
                )
            }
        }

        val manager = AiRuntimeManager(
            budgetTracker = tracker,
            backend = backend,
            preferredDelegates = listOf(AiDelegateType.CPU),
            inferenceDispatcher = dispatcher
        )

        val loadDeferred = async {
            manager.ensureLoaded(AiModelId.SUPER_RES_UPSCALE_FP16)
        }
        testScheduler.runCurrent()
        assertTrue(loadStarted.isCompleted)

        // Trim arrives while ensureLoaded holds sessionMutex: must NOT lie and emit Idle.
        manager.onTrimMemory(MemoryPressureTier.CRITICAL)
        assertNotEquals(
            "Must not emit Idle while mutex is held and handle is not released yet",
            AiRuntimeStatus.Idle,
            manager.state.value.status
        )
        assertEquals(MemoryPressureTier.CRITICAL, manager.state.value.lastTrimEventTier)

        // Let the blocked load complete; runtime must immediately close the handle and transition to Idle.
        allowLoadFinish.complete(Unit)
        testScheduler.advanceUntilIdle()

        var threwCancel = false
        try {
            loadDeferred.await()
        } catch (_: CancellationException) {
            threwCancel = true
        }
        assertTrue("Superseded load should cancel cleanly", threwCancel)
        assertTrue("Superseded handle must be closed", handleClosed.get())
        assertEquals(AiRuntimeStatus.Idle, manager.state.value.status)
        assertEquals(0L, tracker.snapshot().loadedBytes)
    }

    @Test
    fun bug029_releaseImmediatelyForTeardown_releasesLoadedHandleAndClearsBudget() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val tracker = AiModelRegistry.createDefaultBudgetTracker()
        val closeCount = AtomicInteger(0)
        val residentSize = 5L * AiModelBudgetTracker.BYTES_PER_MB

        val backend = object : AiInferenceBackend {
            override val backendName: String = "LoadedFakeBackend"
            override fun inspectBundledModelBytes(spec: AiModelSpec): Long = residentSize
            override suspend fun loadWithDelegate(
                spec: AiModelSpec,
                delegate: AiDelegateType
            ): AiBackendLoadResult = AiBackendLoadResult.Loaded(
                object : AiModelHandle {
                    override val modelId: AiModelId = spec.id
                    override val delegate: AiDelegateType = delegate
                    override val residentBytes: Long = residentSize
                    override fun close() {
                        closeCount.incrementAndGet()
                    }
                }
            )
        }

        val manager = AiRuntimeManager(
            budgetTracker = tracker,
            backend = backend,
            preferredDelegates = listOf(AiDelegateType.CPU),
            inferenceDispatcher = dispatcher
        )

        val loadRes = manager.ensureLoaded(AiModelId.SUPER_RES_UPSCALE_FP16)
        assertTrue(loadRes is AppResult.Success)
        assertEquals(residentSize, tracker.snapshot().loadedBytes)
        assertEquals(AiDelegateType.CPU, manager.currentActiveDelegate())

        manager.releaseImmediatelyForTeardown()
        assertEquals(1, closeCount.get())
        assertEquals(0L, tracker.snapshot().loadedBytes)
        assertEquals(AiRuntimeStatus.Idle, manager.state.value.status)
        assertEquals(1, manager.state.value.unloadCount)
        assertFalse(manager.currentActiveDelegate() != null)
    }

    @Test
    fun bug029_concurrentStateReadsAndTrim_doNotThrowOrLeak() = runTest {
        val tracker = AiModelRegistry.createDefaultBudgetTracker()
        val closeCount = AtomicInteger(0)
        val residentSize = 4L * AiModelBudgetTracker.BYTES_PER_MB
        val backend = object : AiInferenceBackend {
            override val backendName: String = "StressFakeBackend"
            override fun inspectBundledModelBytes(spec: AiModelSpec): Long = residentSize
            override suspend fun loadWithDelegate(
                spec: AiModelSpec,
                delegate: AiDelegateType
            ): AiBackendLoadResult = AiBackendLoadResult.Loaded(
                object : AiModelHandle {
                    override val modelId: AiModelId = spec.id
                    override val delegate: AiDelegateType = delegate
                    override val residentBytes: Long = residentSize
                    override fun close() {
                        closeCount.incrementAndGet()
                    }
                }
            )
        }

        val manager = AiRuntimeManager(
            budgetTracker = tracker,
            backend = backend,
            preferredDelegates = listOf(AiDelegateType.CPU),
            inferenceDispatcher = Dispatchers.Default.limitedParallelism(1)
        )

        withContext(Dispatchers.Default) {
            repeat(10) {
                manager.ensureLoaded(AiModelId.SUPER_RES_UPSCALE_FP16)
                assertEquals(AiDelegateType.CPU, manager.currentActiveDelegate())
                manager.onTrimMemory(MemoryPressureTier.CRITICAL)
            }
            manager.unload("test_end")
        }

        assertEquals(AiRuntimeStatus.Idle, manager.state.value.status)
        assertEquals(0L, tracker.snapshot().loadedBytes)
        assertTrue(closeCount.get() >= 10)
    }
}
