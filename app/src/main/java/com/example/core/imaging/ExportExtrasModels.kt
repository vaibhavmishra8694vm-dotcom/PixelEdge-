package com.example.core.imaging

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

enum class ExportFitMode {
    CROP_TO_FILL,
    FIT_BLUR,
    FIT_SOLID;

    companion object {
        fun fromStoredName(raw: String?): ExportFitMode =
            entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: CROP_TO_FILL
    }
}

enum class WatermarkAnchor(val row: Int, val col: Int) {
    TOP_LEFT(0, 0),
    TOP_CENTER(0, 1),
    TOP_RIGHT(0, 2),
    CENTER_LEFT(1, 0),
    CENTER(1, 1),
    CENTER_RIGHT(1, 2),
    BOTTOM_LEFT(2, 0),
    BOTTOM_CENTER(2, 1),
    BOTTOM_RIGHT(2, 2);

    companion object {
        fun fromStoredName(raw: String?): WatermarkAnchor =
            entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: BOTTOM_RIGHT
    }
}

data class SocialExportPreset(
    val id: String,
    val label: String,
    val width: Int? = null,
    val height: Int? = null,
    val longEdge: Int? = null,
    val quality: Int = 88,
    val format: ExportFormat = ExportFormat.JPEG
) {
    val hasExactAspect: Boolean get() = width != null && height != null && width > 0 && height > 0
}

/**
 * Loads the 12 built-in social/print presets from `assets/export_presets.json` with a safe
 * compiled fallback for JVM tests or unreadable assets.
 */
object ExportPresetCatalog {
    const val ASSET_PATH = "export_presets.json"
    const val DEFAULT_NOTE = "Common sizes (platforms can change)"

    @Volatile
    private var cached: List<SocialExportPreset>? = null

    fun parseJson(rawJson: String): List<SocialExportPreset> = runCatching {
        val root = JSONObject(rawJson)
        val arr = root.optJSONArray("presets") ?: return emptyList()
        buildList {
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val id = o.optString("id", "").trim()
                val label = o.optString("label", "").trim()
                if (id.isEmpty() || label.isEmpty()) continue
                val w = if (o.isNull("width")) null else o.optInt("width", 0).takeIf { it > 0 }
                val h = if (o.isNull("height")) null else o.optInt("height", 0).takeIf { it > 0 }
                val longEdge = if (o.isNull("longEdge")) null else o.optInt("longEdge", 0).takeIf { it > 0 }
                val quality = o.optInt("quality", 88).coerceIn(25, 100)
                val fmt = ExportFormat.fromStoredName(o.optString("format", "JPEG"))
                add(SocialExportPreset(id, label, w, h, longEdge, quality, fmt))
            }
        }
    }.getOrDefault(emptyList())

    fun loadPresets(context: Context?): List<SocialExportPreset> {
        cached?.let { if (it.isNotEmpty()) return it }
        val loaded = context?.let { ctx ->
            runCatching {
                ctx.assets.open(ASSET_PATH).bufferedReader().use { it.readText() }
            }.getOrNull()?.let(::parseJson)
        }.orEmpty()
        val result = if (loaded.isNotEmpty()) loaded else fallbackPresets()
        cached = result
        return result
    }

    fun findById(context: Context?, id: String?): SocialExportPreset? {
        if (id.isNullOrBlank()) return null
        return loadPresets(context).firstOrNull { it.id == id }
    }

    fun fallbackPresets(): List<SocialExportPreset> = listOf(
        SocialExportPreset("ig_post_4_5", "IG Post 4:5", 1080, 1350, null, 90),
        SocialExportPreset("ig_square_1_1", "IG Square 1:1", 1080, 1080, null, 90),
        SocialExportPreset("story_reels_9_16", "Story & Reels 9:16", 1080, 1920, null, 88),
        SocialExportPreset("whatsapp", "WhatsApp", null, null, 1600, 80),
        SocialExportPreset("whatsapp_status_9_16", "WhatsApp Status 9:16", 1080, 1920, null, 80),
        SocialExportPreset("facebook", "Facebook", null, null, 2048, 85),
        SocialExportPreset("x_twitter_16_9", "X / Twitter 16:9", 1600, 900, null, 88),
        SocialExportPreset("youtube_thumb_16_9", "YouTube thumb 16:9", 1280, 720, null, 90),
        SocialExportPreset("linkedin", "LinkedIn", 1200, 627, null, 88),
        SocialExportPreset("pinterest_2_3", "Pinterest 2:3", 1000, 1500, null, 88),
        SocialExportPreset("print_4x6_300dpi", "Print 4×6 @ 300 dpi", 1800, 1200, null, 96),
        SocialExportPreset("print_a4_300dpi", "Print A4 @ 300 dpi", 3508, 2480, null, 96)
    )
}

