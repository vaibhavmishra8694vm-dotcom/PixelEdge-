package com.example.core.imaging

import com.example.core.graph.EditGraph
import com.example.core.graph.EditNode
import com.example.core.graph.NodeParamValue
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Procedural border/frame families covering solid, line, double line, rounded, shadow,
 * polaroid, instant film, film strip with sprocket holes, cinema letterbox bars,
 * stamp perforation, vintage deckle edge, gradient, and blurred photo background.
 */
enum class FrameStyle(
    val displayName: String,
    val defaultBorderPct: Float,
    val defaultCornerPct: Float,
    val defaultPrimaryArgb: Long,
    val defaultSecondaryArgb: Long,
    val bottomExtraRatio: Float = 0f,
    val hasSprocketHoles: Boolean = false,
    val hasStampPerforation: Boolean = false,
    val hasDeckleEdge: Boolean = false,
    val hasShadow: Boolean = false,
    val isGradient: Boolean = false,
    val isBlurredBackground: Boolean = false,
    val isLetterbox: Boolean = false,
    val innerLineMode: InnerLineMode = InnerLineMode.NONE
) {
    SOLID_WHITE(
        displayName = "Gallery White",
        defaultBorderPct = 0.06f,
        defaultCornerPct = 0f,
        defaultPrimaryArgb = 0xFFFFFFFFL,
        defaultSecondaryArgb = 0xFFE6E6E6L
    ),
    SOLID_BLACK(
        displayName = "Obsidian Matte",
        defaultBorderPct = 0.06f,
        defaultCornerPct = 0f,
        defaultPrimaryArgb = 0xFF101012L,
        defaultSecondaryArgb = 0xFF28282DL
    ),
    THIN_LINE(
        displayName = "Fine Line",
        defaultBorderPct = 0.05f,
        defaultCornerPct = 0f,
        defaultPrimaryArgb = 0xFFFAFAFAL,
        defaultSecondaryArgb = 0xFF2A2A2CL,
        innerLineMode = InnerLineMode.THIN
    ),
    THICK_BORDER(
        displayName = "Exhibition Thick",
        defaultBorderPct = 0.12f,
        defaultCornerPct = 0f,
        defaultPrimaryArgb = 0xFFF4F1EAL,
        defaultSecondaryArgb = 0xFFCFC8BCL
    ),
    DOUBLE_LINE(
        displayName = "Double Keyline",
        defaultBorderPct = 0.08f,
        defaultCornerPct = 0f,
        defaultPrimaryArgb = 0xFFF8F6F1L,
        defaultSecondaryArgb = 0xFF1F1F22L,
        innerLineMode = InnerLineMode.DOUBLE
    ),
    ROUNDED(
        displayName = "Soft Rounded",
        defaultBorderPct = 0.05f,
        defaultCornerPct = 0.06f,
        defaultPrimaryArgb = 0xFFFFFFFFL,
        defaultSecondaryArgb = 0xFFE2E2E6L
    ),
    ROUNDED_SHADOW(
        displayName = "Floating Card",
        defaultBorderPct = 0.08f,
        defaultCornerPct = 0.05f,
        defaultPrimaryArgb = 0xFFF5F5F7L,
        defaultSecondaryArgb = 0xFF1A1A1EL,
        hasShadow = true
    ),
    POLAROID_CLASSIC(
        displayName = "Instant Classic",
        defaultBorderPct = 0.06f,
        defaultCornerPct = 0.008f,
        defaultPrimaryArgb = 0xFFFDFCF9L,
        defaultSecondaryArgb = 0xFFD9D6CEL,
        bottomExtraRatio = 0.18f,
        hasShadow = true
    ),
    POLAROID_CREAM(
        displayName = "Vintage Print",
        defaultBorderPct = 0.065f,
        defaultCornerPct = 0.01f,
        defaultPrimaryArgb = 0xFFF2E8D5L,
        defaultSecondaryArgb = 0xFFC5B49BL,
        bottomExtraRatio = 0.20f,
        hasShadow = true
    ),
    INSTANT_WIDE(
        displayName = "Wide Instant",
        defaultBorderPct = 0.055f,
        defaultCornerPct = 0.012f,
        defaultPrimaryArgb = 0xFFFAF9F6L,
        defaultSecondaryArgb = 0xFFCCC8C0L,
        bottomExtraRatio = 0.12f,
        hasShadow = true
    ),
    INSTANT_MINI(
        displayName = "Mini Instant",
        defaultBorderPct = 0.075f,
        defaultCornerPct = 0.015f,
        defaultPrimaryArgb = 0xFFF6F6F4L,
        defaultSecondaryArgb = 0xFFCBCBC6L,
        bottomExtraRatio = 0.22f,
        hasShadow = true
    ),
    FILM_STRIP_35MM(
        displayName = "35mm Strip",
        defaultBorderPct = 0.09f,
        defaultCornerPct = 0.01f,
        defaultPrimaryArgb = 0xFF121214L,
        defaultSecondaryArgb = 0xFFEAEAECL,
        hasSprocketHoles = true
    ),
    FILM_STRIP_WARM(
        displayName = "Cinema Stock",
        defaultBorderPct = 0.09f,
        defaultCornerPct = 0.01f,
        defaultPrimaryArgb = 0xFF1E1713L,
        defaultSecondaryArgb = 0xFFE7C79CL,
        hasSprocketHoles = true
    ),
    CINEMA_LETTERBOX(
        displayName = "Letterbox",
        defaultBorderPct = 0.11f,
        defaultCornerPct = 0f,
        defaultPrimaryArgb = 0xFF000000L,
        defaultSecondaryArgb = 0xFF1A1A1AL,
        isLetterbox = true
    ),
    CINEMA_SCOPE(
        displayName = "Anamorphic Bar",
        defaultBorderPct = 0.16f,
        defaultCornerPct = 0f,
        defaultPrimaryArgb = 0xFF08080AL,
        defaultSecondaryArgb = 0xFF202026L,
        isLetterbox = true
    ),
    STAMP_PERFORATED(
        displayName = "Postage Stamp",
        defaultBorderPct = 0.09f,
        defaultCornerPct = 0f,
        defaultPrimaryArgb = 0xFFFCFBF7L,
        defaultSecondaryArgb = 0xFFD0CCC2L,
        hasStampPerforation = true,
        innerLineMode = InnerLineMode.THIN
    ),
    STAMP_VINTAGE(
        displayName = "Air Mail",
        defaultBorderPct = 0.09f,
        defaultCornerPct = 0f,
        defaultPrimaryArgb = 0xFFF3ECDDL,
        defaultSecondaryArgb = 0xFF9F4A3AL,
        hasStampPerforation = true,
        innerLineMode = InnerLineMode.DOUBLE
    ),
    VINTAGE_DECKLE(
        displayName = "Deckle Edge",
        defaultBorderPct = 0.085f,
        defaultCornerPct = 0f,
        defaultPrimaryArgb = 0xFFF7F2E8L,
        defaultSecondaryArgb = 0xFFCCC3B3L,
        hasDeckleEdge = true
    ),
    VINTAGE_CREAM_DECKLE(
        displayName = "Cotton Rag",
        defaultBorderPct = 0.10f,
        defaultCornerPct = 0f,
        defaultPrimaryArgb = 0xFFEDE2CCL,
        defaultSecondaryArgb = 0xFFBBA98EL,
        hasDeckleEdge = true,
        innerLineMode = InnerLineMode.THIN
    ),
    GRADIENT_SUNSET(
        displayName = "Sunset Fade",
        defaultBorderPct = 0.08f,
        defaultCornerPct = 0.03f,
        defaultPrimaryArgb = 0xFFF48C67L,
        defaultSecondaryArgb = 0xFF4B285EL,
        isGradient = true,
        hasShadow = true
    ),
    GRADIENT_AURORA(
        displayName = "Aurora Glow",
        defaultBorderPct = 0.08f,
        defaultCornerPct = 0.03f,
        defaultPrimaryArgb = 0xFF2EC4B6L,
        defaultSecondaryArgb = 0xFF2B3A67L,
        isGradient = true,
        hasShadow = true
    ),
    BLURRED_BG(
        displayName = "Blurred Backdrop",
        defaultBorderPct = 0.09f,
        defaultCornerPct = 0.035f,
        defaultPrimaryArgb = 0xFF1A1A1EL,
        defaultSecondaryArgb = 0xFF33333AL,
        hasShadow = true,
        isBlurredBackground = true
    );

    companion object {
        fun fromStoredName(raw: String?): FrameStyle =
            entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: SOLID_WHITE
    }
}

