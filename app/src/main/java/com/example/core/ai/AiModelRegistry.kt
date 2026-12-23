package com.example.core.ai

import com.example.core.common.AppResult
import com.example.core.common.ErrorReason

/**
 * Identifiers for bundled offline AI restoration models managed within the 100 MB APK budget.
 * Only one model may be resident in RAM at any instant (single-active-model residency).
 */
enum class AiModelId(val assetKey: String, val displayName: String, val shortLabel: String) {
    RESTORE_DEBLUR_DENOISE_FP16(
        assetKey = "models/nafnet_fp16.tflite",
        displayName = "Motion deblur (NAFNet-GoPro)",
        shortLabel = "Motion deblur"
    ),
    DENOISE_ONLY_FP16(
        assetKey = "models/denoise_not_installed.tflite",
        displayName = "Denoise (Classic filter)",
        shortLabel = "Denoise"
    ),
    SUPER_RES_UPSCALE_FP16(
        assetKey = "models/realesr_general_x4v3.tflite",
        displayName = "Super-Res (Real-ESRGAN x4v3)",
        shortLabel = "SR 2x/4x"
    ),
    FACE_DETAIL_RESTORE_FP16(
        assetKey = "models/pixeledge_face_detail_fp16.tflite",
        displayName = "Face & Detail Restore",
        shortLabel = "Face"
    )
}

enum class AiModelFormat(val extension: String, val bytesPerWeight: Int) {
    FP16_TFLITE(".tflite", 2),
    INT8_TFLITE(".tflite", 1)
}

enum class AiRestoreMode(
    val id: String,
    val displayName: String,
    val shortLabel: String,
    val modelId: AiModelId,
    val scaleFactor: Int,
    val shaderModeId: Int,
    val maxBlendLimit: Float = 1.0f
) {
    BALANCED(
        id = "BALANCED",
        displayName = "Balanced",
        shortLabel = "Balanced",
        modelId = AiModelId.RESTORE_DEBLUR_DENOISE_FP16,
        scaleFactor = 1,
        shaderModeId = 0
    ),
    DEBLUR(
        id = "DEBLUR",
        displayName = "Motion deblur",
        shortLabel = "Motion deblur",
        modelId = AiModelId.RESTORE_DEBLUR_DENOISE_FP16,
        scaleFactor = 1,
        shaderModeId = 1
    ),
    DENOISE(
        id = "DENOISE",
        displayName = "Denoise",
        shortLabel = "Denoise",
        modelId = AiModelId.DENOISE_ONLY_FP16,
        scaleFactor = 1,
        shaderModeId = 2
    ),
    UPSCALE_2X(
        id = "UPSCALE_2X",
        displayName = "Upscale 2x",
        shortLabel = "2x SR",
        modelId = AiModelId.SUPER_RES_UPSCALE_FP16,
        scaleFactor = 2,
        shaderModeId = 3
    ),
    UPSCALE_4X(
        id = "UPSCALE_4X",
        displayName = "Upscale 4x",
        shortLabel = "4x SR",
        modelId = AiModelId.SUPER_RES_UPSCALE_FP16,
        scaleFactor = 4,
        shaderModeId = 4
    ),
    FACE_RESTORE(
        id = "FACE_RESTORE",
        displayName = "Face Restore",
        shortLabel = "Face",
        modelId = AiModelId.FACE_DETAIL_RESTORE_FP16,
        scaleFactor = 1,
        shaderModeId = 5,
        maxBlendLimit = 0.85f
    );

    val isUpscale: Boolean
        get() = scaleFactor > 1

    val isFaceRestore: Boolean
        get() = this == FACE_RESTORE

    companion object {
        fun fromStoredId(raw: String?): AiRestoreMode =
            entries.firstOrNull { it.id.equals(raw, ignoreCase = true) } ?: BALANCED
    }
}

/**
 * Ordered execution delegate preference: hardware accelerators first, CPU second,
 * deterministic edge-preserving DSP fallback last (never crashes on unsupported hardware).
 */
