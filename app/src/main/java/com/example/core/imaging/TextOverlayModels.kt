package com.example.core.imaging

import android.content.Context
import android.graphics.Typeface
import androidx.core.content.res.ResourcesCompat
import com.example.R
import com.example.core.graph.EditGraph
import com.example.core.graph.EditNode
import com.example.core.graph.JsonParser
import com.example.core.graph.JsonWriter
import com.example.core.graph.NodeParamValue
import java.util.UUID

/**
 * Bundled offline OFL/Apache fonts for the Text overlay tool.
 * Strictly capped at 10 bundled fonts (1.1 MB total, including full Devanagari Hindi support).
 */
enum class StudioFontFamily(
    val displayName: String,
    val resId: Int,
    val sampleText: String = "Aa"
) {
    INTER("Inter", R.font.inter),
    SPACE_GROTESK("Space Grotesk", R.font.space_grotesk),
    PLAYFAIR_DISPLAY("Playfair", R.font.playfair_display),
    DM_SERIF_DISPLAY("DM Serif", R.font.dm_serif_display),
    LORA("Lora", R.font.lora),
    OSWALD("Oswald", R.font.oswald),
    BEBAS_NEUE("Bebas Neue", R.font.bebas_neue),
    PACIFICO("Pacifico", R.font.pacifico),
    JETBRAINS_MONO("JetBrains Mono", R.font.jetbrains_mono),
    NOTO_SANS_DEVANAGARI("Noto Hindi", R.font.noto_sans_devanagari, "अ");

    fun resolveTypeface(context: Context?): Typeface {
        if (context == null) return Typeface.DEFAULT
        return runCatching { ResourcesCompat.getFont(context, resId) }.getOrNull() ?: Typeface.DEFAULT
    }

    companion object {
        fun fromStoredName(raw: String?): StudioFontFamily =
            entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: INTER
    }
}

enum class TextHorizontalAlign(val displayName: String) {
    LEFT("Left"),
    CENTER("Center"),
    RIGHT("Right");

    companion object {
        fun fromStoredName(raw: String?): TextHorizontalAlign =
            entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: CENTER
    }
}

/**
 * Single non-destructive text overlay item positioned in normalized `[0, 1]` coordinates
 * on the final post-frame canvas. Size, outline, shadow, and background padding are fractions
 * of the canvas short edge so preview and full-res exports match identically.
 */
data class TextOverlayItem(
    val id: String = "txt_${UUID.randomUUID().toString().take(8)}",
    val text: String = "PixelEdge",
    val font: StudioFontFamily = StudioFontFamily.SPACE_GROTESK,
    val sizePct: Float = 0.065f,
    val colorArgb: Long = 0xFFFFFFFFL,
    val opacity: Float = 1f,
    val align: TextHorizontalAlign = TextHorizontalAlign.CENTER,
    val letterSpacing: Float = 0f,
    val lineHeightMult: Float = 1.15f,
    val outlineWidthPct: Float = 0f,
    val outlineColorArgb: Long = 0xFF000000L,
    val shadowEnabled: Boolean = true,
    val shadowBlurPct: Float = 0.012f,
    val shadowColorArgb: Long = 0x99000000L,
    val bgEnabled: Boolean = false,
    val bgColorArgb: Long = 0xCC111114L,
    val bgCornerPct: Float = 0.018f,
    val bgPadPct: Float = 0.018f,
    val rotationDeg: Float = 0f,
    val posX: Float = 0.5f,
    val posY: Float = 0.5f
) {
    fun sanitized(): TextOverlayItem = copy(
        id = id.trim().ifEmpty { "txt_${UUID.randomUUID().toString().take(8)}" },
        text = text.take(240),
        sizePct = if (sizePct.isFinite()) sizePct.coerceIn(0.015f, 0.35f) else 0.065f,
        opacity = if (opacity.isFinite()) opacity.coerceIn(0f, 1f) else 1f,
        letterSpacing = if (letterSpacing.isFinite()) letterSpacing.coerceIn(-0.08f, 0.5f) else 0f,
        lineHeightMult = if (lineHeightMult.isFinite()) lineHeightMult.coerceIn(0.8f, 2.2f) else 1.15f,
        outlineWidthPct = if (outlineWidthPct.isFinite()) outlineWidthPct.coerceIn(0f, 0.03f) else 0f,
        shadowBlurPct = if (shadowBlurPct.isFinite()) shadowBlurPct.coerceIn(0f, 0.06f) else 0.012f,
        bgCornerPct = if (bgCornerPct.isFinite()) bgCornerPct.coerceIn(0f, 0.12f) else 0.018f,
        bgPadPct = if (bgPadPct.isFinite()) bgPadPct.coerceIn(0f, 0.08f) else 0.018f,
        rotationDeg = if (rotationDeg.isFinite()) ((rotationDeg % 360f) + 360f) % 360f else 0f,
        posX = if (posX.isFinite()) posX.coerceIn(0.02f, 0.98f) else 0.5f,
        posY = if (posY.isFinite()) posY.coerceIn(0.02f, 0.98f) else 0.5f
    )
}