enum class InnerLineMode {
    NONE,
    THIN,
    DOUBLE
}

/**
 * Output canvas aspect ratio presets for framed photos.
 */
enum class FrameAspectRatio(
    val displayName: String,
    val widthRatio: Int,
    val heightRatio: Int
) {
    ORIGINAL("Original", 0, 0),
    RATIO_1_1("1:1", 1, 1),
    RATIO_4_5("4:5", 4, 5),
    RATIO_9_16("9:16", 9, 16),
    RATIO_16_9("16:9", 16, 9);

    val hasFixedRatio: Boolean
        get() = widthRatio > 0 && heightRatio > 0

    companion object {
        fun fromStoredName(raw: String?): FrameAspectRatio =
            entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: ORIGINAL
    }
}

/**
 * Resolution-independent parameters for the global `FRAME_BORDER` overlay node.
 * All sizes are expressed as fractions of the photo's short edge so preview and full-res
 * exports match exactly at any resolution.
 */
data class FrameBorderParams(
    val enabled: Boolean = false,
    val style: FrameStyle = FrameStyle.SOLID_WHITE,
    val borderSizePct: Float = 0.06f,
    val paddingPct: Float = 0f,
    val cornerRadiusPct: Float = 0f,
    val primaryColorArgb: Long = 0xFFFFFFFFL,
    val secondaryColorArgb: Long = 0xFFE6E6E6L,
    val aspectRatio: FrameAspectRatio = FrameAspectRatio.ORIGINAL
) {
    fun sanitized(): FrameBorderParams = copy(
        borderSizePct = if (borderSizePct.isFinite()) borderSizePct.coerceIn(0f, MAX_BORDER_PCT) else 0.06f,
        paddingPct = if (paddingPct.isFinite()) paddingPct.coerceIn(0f, MAX_PADDING_PCT) else 0f,
        cornerRadiusPct = if (cornerRadiusPct.isFinite()) cornerRadiusPct.coerceIn(0f, MAX_CORNER_PCT) else 0f
    )

    fun isNeutral(): Boolean {
        if (!enabled) return true
        val clean = sanitized()
        return clean.borderSizePct <= 0.0005f &&
            clean.paddingPct <= 0.0005f &&
            clean.cornerRadiusPct <= 0.0005f &&
            !clean.aspectRatio.hasFixedRatio &&
            !clean.style.isLetterbox
    }

    fun toParameters(): Map<String, NodeParamValue> {
        val clean = sanitized()
        return linkedMapOf(
            EditGraph.PARAM_FRAME_ENABLED to NodeParamValue.BoolValue(clean.enabled),
            EditGraph.PARAM_FRAME_STYLE to NodeParamValue.StringValue(clean.style.name),
            EditGraph.PARAM_FRAME_BORDER_PCT to NodeParamValue.FloatValue(clean.borderSizePct),
            EditGraph.PARAM_FRAME_PADDING_PCT to NodeParamValue.FloatValue(clean.paddingPct),
            EditGraph.PARAM_FRAME_CORNER_PCT to NodeParamValue.FloatValue(clean.cornerRadiusPct),
            EditGraph.PARAM_FRAME_PRIMARY_COLOR to NodeParamValue.StringValue(formatHexArgb(clean.primaryColorArgb)),
            EditGraph.PARAM_FRAME_SECONDARY_COLOR to NodeParamValue.StringValue(formatHexArgb(clean.secondaryColorArgb)),
            EditGraph.PARAM_FRAME_ASPECT_RATIO to NodeParamValue.StringValue(clean.aspectRatio.name)
        )
    }

    companion object {
        const val MAX_BORDER_PCT = 0.25f
        const val MAX_PADDING_PCT = 0.20f
        const val MAX_CORNER_PCT = 0.16f

        fun fromNode(node: EditNode?): FrameBorderParams {
            if (node == null) return FrameBorderParams()
            val style = FrameStyle.fromStoredName(node.stringParam(EditGraph.PARAM_FRAME_STYLE, FrameStyle.SOLID_WHITE.name))
            return FrameBorderParams(
                enabled = node.boolParam(EditGraph.PARAM_FRAME_ENABLED, false),
                style = style,
                borderSizePct = node.floatParam(EditGraph.PARAM_FRAME_BORDER_PCT, style.defaultBorderPct),
                paddingPct = node.floatParam(EditGraph.PARAM_FRAME_PADDING_PCT, 0f),
                cornerRadiusPct = node.floatParam(EditGraph.PARAM_FRAME_CORNER_PCT, style.defaultCornerPct),
                primaryColorArgb = parseHexArgb(node.stringParam(EditGraph.PARAM_FRAME_PRIMARY_COLOR), style.defaultPrimaryArgb),
                secondaryColorArgb = parseHexArgb(node.stringParam(EditGraph.PARAM_FRAME_SECONDARY_COLOR), style.defaultSecondaryArgb),
                aspectRatio = FrameAspectRatio.fromStoredName(node.stringParam(EditGraph.PARAM_FRAME_ASPECT_RATIO))
            ).sanitized()
        }

        fun formatHexArgb(argb: Long): String =
            String.format("#%08X", argb and 0xFFFFFFFFL)

        fun parseHexArgb(raw: String, fallback: Long): Long {
            val trimmed = raw.trim().removePrefix("#")
            if (trimmed.isEmpty()) return fallback
            return runCatching {
                val parsed = trimmed.toLong(16)
                if (trimmed.length <= 6) (0xFF000000L or parsed) else parsed
            }.getOrDefault(fallback)
        }
    }
}

