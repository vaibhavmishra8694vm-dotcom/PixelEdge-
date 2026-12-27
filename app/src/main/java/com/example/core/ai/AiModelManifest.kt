package com.example.core.ai

import com.example.core.common.AppResult
import com.example.core.common.ErrorReason
import com.example.core.graph.JsonParser
import java.io.InputStream
import java.security.MessageDigest

/**
 * Supported offline ML model roles wired to `assets/models/models.json`.
 * Face Restore and ML Sky are intentionally excluded in this version.
 */
enum class AiModelRole(val id: String) {
    DEBLUR_DENOISE("DEBLUR_DENOISE"),
    DENOISE("DENOISE"),
    SUPER_RES_2X("SUPER_RES_2X"),
    SUBJECT_SEGMENTATION("SUBJECT_SEGMENTATION");

    companion object {
        fun fromId(raw: String?): AiModelRole? =
            entries.firstOrNull { it.id.equals(raw?.trim(), ignoreCase = true) }
    }
}

enum class AiTensorLayout {
    NHWC,
    NCHW;

    companion object {
        fun fromId(raw: String?): AiTensorLayout =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) } ?: NHWC
    }
}

enum class AiTensorDtype {
    FLOAT32,
    FLOAT16,
    INT8,
    UINT8;

    companion object {
        fun fromId(raw: String?): AiTensorDtype =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) } ?: FLOAT32
    }
}

enum class AiChannelOrder {
    RGB,
    BGR;

    companion object {
        fun fromId(raw: String?): AiChannelOrder =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) } ?: RGB
    }
}

/**
 * Per-channel normalization applied when converting linear/sRGB `[0, 1]` pixels into input tensor values:
 *   scaled = min + value * (max - min)
 *   normalized = (scaled - mean[c]) / std[c]
 */
data class AiNormalizationSpec(
    val min: Float = 0f,
    val max: Float = 1f,
    val mean: FloatArray = floatArrayOf(0f, 0f, 0f),
    val std: FloatArray = floatArrayOf(1f, 1f, 1f)
) {
    init {
        require(min.isFinite() && max.isFinite() && max > min) {
            "normalization requires finite max > min"
        }
        require(mean.size == 3 && mean.all { it.isFinite() }) {
            "normalization mean must have 3 finite values"
        }
        require(std.size == 3 && std.all { it.isFinite() && kotlin.math.abs(it) > 1e-6f }) {
            "normalization std must have 3 finite non-zero values"
        }
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is AiNormalizationSpec) return false
        return min == other.min && max == other.max &&
            mean.contentEquals(other.mean) && std.contentEquals(other.std)
    }

    override fun hashCode(): Int {
        var r = min.hashCode()
        r = 31 * r + max.hashCode()
        r = 31 * r + mean.contentHashCode()
        r = 31 * r + std.contentHashCode()
        return r
    }
}

/**
 * Declarative model entry loaded from `assets/models/models.json`.
 * Swapping a `.tflite` file only requires updating this manifest entry — no Kotlin changes.
 */