enum class AiDelegateType(val label: String, val shortBadge: String, val isHardwareAccelerated: Boolean) {
    NPU_NNAPI("NPU / NNAPI", "NPU", true),
    GPU("LiteRT GPU", "GPU", true),
    CPU("LiteRT CPU (XNNPACK)", "CPU", false),
    FALLBACK_DSP("Offline DSP Restore", "DSP", false)
}

/**
 * Declarative spec for a single offline TFLite/LiteRT model slot.
 */
data class AiModelSpec(
    val id: AiModelId,
    val version: Int,
    val format: AiModelFormat,
    val declaredMaxBytes: Long,
    val tileSizePx: Int = 256,
    val tileHaloPx: Int = 24,
    val supportsGpuDelegate: Boolean = true,
    val supportsNpuDelegate: Boolean = true,
    val supportsCpuDelegate: Boolean = true,
    val gpuOnly: Boolean = false,
    val sha256Prefix: String = ""
) {
    init {
        require(declaredMaxBytes > 0L) { "declaredMaxBytes must be positive" }
        require(tileSizePx >= 64) { "tileSizePx must be >= 64" }
        require(tileHaloPx in 4..(tileSizePx / 4)) { "tileHaloPx out of safe overlap bounds" }
    }
}

data class InstalledAiModelInfo(
    val id: String,
    val role: AiModelRole,
    val displayName: String,
    val fileName: String,
    val byteSize: Long?,
    val isInstalled: Boolean,
    val gpuOnly: Boolean,
    val scale: Int,
    val modelNote: String = ""
) {
    val sizeMbLabel: String
        get() {
            val bytes = byteSize ?: return ""
            val mb = bytes.toDouble() / (1024.0 * 1024.0)
            return String.format(java.util.Locale.US, "%.1f MB", mb)
        }
}

data class AiModelBudgetSnapshot(
    val maxBudgetBytes: Long,
    val registeredBytes: Long,
    val bundledBytes: Long,
    val loadedBytes: Long,
    val modelCount: Int,
    val loadedModelCount: Int = 0,
    val activeModelId: AiModelId? = null
) {
    val headroomBytes: Long
        get() = (maxBudgetBytes - registeredBytes).coerceAtLeast(0L)

    val usedMegabytes: Int
        get() = ((registeredBytes + (512L * 1024L)) / (1024L * 1024L)).toInt()

    val maxMegabytes: Int
        get() = (maxBudgetBytes / (1024L * 1024L)).toInt()

    val loadedMegabytes: Float
        get() = loadedBytes.toFloat() / (1024f * 1024f)

    val isWithinBudget: Boolean
        get() = registeredBytes <= maxBudgetBytes &&
            bundledBytes <= maxBudgetBytes &&
            loadedBytes <= maxBudgetBytes &&
            loadedModelCount <= 1

    fun compactLabel(): String = "$usedMegabytes/$maxMegabytes MB"

    fun activeSlotLabel(): String {
        val active = activeModelId?.shortLabel
        return if (active != null) "$active • $usedMegabytes/$maxMegabytes MB" else compactLabel()
    }
}

/**
 * Enforces PixelEdge's strict 100 MB cumulative offline model budget across registration,
 * asset inspection, and live single-active-model memory residency. Thread-safe via lock.
 */