/**
 * Reusable text style preset (built-in or saved by the user as a watermark/signature).
 */
data class TextStylePreset(
    val id: String,
    val name: String,
    val isCustom: Boolean = false,
    val template: TextOverlayItem
)

object TextStyleCatalog {
    val builtInStyles: List<TextStylePreset> = listOf(
        TextStylePreset(
            "editorial_serif", "Editorial Serif",
            template = TextOverlayItem(
                text = "Golden Hour",
                font = StudioFontFamily.PLAYFAIR_DISPLAY,
                sizePct = 0.085f,
                colorArgb = 0xFFFFF8EEL,
                letterSpacing = 0.02f,
                shadowEnabled = true,
                shadowBlurPct = 0.015f
            )
        ),
        TextStylePreset(
            "poster_bebas", "Poster Headline",
            template = TextOverlayItem(
                text = "HORIZON",
                font = StudioFontFamily.BEBAS_NEUE,
                sizePct = 0.13f,
                colorArgb = 0xFFFFFFFFL,
                letterSpacing = 0.08f,
                shadowEnabled = true,
                shadowBlurPct = 0.018f
            )
        ),
        TextStylePreset(
            "film_date_stamp", "Date Stamp",
            template = TextOverlayItem(
                text = "22 · 12 · 26",
                font = StudioFontFamily.JETBRAINS_MONO,
                sizePct = 0.042f,
                colorArgb = 0xFFFF9A3CL,
                letterSpacing = 0.08f,
                shadowEnabled = true,
                shadowBlurPct = 0.01f,
                posX = 0.80f,
                posY = 0.90f
            )
        ),
        TextStylePreset(
            "polaroid_caption", "Print Caption",
            template = TextOverlayItem(
                text = "Sunday Afternoon",
                font = StudioFontFamily.LORA,
                sizePct = 0.048f,
                colorArgb = 0xFF262320L,
                shadowEnabled = false,
                posX = 0.50f,
                posY = 0.92f
            )
        ),
        TextStylePreset(
            "signature_script", "Signature",
            template = TextOverlayItem(
                text = "With love",
                font = StudioFontFamily.PACIFICO,
                sizePct = 0.075f,
                colorArgb = 0xFFFFFFFFL,
                shadowEnabled = true,
                shadowBlurPct = 0.016f,
                posX = 0.50f,
                posY = 0.84f
            )
        ),
        TextStylePreset(
            "clean_minimal", "Clean Minimal",
            template = TextOverlayItem(
                text = "STILLNESS",
                font = StudioFontFamily.INTER,
                sizePct = 0.044f,
                colorArgb = 0xFFFFFFFFL,
                letterSpacing = 0.24f,
                shadowEnabled = false,
                bgEnabled = false
            )
        ),
        TextStylePreset(
            "hindi_greeting", "Hindi नमस्ते",
            template = TextOverlayItem(
                text = "नमस्ते भारत",
                font = StudioFontFamily.NOTO_SANS_DEVANAGARI,
                sizePct = 0.082f,
                colorArgb = 0xFFFFE082L,
                shadowEnabled = true,
                shadowBlurPct = 0.016f,
                shadowColorArgb = 0xCC000000L
            )
        ),
        TextStylePreset(
            "dark_pill", "Dark Pill",
            template = TextOverlayItem(
                text = "Featured Shot",
                font = StudioFontFamily.SPACE_GROTESK,
                sizePct = 0.048f,
                colorArgb = 0xFFFFFFFFL,
                shadowEnabled = false,
                bgEnabled = true,
                bgColorArgb = 0xCC111116L,
                bgCornerPct = 0.05f,
                bgPadPct = 0.022f
            )
        ),
        TextStylePreset(
            "ivory_box", "Ivory Tag",
            template = TextOverlayItem(
                text = "EDITION 01",
                font = StudioFontFamily.OSWALD,
                sizePct = 0.050f,
                colorArgb = 0xFF141416L,
                letterSpacing = 0.10f,
                shadowEnabled = false,
                bgEnabled = true,
                bgColorArgb = 0xE6F6F2E9L,
                bgCornerPct = 0.01f,
                bgPadPct = 0.02f
            )
        ),
        TextStylePreset(
            "retro_outline", "Bold Outline",
            template = TextOverlayItem(
                text = "SUMMER",
                font = StudioFontFamily.BEBAS_NEUE,
                sizePct = 0.115f,
                colorArgb = 0xFFFFD166L,
                letterSpacing = 0.06f,
                outlineWidthPct = 0.008f,
                outlineColorArgb = 0xFF18181BL,
                shadowEnabled = false
            )
        ),
        TextStylePreset(
            "magazine_cover", "Magazine",
            template = TextOverlayItem(
                text = "ATELIER",
                font = StudioFontFamily.DM_SERIF_DISPLAY,
                sizePct = 0.125f,
                colorArgb = 0xFFFFFFFFL,
                letterSpacing = 0.04f,
                shadowEnabled = true,
                shadowBlurPct = 0.014f,
                posX = 0.50f,
                posY = 0.14f
            )
        ),
        TextStylePreset(
            "cinema_subtitle", "Cinema Sub",
            template = TextOverlayItem(
                text = "We stayed until the light faded.",
                font = StudioFontFamily.INTER,
                sizePct = 0.040f,
                colorArgb = 0xFFFBE9A6L,
                outlineWidthPct = 0.004f,
                outlineColorArgb = 0xCC000000L,
                shadowEnabled = true,
                shadowBlurPct = 0.01f,
                posX = 0.50f,
                posY = 0.88f
            )
        ),
        TextStylePreset(
            "mono_tech", "EXIF Badge",
            template = TextOverlayItem(
                text = "35mm · f/2.0 · 1/500s",
                font = StudioFontFamily.JETBRAINS_MONO,
                sizePct = 0.032f,
                colorArgb = 0xFFFFFFFFL,
                letterSpacing = 0.05f,
                shadowEnabled = false,
                bgEnabled = true,
                bgColorArgb = 0x99000000L,
                bgCornerPct = 0.012f,
                bgPadPct = 0.015f,
                posX = 0.50f,
                posY = 0.93f
            )
        ),
        TextStylePreset(
            "travel_condensed", "Travel Title",
            template = TextOverlayItem(
                text = "JAIPUR DIARIES",
                font = StudioFontFamily.OSWALD,
                sizePct = 0.078f,
                colorArgb = 0xFFFFFFFFL,
                letterSpacing = 0.12f,
                shadowEnabled = true,
                shadowBlurPct = 0.016f
            )
        ),
        TextStylePreset(
            "neon_cyan", "Neon Glow",
            template = TextOverlayItem(
                text = "MIDNIGHT",
                font = StudioFontFamily.SPACE_GROTESK,
                sizePct = 0.088f,
                colorArgb = 0xFF7CF7FFL,
                letterSpacing = 0.10f,
                shadowEnabled = true,
                shadowBlurPct = 0.032f,
                shadowColorArgb = 0xEE00B8D4L
            )
        ),
        TextStylePreset(
            "watermark_corner", "Watermark",
            template = TextOverlayItem(
                text = "© Studio",
                font = StudioFontFamily.INTER,
                sizePct = 0.034f,
                colorArgb = 0xFFFFFFFFL,
                opacity = 0.65f,
                align = TextHorizontalAlign.RIGHT,
                shadowEnabled = true,
                shadowBlurPct = 0.008f,
                posX = 0.84f,
                posY = 0.93f
            )
        )
    )
}