data class AiModelManifestEntry(
    val id: String,
    val role: AiModelRole,
    val displayName: String,
    val fileName: String,
    val sha256: String,
    val inputShape: IntArray,
    val outputShape: IntArray,
    val layout: AiTensorLayout = AiTensorLayout.NHWC,
    val inputLayout: AiTensorLayout = layout,
    val outputLayout: AiTensorLayout = layout,
    val dtype: AiTensorDtype = AiTensorDtype.FLOAT32,
    val quantScale: Float = 1f,
    val quantZeroPoint: Int = 0,
    val normalization: AiNormalizationSpec = AiNormalizationSpec(),
    val channelOrder: AiChannelOrder = AiChannelOrder.RGB,
    val tileSize: Int = 256,
    val overlap: Int = 24,
    val scale: Int = 1,
    val maxBytes: Long = 32L * AiModelBudgetTracker.BYTES_PER_MB,
    val supportsGpu: Boolean = true,
    val supportsCpu: Boolean = true,
    val gpuOnly: Boolean = false,
    val modelNote: String = ""
) {
    val assetPath: String
        get() = "$MODELS_ASSET_DIR/$fileName"

    val requiresGpuOnly: Boolean
        get() = gpuOnly || !supportsCpu

    val inputHeight: Int
        get() = if (inputLayout == AiTensorLayout.NHWC) inputShape[1] else inputShape[2]

    val inputWidth: Int
        get() = if (inputLayout == AiTensorLayout.NHWC) inputShape[2] else inputShape[3]

    val inputChannels: Int
        get() = if (inputLayout == AiTensorLayout.NHWC) inputShape[3] else inputShape[1]

    val outputHeight: Int
        get() = if (outputLayout == AiTensorLayout.NHWC) outputShape[1] else outputShape[2]

    val outputWidth: Int
        get() = if (outputLayout == AiTensorLayout.NHWC) outputShape[2] else outputShape[3]

    val outputChannels: Int
        get() = if (outputLayout == AiTensorLayout.NHWC) outputShape[3] else outputShape[1]

    val hasConfiguredChecksum: Boolean
        get() = sha256.length == 64 && sha256.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }

    fun coreTileSize(): Int = (tileSize - overlap * 2).coerceAtLeast(16)

    fun toAiModelSpec(fallbackId: AiModelId): AiModelSpec = AiModelSpec(
        id = fallbackId,
        version = 1,
        format = if (dtype == AiTensorDtype.INT8 || dtype == AiTensorDtype.UINT8) {
            AiModelFormat.INT8_TFLITE
        } else {
            AiModelFormat.FP16_TFLITE
        },
        declaredMaxBytes = maxBytes.coerceAtLeast(1L),
        tileSizePx = tileSize.coerceAtLeast(64),
        tileHaloPx = overlap.coerceIn(4, (tileSize.coerceAtLeast(64)) / 4),
        supportsGpuDelegate = supportsGpu,
        supportsNpuDelegate = false,
        supportsCpuDelegate = supportsCpu && !gpuOnly,
        gpuOnly = requiresGpuOnly,
        sha256Prefix = sha256.take(12).lowercase()
    )

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is AiModelManifestEntry) return false
        return id == other.id && role == other.role && displayName == other.displayName &&
            fileName == other.fileName && sha256 == other.sha256 &&
            inputShape.contentEquals(other.inputShape) && outputShape.contentEquals(other.outputShape) &&
            layout == other.layout && inputLayout == other.inputLayout && outputLayout == other.outputLayout &&
            dtype == other.dtype &&
            quantScale == other.quantScale && quantZeroPoint == other.quantZeroPoint &&
            normalization == other.normalization && channelOrder == other.channelOrder &&
            tileSize == other.tileSize && overlap == other.overlap &&
            scale == other.scale && maxBytes == other.maxBytes && supportsGpu == other.supportsGpu &&
            supportsCpu == other.supportsCpu && gpuOnly == other.gpuOnly && modelNote == other.modelNote
    }

    override fun hashCode(): Int {
        var r = id.hashCode()
        r = 31 * r + role.hashCode()
        r = 31 * r + fileName.hashCode()
        r = 31 * r + sha256.hashCode()
        r = 31 * r + inputShape.contentHashCode()
        r = 31 * r + outputShape.contentHashCode()
        return r
    }

    companion object {
        const val MODELS_ASSET_DIR = "models"
        const val MANIFEST_ASSET_PATH = "models/models.json"
    }
}

