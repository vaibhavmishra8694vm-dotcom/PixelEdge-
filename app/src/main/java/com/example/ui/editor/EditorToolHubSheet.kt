package com.example.ui.editor

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ShowChart
import androidx.compose.material.icons.rounded.Adjust
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.AutoFixHigh
import androidx.compose.material.icons.rounded.BlurOn
import androidx.compose.material.icons.rounded.Brightness7
import androidx.compose.material.icons.rounded.Brush
import androidx.compose.material.icons.rounded.BurstMode
import androidx.compose.material.icons.rounded.Camera
import androidx.compose.material.icons.rounded.CenterFocusStrong
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ColorLens
import androidx.compose.material.icons.rounded.Contrast
import androidx.compose.material.icons.rounded.Crop
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.Deblur
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Face
import androidx.compose.material.icons.rounded.FilterBAndW
import androidx.compose.material.icons.rounded.FilterFrames
import androidx.compose.material.icons.rounded.FilterNone
import androidx.compose.material.icons.rounded.FilterVintage
import androidx.compose.material.icons.rounded.Flare
import androidx.compose.material.icons.rounded.Grain
import androidx.compose.material.icons.rounded.HdrStrong
import androidx.compose.material.icons.rounded.Healing
import androidx.compose.material.icons.rounded.InvertColors
import androidx.compose.material.icons.rounded.LensBlur
import androidx.compose.material.icons.rounded.MotionPhotosOn
import androidx.compose.material.icons.rounded.OpenInFull
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.TextFields
import androidx.compose.material.icons.rounded.Texture
import androidx.compose.material.icons.rounded.TheaterComedy
import androidx.compose.material.icons.rounded.Transform
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Vignette
import androidx.compose.material.icons.rounded.WbCloudy
import androidx.compose.material.icons.rounded.WbSunny
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.core.graph.EditGraph
import com.example.core.graph.EditLayer
import com.example.core.graph.EditNode
import com.example.core.graph.EditNodeKind
import com.example.ui.theme.LocalStudioColors
import com.example.ui.theme.MonoBadgeStyle
import java.util.Locale

enum class ToolHubCategory(val label: String) {
    ALL("ALL"),
    REFINE("REFINE"),
    FIX("FIX"),
    STYLE("STYLE")
}

/**
 * Unique identifier for every individual Snapseed-style tool tile.
 * Allows split tiles (Crop / Perspective, Chromatic Aberration / Optics) to share
 * a single underlying [EditNodeKind] without colliding in grids, tests, or pinned strips.
 */
enum class StudioToolId(val defaultNodeKind: EditNodeKind) {
    TUNE_IMAGE(EditNodeKind.EXPOSURE_TONE),
    DETAILS(EditNodeKind.SHARPEN_DETAIL),
    DEHAZE(EditNodeKind.DEHAZE),
    TONAL_CONTRAST(EditNodeKind.TONAL_CONTRAST),
    CURVES(EditNodeKind.CURVE),
    WHITE_BALANCE(EditNodeKind.WHITE_BALANCE),
    COLOUR(EditNodeKind.COLOUR),
    COLOUR_GRADE(EditNodeKind.COLOR_GRADE_LUT),
    HSL_COLOR(EditNodeKind.HSL_MIXER),
    LENS_BLUR(EditNodeKind.LENS_BLUR),
    VIGNETTE(EditNodeKind.VIGNETTE_OPTICS),
    SELECTIVE(EditNodeKind.SELECTIVE_POINTS),
    BRUSH(EditNodeKind.BRUSH_ADJUST),
    HEALING(EditNodeKind.HEAL_RETOUCH),
    PORTRAIT(EditNodeKind.PORTRAIT_RETOUCH),
    CROP(EditNodeKind.CROP_TRANSFORM),
    PERSPECTIVE(EditNodeKind.CROP_TRANSFORM),
    DENOISE(EditNodeKind.NOISE_REDUCTION),
    GRAINY_FILM(EditNodeKind.FILM_GRAIN),
    BLOOM(EditNodeKind.BLOOM_GLOW),
    HALATION(EditNodeKind.HALATION),
    CHROMATIC_ABERRATION(EditNodeKind.CHROMATIC_ABERRATION),
    OPTICS(EditNodeKind.CHROMATIC_ABERRATION),
    MOTION_BLUR(EditNodeKind.MOTION_BLUR),
    GLAMOUR_GLOW(EditNodeKind.GLAMOUR_GLOW),
    VINTAGE(EditNodeKind.VINTAGE),
    BLACK_AND_WHITE(EditNodeKind.BLACK_WHITE),
    FRAMES(EditNodeKind.FRAME_BORDER),
    TEXT(EditNodeKind.TEXT_OVERLAY),
    RETROLUX(EditNodeKind.RETRO_LUX),
    DRAMA(EditNodeKind.DRAMA),
    NOIR(EditNodeKind.NOIR),
    GRUNGE(EditNodeKind.GRUNGE),
    HDR_SCAPE(EditNodeKind.HDR_SCAPE),
    DOUBLE_EXPOSURE(EditNodeKind.DOUBLE_EXPOSURE),
    EXPAND(EditNodeKind.CANVAS_EXPAND),
    RESTORE(EditNodeKind.AI_RESTORE)
}

