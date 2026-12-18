package com.example.core.ml

import android.app.ActivityManager
import android.content.Context
import com.example.core.common.AppConstants
import com.example.core.common.DispatcherProvider
import com.example.core.gpu.GpuCapabilityDetector
import com.example.core.gpu.GpuCapabilityProfile
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

data class MemoryProfile(
    val totalRamBytes: Long,
    val availableRamBytes: Long,
    val lowMemoryThresholdBytes: Long,
    val isLowMemory: Boolean,
    val recommendedTileSizePx: Int
)

data class DeviceHardwareProfile(
    val gpu: GpuCapabilityProfile,
    val memory: MemoryProfile,
    val cpuCoreCount: Int,
    val ml: MlCapabilityProfile,
    val probedAtMillis: Long
)

class HardwareProfileInspector(
    private val context: Context,
    private val gpuDetector: GpuCapabilityDetector,
    private val mlDetector: MlDelegateDetectorContract,
    private val dispatchers: DispatcherProvider
) {
    private val mutex = Mutex()
    private val _profile = MutableStateFlow<DeviceHardwareProfile?>(null)
    val profile: StateFlow<DeviceHardwareProfile?> = _profile.asStateFlow()

    suspend fun ensureProbed(): DeviceHardwareProfile = mutex.withLock {
        _profile.value?.let { return it }
        return probeInternal()
    }

    suspend fun refreshMemoryAndProbe(): DeviceHardwareProfile = mutex.withLock {
        return probeInternal()
    }

    /**
     * Fast, zero-GL-overhead refresh of [MemoryProfile] used before high-res/batch exports and
     * during [android.content.ComponentCallbacks2.onTrimMemory] callbacks.
     */
    suspend fun refreshMemorySnapshot(): DeviceHardwareProfile = mutex.withLock {
        val current = _profile.value ?: return@withLock probeInternal()
        return withContext(dispatchers.default) {
            val freshMem = readMemoryProfile(current.gpu.maxTextureSize)
            val updated = current.copy(
                memory = freshMem,
                probedAtMillis = System.currentTimeMillis()
            )
            _profile.value = updated
            updated
        }
    }

    private suspend fun probeInternal(): DeviceHardwareProfile = withContext(dispatchers.default) {
        val gpu = gpuDetector.probe()
        val memory = readMemoryProfile(gpu.maxTextureSize)
        val cpuCores = Runtime.getRuntime().availableProcessors().coerceAtLeast(1)
        val ml = mlDetector.detect(gpu)

        val snapshot = DeviceHardwareProfile(
            gpu = gpu,
            memory = memory,
            cpuCoreCount = cpuCores,
            ml = ml,
            probedAtMillis = System.currentTimeMillis()
        )
        _profile.value = snapshot
        snapshot
    }

    private fun readMemoryProfile(maxTextureSize: Int): MemoryProfile {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val info = ActivityManager.MemoryInfo()
        am?.getMemoryInfo(info)

        val totalBytes = info.totalMem.coerceAtLeast(0L)
        val availBytes = info.availMem.coerceAtLeast(0L)
        val thresholdBytes = info.threshold.coerceAtLeast(0L)

        val tileSize = computeRecommendedTileSize(
            totalRamBytes = totalBytes,
            isLowMemory = info.lowMemory,
            maxTextureSize = maxTextureSize
        )

        return MemoryProfile(
            totalRamBytes = totalBytes,
            availableRamBytes = availBytes,
            lowMemoryThresholdBytes = thresholdBytes,
            isLowMemory = info.lowMemory,
            recommendedTileSizePx = tileSize
        )
    }

    companion object {
        fun computeRecommendedTileSize(
            totalRamBytes: Long,
            isLowMemory: Boolean,
            maxTextureSize: Int
        ): Int {
            val totalGb = totalRamBytes / (1024.0 * 1024.0 * 1024.0)
            val desired = when {
                isLowMemory || totalGb < 4.0 -> AppConstants.DEFAULT_TILE_SIZE_LOW_MEM
                totalGb >= 8.0 && maxTextureSize >= 8192 -> AppConstants.DEFAULT_TILE_SIZE_HIGH_MEM
                else -> AppConstants.DEFAULT_TILE_SIZE_STANDARD
            }
            return minOf(desired, maxTextureSize.coerceAtLeast(AppConstants.DEFAULT_TILE_SIZE_LOW_MEM))
        }
    }
}