data class AiModelManifest(
    val schemaVersion: Int,
    val maxTotalBudgetBytes: Long = AiModelBudgetTracker.DEFAULT_MAX_MODEL_BUDGET_BYTES,
    val models: List<AiModelManifestEntry> = emptyList()
) {
    fun entryForId(id: String): AiModelManifestEntry? =
        models.firstOrNull { it.id == id }

    fun entryForRole(role: AiModelRole): AiModelManifestEntry? =
        models.firstOrNull { it.role == role }

    /**
     * Resolves an [AiModelId] to its manifest entry. Face Restore is intentionally unmapped
     * in this step so it remains on its classical/excluded path.
     */
    fun entryForModelId(modelId: AiModelId): AiModelManifestEntry? = when (modelId) {
        AiModelId.RESTORE_DEBLUR_DENOISE_FP16 -> entryForRole(AiModelRole.DEBLUR_DENOISE)
        AiModelId.DENOISE_ONLY_FP16 -> entryForRole(AiModelRole.DENOISE)
        AiModelId.SUPER_RES_UPSCALE_FP16 -> entryForRole(AiModelRole.SUPER_RES_2X)
        AiModelId.FACE_DETAIL_RESTORE_FP16 -> null
    }
}

interface AiModelManifestProvider {
    fun loadManifest(): AppResult<AiModelManifest>
}

object EmptyAiModelManifestProvider : AiModelManifestProvider {
    override fun loadManifest(): AppResult<AiModelManifest> = AppResult.Success(
        AiModelManifest(schemaVersion = 1, models = emptyList())
    )
}

/**
 * Pure-Kotlin SHA-256 verification utilities for bundled offline `.tflite` model weights.
 */
object AiSha256 {
    private const val HEX = "0123456789abcdef"

    fun computeHex(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        return toHex(digest)
    }

    fun computeHex(stream: InputStream): String {
        val md = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(16 * 1024)
        while (true) {
            val n = stream.read(buf)
            if (n <= 0) break
            md.update(buf, 0, n)
        }
        return toHex(md.digest())
    }

    fun matches(expectedHex: String, actualHex: String): Boolean {
        val e = expectedHex.trim().lowercase()
        val a = actualHex.trim().lowercase()
        if (e.length != 64 || a.length != 64) return false
        var diff = 0
        for (i in 0 until 64) {
            diff = diff or (e[i].code xor a[i].code)
        }
        return diff == 0
    }

    private fun toHex(bytes: ByteArray): String {
        val chars = CharArray(bytes.size * 2)
        for (i in bytes.indices) {
            val v = bytes[i].toInt() and 0xFF
            chars[i * 2] = HEX[v ushr 4]
            chars[i * 2 + 1] = HEX[v and 0x0F]
        }
        return String(chars)
    }
}

/**
 * Pure-Kotlin parser and strict validator for `assets/models/models.json`.
 * Reuses [JsonParser] so JVM unit tests work without Robolectric or `org.json`.
 */
object AiModelManifestParser {