data class StudioToolDescriptor(
    val id: StudioToolId,
    val kind: EditNodeKind,
    val labelRes: Int,
    val title: String,
    val subtitle: String,
    val keywords: String,
    val categories: Set<ToolHubCategory>,
    val isHidden: Boolean = false
)

/**
 * Pure Kotlin catalog of all Snapseed-style PixelEdge tool tiles in exact display order.
 * Portrait is registered as a hidden placeholder until Part 2.
 */
object StudioToolCatalog {

    val allCatalogEntries: List<StudioToolDescriptor> = listOf(
        StudioToolDescriptor(
            id = StudioToolId.TUNE_IMAGE,
            kind = EditNodeKind.EXPOSURE_TONE,
            labelRes = R.string.tool_label_tune_image,
            title = "Tune Image",
            subtitle = "EV, Contrast, Whites",
            keywords = "exposure contrast highlights shadows whites blacks tone brightness tune",
            categories = setOf(ToolHubCategory.ALL, ToolHubCategory.REFINE, ToolHubCategory.FIX)
        ),
        StudioToolDescriptor(
            id = StudioToolId.DETAILS,
            kind = EditNodeKind.SHARPEN_DETAIL,
            labelRes = R.string.tool_label_details,
            title = "Details",
            subtitle = "Structure, Sharpen, Clarity",
            keywords = "detail details clarity structure sharpen sharpening radius halo micro contrast texture",
            categories = setOf(ToolHubCategory.ALL, ToolHubCategory.FIX, ToolHubCategory.REFINE)
        ),
        StudioToolDescriptor(
            id = StudioToolId.DEHAZE,
            kind = EditNodeKind.DEHAZE,
            labelRes = R.string.tool_label_dehaze,
            title = "Dehaze",
            subtitle = "Atmospheric Clarity",
            keywords = "dehaze haze fog mist clarity contrast atmosphere sky",
            categories = setOf(ToolHubCategory.ALL, ToolHubCategory.FIX, ToolHubCategory.REFINE)
        ),
        StudioToolDescriptor(
            id = StudioToolId.TONAL_CONTRAST,
            kind = EditNodeKind.TONAL_CONTRAST,
            labelRes = R.string.tool_label_tonal_contrast,
            title = "Tonal Contrast",
            subtitle = "High, Mid, Low Tones",
            keywords = "tonal contrast local bands high mid low tones protect shadows highlights",
            categories = setOf(ToolHubCategory.ALL, ToolHubCategory.REFINE)
        ),
        StudioToolDescriptor(
            id = StudioToolId.CURVES,
            kind = EditNodeKind.CURVE,
            labelRes = R.string.tool_label_curves,
            title = "Curves",
            subtitle = "RGB Spline & Levels",
            keywords = "curves spline levels gamma luma rgb histogram black white point",
            categories = setOf(ToolHubCategory.ALL, ToolHubCategory.REFINE)
        ),
        StudioToolDescriptor(
            id = StudioToolId.WHITE_BALANCE,
            kind = EditNodeKind.WHITE_BALANCE,
            labelRes = R.string.tool_label_white_balance,
            title = "White Balance",
            subtitle = "Temp & Tint",
            keywords = "white balance temperature tint warm cool wb gray world",
            categories = setOf(ToolHubCategory.ALL, ToolHubCategory.FIX)
        ),
        StudioToolDescriptor(
            id = StudioToolId.COLOUR,
            kind = EditNodeKind.COLOUR,
            labelRes = R.string.tool_label_colour,
            title = "Colour",
            subtitle = "Sat, Vibrance, Warmth",
            keywords = "colour color saturation vibrance warmth vivid muted",
            categories = setOf(ToolHubCategory.ALL, ToolHubCategory.REFINE)
        ),
        StudioToolDescriptor(
            id = StudioToolId.COLOUR_GRADE,
            kind = EditNodeKind.COLOR_GRADE_LUT,
            labelRes = R.string.tool_label_colour_grade,
            title = "Colour Grade",
            subtitle = "3-Way Color Wheels",
            keywords = "colour color wheels grading shadows midtones highlights split tone balance",
            categories = setOf(ToolHubCategory.ALL, ToolHubCategory.STYLE)
        ),
        StudioToolDescriptor(
            id = StudioToolId.HSL_COLOR,
            kind = EditNodeKind.HSL_MIXER,
            labelRes = R.string.tool_label_hsl_color,
            title = "HSL Color",
            subtitle = "8-Band Selective",
            keywords = "hsl hue saturation luminance selective color red orange yellow green aqua blue purple magenta",
            categories = setOf(ToolHubCategory.ALL, ToolHubCategory.REFINE, ToolHubCategory.STYLE)
        ),
        StudioToolDescriptor(
            id = StudioToolId.LENS_BLUR,
            kind = EditNodeKind.LENS_BLUR,
            labelRes = R.string.tool_label_lens_blur,
            title = "Lens Blur",
            subtitle = "Bokeh & Focus",
            keywords = "lens blur bokeh depth of field dof tilt shift radial linear hexagon aperture",
            categories = setOf(ToolHubCategory.ALL, ToolHubCategory.STYLE, ToolHubCategory.REFINE)
        ),
        StudioToolDescriptor(
            id = StudioToolId.VIGNETTE,
            kind = EditNodeKind.VIGNETTE_OPTICS,
            labelRes = R.string.tool_label_vignette,
            title = "Vignette",
            subtitle = "Optical Falloff",
            keywords = "vignette optics edge darken spotlight frame midpoint roundness feather highlight",
            categories = setOf(ToolHubCategory.ALL, ToolHubCategory.STYLE)
        ),
        StudioToolDescriptor(
            id = StudioToolId.SELECTIVE,
            kind = EditNodeKind.SELECTIVE_POINTS,
            labelRes = R.string.tool_label_selective,
            title = "Selective",
            subtitle = "U-Point Local Pins",
            keywords = "selective u-point control point local adjustment pin brightness contrast saturation structure warmth",
            categories = setOf(ToolHubCategory.ALL, ToolHubCategory.REFINE)
        ),
        StudioToolDescriptor(
            id = StudioToolId.BRUSH,
            kind = EditNodeKind.BRUSH_ADJUST,
            labelRes = R.string.tool_label_brush,
            title = "Brush",
            subtitle = "Dodge, Burn & Local",
            keywords = "brush paint local dodge burn exposure temperature saturation eraser stroke",
            categories = setOf(ToolHubCategory.ALL, ToolHubCategory.REFINE)
        ),
        StudioToolDescriptor(
            id = StudioToolId.HEALING,
            kind = EditNodeKind.HEAL_RETOUCH,
            labelRes = R.string.tool_label_healing,
            title = "Healing",
            subtitle = "Spot & Patch Retouch",
            keywords = "heal healing spot blemish dust remove clone stamp patch retouch skin repair",
            categories = setOf(ToolHubCategory.ALL, ToolHubCategory.FIX)
        ),
        StudioToolDescriptor(
            id = StudioToolId.PORTRAIT,
            kind = EditNodeKind.PORTRAIT_RETOUCH,
            labelRes = R.string.tool_label_portrait,
            title = "Portrait",
            subtitle = "Skin, Eyes, Teeth & Light",
            keywords = "portrait face skin smooth eyes brighten teeth whiten light glow tone",
            categories = setOf(ToolHubCategory.ALL, ToolHubCategory.STYLE, ToolHubCategory.REFINE),
            isHidden = false
        ),
        StudioToolDescriptor(
            id = StudioToolId.CROP,
            kind = EditNodeKind.CROP_TRANSFORM,
            labelRes = R.string.tool_label_crop,
            title = "Crop",
            subtitle = "Frame, Rotate, Flip",
            keywords = "crop aspect ratio rotate flip straighten framing",
            categories = setOf(ToolHubCategory.ALL, ToolHubCategory.FIX)
        ),
        StudioToolDescriptor(
            id = StudioToolId.PERSPECTIVE,
            kind = EditNodeKind.CROP_TRANSFORM,
            labelRes = R.string.tool_label_perspective,
            title = "Perspective",
            subtitle = "Tilt, Scale, Distortion",
            keywords = "perspective keystone vertical horizontal rotate scale tilt lens distortion geometry",
            categories = setOf(ToolHubCategory.ALL, ToolHubCategory.FIX, ToolHubCategory.REFINE)
        ),
        StudioToolDescriptor(
            id = StudioToolId.DENOISE,
            kind = EditNodeKind.NOISE_REDUCTION,
            labelRes = R.string.tool_label_denoise,
            title = "Denoise",
            subtitle = "Luma & Chroma NR",
            keywords = "denoise noise reduction luminance chroma nr smooth clean iso",
            categories = setOf(ToolHubCategory.ALL, ToolHubCategory.FIX, ToolHubCategory.REFINE)
        ),
        StudioToolDescriptor(
            id = StudioToolId.GRAINY_FILM,
            kind = EditNodeKind.FILM_GRAIN,
            labelRes = R.string.tool_label_grainy_film,
            title = "Film Look",
            subtitle = "12 Film Stocks & Grain",
            keywords = "film look grain texture analog silver halide roughness noise seed stock",
            categories = setOf(ToolHubCategory.ALL, ToolHubCategory.STYLE)
        ),
        StudioToolDescriptor(
            id = StudioToolId.BLOOM,
            kind = EditNodeKind.BLOOM_GLOW,
            labelRes = R.string.tool_label_bloom,
            title = "Bloom",
            subtitle = "Highlight Bloom",
            keywords = "bloom highlight glow diffusion mist soft",
            categories = setOf(ToolHubCategory.ALL, ToolHubCategory.STYLE)
        ),
        StudioToolDescriptor(
            id = StudioToolId.HALATION,
            kind = EditNodeKind.HALATION,
            labelRes = R.string.tool_label_halation,
            title = "Halation",
            subtitle = "Analog Film Glow",
            keywords = "halation analog film red glow backlight cinema",
            categories = setOf(ToolHubCategory.ALL, ToolHubCategory.STYLE)
        ),
        StudioToolDescriptor(
            id = StudioToolId.CHROMATIC_ABERRATION,
            kind = EditNodeKind.CHROMATIC_ABERRATION,
            labelRes = R.string.tool_label_chromatic_aberration,
            title = "Chromatic Aberration",
            subtitle = "Auto & Manual Fringe",
            keywords = "chromatic aberration ca fringe purple green red cyan blue yellow defringe",
            categories = setOf(ToolHubCategory.ALL, ToolHubCategory.FIX)
        ),
        StudioToolDescriptor(
            id = StudioToolId.OPTICS,
            kind = EditNodeKind.CHROMATIC_ABERRATION,
            labelRes = R.string.tool_label_optics,
            title = "Optics",
            subtitle = "Lens Profile & Distortion",
            keywords = "optics lens correction profile dng distortion vignetting barrel pincushion",
            categories = setOf(ToolHubCategory.ALL, ToolHubCategory.FIX, ToolHubCategory.REFINE)
        ),
        StudioToolDescriptor(
            id = StudioToolId.MOTION_BLUR,
            kind = EditNodeKind.MOTION_BLUR,
            labelRes = R.string.tool_label_motion_blur,
            title = "Motion Blur",
            subtitle = "Speed & Spin",
            keywords = "motion blur speed pan spin zoom radial directional action movement",
            categories = setOf(ToolHubCategory.ALL, ToolHubCategory.STYLE)
        ),
        StudioToolDescriptor(
            id = StudioToolId.GLAMOUR_GLOW,
            kind = EditNodeKind.GLAMOUR_GLOW,
            labelRes = R.string.tool_label_glamour_glow,
            title = "Soft Glow",
            subtitle = "Soft Linear Diffusion",
            keywords = "soft glow dreamy diffusion warmth portrait light",
            categories = setOf(ToolHubCategory.ALL, ToolHubCategory.STYLE)
        ),
        StudioToolDescriptor(
            id = StudioToolId.VINTAGE,
            kind = EditNodeKind.VINTAGE,
            labelRes = R.string.tool_label_vintage,
            title = "Vintage",
            subtitle = "10 Retro Color Styles",
            keywords = "vintage retro faded warm nostalgic vignette soft focus",
            categories = setOf(ToolHubCategory.ALL, ToolHubCategory.STYLE)
        ),
        StudioToolDescriptor(
            id = StudioToolId.BLACK_AND_WHITE,
            kind = EditNodeKind.BLACK_WHITE,
            labelRes = R.string.tool_label_black_and_white,
            title = "Black and White",
            subtitle = "8 Channel-Mixer Filters",
            keywords = "black and white bw monochrome grayscale channel mixer red yellow green blue filter grain",
            categories = setOf(ToolHubCategory.ALL, ToolHubCategory.STYLE)
        ),
        StudioToolDescriptor(
            id = StudioToolId.FRAMES,
            kind = EditNodeKind.FRAME_BORDER,
            labelRes = R.string.tool_label_frames,
            title = "Frames",
            subtitle = "Borders & Ratios",
            keywords = "frame border instant film strip letterbox cinema mat aspect ratio rounded",
            categories = setOf(ToolHubCategory.ALL, ToolHubCategory.STYLE)
        ),
        StudioToolDescriptor(
            id = StudioToolId.TEXT,
            kind = EditNodeKind.TEXT_OVERLAY,
            labelRes = R.string.tool_label_text,
            title = "Text",
            subtitle = "Fonts & Styles",
            keywords = "text typography font caption watermark signature title hindi devanagari label overlay",
            categories = setOf(ToolHubCategory.ALL, ToolHubCategory.STYLE)
        ),
        StudioToolDescriptor(
            id = StudioToolId.RETROLUX,
            kind = EditNodeKind.RETRO_LUX,
            labelRes = R.string.tool_label_retrolux,
            title = "Retro Light",
            subtitle = "Light Leaks & Scratches",
            keywords = "retro light leak scratches randomize seed vintage film",
            categories = setOf(ToolHubCategory.ALL, ToolHubCategory.STYLE)
        ),
        StudioToolDescriptor(
            id = StudioToolId.DRAMA,
            kind = EditNodeKind.DRAMA,
            labelRes = R.string.tool_label_drama,
            title = "Drama",
            subtitle = "6 Local-Contrast Styles",
            keywords = "drama dramatic local contrast hdr bright dark punch",
            categories = setOf(ToolHubCategory.ALL, ToolHubCategory.STYLE)
        ),
        StudioToolDescriptor(
            id = StudioToolId.NOIR,
            kind = EditNodeKind.NOIR,
            labelRes = R.string.tool_label_noir,
            title = "Noir",
            subtitle = "8 High-Contrast Mono",
            keywords = "noir dark monochrome cinematic fade grain shadows",
            categories = setOf(ToolHubCategory.ALL, ToolHubCategory.STYLE)
        ),
        StudioToolDescriptor(
            id = StudioToolId.GRUNGE,
            kind = EditNodeKind.GRUNGE,
            labelRes = R.string.tool_label_grunge,
            title = "Grunge",
            subtitle = "8 Textured Styles",
            keywords = "grunge texture gritty noise distressed seed raw",
            categories = setOf(ToolHubCategory.ALL, ToolHubCategory.STYLE)
        ),
        StudioToolDescriptor(
            id = StudioToolId.HDR_SCAPE,
            kind = EditNodeKind.HDR_SCAPE,
            labelRes = R.string.tool_label_hdr_scape,
            title = "HDR Tone",
            subtitle = "Multi-Scale Tone Map",
            keywords = "hdr tone map local contrast shadows highlights dramatic natural people fine strong",
            categories = setOf(ToolHubCategory.ALL, ToolHubCategory.STYLE, ToolHubCategory.REFINE)
        ),
        StudioToolDescriptor(
            id = StudioToolId.DOUBLE_EXPOSURE,
            kind = EditNodeKind.DOUBLE_EXPOSURE,
            labelRes = R.string.tool_label_double_exposure,
            title = "Double Exposure",
            subtitle = "Blend Two Photos",
            keywords = "double exposure blend overlay layer second photo screen multiply lighten darken add subtract difference",
            categories = setOf(ToolHubCategory.ALL, ToolHubCategory.STYLE)
        ),
        StudioToolDescriptor(
            id = StudioToolId.EXPAND,
            kind = EditNodeKind.CANVAS_EXPAND,
            labelRes = R.string.tool_label_expand,
            title = "Expand",
            subtitle = "Extend Canvas Borders",
            keywords = "expand outpaint extend canvas border smart fill mirror blur color aspect ratio 1:1 4:5 16:9 9:16",
            categories = setOf(ToolHubCategory.ALL, ToolHubCategory.FIX)
        ),
        StudioToolDescriptor(
            id = StudioToolId.RESTORE,
            kind = EditNodeKind.AI_RESTORE,
            labelRes = R.string.tool_label_restore,
            title = "Restore",
            subtitle = "Upscale & Denoise",
            keywords = "ai restore deblur denoise offline litert tflite sharpen clean recovery restoration super resolution upscale 2x 4x face portrait skin detail",
            categories = setOf(ToolHubCategory.ALL, ToolHubCategory.FIX)
        )
    )