/**
 * Deterministic pixel layout for a framed photo inside its final output canvas.
 */
data class FrameLayout(
    val canvasWidth: Int,
    val canvasHeight: Int,
    val photoLeft: Int,
    val photoTop: Int,
    val photoWidth: Int,
    val photoHeight: Int,
    val cornerRadiusPx: Float,
    val borderPx: Float,
    val bottomExtraPx: Float,
    val isActive: Boolean
) {
    val photoRight: Int get() = photoLeft + photoWidth
    val photoBottom: Int get() = photoTop + photoHeight
}

/**
 * Pure-Kotlin geometry engine for [FrameBorderParams]. Shared identically by preview,
 * export sheet sizing, JPEG/PNG/WebP export, 16-bit TIFF export, and batch export.
 */
object FrameBorderLayoutEngine {

    fun computeLayout(
        photoWidth: Int,
        photoHeight: Int,
        params: FrameBorderParams
    ): FrameLayout {
        val pw = photoWidth.coerceAtLeast(1)
        val ph = photoHeight.coerceAtLeast(1)
        val clean = params.sanitized()
        if (clean.isNeutral()) {
            return FrameLayout(
                canvasWidth = pw,
                canvasHeight = ph,
                photoLeft = 0,
                photoTop = 0,
                photoWidth = pw,
                photoHeight = ph,
                cornerRadiusPx = 0f,
                borderPx = 0f,
                bottomExtraPx = 0f,
                isActive = false
            )
        }

        val shortEdge = max(1, minOf(pw, ph)).toFloat()
        val borderPx = (shortEdge * (clean.borderSizePct + clean.paddingPct)).roundToInt().toFloat()
        val cornerPx = (shortEdge * clean.cornerRadiusPct).coerceAtMost(shortEdge * 0.45f)

        // Letterbox bars overlay top & bottom inside the canvas without widening horizontally
        if (clean.style.isLetterbox && !clean.aspectRatio.hasFixedRatio) {
            return FrameLayout(
                canvasWidth = pw,
                canvasHeight = ph,
                photoLeft = 0,
                photoTop = 0,
                photoWidth = pw,
                photoHeight = ph,
                cornerRadiusPx = cornerPx,
                borderPx = borderPx,
                bottomExtraPx = 0f,
                isActive = true
            )
        }

        val bottomExtraPx = (shortEdge * clean.style.bottomExtraRatio).roundToInt().toFloat()
        val sidePad = borderPx.roundToInt()
        val topPad = borderPx.roundToInt()
        val bottomPad = (borderPx + bottomExtraPx).roundToInt()

        var canvasW = (pw + sidePad * 2).coerceAtLeast(pw)
        var canvasH = (ph + topPad + bottomPad).coerceAtLeast(ph)

        if (clean.aspectRatio.hasFixedRatio) {
            val targetRatio = clean.aspectRatio.widthRatio.toFloat() / clean.aspectRatio.heightRatio.toFloat()
            val curRatio = canvasW.toFloat() / canvasH.toFloat()
            if (curRatio < targetRatio) {
                canvasW = (canvasH * targetRatio).roundToInt().coerceAtLeast(canvasW)
            } else if (curRatio > targetRatio) {
                canvasH = (canvasW / targetRatio).roundToInt().coerceAtLeast(canvasH)
            }
        }

        val freeH = (canvasH - ph - bottomExtraPx.roundToInt()).coerceAtLeast(0)
        val photoLeft = ((canvasW - pw) / 2f).roundToInt().coerceAtLeast(0)
        val photoTop = (freeH / 2f).roundToInt().coerceAtLeast(0)

        return FrameLayout(
            canvasWidth = canvasW.coerceAtLeast(1),
            canvasHeight = canvasH.coerceAtLeast(1),
            photoLeft = photoLeft,
            photoTop = photoTop,
            photoWidth = pw,
            photoHeight = ph,
            cornerRadiusPx = cornerPx,
            borderPx = borderPx,
            bottomExtraPx = bottomExtraPx,
            isActive = true
        )
    }

    fun computeOutputDimensions(
        photoWidth: Int,
        photoHeight: Int,
        params: FrameBorderParams
    ): Pair<Int, Int> {
        val layout = computeLayout(photoWidth, photoHeight, params)
        return layout.canvasWidth to layout.canvasHeight
    }

    /**
     * Pure-Kotlin deterministic check returning whether a global pixel `(x, y)` lies inside
     * the rounded photo window or on the frame background. Used for both tile-boundary tests
     * and headless pixel verification.
     */
    fun isInsidePhotoMask(x: Float, y: Float, layout: FrameLayout): Boolean {
        val left = layout.photoLeft.toFloat()
        val top = layout.photoTop.toFloat()
        val right = layout.photoRight.toFloat()
        val bottom = layout.photoBottom.toFloat()
        if (x < left || x >= right || y < top || y >= bottom) return false
        val r = layout.cornerRadiusPx
        if (r <= 0.5f) return true

        val cx = when {
            x < left + r -> left + r
            x > right - r -> right - r
            else -> x
        }
        val cy = when {
            y < top + r -> top + r
            y > bottom - r -> bottom - r
            else -> y
        }
        val dx = x - cx
        val dy = y - cy
        return (dx * dx + dy * dy) <= (r * r)
    }
}
