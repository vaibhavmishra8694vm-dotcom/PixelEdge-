package com.example.core.ai

import android.content.Context
import android.os.SystemClock
import java.io.InputStream

/**
 * Android offline AI inference backend backed by bundled assets and LiteRT (`CompiledModel`)
 * when packaged, falling back cleanly to [DspFallbackModelHandle] without network calls or crashes.
 */
class AndroidAiInferenceBackend(
    context: Context
) : AiInferenceBackend {

    private val appContext = context.applicationContext
    override val backendName: String = "LiteRT / Offline DSP"

    override fun inspectBundledModelBytes(spec: AiModelSpec): Long? {
        return runCatching {
            appContext.assets.openFd(spec.id.assetKey).use { fd ->
                fd.length.takeIf { it >= 0L }
            }
        }.getOrElse {
            // Compressed assets cannot use openFd; fall back to bounded header+count check.
            runCatching {
                appContext.assets.open(spec.id.assetKey).use { stream ->
                    countStreamBytesBounded(stream, AiModelBudgetTracker.DEFAULT_MAX_MODEL_BUDGET_BYTES + 1L)
                }
            }.getOrNull()
        }
    }

    override suspend fun loadWithDelegate(
        spec: AiModelSpec,
        delegate: AiDelegateType
    ): AiBackendLoadResult {
        if (delegate == AiDelegateType.FALLBACK_DSP) {
            return AiBackendLoadResult.Loaded(DspFallbackModelHandle(spec.id))
        }

        val byteSize = inspectBundledModelBytes(spec)
            ?: return AiBackendLoadResult.Unavailable(
                reason = "Model weights not bundled (${spec.id.assetKey})",
                isAssetMissing = true
            )

        if (byteSize < TFLITE_MIN_HEADER_BYTES || !hasValidTfliteMagic(spec.id.assetKey)) {
            return AiBackendLoadResult.Failed(
                reason = "Invalid or corrupted TFLite model header for ${spec.id.displayName}"
            )
        }

        if (delegate == AiDelegateType.NPU_NNAPI || delegate == AiDelegateType.GPU || delegate == AiDelegateType.CPU) {
            val startMs = SystemClock.elapsedRealtime()
            val handle = tryCreateBundledLiteRtHandle(spec, delegate, byteSize)
            if (handle != null) {
                return AiBackendLoadResult.Loaded(
                    handle = handle,
                    warmUpMs = (SystemClock.elapsedRealtime() - startMs).coerceAtLeast(0L)
                )
            }
            return AiBackendLoadResult.Unavailable(
                reason = "Bundled LiteRT runtime unavailable for ${delegate.label}"
            )
        }

        return AiBackendLoadResult.Unavailable("Delegate ${delegate.label} unavailable")
    }

    private fun hasValidTfliteMagic(assetKey: String): Boolean = runCatching {
        appContext.assets.open(assetKey).use { stream ->
            val header = ByteArray(8)
            val read = stream.read(header)
            if (read < 8) return false
            // Standard TensorFlow Lite / LiteRT FlatBuffer identifier at offset 4..7 is "TFL3"
            header[4] == 'T'.code.toByte() &&
                header[5] == 'F'.code.toByte() &&
                header[6] == 'L'.code.toByte() &&
                header[7] == '3'.code.toByte()
        }
    }.getOrDefault(false)

    private fun tryCreateBundledLiteRtHandle(
        spec: AiModelSpec,
        delegate: AiDelegateType,
        residentBytes: Long
    ): AiModelHandle? {
        // Detects packaged com.google.ai.edge.litert.CompiledModel without forcing a hard
        // compile-time dependency on multi-ABI native AARs when weights are not yet bundled.
        return try {
            val compiledModelClass = Class.forName("com.google.ai.edge.litert.CompiledModel")
            val acceleratorClass = Class.forName("com.google.ai.edge.litert.Accelerator")
            val optionsClass = Class.forName("com.google.ai.edge.litert.CompiledModel\$Options")
            val enumName = when (delegate) {
                AiDelegateType.NPU_NNAPI -> "NPU"
                AiDelegateType.GPU -> "GPU"
                else -> "CPU"
            }
            val acceleratorEnum = acceleratorClass.enumConstants
                ?.firstOrNull { (it as? Enum<*>)?.name == enumName }
                ?: return null
            val options = optionsClass.getConstructor(acceleratorClass).newInstance(acceleratorEnum)
            val createMethod = compiledModelClass.getMethod(
                "create",
                android.content.res.AssetManager::class.java,
                String::class.java,
                optionsClass
            )
            val instance = createMethod.invoke(null, appContext.assets, spec.id.assetKey, options)
                ?: return null
            ReflectiveLiteRtModelHandle(
                modelId = spec.id,
                delegate = delegate,
                residentBytes = residentBytes,
                compiledModelInstance = instance
            )
        } catch (_: OutOfMemoryError) {
            throw OutOfMemoryError("LiteRT allocation exceeded memory while initializing ${delegate.label}")
        } catch (_: Throwable) {
            null
        }
    }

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

    private class ReflectiveLiteRtModelHandle(
        override val modelId: AiModelId,
        override val delegate: AiDelegateType,
        override val residentBytes: Long,
        private val compiledModelInstance: Any
    ) : AiModelHandle {
        override fun close() {
            runCatching {
                compiledModelInstance.javaClass.getMethod("close").invoke(compiledModelInstance)
            }
        }
    }

    companion object {
        private const val TFLITE_MIN_HEADER_BYTES = 16L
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