    /** Visible tools rendered in the Tools grid (Portrait hidden until Part 2). */
    val tools: List<StudioToolDescriptor> = allCatalogEntries.filterNot { it.isHidden }

    val defaultPinnedToolIds: List<StudioToolId> = listOf(
        StudioToolId.TUNE_IMAGE,
        StudioToolId.DETAILS,
        StudioToolId.CURVES,
        StudioToolId.WHITE_BALANCE,
        StudioToolId.COLOUR,
        StudioToolId.COLOUR_GRADE,
        StudioToolId.HSL_COLOR,
        StudioToolId.SELECTIVE,
        StudioToolId.BRUSH,
        StudioToolId.HEALING,
        StudioToolId.CROP,
        StudioToolId.PERSPECTIVE,
        StudioToolId.LENS_BLUR,
        StudioToolId.GRAINY_FILM,
        StudioToolId.BLACK_AND_WHITE,
        StudioToolId.FRAMES,
        StudioToolId.TEXT,
        StudioToolId.RESTORE
    )

    val stripTools: List<StudioToolDescriptor> by lazy {
        val byId = tools.associateBy { it.id }
        defaultPinnedToolIds.mapNotNull { byId[it] }
    }

    fun resolveStripTools(pinnedIds: List<StudioToolId>): List<StudioToolDescriptor> {
        val byId = tools.associateBy { it.id }
        val resolved = pinnedIds.mapNotNull { byId[it] }.distinctBy { it.id }
        return if (resolved.isEmpty()) stripTools else resolved
    }

