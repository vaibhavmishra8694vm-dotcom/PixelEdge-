package com.example.ui.editor

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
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
import androidx.compose.material.icons.rounded.AutoFixHigh
import androidx.compose.material.icons.rounded.BlurOn
import androidx.compose.material.icons.rounded.Brightness7
import androidx.compose.material.icons.rounded.CenterFocusStrong
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ColorLens
import androidx.compose.material.icons.rounded.Crop
import androidx.compose.material.icons.rounded.FilterFrames
import androidx.compose.material.icons.rounded.Flare
import androidx.compose.material.icons.rounded.Grain
import androidx.compose.material.icons.rounded.Healing
import androidx.compose.material.icons.rounded.LensBlur
import androidx.compose.material.icons.rounded.MotionPhotosOn
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.TextFields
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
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

data class StudioToolDescriptor(
    val kind: EditNodeKind,
    val title: String,
    val subtitle: String,
    val keywords: String,
    val categories: Set<ToolHubCategory>
)

/**
 * Pure Kotlin catalog of all real GPU-backed studio tools displayed in the Snapseed-style Tool Hub.
 */
object StudioToolCatalog {

    val tools: List<StudioToolDescriptor> = listOf(
        StudioToolDescriptor(
            kind = EditNodeKind.EXPOSURE_TONE,
            title = "Tune Image",
            subtitle = "EV, Contrast, Whites",
            keywords = "exposure contrast highlights shadows whites blacks tone brightness",
            categories = setOf(ToolHubCategory.ALL, ToolHubCategory.REFINE, ToolHubCategory.FIX)
        ),
        StudioToolDescriptor(
            kind = EditNodeKind.CURVE,
            title = "Curves & Levels",
            subtitle = "RGB Spline & Gamma",
            keywords = "curves spline levels gamma luma rgb histogram black white point",
            categories = setOf(ToolHubCategory.ALL, ToolHubCategory.REFINE)
        ),
        StudioToolDescriptor(
            kind = EditNodeKind.WHITE_BALANCE,
            title = "White Balance",
            subtitle = "Temp & Tint",
            keywords = "white balance temperature tint warm cool wb gray world",
            categories = setOf(ToolHubCategory.ALL, ToolHubCategory.FIX)
        ),
        StudioToolDescriptor(
            kind = EditNodeKind.COLOR_GRADE_LUT,
            title = "Color Grade",
            subtitle = "3-Way Wheels & Sat",
            keywords = "color wheels grading shadows midtones highlights vibrance saturation split tone",
            categories = setOf(ToolHubCategory.ALL, ToolHubCategory.STYLE)
        ),
        StudioToolDescriptor(
            kind = EditNodeKind.HSL_MIXER,
            title = "HSL Color",
            subtitle = "8-Band Selective",
            keywords = "hsl hue saturation luminance selective color red orange yellow green aqua blue purple magenta",
            categories = setOf(ToolHubCategory.ALL, ToolHubCategory.REFINE, ToolHubCategory.STYLE)
        ),
        StudioToolDescriptor(
            kind = EditNodeKind.SHARPEN_DETAIL,
            title = "Detail & Clarity",
            subtitle = "Sharpen & Structure",
            keywords = "detail clarity structure sharpen sharpening radius halo micro contrast texture",
            categories = setOf(ToolHubCategory.ALL, ToolHubCategory.FIX, ToolHubCategory.REFINE)
        ),
        StudioToolDescriptor(
            kind = EditNodeKind.FILM_GRAIN,
            title = "Film Grain",
            subtitle = "Organic Texture",
            keywords = "film grain texture analog silver halide roughness noise seed",
            categories = setOf(ToolHubCategory.ALL, ToolHubCategory.STYLE)
        ),
        StudioToolDescriptor(
            kind = EditNodeKind.CROP_TRANSFORM,
            title = "Crop & Transform",
            subtitle = "Crop, Rotate, Perspective",
            keywords = "crop aspect ratio rotate flip straighten perspective keystone lens distortion framing geometry",
            categories = setOf(ToolHubCategory.ALL, ToolHubCategory.FIX, ToolHubCategory.REFINE)
        ),
        StudioToolDescriptor(
            kind = EditNodeKind.HEAL_RETOUCH,
            title = "Heal & Clone",
            subtitle = "Spot & Patch Retouch",
            keywords = "heal healing spot blemish dust remove clone stamp patch retouch skin repair",
            categories = setOf(ToolHubCategory.ALL, ToolHubCategory.FIX)
        ),
        StudioToolDescriptor(
            kind = EditNodeKind.SELECTIVE_POINTS,
            title = "Selective",
            subtitle = "U-Point Local Pins",
            keywords = "selective u-point control point local adjustment pin brightness contrast saturation structure warmth",
            categories = setOf(ToolHubCategory.ALL, ToolHubCategory.REFINE, ToolHubCategory.STYLE)
        ),
        StudioToolDescriptor(
            kind = EditNodeKind.AI_RESTORE,
            title = "AI Restore",
            subtitle = "Upscale & Denoise",
            keywords = "ai restore deblur denoise offline litert tflite sharpen clean recovery restoration super resolution upscale 2x 4x face portrait skin detail",
            categories = setOf(ToolHubCategory.ALL, ToolHubCategory.FIX)
        ),
        StudioToolDescriptor(
            kind = EditNodeKind.NOISE_REDUCTION,
            title = "Denoise",
            subtitle = "Luma & Chroma NR",
            keywords = "denoise noise reduction luminance chroma nr smooth clean iso",
            categories = setOf(ToolHubCategory.ALL, ToolHubCategory.FIX, ToolHubCategory.REFINE)
        ),
        StudioToolDescriptor(
            kind = EditNodeKind.DEHAZE,
            title = "Dehaze",
            subtitle = "Atmospheric Clarity",
            keywords = "dehaze haze fog mist clarity contrast atmosphere sky",
            categories = setOf(ToolHubCategory.ALL, ToolHubCategory.FIX, ToolHubCategory.REFINE)
        ),
        StudioToolDescriptor(
            kind = EditNodeKind.CHROMATIC_ABERRATION,
            title = "Optics",
            subtitle = "CA, Lens & Fringe",
            keywords = "optics chromatic aberration ca lens fringe purple green red cyan blue yellow distortion vignetting profile dng",
            categories = setOf(ToolHubCategory.ALL, ToolHubCategory.REFINE, ToolHubCategory.FIX)
        ),
        StudioToolDescriptor(
            kind = EditNodeKind.BLOOM_GLOW,
            title = "Bloom & Glow",
            subtitle = "Soft Highlight Glow",
            keywords = "bloom glow glamour dreamy diffusion mist highlight soft",
            categories = setOf(ToolHubCategory.ALL, ToolHubCategory.STYLE)
        ),
        StudioToolDescriptor(
            kind = EditNodeKind.HALATION,
            title = "Halation",
            subtitle = "Analog Film Glow",
            keywords = "halation analog film red glow cinestill backlight cinema",
            categories = setOf(ToolHubCategory.ALL, ToolHubCategory.STYLE)
        ),
        StudioToolDescriptor(
            kind = EditNodeKind.VIGNETTE_OPTICS,
            title = "Vignette",
            subtitle = "Optical Falloff",
            keywords = "vignette optics edge darken spotlight frame midpoint roundness feather highlight",
            categories = setOf(ToolHubCategory.ALL, ToolHubCategory.STYLE)
        ),
        StudioToolDescriptor(
            kind = EditNodeKind.LENS_BLUR,
            title = "Lens Blur",
            subtitle = "Bokeh & Focus",
            keywords = "lens blur bokeh depth of field dof tilt shift radial linear hexagon aperture portrait",
            categories = setOf(ToolHubCategory.ALL, ToolHubCategory.STYLE, ToolHubCategory.REFINE)
        ),
        StudioToolDescriptor(
            kind = EditNodeKind.MOTION_BLUR,
            title = "Motion Blur",
            subtitle = "Speed & Spin",
            keywords = "motion blur speed pan spin zoom radial directional action movement",
            categories = setOf(ToolHubCategory.ALL, ToolHubCategory.STYLE)
        ),
        StudioToolDescriptor(
            kind = EditNodeKind.FRAME_BORDER,
            title = "Frames",
            subtitle = "Borders & Ratios",
            keywords = "frame border polaroid instant film strip letterbox cinema stamp vintage mat aspect ratio rounded",
            categories = setOf(ToolHubCategory.ALL, ToolHubCategory.STYLE)
        ),
        StudioToolDescriptor(
            kind = EditNodeKind.TEXT_OVERLAY,
            title = "Text",
            subtitle = "Fonts & Styles",
            keywords = "text typography font caption watermark signature title hindi devanagari label overlay",
            categories = setOf(ToolHubCategory.ALL, ToolHubCategory.STYLE)
        )
    )