/**
 * Pure geometry and bitmap helper for Crop-to-Fill (focus point) and Fit-with-Padding (blur/solid).
 */
object ExportFitEngine {

    fun computeCropSourceRect(
        srcWidth: Int,
        srcHeight: Int,
        targetWidth: Int,
        targetHeight: Int,
        focusX: Float,
        focusY: Float
    ): Rect {
        val sw = srcWidth.coerceAtLeast(1)
        val sh = srcHeight.coerceAtLeast(1)
        val tw = targetWidth.coerceAtLeast(1)
        val th = targetHeight.coerceAtLeast(1)
        val srcAspect = sw.toDouble() / sh.toDouble()
        val dstAspect = tw.toDouble() / th.toDouble()
        val fx = if (focusX.isFinite()) focusX.coerceIn(0f, 1f) else 0.5f
        val fy = if (focusY.isFinite()) focusY.coerceIn(0f, 1f) else 0.5f

        return if (srcAspect > dstAspect) {
            // Source is wider than target -> crop horizontally around focusX
            val cropW = (sh * dstAspect).roundToInt().coerceIn(1, sw)
            val maxLeft = (sw - cropW).coerceAtLeast(0)
            val left = (fx * sw - cropW * 0.5f).roundToInt().coerceIn(0, maxLeft)
            Rect(left, 0, left + cropW, sh)
        } else {
            // Source is taller than target -> crop vertically around focusY
            val cropH = (sw / dstAspect).roundToInt().coerceIn(1, sh)
            val maxTop = (sh - cropH).coerceAtLeast(0)
            val top = (fy * sh - cropH * 0.5f).roundToInt().coerceIn(0, maxTop)
            Rect(0, top, sw, top + cropH)
        }
    }

    fun computeFitDestRect(
        srcWidth: Int,
        srcHeight: Int,
        targetWidth: Int,
        targetHeight: Int
    ): RectF {
        val sw = srcWidth.coerceAtLeast(1).toFloat()
        val sh = srcHeight.coerceAtLeast(1).toFloat()
        val tw = targetWidth.coerceAtLeast(1).toFloat()
        val th = targetHeight.coerceAtLeast(1).toFloat()
        val scale = min(tw / sw, th / sh)
        val drawW = sw * scale
        val drawH = sh * scale
        val left = (tw - drawW) * 0.5f
        val top = (th - drawH) * 0.5f
        return RectF(left, top, left + drawW, top + drawH)
    }

    fun applyCropOrPad(
        source: Bitmap,
        targetWidth: Int,
        targetHeight: Int,
        fitMode: ExportFitMode,
        focusX: Float,
        focusY: Float,
        padColorArgb: Int
    ): Bitmap {
        val outW = targetWidth.coerceAtLeast(1)
        val outH = targetHeight.coerceAtLeast(1)
        if (source.width == outW && source.height == outH) return source

        val out = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

        when (fitMode) {
            ExportFitMode.CROP_TO_FILL -> {
                val srcRect = computeCropSourceRect(source.width, source.height, outW, outH, focusX, focusY)
                canvas.drawBitmap(source, srcRect, Rect(0, 0, outW, outH), paint)
            }
            ExportFitMode.FIT_SOLID -> {
                canvas.drawColor(padColorArgb)
                val dstRect = computeFitDestRect(source.width, source.height, outW, outH)
                canvas.drawBitmap(source, Rect(0, 0, source.width, source.height), dstRect, paint)
            }
            ExportFitMode.FIT_BLUR -> {
                val blurred = OverlayStageRenderer.buildBlurredBackdrop(source, maxEdgePx = 96)
                try {
                    if (blurred != null) {
                        val bgSrc = computeCropSourceRect(blurred.width, blurred.height, outW, outH, 0.5f, 0.5f)
                        canvas.drawBitmap(blurred, bgSrc, Rect(0, 0, outW, outH), paint)
                    } else {
                        canvas.drawColor(padColorArgb)
                    }
                } finally {
                    if (blurred != null && !blurred.isRecycled) blurred.recycle()
                }
                val dstRect = computeFitDestRect(source.width, source.height, outW, outH)
                canvas.drawBitmap(source, Rect(0, 0, source.width, source.height), dstRect, paint)
            }
        }
        return out
    }
}

