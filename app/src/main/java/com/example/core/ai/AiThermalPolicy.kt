package com.example.core.ai

import com.example.core.gpu.MemoryPressureTier

/**
 * Device thermal headroom state mapped cleanly from Android `PowerManager.THERMAL_STATUS_*`
 * without requiring Android framework classes inside pure-Kotlin policy and unit tests.
 */
enum class AiThermalState(val severity: Int, val label: String) {
    NOMINAL(0, "Cool"),
    FAIR(1, "Warm"),
    MODERATE(2, "Moderate"),
    SEVERE(3, "Hot"),
    CRITICAL(4, "Critical");

    val isThrottled: Boolean
        get() = severity >= MODERATE.severity

    companion object {
        /**
         * Maps Android `PowerManager.THERMAL_STATUS_*` constants (API 29+):
         * 0=NONE, 1=LIGHT, 2=MODERATE, 3=SEVERE, 4=CRITICAL, 5=EMERGENCY, 6=SHUTDOWN.
         */
        fun fromAndroidThermalStatus(status: Int): AiThermalState = when {
            status <= 0 -> NOMINAL
            status == 1 -> FAIR
            status == 2 -> MODERATE
            status == 3 -> SEVERE
            else -> CRITICAL
        }
    }
}

/**
 * Snapshot of live thermal and power-save constraints used to tune AI tile geometry,
 * delegate selection order, and cooperative inter-tile cooldown pacing.
 */
data class AiDeviceThermalSnapshot(
    val thermalState: AiThermalState = AiThermalState.NOMINAL,
    val isBatterySaverActive: Boolean = false
)

/**
 * Pluggable provider for reading thermal/battery state (real `PowerManager` on Android,
 * deterministic fakes in unit tests).
 */
interface AiThermalStatusProvider {
    fun currentSnapshot(): AiDeviceThermalSnapshot
}

object NominalAiThermalStatusProvider : AiThermalStatusProvider {
    override fun currentSnapshot(): AiDeviceThermalSnapshot = AiDeviceThermalSnapshot()
}

/**
 * Computed tile geometry, pacing, and delegate order for a single offline AI run.
 */
data class AiExecutionTuning(
    val tileCoreSizePx: Int,
    val haloPx: Int,
    val interTileCooldownMs: Long,
    val preferredDelegates: List<AiDelegateType>,
    val shouldAbortForThermalSafety: Boolean,
    val thermalNotice: String? = null
)

/**
 * Pure-Kotlin thermal, battery, and memory tuning policy for PixelEdge offline AI inference.
 * Guarantees:
 * - Zero seam loss: `haloPx` stays >= 8 px across every tile downgrade tier.
 * - Gentle overheating/battery protection: shrinks tiles and inserts cooperative inter-tile
 *   cooldown delays under Warm/Moderate/Hot/Battery-Saver states.
 * - Cooler delegate fallback: shifts away from sustained NPU/GPU boosts when throttled.
 * - Hard safety abort at CRITICAL thermal status.
 */
object AiThermalPolicy {

    const val MIN_SAFE_HALO_PX = 8
    const val MAX_COOLDOWN_MS = 60L