    fun encodePinnedToolIds(pinnedIds: List<StudioToolId>): String {
        val visibleIds = tools.map { it.id }.toSet()
        return pinnedIds
            .filter { it in visibleIds }
            .distinct()
            .joinToString(",") { it.name }
    }

    fun decodePinnedToolIds(raw: String?): List<StudioToolId> {
        if (raw.isNullOrBlank()) return defaultPinnedToolIds
        val visibleByName = tools.associateBy { it.id.name }
        val decoded = raw.split(',')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .mapNotNull { visibleByName[it]?.id }
            .distinct()
        return if (decoded.isEmpty()) defaultPinnedToolIds else decoded
    }

    fun descriptorForId(id: StudioToolId): StudioToolDescriptor? =
        allCatalogEntries.firstOrNull { it.id == id }

    fun defaultToolIdForKind(kind: EditNodeKind): StudioToolId =
        tools.firstOrNull { it.kind == kind }?.id ?: StudioToolId.TUNE_IMAGE

    fun titleForTool(tool: StudioToolDescriptor, hasAiModel: Boolean = false): String =
        if (tool.kind == EditNodeKind.AI_RESTORE && hasAiModel) "AI Restore" else tool.title

    fun stripLabelForTool(tool: StudioToolDescriptor, hasAiModel: Boolean = false): String =
        titleForTool(tool, hasAiModel = hasAiModel)

