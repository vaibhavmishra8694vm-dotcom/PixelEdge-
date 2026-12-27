package com.example.core.ai

import android.content.Context
import android.os.SystemClock
import com.google.ai.edge.litert.Accelerator
import com.google.ai.edge.litert.CompiledModel
import com.google.ai.edge.litert.TensorBuffer
import java.io.InputStream

/**
 * Loads `assets/models/models.json` from Android assets without any network access.
 */
class AndroidAiModelManifestProvider(
    context: Context
) : AiModelManifestProvider {

    private val appContext = context.applicationContext

    @Volatile
    private var cachedResult: com.example.core.common.AppResult<AiModelManifest>? = null

    override fun loadManifest(): com.example.core.common.AppResult<AiModelManifest> {
        cachedResult?.let { return it }
        val parsed = runCatching {
            appContext.assets.open(AiModelManifestEntry.MANIFEST_ASSET_PATH).use { stream ->
                stream.bufferedReader(Charsets.UTF_8).readText()
            }
        }.fold(
            onSuccess = { json -> AiModelManifestParser.parse(json) },
            onFailure = { err ->
                com.example.core.common.AppResult.Error(
                    message = "Model manifest unavailable: ${err.message}",
                    reason = com.example.core.common.ErrorReason.IO_FAILURE
                )
            }
        )
        cachedResult = parsed
        return parsed
    }
}

/**
 * Real offline LiteRT backend backed by `com.google.ai.edge.litert.CompiledModel` and
 * `assets/models/models.json`.
 *
 * Guarantees:
 * - Zero `Class.forName` reflection.
 * - Zero network access or runtime downloads.
 * - Strict asset path traversal rejection, `TFL3` header check, size cap, and SHA-256 verification.
 * - Clean delegate fallback (`GPU -> CPU -> FALLBACK_DSP`) when weights are missing, unverified,
 *   or unsupported on the device chipset.
 */