    fun parse(json: String): AppResult<AiModelManifest> {
        val rootAny = try {
            JsonParser(json, maxDepth = JsonParser.MAX_NESTING_DEPTH).parseRoot()
        } catch (t: Throwable) {
            return AppResult.Error(
                message = "Invalid models.json syntax: ${t.message ?: t.javaClass.simpleName}",
                reason = ErrorReason.CORRUPTED_IMAGE
            )
        }
        val root = rootAny as? Map<*, *>
            ?: return AppResult.Error("models.json root must be a JSON object.", reason = ErrorReason.CORRUPTED_IMAGE)

        val schemaVersion = (root["schemaVersion"] as? Number)?.toInt() ?: 1
        val maxTotalBudget = ((root["maxTotalBudgetBytes"] as? Number)?.toLong()
            ?: AiModelBudgetTracker.DEFAULT_MAX_MODEL_BUDGET_BYTES)
            .coerceIn(1L, AiModelBudgetTracker.DEFAULT_MAX_MODEL_BUDGET_BYTES)

        val modelsRaw = root["models"] as? List<*>
            ?: return AppResult.Error("models.json missing 'models' array.", reason = ErrorReason.CORRUPTED_IMAGE)

        val parsed = ArrayList<AiModelManifestEntry>(modelsRaw.size)
        val seenIds = HashSet<String>()
        var cumulativeMaxBytes = 0L

        for ((index, item) in modelsRaw.withIndex()) {
            val obj = item as? Map<*, *>
                ?: return AppResult.Error("models[$index] must be an object.", reason = ErrorReason.CORRUPTED_IMAGE)

            val id = (obj["id"] as? String)?.trim().orEmpty()
            if (id.isEmpty()) {
                return AppResult.Error("models[$index] missing 'id'.", reason = ErrorReason.CORRUPTED_IMAGE)
            }
            if (!seenIds.add(id)) {
                return AppResult.Error("Duplicate model id '$id' in models.json.", reason = ErrorReason.CORRUPTED_IMAGE)
            }

            val roleRaw = (obj["role"] as? String)?.trim()
            val role = AiModelRole.fromId(roleRaw)
                ?: return AppResult.Error(
                    "Unsupported model role '$roleRaw' for '$id'.",
                    reason = ErrorReason.UNSUPPORTED_MIME
                )

            val displayName = (obj["displayName"] as? String)?.trim().takeUnless { it.isNullOrEmpty() } ?: id
            val fileName = (obj["fileName"] as? String)?.trim().orEmpty()
            if (!isSafeAssetFileName(fileName)) {
                return AppResult.Error(
                    "Invalid or unsafe fileName '$fileName' for model '$id'.",
                    reason = ErrorReason.CORRUPTED_IMAGE
                )
            }

            val sha256 = (obj["sha256"] as? String)?.trim()?.lowercase().orEmpty()
            if (sha256.isNotEmpty() && !(sha256.length == 64 && sha256.all { it in '0'..'9' || it in 'a'..'f' })) {
                return AppResult.Error(
                    "Invalid sha256 for model '$id' (expected empty or 64 hex chars).",
                    reason = ErrorReason.CORRUPTED_IMAGE
                )
            }

            val layout = AiTensorLayout.fromId(obj["layout"] as? String)
            val inputLayout = (obj["inputLayout"] as? String)?.let { AiTensorLayout.fromId(it) } ?: layout
            val outputLayout = (obj["outputLayout"] as? String)?.let { AiTensorLayout.fromId(it) } ?: layout
            val dtype = AiTensorDtype.fromId(obj["dtype"] as? String)
            val channelOrder = AiChannelOrder.fromId(obj["channelOrder"] as? String)

            val inputShape = parseIntShape(obj["inputShape"])
                ?: return AppResult.Error("models[$index] ('$id') requires 4D positive 'inputShape'.", reason = ErrorReason.CORRUPTED_IMAGE)
            val outputShape = parseIntShape(obj["outputShape"])
                ?: return AppResult.Error("models[$index] ('$id') requires 4D positive 'outputShape'.", reason = ErrorReason.CORRUPTED_IMAGE)

            val quantScale = (obj["quantScale"] as? Number)?.toFloat()?.takeIf { it.isFinite() && it > 0f } ?: 1f
            val quantZeroPoint = (obj["quantZeroPoint"] as? Number)?.toInt() ?: 0

            val normalization = parseNormalization(obj["normalization"])
                ?: return AppResult.Error("Invalid 'normalization' block for model '$id'.", reason = ErrorReason.CORRUPTED_IMAGE)

            val tileSize = (obj["tileSize"] as? Number)?.toInt() ?: 256
            if (tileSize < 16 || tileSize > 2048) {
                return AppResult.Error("tileSize $tileSize out of range for '$id'.", reason = ErrorReason.CORRUPTED_IMAGE)
            }
            val overlap = (obj["overlap"] as? Number)?.toInt() ?: 0
            if (overlap < 0 || overlap > tileSize / 2) {
                return AppResult.Error("overlap $overlap out of range for '$id'.", reason = ErrorReason.CORRUPTED_IMAGE)
            }
            val scale = (obj["scale"] as? Number)?.toInt() ?: 1
            if (scale !in 1..4) {
                return AppResult.Error("scale $scale out of range (1..4) for '$id'.", reason = ErrorReason.CORRUPTED_IMAGE)
            }

            val maxBytes = (obj["maxBytes"] as? Number)?.toLong() ?: (32L * AiModelBudgetTracker.BYTES_PER_MB)
            if (maxBytes <= 0L) {
                return AppResult.Error("maxBytes must be positive for '$id'.", reason = ErrorReason.CORRUPTED_IMAGE)
            }
            cumulativeMaxBytes += maxBytes
            if (cumulativeMaxBytes > maxTotalBudget) {
                return AppResult.Error(
                    "Manifest models exceed total ${maxTotalBudget / AiModelBudgetTracker.BYTES_PER_MB} MB budget.",
                    reason = ErrorReason.IO_FAILURE
                )
            }

            val supportsGpu = (obj["supportsGpu"] as? Boolean) ?: true
            val gpuOnly = (obj["gpuOnly"] as? Boolean) ?: false
            val supportsCpu = if (gpuOnly) false else (obj["supportsCpu"] as? Boolean) ?: true
            val modelNote = (obj["modelNote"] as? String)?.trim().orEmpty()

            parsed.add(
                AiModelManifestEntry(
                    id = id,
                    role = role,
                    displayName = displayName,
                    fileName = fileName,
                    sha256 = sha256,
                    inputShape = inputShape,
                    outputShape = outputShape,
                    layout = layout,
                    inputLayout = inputLayout,
                    outputLayout = outputLayout,
                    dtype = dtype,
                    quantScale = quantScale,
                    quantZeroPoint = quantZeroPoint,
                    normalization = normalization,
                    channelOrder = channelOrder,
                    tileSize = tileSize,
                    overlap = overlap,
                    scale = scale,
                    maxBytes = maxBytes,
                    supportsGpu = supportsGpu,
                    supportsCpu = supportsCpu,
                    gpuOnly = gpuOnly,
                    modelNote = modelNote
                )
            )
        }

        return AppResult.Success(
            AiModelManifest(
                schemaVersion = schemaVersion,
                maxTotalBudgetBytes = maxTotalBudget,
                models = parsed
            )
        )
    }