    fun computeTuning(
        thermalSnapshot: AiDeviceThermalSnapshot,
        memoryTier: MemoryPressureTier,
        mode: AiRestoreMode,
        baseDelegates: List<AiDelegateType> = AiRuntimeManager.DEFAULT_DELEGATE_ORDER
    ): AiExecutionTuning {
        val thermal = thermalSnapshot.thermalState
        val batterySaver = thermalSnapshot.isBatterySaverActive

        if (thermal == AiThermalState.CRITICAL) {
            return AiExecutionTuning(
                tileCoreSizePx = 96,
                haloPx = MIN_SAFE_HALO_PX,
                interTileCooldownMs = MAX_COOLDOWN_MS,
                preferredDelegates = listOf(AiDelegateType.FALLBACK_DSP),
                shouldAbortForThermalSafety = true,
                thermalNotice = "Device temperature critical — paused AI processing to cool down"
            )
        }

        val isHighCostMode = mode.isUpscale || mode.scaleFactor >= 4
        val baseTile = when {
            memoryTier >= MemoryPressureTier.LOW_MEMORY -> 96
            thermal == AiThermalState.SEVERE -> 96
            thermal == AiThermalState.MODERATE -> if (isHighCostMode) 96 else 128
            memoryTier == MemoryPressureTier.MODERATE -> 128
            batterySaver -> if (isHighCostMode) 112 else 128
            thermal == AiThermalState.FAIR -> if (isHighCostMode) 128 else 160
            else -> if (isHighCostMode) 128 else 192
        }

        val halo = when {
            baseTile <= 96 -> MIN_SAFE_HALO_PX
            baseTile <= 128 -> 12
            else -> 16
        }

        val baseCooldown = when (thermal) {
            AiThermalState.NOMINAL -> 0L
            AiThermalState.FAIR -> 6L
            AiThermalState.MODERATE -> 16L
            AiThermalState.SEVERE -> 40L
            AiThermalState.CRITICAL -> MAX_COOLDOWN_MS
        }
        val batteryExtra = if (batterySaver && baseCooldown < 12L) 10L else 0L
        val memExtra = if (memoryTier >= MemoryPressureTier.MODERATE && baseCooldown < 10L) 6L else 0L
        val cooldownMs = (baseCooldown + batteryExtra + memExtra).coerceIn(0L, MAX_COOLDOWN_MS)

        val delegates = when {
            thermal == AiThermalState.SEVERE ->
                prioritizeDelegates(baseDelegates, AiDelegateType.CPU, AiDelegateType.FALLBACK_DSP)
            thermal == AiThermalState.MODERATE || batterySaver ->
                prioritizeDelegates(baseDelegates, AiDelegateType.CPU, AiDelegateType.GPU, AiDelegateType.FALLBACK_DSP)
            else -> baseDelegates
        }

        val notice = when {
            thermal == AiThermalState.SEVERE -> "Thermal protection active — paced CPU/DSP mode"
            thermal == AiThermalState.MODERATE -> "Device warm — pacing tiles to keep cool"
            batterySaver -> "Battery saver active — power-saving AI mode"
            else -> null
        }

        return AiExecutionTuning(
            tileCoreSizePx = baseTile,
            haloPx = halo,
            interTileCooldownMs = cooldownMs,
            preferredDelegates = delegates,
            shouldAbortForThermalSafety = false,
            thermalNotice = notice
        )
    }

    /**
     * Inter-tile pacing helper used by tiled export pipelines when heavy AI upscale/restore nodes
     * run across large photo sets.
     */
    fun computeExportInterTileCooldownMs(
        thermalSnapshot: AiDeviceThermalSnapshot,
        memoryTier: MemoryPressureTier,
        hasActiveAiUpscaleOrRestore: Boolean
    ): Long {
        if (!hasActiveAiUpscaleOrRestore && thermalSnapshot.thermalState == AiThermalState.NOMINAL && !thermalSnapshot.isBatterySaverActive) {
            return 0L
        }
        val base = when (thermalSnapshot.thermalState) {
            AiThermalState.NOMINAL -> 0L
            AiThermalState.FAIR -> if (hasActiveAiUpscaleOrRestore) 4L else 0L
            AiThermalState.MODERATE -> if (hasActiveAiUpscaleOrRestore) 12L else 6L
            AiThermalState.SEVERE -> 28L
            AiThermalState.CRITICAL -> MAX_COOLDOWN_MS
        }
        val extra = if (thermalSnapshot.isBatterySaverActive && hasActiveAiUpscaleOrRestore) 6L else 0L
        val memExtra = if (memoryTier >= MemoryPressureTier.LOW_MEMORY) 8L else 0L
        return (base + extra + memExtra).coerceIn(0L, MAX_COOLDOWN_MS)
    }

    private fun prioritizeDelegates(
        available: List<AiDelegateType>,
        vararg preferredOrder: AiDelegateType
    ): List<AiDelegateType> {
        val result = ArrayList<AiDelegateType>(available.size)
        for (p in preferredOrder) {
            if (p in available && p !in result) result.add(p)
        }
        for (a in available) {
            if (a !in result) result.add(a)
        }
        return if (result.isEmpty()) listOf(AiDelegateType.FALLBACK_DSP) else result
    }
}
