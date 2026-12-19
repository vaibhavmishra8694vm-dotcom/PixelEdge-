package com.example.ui.editor

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.material.icons.rounded.Flare
import androidx.compose.material.icons.rounded.Grain
import androidx.compose.material.icons.rounded.Healing
import androidx.compose.material.icons.rounded.LensBlur
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.Search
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.core.graph.EditGraph
import com.example.core.graph.EditNode
import com.example.core.graph.EditNodeKind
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
            title = "Lens Fringe",
            subtitle = "CA & Defringe",
            keywords = "chromatic aberration ca lens fringe purple green red cyan blue yellow optics",
            categories = setOf(ToolHubCategory.ALL, ToolHubCategory.FIX)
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
        )
    )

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

private fun iconForToolKind(kind: EditNodeKind): ImageVector = when (kind) {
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
    onSelectTool: (EditNodeKind) -> Unit,
    onOpenLooks: () -> Unit = {},
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    if (!visible) return

    var selectedCategory by rememberSaveable { mutableStateOf(ToolHubCategory.ALL) }
    var searchQuery by rememberSaveable { mutableStateOf("") }
    val filteredTools = remember(selectedCategory, searchQuery) {
        StudioToolCatalog.filter(selectedCategory, searchQuery)
    }
    val showLooksTile = remember(selectedCategory, searchQuery) {
        val catOk = selectedCategory == ToolHubCategory.ALL || selectedCategory == ToolHubCategory.STYLE
        val q = searchQuery.trim().lowercase(Locale.US)
        val queryOk = q.isEmpty() || "styles looks film style packs presets portra cinestill".contains(q)
        catOk && queryOk
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 6.dp)
            .testTag("editor_tool_hub_sheet"),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        // Compact header with title, numeric count, and close button
        Row(
            modifier = Modifier.fillMaxWidth(),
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
                    color = Color(0xFFF3F4F6)
                )
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = Color(0xFF1A1F2B)
                ) {
                    Text(
                        text = filteredTools.size.toString(),
                        style = MonoBadgeStyle,
                        color = MaterialTheme.colorScheme.primary,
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
                    contentDescription = stringResource(R.string.action_close),
                    tint = Color(0xFF9AA2B1),
                    modifier = Modifier.size(20.dp)
                )
            }
        }

        // Compact search + filter chips row
        OutlinedTextField(
            value = searchQuery,
            onValueChange = { searchQuery = it },
            singleLine = true,
            placeholder = {
                Text(
                    text = stringResource(R.string.editor_tool_search_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = Color(0xFF8B94A6)
                )
            },
            leadingIcon = {
                Icon(
                    imageVector = Icons.Rounded.Search,
                    contentDescription = null,
                    tint = Color(0xFF9AA2B1),
                    modifier = Modifier.size(18.dp)
                )
            },
            trailingIcon = {
                if (searchQuery.isNotEmpty()) {
                    IconButton(onClick = { searchQuery = "" }) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = stringResource(R.string.action_clear_search),
                            tint = Color(0xFF9AA2B1),
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            },
            textStyle = MaterialTheme.typography.bodySmall,
            shape = RoundedCornerShape(12.dp),
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = MaterialTheme.colorScheme.primary,
                unfocusedBorderColor = Color(0xFF2B3240),
                focusedTextColor = Color(0xFFF3F4F6),
                unfocusedTextColor = Color(0xFFF3F4F6),
                focusedContainerColor = Color(0xFF171B24),
                unfocusedContainerColor = Color(0xFF171B24)
            ),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("editor_tool_hub_search")
        )

        Row(
            modifier = Modifier
                .fillMaxWidth()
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

        if (filteredTools.isEmpty() && !showLooksTile) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(80.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = stringResource(R.string.editor_tool_empty),
                    style = MaterialTheme.typography.bodySmall,
                    color = Color(0xFF8B94A6)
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
                if (showLooksTile) {
                    item(key = "tool_hub_looks_pack") {
                        LooksHubShortcutTile(
                            isActive = isLooksActive,
                            hasAppliedLook = graph.activeLook != null,
                            onClick = {
                                onOpenLooks()
                                onDismiss()
                            }
                        )
                    }
                }
                items(filteredTools, key = { it.kind.name }) { tool ->
                    val existingNode = graph.nodes.firstOrNull { it.kind == tool.kind }
                    val isActive = selectedNode?.kind == tool.kind
                    val isEdited = existingNode != null &&
                        EditorGestureEngine.isNodeEdited(existingNode)
                    ToolHubGridTile(
                        tool = tool,
                        isActive = isActive,
                        isEdited = isEdited,
                        hasMask = existingNode?.hasAnyMask == true,
                        showClassicFilterHint = tool.kind == EditNodeKind.AI_RESTORE && !hasAiModel,
                        onClick = {
                            onSelectTool(tool.kind)
                            onDismiss()
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun LooksHubShortcutTile(
    isActive: Boolean,
    hasAppliedLook: Boolean,
    onClick: () -> Unit
) {
    val accent = MaterialTheme.colorScheme.primary
    val bgColor = if (isActive) accent.copy(alpha = 0.20f) else Color(0xFF171B24)
    val borderColor = if (isActive) accent else Color(0xFF282F3D)
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = bgColor,
        border = BorderStroke(1.dp, borderColor),
        modifier = Modifier
            .fillMaxWidth()
            .minimumInteractiveComponentSize()
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
            .testTag("tool_hub_item_looks")
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp, vertical = 10.dp)
        ) {
            if (hasAppliedLook) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(end = 2.dp)
                        .size(6.dp)
                        .clip(CircleShape)
                        .background(accent)
                )
            }
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.Palette,
                    contentDescription = stringResource(R.string.editor_tab_styles),
                    tint = if (isActive || hasAppliedLook) accent else Color(0xFFF3F4F6),
                    modifier = Modifier.size(22.dp)
                )
                Text(
                    text = stringResource(R.string.editor_tab_styles),
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontSize = 11.sp,
                        lineHeight = 13.sp,
                        fontWeight = FontWeight.Medium
                    ),
                    color = Color(0xFFF3F4F6),
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    softWrap = true
                )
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
    showClassicFilterHint: Boolean = false,
    onClick: () -> Unit
) {
    val accent = MaterialTheme.colorScheme.primary
    val bgColor = if (isActive) accent.copy(alpha = 0.20f) else Color(0xFF171B24)
    val borderColor = if (isActive) accent else Color(0xFF282F3D)

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = bgColor,
        border = BorderStroke(1.dp, borderColor),
        modifier = Modifier
            .fillMaxWidth()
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
                            if (hasMask) Color(0xFF38BDF8) else accent
                        )
                )
            }
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                Icon(
                    imageVector = iconForToolKind(tool.kind),
                    contentDescription = tool.title,
                    tint = if (isActive) accent else Color(0xFFF3F4F6),
                    modifier = Modifier.size(22.dp)
                )
                Text(
                    text = tool.title,
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontSize = 11.sp,
                        lineHeight = 13.sp,
                        fontWeight = if (isActive) FontWeight.SemiBold else FontWeight.Medium
                    ),
                    color = Color(0xFFF3F4F6),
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
                        color = Color(0xFF9AA2B1),
                        textAlign = TextAlign.Center,
                        maxLines = 2,
                        softWrap = true
                    )
                }
            }
        }
    }
}