/**
 * Downscale-dependent subtle output sharpening (unsharp mask on 3×3 neighborhood).
 * No-op when the image was not downscaled.
 */
object ExportSharpeningEngine {

    fun computeStrength(sourceLongEdge: Int, outputLongEdge: Int): Float {
        if (sourceLongEdge <= 0 || outputLongEdge <= 0 || outputLongEdge >= sourceLongEdge) return 0f
        val ratio = sourceLongEdge.toFloat() / outputLongEdge.toFloat()
        return ((ratio - 1f) * 0.14f).coerceIn(0.06f, 0.42f)
    }

    fun applyDownscaleSharpen(source: Bitmap, sourceLongEdge: Int, outputLongEdge: Int): Bitmap {
        val amount = computeStrength(sourceLongEdge, outputLongEdge)
        if (amount <= 0.001f) return source
        val w = source.width
        val h = source.height
        if (w < 3 || h < 3) return source

        val src = IntArray(w * h)
        source.getPixels(src, 0, w, 0, 0, w, h)
        val dst = src.copyOf()

        for (y in 1 until h - 1) {
            val row = y * w
            val rowUp = row - w
            val rowDn = row + w
            for (x in 1 until w - 1) {
                val idx = row + x
                val c = src[idx]
                val cr = (c shr 16) and 0xFF
                val cg = (c shr 8) and 0xFF
                val cb = c and 0xFF
                val a = c and (0xFF shl 24)

                val n1 = src[rowUp + x]
                val n2 = src[rowDn + x]
                val n3 = src[idx - 1]
                val n4 = src[idx + 1]

                val blurR = (((n1 shr 16) and 0xFF) + ((n2 shr 16) and 0xFF) + ((n3 shr 16) and 0xFF) + ((n4 shr 16) and 0xFF)) * 0.25f
                val blurG = (((n1 shr 8) and 0xFF) + ((n2 shr 8) and 0xFF) + ((n3 shr 8) and 0xFF) + ((n4 shr 8) and 0xFF)) * 0.25f
                val blurB = ((n1 and 0xFF) + (n2 and 0xFF) + (n3 and 0xFF) + (n4 and 0xFF)) * 0.25f

                val outR = (cr + (cr - blurR) * amount).roundToInt().coerceIn(0, 255)
                val outG = (cg + (cg - blurG) * amount).roundToInt().coerceIn(0, 255)
                val outB = (cb + (cb - blurB) * amount).roundToInt().coerceIn(0, 255)
                dst[idx] = a or (outR shl 16) or (outG shl 8) or outB
            }
        }
        val sharpened = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        sharpened.setPixels(dst, 0, w, 0, 0, w, h)
        return sharpened
    }
}

/**
 * Deterministic binary search solver picking the highest JPEG/WebP quality that fits under
 * [targetBytes], clamped above [minQuality].
 */
object TargetFileSizeSolver {
    const val MIN_FLOOR_QUALITY = 25

    data class SolveResult(val quality: Int, val estimatedBytes: Long, val metTarget: Boolean)

    fun solveQuality(
        targetBytes: Long,
        minQuality: Int = MIN_FLOOR_QUALITY,
        maxQuality: Int = 100,
        measureBytesAtQuality: (Int) -> Long
    ): SolveResult {
        val loInit = minQuality.coerceIn(1, 100)
        val hiInit = maxQuality.coerceIn(loInit, 100)
        val atMax = measureBytesAtQuality(hiInit)
        if (targetBytes <= 0L || atMax <= targetBytes) {
            return SolveResult(hiInit, atMax, metTarget = true)
        }
        val atMin = measureBytesAtQuality(loInit)
        if (atMin > targetBytes) {
            return SolveResult(loInit, atMin, metTarget = false)
        }

        var lo = loInit
        var hi = hiInit
        var bestQ = loInit
        var bestBytes = atMin
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            val size = measureBytesAtQuality(mid)
            if (size <= targetBytes) {
                bestQ = mid
                bestBytes = size
                lo = mid + 1
            } else {
                hi = mid - 1
            }
        }
        return SolveResult(bestQ, bestBytes, metTarget = true)
    }
}