    fun stripLabelForKind(kind: EditNodeKind, hasAiModel: Boolean = false): String = when (kind) {
        EditNodeKind.AI_RESTORE -> if (hasAiModel) "AI Restore" else "Restore"
        else -> tools.firstOrNull { it.kind == kind }?.title ?: kind.displayName
    }

    fun filter(category: ToolHubCategory, query: String): List<StudioToolDescriptor> {
        val needle = query.trim().lowercase(Locale.US)
        return tools.filter { tool ->
            val catMatch = category == ToolHubCategory.ALL || category in tool.categories
            val queryMatch = needle.isEmpty() ||
                tool.title.lowercase(Locale.US).contains(needle) ||
                tool.subtitle.lowercase(Locale.US).contains(needle) ||
                tool.keywords.contains(needle)
            catMatch && queryMatch
        }
    }
}

internal fun iconForToolId(id: StudioToolId): ImageVector = when (id) {
    StudioToolId.TUNE_IMAGE -> Icons.Rounded.Tune
    StudioToolId.DETAILS -> Icons.Rounded.CenterFocusStrong
    StudioToolId.DEHAZE -> Icons.Rounded.WbCloudy
    StudioToolId.TONAL_CONTRAST -> Icons.Rounded.Contrast
    StudioToolId.CURVES -> Icons.AutoMirrored.Rounded.ShowChart
    StudioToolId.WHITE_BALANCE -> Icons.Rounded.WbSunny
    StudioToolId.COLOUR -> Icons.Rounded.InvertColors
    StudioToolId.COLOUR_GRADE -> Icons.Rounded.Palette
    StudioToolId.HSL_COLOR -> Icons.Rounded.ColorLens
    StudioToolId.LENS_BLUR -> Icons.Rounded.LensBlur
    StudioToolId.VIGNETTE -> Icons.Rounded.Vignette
    StudioToolId.SELECTIVE -> Icons.Rounded.Adjust
    StudioToolId.BRUSH -> Icons.Rounded.Brush
    StudioToolId.HEALING -> Icons.Rounded.Healing
    StudioToolId.PORTRAIT -> Icons.Rounded.Face
    StudioToolId.CROP -> Icons.Rounded.Crop
    StudioToolId.PERSPECTIVE -> Icons.Rounded.Transform
    StudioToolId.DENOISE -> Icons.Rounded.BlurOn
    StudioToolId.GRAINY_FILM -> Icons.Rounded.Grain
    StudioToolId.BLOOM -> Icons.Rounded.Flare
    StudioToolId.HALATION -> Icons.Rounded.Brightness7
    StudioToolId.CHROMATIC_ABERRATION -> Icons.Rounded.Deblur
    StudioToolId.OPTICS -> Icons.Rounded.Camera
    StudioToolId.MOTION_BLUR -> Icons.Rounded.MotionPhotosOn
    StudioToolId.GLAMOUR_GLOW -> Icons.Rounded.AutoAwesome
    StudioToolId.VINTAGE -> Icons.Rounded.FilterVintage
    StudioToolId.BLACK_AND_WHITE -> Icons.Rounded.FilterBAndW
    StudioToolId.FRAMES -> Icons.Rounded.FilterFrames
    StudioToolId.TEXT -> Icons.Rounded.TextFields
    StudioToolId.RETROLUX -> Icons.Rounded.BurstMode
    StudioToolId.DRAMA -> Icons.Rounded.TheaterComedy
    StudioToolId.NOIR -> Icons.Rounded.DarkMode
    StudioToolId.GRUNGE -> Icons.Rounded.Texture
    StudioToolId.HDR_SCAPE -> Icons.Rounded.HdrStrong
    StudioToolId.DOUBLE_EXPOSURE -> Icons.Rounded.FilterNone
    StudioToolId.EXPAND -> Icons.Rounded.OpenInFull
    StudioToolId.RESTORE -> Icons.Rounded.AutoFixHigh
}

