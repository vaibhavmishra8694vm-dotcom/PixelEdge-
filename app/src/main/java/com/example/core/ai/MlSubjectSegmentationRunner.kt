package com.example.core.ai

import com.example.core.common.AppResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlin.math.max
import kotlin.math.min

/**
 * Output of an offline ML subject segmentation attempt (pure Kotlin, Bitmap-free).
 */
data class MlSegmentationOutput(
    val width: Int,
    val height: Int,
    val alphaGrid: FloatArray,
    val confidence: Float,
    val modelDisplayName: String,
    val delegate: AiDelegateType
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is MlSegmentationOutput) return false
        return width == other.width && height == other.height &&
            confidence == other.confidence && modelDisplayName == other.modelDisplayName &&
            delegate == other.delegate && alphaGrid.contentEquals(other.alphaGrid)
    }

    override fun hashCode(): Int {
        var r = width
        r = 31 * r + height
        r = 31 * r + alphaGrid.contentHashCode()
        return r
    }
}

/**
 * Runs manifest-driven offline ML subject segmentation with delegate fallback (`GPU -> CPU`).
 * Returns `null` when weights are absent, checksum verification fails, or confidence is degenerate
 * so callers fall back seamlessly to the classical OKLab [SubjectSegmentationEngine].
 *
 * Sky segmentation is intentionally NOT wired here (remains strictly classical).
 */
class MlSubjectSegmentationRunner(
    private val backend: AiInferenceBackend,
    private val preferredDelegates: List<AiDelegateType> = listOf(AiDelegateType.GPU, AiDelegateType.CPU),
    private val inferenceDispatcher: CoroutineDispatcher = Dispatchers.Default.limitedParallelism(1)
) {

    /**
     * Attempts to segment foreground subject from [source]. Returns `null` if unavailable/failed
     * so caller should fall back to classical segmentation.
     */
    suspend fun segmentOrNull(
        source: FloatRgbImage,
        maxGridEdge: Int = 512
    ): MlSegmentationOutput? = withContext(inferenceDispatcher) {
        currentCoroutineContext().ensureActive()
        val entry = backend.manifestEntryForRole(AiModelRole.SUBJECT_SEGMENTATION) ?: return@withContext null
        var loaded: TensorAiModelHandle? = null
        try {
            for (delegate in preferredDelegates) {
                currentCoroutineContext().ensureActive()
                if (delegate == AiDelegateType.FALLBACK_DSP || delegate == AiDelegateType.NPU_NNAPI) continue
                val res = try {
                    backend.loadRoleWithDelegate(AiModelRole.SUBJECT_SEGMENTATION, delegate)
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Throwable) {
                    AiBackendLoadResult.Unavailable("Delegate failed")
                }
                if (res is AiBackendLoadResult.Loaded && res.handle is TensorAiModelHandle) {
                    loaded = res.handle
                    break
                } else if (res is AiBackendLoadResult.Loaded) {
                    runCatching { res.handle.close() }
                } else if (res is AiBackendLoadResult.Unavailable && res.isAssetMissing) {
                    return@withContext null
                }
            }
            val handle = loaded ?: return@withContext null
            currentCoroutineContext().ensureActive()
            val rawAlpha = handle.runSegmentation(source) ?: return@withContext null
            if (rawAlpha.size != source.width * source.height) return@withContext null

            val confidence = estimateMatteConfidence(rawAlpha)
            if (confidence < 0.05f) return@withContext null

            val (outW, outH, outAlpha) = downsampleAlpha(rawAlpha, source.width, source.height, maxGridEdge)
            MlSegmentationOutput(
                width = outW,
                height = outH,
                alphaGrid = outAlpha,
                confidence = confidence,
                modelDisplayName = entry.displayName,
                delegate = handle.delegate
            )
        } finally {
            runCatching { loaded?.close() }
        }
    }

    fun configuredModelName(): String? =
        backend.manifestEntryForRole(AiModelRole.SUBJECT_SEGMENTATION)?.displayName

    fun isAvailableInManifest(): Boolean =
        backend.manifestEntryForRole(AiModelRole.SUBJECT_SEGMENTATION) != null

    fun preferredInputLongEdge(): Int {
        val entry = backend.manifestEntryForRole(AiModelRole.SUBJECT_SEGMENTATION) ?: return 256
        return max(entry.inputWidth, entry.inputHeight).coerceIn(64, 1024)
    }

    private fun estimateMatteConfidence(alpha: FloatArray): Float {
        if (alpha.isEmpty()) return 0f
        var minV = 1f
        var maxV = 0f
        var sum = 0.0
        for (v in alpha) {
            val c = if (v.isFinite()) v.coerceIn(0f, 1f) else 0f
            if (c < minV) minV = c
            if (c > maxV) maxV = c
            sum += c
        }
        val spread = (maxV - minV).coerceIn(0f, 1f)
        val mean = (sum / alpha.size).toFloat()
        // Reject completely empty or completely solid masks
        if (spread < 0.15f || mean < 0.01f || mean > 0.99f) return 0f
        return (spread * 0.7f + 0.3f * (1f - kotlin.math.abs(mean - 0.38f).coerceAtMost(1f))).coerceIn(0f, 1f)
    }

    private fun downsampleAlpha(
        alpha: FloatArray,
        srcW: Int,
        srcH: Int,
        maxEdge: Int
    ): Triple<Int, Int, FloatArray> {
        val longEdge = max(srcW, srcH)
        if (longEdge <= maxEdge) return Triple(srcW, srcH, alpha)
        val scale = maxEdge.toFloat() / longEdge.toFloat()
        val dstW = (srcW * scale).toInt().coerceIn(8, maxEdge)
        val dstH = (srcH * scale).toInt().coerceIn(8, maxEdge)
        val out = FloatArray(dstW * dstH)
        for (y in 0 until dstH) {
            val fy = if (dstH <= 1) 0f else (y.toFloat() / (dstH - 1)) * (srcH - 1)
            val y0 = fy.toInt().coerceIn(0, srcH - 1)
            val y1 = min(y0 + 1, srcH - 1)
            val wy = fy - y0
            for (x in 0 until dstW) {
                val fx = if (dstW <= 1) 0f else (x.toFloat() / (dstW - 1)) * (srcW - 1)
                val x0 = fx.toInt().coerceIn(0, srcW - 1)
                val x1 = min(x0 + 1, srcW - 1)
                val wx = fx - x0
                val p00 = alpha[y0 * srcW + x0]
                val p10 = alpha[y0 * srcW + x1]
                val p01 = alpha[y1 * srcW + x0]
                val p11 = alpha[y1 * srcW + x1]
                val top = p00 + (p10 - p00) * wx
                val bot = p01 + (p11 - p01) * wx
                out[y * dstW + x] = (top + (bot - top) * wy).coerceIn(0f, 1f)
            }
        }
        return Triple(dstW, dstH, out)
    }
}