/**
 * Export-time watermark configuration (NOT stored as an EditGraph node).
 */
data class WatermarkConfig(
    val enabled: Boolean = false,
    val text: String = "",
    val logoPath: String? = null,
    val anchor: WatermarkAnchor = WatermarkAnchor.BOTTOM_RIGHT,
    val marginPct: Float = 0.04f,
    val sizePct: Float = 0.06f,
    val opacity: Float = 0.72f,
    val rotationDeg: Float = 0f,
    val colorArgb: Long = 0xFFFFFFFFL,
    val shadowEnabled: Boolean = true,
    val repeatDiagonal: Boolean = false
) {
    val isActive: Boolean
        get() = enabled && (text.isNotBlank() || !logoPath.isNullOrBlank()) && opacity > 0.005f

    fun sanitized(): WatermarkConfig = copy(
        text = text.take(120),
        marginPct = if (marginPct.isFinite()) marginPct.coerceIn(0f, 0.2f) else 0.04f,
        sizePct = if (sizePct.isFinite()) sizePct.coerceIn(0.02f, 0.28f) else 0.06f,
        opacity = if (opacity.isFinite()) opacity.coerceIn(0f, 1f) else 0.72f,
        rotationDeg = if (rotationDeg.isFinite()) rotationDeg.coerceIn(-45f, 45f) else 0f
    )
}

data class WatermarkPreset(
    val id: String = "wm_${UUID.randomUUID().toString().take(8)}",
    val name: String,
    val config: WatermarkConfig
)

object WatermarkPresetCodec {

    fun encodeConfig(c: WatermarkConfig): JSONObject = JSONObject()
        .put("enabled", c.enabled)
        .put("text", c.text)
        .put("logoPath", c.logoPath ?: JSONObject.NULL)
        .put("anchor", c.anchor.name)
        .put("marginPct", c.marginPct.toDouble())
        .put("sizePct", c.sizePct.toDouble())
        .put("opacity", c.opacity.toDouble())
        .put("rotationDeg", c.rotationDeg.toDouble())
        .put("colorArgb", c.colorArgb)
        .put("shadowEnabled", c.shadowEnabled)
        .put("repeatDiagonal", c.repeatDiagonal)

    fun decodeConfig(o: JSONObject?): WatermarkConfig {
        if (o == null) return WatermarkConfig()
        return WatermarkConfig(
            enabled = o.optBoolean("enabled", false),
            text = o.optString("text", ""),
            logoPath = if (o.isNull("logoPath")) null else o.optString("logoPath", "").ifBlank { null },
            anchor = WatermarkAnchor.fromStoredName(o.optString("anchor", "BOTTOM_RIGHT")),
            marginPct = o.optDouble("marginPct", 0.04).toFloat(),
            sizePct = o.optDouble("sizePct", 0.06).toFloat(),
            opacity = o.optDouble("opacity", 0.72).toFloat(),
            rotationDeg = o.optDouble("rotationDeg", 0.0).toFloat(),
            colorArgb = o.optLong("colorArgb", 0xFFFFFFFFL),
            shadowEnabled = o.optBoolean("shadowEnabled", true),
            repeatDiagonal = o.optBoolean("repeatDiagonal", false)
        ).sanitized()
    }

    fun encodePresets(presets: List<WatermarkPreset>): String = JSONArray().apply {
        presets.forEach { p ->
            put(
                JSONObject()
                    .put("id", p.id)
                    .put("name", p.name)
                    .put("config", encodeConfig(p.config))
            )
        }
    }.toString()

    fun decodePresets(rawJson: String?): List<WatermarkPreset> {
        if (rawJson.isNullOrBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(rawJson)
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val id = o.optString("id", "").ifBlank { continue }
                    val name = o.optString("name", "").ifBlank { continue }
                    add(WatermarkPreset(id, name, decodeConfig(o.optJSONObject("config"))))
                }
            }
        }.getOrDefault(emptyList())
    }
}
