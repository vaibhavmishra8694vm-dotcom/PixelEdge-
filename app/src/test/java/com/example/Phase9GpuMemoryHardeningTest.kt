package com.example

import com.example.core.common.AppResult
import com.example.core.common.DispatcherProvider
import com.example.core.common.MonotonicGeneration
import com.example.core.common.ResourceLeaseManager
import com.example.core.gpu.CachedGpuResourceFootprint
import com.example.core.gpu.GpuCapabilityProfile
import com.example.core.gpu.MemoryPressureTier
import com.example.core.gpu.StudioMaskShaders
import com.example.core.gpu.StudioOpticalShaders
import com.example.core.gpu.StudioSelectiveShaders
import com.example.core.gpu.StudioShaders
import com.example.core.gpu.TilePyramidScheduler
import com.example.core.gpu.VulkanSupportInfo
import com.example.core.graph.EditGraph
import com.example.core.graph.EditGraphDirtyTracker
import com.example.core.graph.EditNodeKind
import com.example.core.graph.NodeParamValue
import com.example.core.graph.PxeIntegrityEngine
import com.example.core.graph.PxeRecipeCodec
import com.example.core.imaging.BatchExportEngine
import com.example.core.imaging.BatchExportItemInput
import com.example.core.imaging.BatchExportItemStatus
import com.example.core.imaging.BatchSingleItemExporter
import com.example.core.imaging.ExportDestinationMode
import com.example.core.imaging.ExportOptions
import com.example.core.imaging.ExportProgressState
import com.example.core.imaging.ExportSuccessResult
import com.example.core.ml.DeviceHardwareProfile
import com.example.core.ml.MemoryProfile
import com.example.core.ml.MlAccelerationDelegate
import com.example.core.ml.MlCapabilityProfile
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class Phase9GpuMemoryHardeningTest {

    private val testDispatchers = object : DispatcherProvider {
        override val main: CoroutineDispatcher = Dispatchers.Unconfined
        override val io: CoroutineDispatcher = Dispatchers.Unconfined
        override val default: CoroutineDispatcher = Dispatchers.Unconfined
        override val unconfined: CoroutineDispatcher = Dispatchers.Unconfined
    }

    private fun fakeGpu(
        maxTextureSize: Int = 8192,
        supportsHalfFloat: Boolean = true
    ) = GpuCapabilityProfile(
        glEsVersionString = "OpenGL ES 3.2",
        glEsMajorVersion = 3,
        glEsMinorVersion = 2,
        supportsGlEs32 = true,
        maxTextureSize = maxTextureSize,
        supportsTextureFloat = supportsHalfFloat,
        supportsColorBufferHalfFloat = supportsHalfFloat,
        supportsColorBufferFloat = supportsHalfFloat,
        glRenderer = "TestAdreno",
        glVendor = "TestVendor",
        vulkan = VulkanSupportInfo(false, 0, 0, 0)
    )

    private fun fakeMemory(
        totalGb: Long = 8,
        availMb: Long = 3500,
        isLowMemory: Boolean = false
    ) = MemoryProfile(
        totalRamBytes = totalGb * 1024L * 1024L * 1024L,
        availableRamBytes = availMb * 1024L * 1024L,
        lowMemoryThresholdBytes = 256L * 1024L * 1024L,
        isLowMemory = isLowMemory,
        recommendedTileSizePx = 1024
    )

    private fun fakeHardwareProfile(availMb: Long = 3500, isLowMemory: Boolean = false) = DeviceHardwareProfile(
        gpu = fakeGpu(),
        memory = fakeMemory(totalGb = 8, availMb = availMb, isLowMemory = isLowMemory),
        cpuCoreCount = 8,
        ml = MlCapabilityProfile(
            nnapiAvailable = true,
            gpuDelegateCandidate = true,
            recommendedDelegate = MlAccelerationDelegate.GPU_DELEGATE,
            summary = "Test"
        ),
        probedAtMillis = 1_000L
    )

    @Test
    fun memoryPressureTierMapsTrimLevelsDeterministically() {
        assertEquals(MemoryPressureTier.NONE, MemoryPressureTier.fromTrimLevel(0))
        assertEquals(MemoryPressureTier.MODERATE, MemoryPressureTier.fromTrimLevel(5))
        assertEquals(MemoryPressureTier.MODERATE, MemoryPressureTier.fromTrimLevel(20))
        assertEquals(MemoryPressureTier.LOW_MEMORY, MemoryPressureTier.fromTrimLevel(10))
        assertEquals(MemoryPressureTier.LOW_MEMORY, MemoryPressureTier.fromTrimLevel(40))
        assertEquals(MemoryPressureTier.LOW_MEMORY, MemoryPressureTier.fromTrimLevel(60))
        assertEquals(MemoryPressureTier.CRITICAL, MemoryPressureTier.fromTrimLevel(15))
        assertEquals(MemoryPressureTier.CRITICAL, MemoryPressureTier.fromTrimLevel(80))
    }

    @Test
    fun tileBudgetTightensProportionallyUnderMemoryPressureAndClampsToMaxTexture() {
        val gpu = fakeGpu(maxTextureSize = 8192, supportsHalfFloat = true)
        val mem = fakeMemory(totalGb = 12, availMb = 5000, isLowMemory = false)

        val normal = TilePyramidScheduler.computeBudget(gpu, mem, MemoryPressureTier.NONE)
        val moderate = TilePyramidScheduler.computeBudget(gpu, mem, MemoryPressureTier.MODERATE)
        val low = TilePyramidScheduler.computeBudget(gpu, mem, MemoryPressureTier.LOW_MEMORY)
        val critical = TilePyramidScheduler.computeBudget(gpu, mem, MemoryPressureTier.CRITICAL)

        assertTrue(normal.tileSizePx > moderate.tileSizePx)
        assertTrue(moderate.tileSizePx > low.tileSizePx)
        assertTrue(low.tileSizePx > critical.tileSizePx)
        assertTrue(normal.maxFboPoolBytes > low.maxFboPoolBytes)
        assertTrue(low.maxFboPoolBytes > critical.maxFboPoolBytes)
        assertTrue(normal.maxMaskTexEdgePx >= low.maxMaskTexEdgePx)
        assertTrue(low.maxMaskTexEdgePx > critical.maxMaskTexEdgePx)

        val tinyGpu = fakeGpu(maxTextureSize = 1024, supportsHalfFloat = false)
        listOf(
            MemoryPressureTier.NONE,
            MemoryPressureTier.MODERATE,
            MemoryPressureTier.LOW_MEMORY,
            MemoryPressureTier.CRITICAL
        ).forEach { tier ->
            val b = TilePyramidScheduler.computeBudget(tinyGpu, mem, tier)
            assertTrue("Tile + 2*halo exceeded GL_MAX_TEXTURE_SIZE", b.tileSizePx + 2 * b.overlapHaloPx <= 1024)
            assertTrue("Halo exceeded quarter of tile size", b.overlapHaloPx <= b.tileSizePx / 4)
        }
    }

    @Test
    fun selectKeysToEvictRespectsByteAndCountCeilingsWhileProtectingActiveTargets() {
        val mb = 1024L * 1024L
        val entries = listOf(
            CachedGpuResourceFootprint("oldest_idle", 30L * mb),
            CachedGpuResourceFootprint("active_scene", 32L * mb),
            CachedGpuResourceFootprint("mid_idle", 24L * mb),
            CachedGpuResourceFootprint("recent_idle", 20L * mb)
        )

        val evictKeys = TilePyramidScheduler.selectKeysToEvict(
            lruEntriesOldestFirst = entries,
            reservedSlots = 1,
            incomingBytes = 16L * mb,
            maxEntries = 4,
            maxBytes = 72L * mb,
            protectedKeys = setOf("active_scene")
        )

        assertFalse("Protected active_scene key must never be evicted", "active_scene" in evictKeys)
        assertEquals(listOf("oldest_idle", "mid_idle"), evictKeys)
    }

    @Test
    fun resourceLeaseManagerDefersDisposalUntilAllBackgroundReadersFinish() {
        val retiredIds = mutableListOf<String>()
        val manager = ResourceLeaseManager<String>(
            isStillValid = { it.isNotEmpty() },
            onRetire = { retiredIds.add(it) }
        )

        val gen1 = manager.replace("proxy_v1")
        val lease1 = manager.acquireLease()
        assertNotNull(lease1)
        assertEquals(gen1, lease1!!.generation)

        // Replace while lease1 is still held: must NOT retire proxy_v1 yet
        val gen2 = manager.replace("proxy_v2")
        assertTrue(gen2 > gen1)
        assertTrue("Active leased resource must stay alive", retiredIds.isEmpty())

        val lease2 = manager.acquireLease()
        assertNotNull(lease2)
        assertEquals("proxy_v2", lease2!!.value)

        // Releasing lease1 triggers deferred retirement of proxy_v1 immediately
        manager.releaseLease(lease1)
        assertEquals(listOf("proxy_v1"), retiredIds)

        // Retiring all while lease2 is held also defers proxy_v2 until lease2 exits
        manager.retireAll()
        assertEquals(listOf("proxy_v1"), retiredIds)
        assertNull(manager.acquireLease())

        manager.releaseLease(lease2)
        assertEquals(listOf("proxy_v1", "proxy_v2"), retiredIds)
    }

    @Test
    fun monotonicGenerationDiscardsStaleTokensCleanly() {
        val gen = MonotonicGeneration()
        val t1 = gen.advance()
        assertTrue(gen.isCurrent(t1))
        val t2 = gen.advance()
        assertFalse(gen.isCurrent(t1))
        assertTrue(gen.isCurrent(t2))
    }

    @Test
    fun editGraphDirtyTrackerBoundsCacheEvictsLruAndReusesCleanPrefixAfterPxeRoundTrip() {
        val tracker = EditGraphDirtyTracker<String>(maxCacheEntries = 3)
        val base = EditGraph.defaultStudioGraph("content://photo/901")

        val diff1 = tracker.evaluateDiff(base)
        assertFalse(diff1.isFullCacheHit)
        assertEquals(0, diff1.dirtyFromIndex)

        base.nodes.forEach { n ->
            tracker.putCachedOutput(diff1.cumulativeFingerprints[n.id]!!, "cached_${n.id.value}")
        }
        assertEquals("Cache must stay bounded at maxCacheEntries=3", 3, tracker.cachedEntryCount())

        // Encode/decode via PxeRecipeCodec + PxeIntegrityEngine and modify downstream saturation only
        val encoded = PxeRecipeCodec.encode(base)
        val decoded = PxeIntegrityEngine.decodeWithIntegrityRecovery(encoded, "content://photo/901")
        val doc = decoded.document!!
        val colorNode = doc.graph.nodes.first { it.kind == EditNodeKind.COLOR_GRADE_LUT }
        val modified = doc.graph.updateParameter(
            colorNode.id,
            EditGraph.PARAM_SATURATION,
            NodeParamValue.FloatValue(0.35f)
        )

        val diff2 = tracker.evaluateDiff(modified)
        assertFalse(diff2.isFullCacheHit)
        val colorIdx = modified.nodes.indexOfFirst { it.id == colorNode.id }
        assertEquals(colorIdx, diff2.dirtyFromIndex)
        assertEquals(colorIdx, diff2.reusedUpstreamCount)
        assertEquals(modified.nodes.size - colorIdx, diff2.dirtyCount)
    }

    @Test
    fun batchExportPollsLiveHardwareProfileAndRecoversDamagedPxeRecipes() = runBlocking {
        val seenLowMemoryFlags = mutableListOf<Boolean>()
        val pollCount = AtomicInteger(0)

        val exporter = object : BatchSingleItemExporter {
            override suspend fun exportPhoto(
                sourceUriString: String,
                sourceDisplayName: String,
                graph: EditGraph,
                options: ExportOptions,
                hardwareProfile: DeviceHardwareProfile,
                onProgress: (ExportProgressState) -> Unit
            ): AppResult<ExportSuccessResult> = exportPhoto(
                sourceUriString, sourceDisplayName, graph, options, hardwareProfile, 1, 1000L, onProgress
            )

            override suspend fun exportPhoto(
                sourceUriString: String,
                sourceDisplayName: String,
                graph: EditGraph,
                options: ExportOptions,
                hardwareProfile: DeviceHardwareProfile,
                itemSequence: Int,
                timestampMillis: Long,
                onProgress: (ExportProgressState) -> Unit
            ): AppResult<ExportSuccessResult> {
                seenLowMemoryFlags.add(hardwareProfile.memory.isLowMemory)
                return AppResult.Success(
                    ExportSuccessResult(
                        uriString = "content://export/$itemSequence",
                        displayName = "Out_$itemSequence.jpg",
                        format = options.format,
                        outputWidth = 2000,
                        outputHeight = 1500,
                        fileSizeBytes = 123_456L,
                        colorProfile = options.colorProfile,
                        durationMs = 45L,
                        destinationMode = ExportDestinationMode.MEDIA_STORE_GALLERY
                    )
                )
            }
        }

        val batchEngine = BatchExportEngine(testDispatchers, exporter)
        val baseGraph = EditGraph.defaultStudioGraph("content://src/2")
        val exp = baseGraph.nodes.first { it.kind == EditNodeKind.EXPOSURE_TONE }
        val validGraphJson = PxeRecipeCodec.encode(
            baseGraph.updateParameter(exp.id, EditGraph.PARAM_EXPOSURE_EV, NodeParamValue.FloatValue(0.6f))
        )

        val items = listOf(
            BatchExportItemInput("1", "content://src/1", "First.jpg"),
            BatchExportItemInput("2", "content://src/2", "Second.jpg", overrideRecipePxeJson = validGraphJson),
            BatchExportItemInput("3", "content://src/3", "Broken.jpg", overrideRecipePxeJson = "{not_valid_json")
        )

        val summary = batchEngine.runBatch(
            items = items,
            options = ExportOptions(),
            hardwareProfile = fakeHardwareProfile(availMb = 3500, isLowMemory = false),
            hardwareProfileProvider = {
                val n = pollCount.incrementAndGet()
                fakeHardwareProfile(availMb = if (n >= 2) 300 else 3500, isLowMemory = n >= 2)
            }
        )

        assertEquals(3, summary.totalCount)
        assertEquals(2, summary.succeededCount)
        assertEquals(1, summary.failedCount)
        assertEquals(BatchExportItemStatus.FAILED, summary.items[2].status)
        assertEquals(listOf(false, true), seenLowMemoryFlags)
    }

    @Test
    fun shadersContainNoZeroBasePowCallsToPreventFp16NaNs() {
        val shaderSources = listOf(
            StudioShaders.SCENE_LINEAR_FRAGMENT_SHADER,
            StudioShaders.DISPLAY_VIEWPORT_FRAGMENT_SHADER,
            StudioShaders.NODE_EVAL_FRAGMENT_SHADER,
            StudioMaskShaders.MASK_COMPOSE_FRAGMENT_SHADER,
            StudioOpticalShaders.OPTICAL_FUNCTIONS_GLSL,
            StudioSelectiveShaders.SELECTIVE_FUNCTIONS_GLSL
        )
        val outerZeroGuardRegex = Regex("""^(?:max|clamp)\(.+,\s*(?:vec3\(\s*)?0\.0\s*\)?\)$""")
        shaderSources.forEach { src ->
            var idx = src.indexOf("pow(")
            while (idx >= 0) {
                val baseArg = extractFirstCallArgument(src, idx + 4)?.trim().orEmpty()
                assertFalse(
                    "Shader pow base must be guarded strictly > 0.0, found: pow($baseArg, ...)",
                    outerZeroGuardRegex.matches(baseArg)
                )
                assertFalse(
                    "Found unguarded pow(vec3(l, m, q)",
                    baseArg == "vec3(l, m, q)"
                )
                idx = src.indexOf("pow(", idx + 4)
            }
            assertFalse("Detail shader must clamp newPercL >= 1e-6", src.contains("max(targetL, 0.0)"))
        }
    }

    private fun extractFirstCallArgument(source: String, startAfterOpenParen: Int): String? {
        var depth = 1
        var i = startAfterOpenParen
        while (i < source.length) {
            when (source[i]) {
                '(' -> depth++
                ')' -> {
                    depth--
                    if (depth == 0) return null
                }
                ',' -> if (depth == 1) return source.substring(startAfterOpenParen, i)
            }
            i++
        }
        return null
    }
}