    internal fun isSafeAssetFileName(name: String): Boolean {
        if (name.isBlank()) return false
        if (name.contains("..") || name.contains('/') || name.contains('\\') || name.contains('\u0000')) {
            return false
        }
        return name.endsWith(".tflite", ignoreCase = true)
    }

    private fun parseIntShape(raw: Any?): IntArray? {
        val list = raw as? List<*> ?: return null
        if (list.size != 4) return null
        val shape = IntArray(4)
        for (i in 0 until 4) {
            val v = (list[i] as? Number)?.toInt() ?: return null
            if (v <= 0) return null
            shape[i] = v
        }
        return shape
    }

    private fun parseNormalization(raw: Any?): AiNormalizationSpec? {
        if (raw == null) return AiNormalizationSpec()
        val obj = raw as? Map<*, *> ?: return null
        val min = (obj["min"] as? Number)?.toFloat() ?: 0f
        val max = (obj["max"] as? Number)?.toFloat() ?: 1f
        val meanList = obj["mean"] as? List<*>
        val stdList = obj["std"] as? List<*>
        val mean = if (meanList != null) {
            if (meanList.size != 3) return null
            FloatArray(3) { (meanList[it] as? Number)?.toFloat() ?: return null }
        } else {
            floatArrayOf(0f, 0f, 0f)
        }
        val std = if (stdList != null) {
            if (stdList.size != 3) return null
            FloatArray(3) { (stdList[it] as? Number)?.toFloat() ?: return null }
        } else {
            floatArrayOf(1f, 1f, 1f)
        }
        return runCatching { AiNormalizationSpec(min = min, max = max, mean = mean, std = std) }.getOrNull()
    }
}