class AiModelBudgetTracker(
    val maxBudgetBytes: Long = DEFAULT_MAX_MODEL_BUDGET_BYTES,
    val enforceSingleActiveModel: Boolean = true
) {
    private val lock = Any()
    private val registeredSpecs = LinkedHashMap<AiModelId, AiModelSpec>()
    private val bundledByteSizes = LinkedHashMap<AiModelId, Long>()
    private val loadedByteSizes = LinkedHashMap<AiModelId, Long>()

    init {
        require(maxBudgetBytes > 0L) { "maxBudgetBytes must be positive" }
    }

    fun registerSpec(spec: AiModelSpec): AppResult<AiModelBudgetSnapshot> = synchronized(lock) {
        val currentWithoutSelf = registeredSpecs.entries
            .filter { it.key != spec.id }
            .sumOf { it.value.declaredMaxBytes }
        val projected = currentWithoutSelf + spec.declaredMaxBytes
        if (projected > maxBudgetBytes) {
            return AppResult.Error(
                message = "Model '${spec.id.displayName}' exceeds the ${maxBudgetBytes / BYTES_PER_MB} MB offline AI budget " +
                    "(projected ${projected / BYTES_PER_MB} MB).",
                reason = ErrorReason.IO_FAILURE
            )
        }
        registeredSpecs[spec.id] = spec
        AppResult.Success(snapshotLocked())
    }

    fun recordBundledAssetBytes(modelId: AiModelId, byteSize: Long): AppResult<AiModelBudgetSnapshot> =
        synchronized(lock) {
            if (byteSize < 0L) {
                return AppResult.Error(
                    message = "Invalid negative asset size for '${modelId.displayName}'.",
                    reason = ErrorReason.CORRUPTED_IMAGE
                )
            }
            val otherBundled = bundledByteSizes.entries
                .filter { it.key != modelId }
                .sumOf { it.value }
            val projected = otherBundled + byteSize
            if (projected > maxBudgetBytes) {
                return AppResult.Error(
                    message = "Bundled model '${modelId.displayName}' (${byteSize / BYTES_PER_MB} MB) " +
                        "exceeds cumulative ${maxBudgetBytes / BYTES_PER_MB} MB budget.",
                    reason = ErrorReason.IO_FAILURE
                )
            }
            val spec = registeredSpecs[modelId]
            if (spec != null && byteSize > spec.declaredMaxBytes) {
                return AppResult.Error(
                    message = "Bundled model '${modelId.displayName}' exceeds its reserved slot " +
                        "(${byteSize / BYTES_PER_MB} MB > ${spec.declaredMaxBytes / BYTES_PER_MB} MB).",
                    reason = ErrorReason.IO_FAILURE
                )
            }
            bundledByteSizes[modelId] = byteSize
            AppResult.Success(snapshotLocked())
        }

    fun markLoaded(modelId: AiModelId, residentBytes: Long): AppResult<AiModelBudgetSnapshot> =
        synchronized(lock) {
            if (residentBytes < 0L) {
                return AppResult.Error(
                    message = "Invalid negative resident byte count.",
                    reason = ErrorReason.CORRUPTED_IMAGE
                )
            }
            if (enforceSingleActiveModel && loadedByteSizes.keys.any { it != modelId }) {
                return AppResult.Error(
                    message = "Single-active-model policy prevents keeping multiple AI models resident simultaneously.",
                    reason = ErrorReason.IO_FAILURE
                )
            }
            val otherLoaded = loadedByteSizes.entries
                .filter { it.key != modelId }
                .sumOf { it.value }
            if (otherLoaded + residentBytes > maxBudgetBytes) {
                return AppResult.Error(
                    message = "Loading '${modelId.displayName}' would exceed the ${maxBudgetBytes / BYTES_PER_MB} MB model budget.",
                    reason = ErrorReason.IO_FAILURE
                )
            }
            loadedByteSizes[modelId] = residentBytes
            AppResult.Success(snapshotLocked())
        }

    fun markUnloaded(modelId: AiModelId): AiModelBudgetSnapshot = synchronized(lock) {
        loadedByteSizes.remove(modelId)
        snapshotLocked()
    }

    fun clearLoaded(): AiModelBudgetSnapshot = synchronized(lock) {
        loadedByteSizes.clear()
        snapshotLocked()
    }

    fun registeredSpec(modelId: AiModelId): AiModelSpec? = synchronized(lock) {
        registeredSpecs[modelId]
    }

    fun allSpecs(): List<AiModelSpec> = synchronized(lock) {
        registeredSpecs.values.toList()
    }

    fun snapshot(): AiModelBudgetSnapshot = synchronized(lock) { snapshotLocked() }

    private fun snapshotLocked(): AiModelBudgetSnapshot = AiModelBudgetSnapshot(
        maxBudgetBytes = maxBudgetBytes,
        registeredBytes = registeredSpecs.values.sumOf { it.declaredMaxBytes },
        bundledBytes = bundledByteSizes.values.sumOf { it },
        loadedBytes = loadedByteSizes.values.sumOf { it },
        modelCount = registeredSpecs.size,
        loadedModelCount = loadedByteSizes.size,
        activeModelId = loadedByteSizes.keys.lastOrNull()
    )

    companion object {
        const val BYTES_PER_MB: Long = 1024L * 1024L
        const val DEFAULT_MAX_MODEL_BUDGET_BYTES: Long = 100L * BYTES_PER_MB
    }
}