class AndroidAiInferenceBackend(
    context: Context,
    private val manifestProvider: AiModelManifestProvider = AndroidAiModelManifestProvider(context)
) : AiInferenceBackend {

    private val appContext = context.applicationContext
    override val backendName: String = "LiteRT / Classic Fallback"

    override fun loadedManifest(): AiModelManifest? =
        (manifestProvider.loadManifest() as? com.example.core.common.AppResult.Success)?.data

    override fun manifestEntryForRole(role: AiModelRole): AiModelManifestEntry? =
        loadedManifest()?.entryForRole(role)

    override fun inspectBundledModelBytes(spec: AiModelSpec): Long? {
        val entry = manifestEntryForModelId(spec.id) ?: return null
        return inspectAssetBytes(entry.assetPath)
    }

    override fun inspectInstalledModels(): List<InstalledAiModelInfo> {
        val manifest = loadedManifest() ?: return emptyList()
        return manifest.models.map { entry ->
            val bytes = inspectAssetBytes(entry.assetPath)
            val validSize = bytes != null && bytes >= TFLITE_MIN_HEADER_BYTES && bytes <= entry.maxBytes
            InstalledAiModelInfo(
                id = entry.id,
                role = entry.role,
                displayName = entry.displayName,
                fileName = entry.fileName,
                byteSize = bytes,
                isInstalled = validSize && entry.hasConfiguredChecksum && hasValidTfliteMagic(entry.assetPath),
                gpuOnly = entry.requiresGpuOnly,
                scale = entry.scale,
                modelNote = entry.modelNote
            )
        }
    }

    override suspend fun loadWithDelegate(
        spec: AiModelSpec,
        delegate: AiDelegateType
    ): AiBackendLoadResult {
        if (delegate == AiDelegateType.FALLBACK_DSP) {
            return AiBackendLoadResult.Loaded(DspFallbackModelHandle(spec.id))
        }
        val entry = manifestEntryForModelId(spec.id)
            ?: return AiBackendLoadResult.Unavailable(
                reason = when (spec.id) {
                    AiModelId.FACE_DETAIL_RESTORE_FP16 ->
                        "Face Restore ML model is excluded; using classic filter"
                    AiModelId.DENOISE_ONLY_FP16 ->
                        AiRuntimeManager.CLASSIC_MODEL_NOT_INSTALLED
                    else ->
                        AiRuntimeManager.CLASSIC_MODEL_NOT_INSTALLED
                },
                isAssetMissing = true
            )
        return loadEntryWithDelegate(spec.id, entry, delegate)
    }

    override suspend fun loadRoleWithDelegate(
        role: AiModelRole,
        delegate: AiDelegateType
    ): AiBackendLoadResult {
        val placeholderId = when (role) {
            AiModelRole.DEBLUR_DENOISE -> AiModelId.RESTORE_DEBLUR_DENOISE_FP16
            AiModelRole.DENOISE -> AiModelId.DENOISE_ONLY_FP16
            AiModelRole.SUPER_RES_2X -> AiModelId.SUPER_RES_UPSCALE_FP16
            AiModelRole.SUBJECT_SEGMENTATION -> AiModelId.RESTORE_DEBLUR_DENOISE_FP16
        }
        if (delegate == AiDelegateType.FALLBACK_DSP) {
            return AiBackendLoadResult.Loaded(DspFallbackModelHandle(placeholderId))
        }
        val entry = manifestEntryForRole(role)
            ?: return AiBackendLoadResult.Unavailable(
                reason = AiRuntimeManager.CLASSIC_MODEL_NOT_INSTALLED,
                isAssetMissing = true
            )
        return loadEntryWithDelegate(placeholderId, entry, delegate)
    }

    internal fun loadEntryWithDelegate(
        modelId: AiModelId,
        entry: AiModelManifestEntry,
        delegate: AiDelegateType
    ): AiBackendLoadResult {
        if (delegate == AiDelegateType.NPU_NNAPI) {
            return AiBackendLoadResult.Unavailable(reason = "NPU delegate skipped; using GPU/CPU order")
        }
        if (delegate == AiDelegateType.GPU && !entry.supportsGpu) {
            return AiBackendLoadResult.Unavailable(reason = "${entry.displayName} disables GPU delegate")
        }
        if (delegate == AiDelegateType.CPU && entry.requiresGpuOnly) {
            return AiBackendLoadResult.Unavailable(
                reason = AiRuntimeManager.CLASSIC_MODEL_UNAVAILABLE_ON_PHONE
            )
        }

        val byteSize = inspectAssetBytes(entry.assetPath)
            ?: return AiBackendLoadResult.Unavailable(
                reason = "Model not available (${entry.fileName})",
                isAssetMissing = true
            )

        if (byteSize < TFLITE_MIN_HEADER_BYTES) {
            return AiBackendLoadResult.Failed("Invalid or truncated model file (${entry.fileName})")
        }
        if (byteSize > entry.maxBytes || byteSize > AiModelBudgetTracker.DEFAULT_MAX_MODEL_BUDGET_BYTES) {
            return AiBackendLoadResult.Failed(
                "Model ${entry.fileName} exceeds allowed size budget (${byteSize / AiModelBudgetTracker.BYTES_PER_MB} MB)"
            )
        }
        if (!hasValidTfliteMagic(entry.assetPath)) {
            return AiBackendLoadResult.Failed("Invalid TFLite header (missing TFL3) for ${entry.fileName}")
        }
        if (!entry.hasConfiguredChecksum) {
            return AiBackendLoadResult.Unavailable(
                reason = "SHA-256 checksum not set in models.json for ${entry.fileName}",
                isAssetMissing = true
            )
        }
        val actualSha = computeAssetSha256(entry.assetPath)
            ?: return AiBackendLoadResult.Failed("Unable to verify checksum for ${entry.fileName}")
        if (!AiSha256.matches(entry.sha256, actualSha)) {
            return AiBackendLoadResult.Failed("SHA-256 checksum mismatch for ${entry.fileName}")
        }

        val startMs = SystemClock.elapsedRealtime()
        var compiled: CompiledModel? = null
        var inputBuffers: List<TensorBuffer> = emptyList()
        var outputBuffers: List<TensorBuffer> = emptyList()
        fun cleanupPartial() {
            releasePartialInitResources(
                compiledClose = compiled?.let { model -> { model.close() } },
                inputBufferCloses = inputBuffers.map { buf -> { buf.close() } },
                outputBufferCloses = outputBuffers.map { buf -> { buf.close() } }
            )
            inputBuffers = emptyList()
            outputBuffers = emptyList()
            compiled = null
        }
        return try {
            val accelerator = when (delegate) {
                AiDelegateType.GPU -> Accelerator.GPU
                AiDelegateType.CPU -> Accelerator.CPU
                else -> return AiBackendLoadResult.Unavailable("Unsupported delegate ${delegate.label}")
            }
            val options = CompiledModel.Options(accelerator)
            val createdModel = CompiledModel.create(appContext.assets, entry.assetPath, options)
            compiled = createdModel
            inputBuffers = createdModel.createInputBuffers()
            outputBuffers = createdModel.createOutputBuffers()
            if (inputBuffers.isEmpty() || outputBuffers.isEmpty()) {
                cleanupPartial()
                return AiBackendLoadResult.Failed("Model ${entry.fileName} exposed empty tensor buffers")
            }
            val handle = LiteRtCompiledModelHandle(
                modelId = modelId,
                manifestEntry = entry,
                delegate = delegate,
                residentBytes = byteSize,
                compiledModel = createdModel,
                inputBuffers = inputBuffers,
                outputBuffers = outputBuffers
            )
            // Ownership transferred to LiteRtCompiledModelHandle.
            compiled = null
            inputBuffers = emptyList()
            outputBuffers = emptyList()
            AiBackendLoadResult.Loaded(
                handle = handle,
                warmUpMs = (SystemClock.elapsedRealtime() - startMs).coerceAtLeast(0L)
            )
        } catch (_: OutOfMemoryError) {
            cleanupPartial()
            AiBackendLoadResult.Failed("Insufficient memory for ${delegate.label}", isOutOfMemory = true)
        } catch (t: Throwable) {
            cleanupPartial()
            AiBackendLoadResult.Unavailable(
                reason = "${delegate.label} unavailable: ${t.message ?: t.javaClass.simpleName}"
            )
        }
    }

    private fun manifestEntryForModelId(modelId: AiModelId): AiModelManifestEntry? =
        loadedManifest()?.entryForModelId(modelId)

    private fun inspectAssetBytes(assetPath: String): Long? {
        return runCatching {
            appContext.assets.openFd(assetPath).use { fd ->
                fd.length.takeIf { it >= 0L }
            }
        }.getOrElse {
            runCatching {
                appContext.assets.open(assetPath).use { stream ->
                    countStreamBytesBounded(stream, AiModelBudgetTracker.DEFAULT_MAX_MODEL_BUDGET_BYTES + 1L)
                }
            }.getOrNull()
        }
    }

    private fun hasValidTfliteMagic(assetPath: String): Boolean = runCatching {
        appContext.assets.open(assetPath).use { stream ->
            val header = ByteArray(8)
            val read = stream.read(header)
            if (read < 8) return false
            header[4] == 'T'.code.toByte() &&
                header[5] == 'F'.code.toByte() &&
                header[6] == 'L'.code.toByte() &&
                header[7] == '3'.code.toByte()
        }
    }.getOrDefault(false)

    private fun computeAssetSha256(assetPath: String): String? = runCatching {
        appContext.assets.open(assetPath).use { stream ->
            AiSha256.computeHex(stream)
        }
    }.getOrNull()

    private fun countStreamBytesBounded(stream: InputStream, maxBytes: Long): Long {
        val buf = ByteArray(16 * 1024)
        var total = 0L
        while (true) {
            val n = stream.read(buf)
            if (n <= 0) break
            total += n
            if (total > maxBytes) return total
        }
        return total
    }

    private class LiteRtCompiledModelHandle(
        override val modelId: AiModelId,
        override val manifestEntry: AiModelManifestEntry,
        override val delegate: AiDelegateType,
        override val residentBytes: Long,
        private val compiledModel: CompiledModel,
        private val inputBuffers: List<TensorBuffer>,
        private val outputBuffers: List<TensorBuffer>
    ) : TensorAiModelHandle {

        private val runLock = Any()
        @Volatile
        private var closed = false

        override fun runImageTile(input: FloatRgbImage): FloatRgbImage? = synchronized(runLock) {
            if (closed) return null
            val outFloats = runRaw(input, edgePadToShape = true) ?: return null
            val targetW = (input.width * manifestEntry.scale).coerceAtLeast(1)
            val targetH = (input.height * manifestEntry.scale).coerceAtLeast(1)
            val useCrop = targetW <= manifestEntry.outputWidth && targetH <= manifestEntry.outputHeight
            ModelTensorCodec.unpackFloatTensorToRgb(
                tensor = outFloats,
                entry = manifestEntry,
                targetWidth = targetW,
                targetHeight = targetH,
                cropFromEdgePad = useCrop
            )
        }

        override fun runSegmentation(input: FloatRgbImage): FloatArray? = synchronized(runLock) {
            if (closed) return null
            val outFloats = runRaw(input, edgePadToShape = false) ?: return null
            ModelTensorCodec.unpackSegmentationAlpha(
                tensor = outFloats,
                entry = manifestEntry,
                targetWidth = input.width,
                targetHeight = input.height
            )
        }

        private fun runRaw(input: FloatRgbImage, edgePadToShape: Boolean): FloatArray? = runCatching {
            val inFloats = ModelTensorCodec.packImageToFloatTensor(
                src = input,
                entry = manifestEntry,
                edgePadToShape = edgePadToShape
            )
            val inBuf = inputBuffers[0]
            val outBuf = outputBuffers[0]
            when (manifestEntry.dtype) {
                AiTensorDtype.INT8 -> {
                    inBuf.writeInt8(ModelTensorCodec.floatToInt8(inFloats, manifestEntry))
                }
                AiTensorDtype.UINT8 -> {
                    inBuf.writeInt8(ModelTensorCodec.floatToUint8(inFloats, manifestEntry))
                }
                AiTensorDtype.FLOAT32, AiTensorDtype.FLOAT16 -> {
                    inBuf.writeFloat(inFloats)
                }
            }
            compiledModel.run(inputBuffers, outputBuffers)
            when (manifestEntry.dtype) {
                AiTensorDtype.INT8 -> ModelTensorCodec.int8ToFloat(outBuf.readInt8(), manifestEntry)
                AiTensorDtype.UINT8 -> ModelTensorCodec.uint8ToFloat(outBuf.readInt8(), manifestEntry)
                AiTensorDtype.FLOAT32, AiTensorDtype.FLOAT16 -> outBuf.readFloat()
            }
        }.getOrNull()

        override fun close() {
            synchronized(runLock) {
                if (closed) return
                closed = true
                inputBuffers.forEach { runCatching { it.close() } }
                outputBuffers.forEach { runCatching { it.close() } }
                runCatching { compiledModel.close() }
            }
        }
    }

    companion object {
        private const val TFLITE_MIN_HEADER_BYTES = 16L

        internal fun releasePartialInitResources(
            compiledClose: (() -> Unit)?,
            inputBufferCloses: List<() -> Unit>,
            outputBufferCloses: List<() -> Unit>
        ) {
            inputBufferCloses.forEach { close -> runCatching { close() } }
            outputBufferCloses.forEach { close -> runCatching { close() } }
            compiledClose?.let { close -> runCatching { close() } }
        }
    }
}

/**
 * Reads live device thermal headroom (`PowerManager.currentThermalStatus`, API 29+) and
 * battery-saver mode without any network or special permissions.
 */
class AndroidThermalStatusProvider(
    context: Context
) : AiThermalStatusProvider {

    private val powerManager = context.applicationContext.getSystemService(Context.POWER_SERVICE) as? android.os.PowerManager

    override fun currentSnapshot(): AiDeviceThermalSnapshot {
        val pm = powerManager ?: return AiDeviceThermalSnapshot()
        val thermal = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
            runCatching { AiThermalState.fromAndroidThermalStatus(pm.currentThermalStatus) }
                .getOrDefault(AiThermalState.NOMINAL)
        } else {
            AiThermalState.NOMINAL
        }
        val batterySaver = runCatching { pm.isPowerSaveMode }.getOrDefault(false)
        return AiDeviceThermalSnapshot(
            thermalState = thermal,
            isBatterySaverActive = batterySaver
        )
    }
}