/**
 * Pure-Kotlin serializer for `TEXT_OVERLAY` items and user-saved text style presets.
 */
object TextOverlayCodec {

    fun encodeItems(items: List<TextOverlayItem>): String {
        val list = items.map { itemToMap(it.sanitized()) }
        return JsonWriter.write(list, pretty = false)
    }

    fun decodeItems(rawJson: String?): List<TextOverlayItem> {
        if (rawJson.isNullOrBlank()) return emptyList()
        val parsed = runCatching { JsonParser(rawJson).parseRoot() as? List<*> }.getOrNull() ?: return emptyList()
        return parsed.mapNotNull { entry ->
            (entry as? Map<*, *>)?.let { mapToItem(it) }
        }
    }

    fun encodeStylePresets(presets: List<TextStylePreset>): String {
        val list = presets.map { p ->
            linkedMapOf<String, Any?>(
                "id" to p.id,
                "name" to p.name,
                "isCustom" to p.isCustom,
                "template" to itemToMap(p.template.sanitized())
            )
        }
        return JsonWriter.write(list, pretty = false)
    }

    fun decodeStylePresets(rawJson: String?): List<TextStylePreset> {
        if (rawJson.isNullOrBlank()) return emptyList()
        val parsed = runCatching { JsonParser(rawJson).parseRoot() as? List<*> }.getOrNull() ?: return emptyList()
        return parsed.mapNotNull { entry ->
            val m = entry as? Map<*, *> ?: return@mapNotNull null
            val id = (m["id"] as? String)?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val name = (m["name"] as? String)?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val templateMap = m["template"] as? Map<*, *> ?: return@mapNotNull null
            val tpl = mapToItem(templateMap) ?: return@mapNotNull null
            TextStylePreset(id = id, name = name, isCustom = m["isCustom"] as? Boolean ?: true, template = tpl)
        }
    }