/**
 * PixelEdge Phase 10 offline multi-model catalog:
 * - Deblur & Denoise FP16: 28 MB slot
 * - Super-Resolution 2x/4x FP16: 36 MB slot
 * - Face & Detail Restore FP16: 28 MB slot
 * Cumulative = 92 MB / 100 MB budget (8 MB safety headroom).
 */
object AiModelRegistry {
    const val PRIMARY_RESTORE_SLOT_BYTES: Long = 40L * AiModelBudgetTracker.BYTES_PER_MB
    const val DENOISE_SLOT_BYTES: Long = 8L * AiModelBudgetTracker.BYTES_PER_MB
    const val SUPER_RES_SLOT_BYTES: Long = 12L * AiModelBudgetTracker.BYTES_PER_MB
    const val FACE_RESTORE_SLOT_BYTES: Long = 28L * AiModelBudgetTracker.BYTES_PER_MB

    val PRIMARY_RESTORE_SPEC = AiModelSpec(
        id = AiModelId.RESTORE_DEBLUR_DENOISE_FP16,
        version = 2,
        format = AiModelFormat.FP16_TFLITE,
        declaredMaxBytes = PRIMARY_RESTORE_SLOT_BYTES,
        tileSizePx = 256,
        tileHaloPx = 32,
        supportsGpuDelegate = true,
        supportsNpuDelegate = false,
        supportsCpuDelegate = false,
        gpuOnly = true
    )

    val DENOISE_SPEC = AiModelSpec(
        id = AiModelId.DENOISE_ONLY_FP16,
        version = 1,
        format = AiModelFormat.FP16_TFLITE,
        declaredMaxBytes = DENOISE_SLOT_BYTES,
        tileSizePx = 256,
        tileHaloPx = 24,
        supportsGpuDelegate = false,
        supportsNpuDelegate = false,
        supportsCpuDelegate = false,
        gpuOnly = false
    )

    val SUPER_RES_SPEC = AiModelSpec(
        id = AiModelId.SUPER_RES_UPSCALE_FP16,
        version = 2,
        format = AiModelFormat.FP16_TFLITE,
        declaredMaxBytes = SUPER_RES_SLOT_BYTES,
        tileSizePx = 128,
        tileHaloPx = 16,
        supportsGpuDelegate = true,
        supportsNpuDelegate = false,
        supportsCpuDelegate = true,
        gpuOnly = false
    )

    val FACE_RESTORE_SPEC = AiModelSpec(
        id = AiModelId.FACE_DETAIL_RESTORE_FP16,
        version = 1,
        format = AiModelFormat.FP16_TFLITE,
        declaredMaxBytes = FACE_RESTORE_SLOT_BYTES,
        tileSizePx = 256,
        tileHaloPx = 24,
        supportsGpuDelegate = true,
        supportsNpuDelegate = true
    )

    fun createDefaultBudgetTracker(): AiModelBudgetTracker = AiModelBudgetTracker().apply {
        registerSpec(PRIMARY_RESTORE_SPEC)
        registerSpec(DENOISE_SPEC)
        registerSpec(SUPER_RES_SPEC)
        registerSpec(FACE_RESTORE_SPEC)
    }
}