    private val stripOrder: List<EditNodeKind> = listOf(
        EditNodeKind.EXPOSURE_TONE,
        EditNodeKind.SHARPEN_DETAIL,
        EditNodeKind.CURVE,
        EditNodeKind.WHITE_BALANCE,
        EditNodeKind.COLOR_GRADE_LUT,
        EditNodeKind.HSL_MIXER,
        EditNodeKind.SELECTIVE_POINTS,
        EditNodeKind.HEAL_RETOUCH,
        EditNodeKind.CROP_TRANSFORM,
        EditNodeKind.CHROMATIC_ABERRATION,
        EditNodeKind.AI_RESTORE,
        EditNodeKind.LENS_BLUR,
        EditNodeKind.MOTION_BLUR,
        EditNodeKind.FRAME_BORDER,
        EditNodeKind.TEXT_OVERLAY
    )

    val stripTools: List<StudioToolDescriptor> by lazy {
        val byKind = tools.associateBy { it.kind }
        val ordered = stripOrder.mapNotNull { byKind[it] }
        val remainder = tools.filter { it.kind !in stripOrder }
        ordered + remainder
    }

    fun titleForTool(tool: StudioToolDescriptor, hasAiModel: Boolean = false): String =
        if (tool.kind == EditNodeKind.AI_RESTORE && !hasAiModel) "Restore" else tool.title