internal fun iconForToolKind(kind: EditNodeKind): ImageVector =
    iconForToolId(StudioToolCatalog.defaultToolIdForKind(kind))

/**
 * Docked photo-first Tool Hub panel with instant search, category filters, and a 4-column grid.
 * Uses full untruncated labels from strings.xml wrapping cleanly across up to 2 lines.
 */
@Composable
fun EditorToolHubSheet(
    visible: Boolean,
    graph: EditGraph,
    selectedNode: EditNode?,
    activeToolId: StudioToolId? = null,
    isLooksActive: Boolean = false,
    hasAiModel: Boolean = false,
    activeLayerId: String? = null,
    onSelectTool: (EditNodeKind) -> Unit,
    onSelectToolById: (StudioToolId) -> Unit = { onSelectTool(it.defaultNodeKind) },
    onGlobalOnlyBlocked: () -> Unit = {},
    onOpenLooks: () -> Unit = {},
    onCustomizeStrip: (() -> Unit)? = null,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    if (!visible) return

    var selectedCategory by rememberSaveable { mutableStateOf(ToolHubCategory.ALL) }
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var isSearchExpanded by rememberSaveable { mutableStateOf(false) }
    val filteredTools = remember(selectedCategory, searchQuery) {
        StudioToolCatalog.filter(selectedCategory, searchQuery)
    }
    val colorScheme = MaterialTheme.colorScheme

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp)
            .testTag("editor_tool_hub_sheet"),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        // Compact header with swipe-down-to-close, title, real tool count, and close button
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .pointerInput(Unit) {
                    var accumDy = 0f
                    var dismissed = false
                    detectVerticalDragGestures(
                        onDragStart = {
                            accumDy = 0f
                            dismissed = false
                        },
                        onVerticalDrag = { _, dragAmount ->
                            if (!dismissed) {
                                accumDy += dragAmount
                                if (accumDy > 60f) {
                                    dismissed = true
                                    onDismiss()
                                }
                            }
                        }
                    )
                },
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = stringResource(R.string.editor_tool_hub_title),
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = colorScheme.onSurface
                )
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = colorScheme.surfaceContainerHigh
                ) {
                    Text(
                        text = filteredTools.size.toString(),
                        style = MonoBadgeStyle,
                        color = colorScheme.primary,
                        modifier = Modifier
                            .padding(horizontal = 7.dp, vertical = 2.dp)
                            .testTag("tool_hub_count_badge")
                    )
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (onCustomizeStrip != null) {
                    IconButton(
                        onClick = onCustomizeStrip,
                        modifier = Modifier.testTag("tool_hub_customize_strip_button")
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Edit,
                            contentDescription = stringResource(R.string.editor_customize_strip_title),
                            tint = colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(19.dp)
                        )
                    }
                }
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier.testTag("tool_hub_close_button")
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = stringResource(R.string.editor_tools_collapse),
                        tint = colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
        }

        // Category chips + collapsed search icon button
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                ToolHubCategory.entries.forEach { category ->
                    FilterChip(
                        selected = selectedCategory == category,
                        onClick = { selectedCategory = category },
                        label = {
                            Text(
                                text = category.label,
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Medium)
                            )
                        },
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("tool_hub_cat_${category.name.lowercase(Locale.US)}")
                    )
                }
            }
            IconButton(
                onClick = {
                    if (isSearchExpanded && searchQuery.isNotEmpty()) {
                        searchQuery = ""
                    }
                    isSearchExpanded = !isSearchExpanded
                },
                modifier = Modifier.testTag("tool_hub_search_toggle")
            ) {
                Icon(
                    imageVector = if (isSearchExpanded) Icons.Rounded.Close else Icons.Rounded.Search,
                    contentDescription = stringResource(R.string.editor_tools_search_toggle),
                    tint = if (isSearchExpanded || searchQuery.isNotEmpty()) {
                        colorScheme.primary
                    } else {
                        colorScheme.onSurfaceVariant
                    },
                    modifier = Modifier.size(20.dp)
                )
            }
        }

        if (isSearchExpanded) {
            OutlinedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                singleLine = true,
                placeholder = {
                    Text(
                        text = stringResource(R.string.editor_tool_search_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = colorScheme.onSurfaceVariant
                    )
                },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Rounded.Search,
                        contentDescription = null,
                        tint = colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp)
                    )
                },
                trailingIcon = {
                    if (searchQuery.isNotEmpty()) {
                        IconButton(onClick = { searchQuery = "" }) {
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = stringResource(R.string.action_clear_search),
                                tint = colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                },
                textStyle = MaterialTheme.typography.bodySmall,
                shape = RoundedCornerShape(12.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = colorScheme.primary,
                    unfocusedBorderColor = colorScheme.outlineVariant,
                    focusedTextColor = colorScheme.onSurface,
                    unfocusedTextColor = colorScheme.onSurface,
                    focusedContainerColor = colorScheme.surfaceContainer,
                    unfocusedContainerColor = colorScheme.surfaceContainer
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("editor_tool_hub_search")
            )
        }

        if (activeLayerId != null) {
            Text(
                text = stringResource(R.string.editor_common_layer_global_only_note),
                style = MaterialTheme.typography.labelSmall,
                color = colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 4.dp)
            )
        }
        if (filteredTools.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(80.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = stringResource(R.string.editor_tool_empty),
                    style = MaterialTheme.typography.bodySmall,
                    color = colorScheme.onSurfaceVariant
                )
            }
        } else {
            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
            ) {
                val columnCount = when {
                    maxWidth >= 700.dp -> 6
                    maxWidth >= 480.dp -> 5
                    else -> 4
                }
                val approxTileWidth = (maxWidth - 8.dp * (columnCount - 1)) / columnCount
                val showSubtitle = approxTileWidth >= 108.dp
                LazyVerticalGrid(
                    columns = GridCells.Fixed(columnCount),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    contentPadding = PaddingValues(bottom = 8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    items(filteredTools, key = { it.id.name }) { tool ->
                        val isGlobalBlocked = activeLayerId != null && EditLayer.isGlobalOnly(tool.kind)
                        val existingNode = if (isGlobalBlocked) null else graph.findNodeOnLayer(tool.kind, activeLayerId)
                        val isActive = !isGlobalBlocked && (
                            if (activeToolId != null) {
                                activeToolId == tool.id && selectedNode?.layerId == activeLayerId
                            } else {
                                selectedNode?.kind == tool.kind && selectedNode.layerId == activeLayerId
                            }
                            )
                        val isEdited = existingNode != null &&
                            EditorGestureEngine.isNodeEdited(existingNode)
                        ToolHubGridTile(
                            tool = tool,
                            isActive = isActive,
                            isEdited = isEdited,
                            hasMask = existingNode?.hasAnyMask == true,
                            isGlobalBlocked = isGlobalBlocked,
                            showClassicFilterHint = tool.kind == EditNodeKind.AI_RESTORE && !hasAiModel,
                            showSubtitle = showSubtitle,
                            onClick = {
                                if (isGlobalBlocked) {
                                    onGlobalOnlyBlocked()
                                } else {
                                    onSelectToolById(tool.id)
                                    onDismiss()
                                }
                            }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ToolHubGridTile(
    tool: StudioToolDescriptor,
    isActive: Boolean,
    isEdited: Boolean,
    hasMask: Boolean,
    isGlobalBlocked: Boolean = false,
    showClassicFilterHint: Boolean = false,
    showSubtitle: Boolean = false,
    onClick: () -> Unit
) {
    val colorScheme = MaterialTheme.colorScheme
    val studioColors = LocalStudioColors.current
    val accent = colorScheme.primary
    val bgColor = if (isActive) accent.copy(alpha = 0.16f) else colorScheme.surfaceContainer
    val borderColor = if (isActive) accent else colorScheme.outlineVariant

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = bgColor,
        border = BorderStroke(1.dp, borderColor),
        modifier = Modifier
            .fillMaxWidth()
            .alpha(if (isGlobalBlocked) 0.42f else 1f)
            .minimumInteractiveComponentSize()
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
            .testTag("tool_hub_item_${tool.id.name.lowercase(Locale.US)}")
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp, vertical = 10.dp)
        ) {
            if (isEdited || hasMask) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(end = 2.dp)
                        .size(6.dp)
                        .clip(CircleShape)
                        .background(
                            if (hasMask) studioColors.maskCyan else accent
                        )
                )
            }
            val displayTitle = stringResource(tool.labelRes)
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                Icon(
                    imageVector = iconForToolId(tool.id),
                    contentDescription = displayTitle,
                    tint = if (isActive) accent else colorScheme.onSurface,
                    modifier = Modifier.size(22.dp)
                )
                Text(
                    text = displayTitle,
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontSize = 10.5.sp,
                        lineHeight = 12.5.sp,
                        fontWeight = if (isActive) FontWeight.SemiBold else FontWeight.Medium
                    ),
                    color = colorScheme.onSurface,
                    textAlign = TextAlign.Center,
                    softWrap = true
                )
                if (showSubtitle && tool.subtitle.isNotBlank()) {
                    Text(
                        text = tool.subtitle,
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontSize = 9.5.sp,
                            lineHeight = 11.sp
                        ),
                        color = colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (showClassicFilterHint) {
                    Text(
                        text = stringResource(R.string.editor_ai_restore_classic_short),
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontSize = 9.sp,
                            lineHeight = 10.5.sp
                        ),
                        color = colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        softWrap = true
                    )
                }
            }
        }
    }
}