    fun itemsFromNode(node: EditNode?): List<TextOverlayItem> {
        if (node == null || !node.isEnabled) return emptyList()
        return decodeItems(node.stringParam(EditGraph.PARAM_TEXT_ITEMS_JSON, "[]"))
    }

    fun toNodeParameters(items: List<TextOverlayItem>): Map<String, NodeParamValue> =
        mapOf(EditGraph.PARAM_TEXT_ITEMS_JSON to NodeParamValue.StringValue(encodeItems(items)))

    private fun itemToMap(item: TextOverlayItem): Map<String, Any?> = linkedMapOf(
        "id" to item.id,
        "text" to item.text,
        "font" to item.font.name,
        "sizePct" to item.sizePct,
        "color" to FrameBorderParams.formatHexArgb(item.colorArgb),
        "opacity" to item.opacity,
        "align" to item.align.name,
        "letterSpacing" to item.letterSpacing,
        "lineHeightMult" to item.lineHeightMult,
        "outlineWidthPct" to item.outlineWidthPct,
        "outlineColor" to FrameBorderParams.formatHexArgb(item.outlineColorArgb),
        "shadowEnabled" to item.shadowEnabled,
        "shadowBlurPct" to item.shadowBlurPct,
        "shadowColor" to FrameBorderParams.formatHexArgb(item.shadowColorArgb),
        "bgEnabled" to item.bgEnabled,
        "bgColor" to FrameBorderParams.formatHexArgb(item.bgColorArgb),
        "bgCornerPct" to item.bgCornerPct,
        "bgPadPct" to item.bgPadPct,
        "rotationDeg" to item.rotationDeg,
        "posX" to item.posX,
        "posY" to item.posY
    )

    private fun mapToItem(m: Map<*, *>): TextOverlayItem? {
        val text = (m["text"] as? String) ?: return null
        fun f(k: String, d: Float): Float = (m[k] as? Number)?.toFloat()?.takeIf { it.isFinite() } ?: d
        fun c(k: String, d: Long): Long = (m[k] as? String)?.let { FrameBorderParams.parseHexArgb(it, d) } ?: d
        return TextOverlayItem(
            id = (m["id"] as? String)?.ifBlank { null } ?: "txt_${UUID.randomUUID().toString().take(8)}",
            text = text,
            font = StudioFontFamily.fromStoredName(m["font"] as? String),
            sizePct = f("sizePct", 0.065f),
            colorArgb = c("color", 0xFFFFFFFFL),
            opacity = f("opacity", 1f),
            align = TextHorizontalAlign.fromStoredName(m["align"] as? String),
            letterSpacing = f("letterSpacing", 0f),
            lineHeightMult = f("lineHeightMult", 1.15f),
            outlineWidthPct = f("outlineWidthPct", 0f),
            outlineColorArgb = c("outlineColor", 0xFF000000L),
            shadowEnabled = m["shadowEnabled"] as? Boolean ?: true,
            shadowBlurPct = f("shadowBlurPct", 0.012f),
            shadowColorArgb = c("shadowColor", 0x99000000L),
            bgEnabled = m["bgEnabled"] as? Boolean ?: false,
            bgColorArgb = c("bgColor", 0xCC111114L),
            bgCornerPct = f("bgCornerPct", 0.018f),
            bgPadPct = f("bgPadPct", 0.018f),
            rotationDeg = f("rotationDeg", 0f),
            posX = f("posX", 0.5f),
            posY = f("posY", 0.5f)
        ).sanitized()
    }
}