    fun stripLabelForKind(kind: EditNodeKind, hasAiModel: Boolean = false): String = when (kind) {
        EditNodeKind.EXPOSURE_TONE -> "Tune Image"
        EditNodeKind.SHARPEN_DETAIL -> "Details"
        EditNodeKind.CURVE -> "Curves"
        EditNodeKind.WHITE_BALANCE -> "White Balance"
        EditNodeKind.COLOR_GRADE_LUT -> "Color Grade"
        EditNodeKind.HSL_MIXER -> "HSL"
        EditNodeKind.SELECTIVE_POINTS -> "Selective"
        EditNodeKind.HEAL_RETOUCH -> "Heal"
        EditNodeKind.CROP_TRANSFORM -> "Crop"
        EditNodeKind.AI_RESTORE -> if (hasAiModel) "AI Restore" else "Restore"
        EditNodeKind.NOISE_REDUCTION -> "Denoise"
        EditNodeKind.DEHAZE -> "Dehaze"
        EditNodeKind.CHROMATIC_ABERRATION -> "Optics"
        EditNodeKind.BLOOM_GLOW -> "Bloom & Glow"
        EditNodeKind.HALATION -> "Halation"
        EditNodeKind.VIGNETTE_OPTICS -> "Vignette"
        EditNodeKind.FILM_GRAIN -> "Film Grain"
        EditNodeKind.LENS_BLUR -> "Lens Blur"
        EditNodeKind.MOTION_BLUR -> "Motion Blur"
        EditNodeKind.FRAME_BORDER -> "Frames"
        EditNodeKind.TEXT_OVERLAY -> "Text"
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

internal fun iconForToolKind(kind: EditNodeKind): ImageVector = when (kind) {
    EditNodeKind.EXPOSURE_TONE -> Icons.Rounded.Tune
    EditNodeKind.CURVE -> Icons.AutoMirrored.Rounded.ShowChart
    EditNodeKind.WHITE_BALANCE -> Icons.Rounded.WbSunny
    EditNodeKind.COLOR_GRADE_LUT -> Icons.Rounded.Palette
    EditNodeKind.HSL_MIXER -> Icons.Rounded.ColorLens
    EditNodeKind.SHARPEN_DETAIL -> Icons.Rounded.CenterFocusStrong
    EditNodeKind.FILM_GRAIN -> Icons.Rounded.Grain
    EditNodeKind.CROP_TRANSFORM -> Icons.Rounded.Crop
    EditNodeKind.HEAL_RETOUCH -> Icons.Rounded.Healing
    EditNodeKind.SELECTIVE_POINTS -> Icons.Rounded.Adjust
    EditNodeKind.AI_RESTORE -> Icons.Rounded.AutoFixHigh
    EditNodeKind.NOISE_REDUCTION -> Icons.Rounded.BlurOn
    EditNodeKind.DEHAZE -> Icons.Rounded.WbCloudy
    EditNodeKind.CHROMATIC_ABERRATION -> Icons.Rounded.LensBlur
    EditNodeKind.BLOOM_GLOW -> Icons.Rounded.Flare
    EditNodeKind.HALATION -> Icons.Rounded.Brightness7
    EditNodeKind.VIGNETTE_OPTICS -> Icons.Rounded.Vignette
    EditNodeKind.LENS_BLUR -> Icons.Rounded.LensBlur
    EditNodeKind.MOTION_BLUR -> Icons.Rounded.MotionPhotosOn
    EditNodeKind.FRAME_BORDER -> Icons.Rounded.FilterFrames
    EditNodeKind.TEXT_OVERLAY -> Icons.Rounded.TextFields
    else -> Icons.Rounded.Tune
}

/**
 * Docked photo-first Tool Hub panel with instant search, category filters, and a 4-column Inter grid.
 * Uses full tool names wrapping cleanly across up to 2 lines with zero ellipsis truncation.
 */
@Composable
fun EditorToolHubSheet(
    visible: Boolean,
    graph: EditGraph,
    selectedNode: EditNode?,
    isLooksActive: Boolean = false,
    hasAiModel: Boolean = false,
    activeLayerId: String? = null,
    onSelectTool: (EditNodeKind) -> Unit,
    onGlobalOnlyBlocked: () -> Unit = {},
    onOpenLooks: () -> Unit = {},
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
        // Compact header with swipe-down-to-close, title, numeric count, and close button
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
                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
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

        // Category chips + collapsed search icon button (expands search field only when tapped)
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
            LazyVerticalGrid(
                columns = GridCells.Fixed(4),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = PaddingValues(bottom = 8.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
            ) {
                items(filteredTools, key = { it.kind.name }) { tool ->
                    val isGlobalBlocked = activeLayerId != null && EditLayer.isGlobalOnly(tool.kind)
                    val existingNode = if (isGlobalBlocked) null else graph.findNodeOnLayer(tool.kind, activeLayerId)
                    val isActive = !isGlobalBlocked && selectedNode?.kind == tool.kind && selectedNode.layerId == activeLayerId
                    val isEdited = existingNode != null &&
                        EditorGestureEngine.isNodeEdited(existingNode)
                    ToolHubGridTile(
                        tool = tool,
                        isActive = isActive,
                        isEdited = isEdited,
                        hasMask = existingNode?.hasAnyMask == true,
                        isGlobalBlocked = isGlobalBlocked,
                        showClassicFilterHint = tool.kind == EditNodeKind.AI_RESTORE && !hasAiModel,
                        onClick = {
                            if (isGlobalBlocked) {
                                onGlobalOnlyBlocked()
                            } else {
                                onSelectTool(tool.kind)
                                onDismiss()
                            }
                        }
                    )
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
            .testTag("tool_hub_item_${tool.kind.name.lowercase(Locale.US)}")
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
            val displayTitle = StudioToolCatalog.titleForTool(tool, hasAiModel = !showClassicFilterHint)
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                Icon(
                    imageVector = iconForToolKind(tool.kind),
                    contentDescription = displayTitle,
                    tint = if (isActive) accent else colorScheme.onSurface,
                    modifier = Modifier.size(22.dp)
                )
                Text(
                    text = displayTitle,
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontSize = 11.sp,
                        lineHeight = 13.sp,
                        fontWeight = if (isActive) FontWeight.SemiBold else FontWeight.Medium
                    ),
                    color = colorScheme.onSurface,
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    softWrap = true
                )
                if (showClassicFilterHint) {
                    Text(
                        text = stringResource(R.string.editor_ai_restore_classic_short),
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontSize = 9.5.sp,
                            lineHeight = 11.sp
                        ),
                        color = colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        maxLines = 2,
                        softWrap = true
                    )
                }
            }
        }
    }
}
