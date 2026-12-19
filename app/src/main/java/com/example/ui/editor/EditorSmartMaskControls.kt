package com.example.ui.editor

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoFixNormal
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoFixHigh
import androidx.compose.material.icons.rounded.Brush
import androidx.compose.material.icons.rounded.Cloud
import androidx.compose.material.icons.rounded.Colorize
import androidx.compose.material.icons.rounded.Contrast
import androidx.compose.material.icons.rounded.FilterTiltShift
import androidx.compose.material.icons.rounded.Gradient
import androidx.compose.material.icons.rounded.Landscape
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.core.imaging.MaskComponent
import com.example.core.imaging.MaskToolMode
import com.example.core.imaging.SubjectMaskTarget
import com.example.ui.theme.MonoBadgeStyle
import kotlin.math.roundToInt

/**
 * Context-aware controls for Subject & Background smart segmentation masks, plus reusable
 * darkroom mask micro-widgets shared with [EditorMaskFloatingBar].
 */
@Composable
internal fun SubjectMaskControlsRow(
    component: MaskComponent.SubjectSegmentation?,
    activeTarget: SubjectMaskTarget,
    isGenerating: Boolean,
    onSelectTarget: (SubjectMaskTarget) -> Unit,
    onRegenerate: () -> Unit,
    onJumpToTool: (MaskToolMode) -> Unit
) {
    val accent = MaterialTheme.colorScheme.primary
    val rubyColor = Color(0xFFFF4D6D)
    val effectiveTarget = component?.target ?: activeTarget

    if (isGenerating) {
        Surface(
            shape = RoundedCornerShape(999.dp),
            color = accent.copy(alpha = 0.16f),
            border = BorderStroke(1.dp, accent),
            modifier = Modifier
                .minimumInteractiveComponentSize()
                .testTag("mask_subject_progress_pill")
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                CircularProgressIndicator(
                    strokeWidth = 2.dp,
                    color = accent,
                    modifier = Modifier.size(13.dp)
                )
                Text(
                    text = if (effectiveTarget == SubjectMaskTarget.SKY) {
                        stringResource(R.string.editor_mask_sky_detecting)
                    } else {
                        stringResource(R.string.editor_mask_subject_detecting)
                    },
                    style = MonoBadgeStyle,
                    color = accent,
                    maxLines = 1
                )
            }
        }
    }

    MaskIconPill(
        icon = Icons.Rounded.Person,
        label = stringResource(R.string.editor_mask_subject_target_sub),
        highlighted = effectiveTarget == SubjectMaskTarget.SUBJECT,
        highlightColor = accent,
        onClick = { onSelectTarget(SubjectMaskTarget.SUBJECT) },
        modifier = Modifier.testTag("mask_subject_target_subject")
    )

    MaskIconPill(
        icon = Icons.Rounded.Landscape,
        label = stringResource(R.string.editor_mask_subject_target_bg),
        highlighted = effectiveTarget == SubjectMaskTarget.BACKGROUND,
        highlightColor = Color(0xFF38BDF8),
        onClick = { onSelectTarget(SubjectMaskTarget.BACKGROUND) },
        modifier = Modifier.testTag("mask_subject_target_background")
    )

    MaskIconPill(
        icon = Icons.Rounded.Cloud,
        label = stringResource(R.string.editor_mask_subject_target_sky),
        highlighted = effectiveTarget == SubjectMaskTarget.SKY,
        highlightColor = Color(0xFF60A5FA),
        onClick = { onSelectTarget(SubjectMaskTarget.SKY) },
        modifier = Modifier.testTag("mask_subject_target_sky")
    )

    if (component != null && !isGenerating) {
        val statusText = when {
            component.isFallback -> "FALLBACK"
            component.usedMlModel -> {
                val shortEngine = component.engineLabel.ifBlank { "ML" }
                "$shortEngine • ${(component.confidence * 100f).roundToInt()}%"
            }
            else -> "CLASSIC • ${(component.confidence * 100f).roundToInt()}%"
        }
        Surface(
            shape = RoundedCornerShape(999.dp),
            color = Color(0xFF171C27),
            border = BorderStroke(
                1.dp,
                when {
                    component.isFallback -> Color(0xFFF59E0B)
                    component.usedMlModel -> accent
                    else -> Color(0xFF2E3646)
                }
            ),
            modifier = Modifier.testTag("mask_subject_confidence_badge")
        ) {
            Text(
                text = statusText,
                style = MonoBadgeStyle,
                color = when {
                    component.isFallback -> Color(0xFFF59E0B)
                    component.usedMlModel -> accent
                    else -> Color(0xFF9AA2B1)
                },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp)
            )
        }
    }

    MaskIconPill(
        icon = Icons.Rounded.AutoFixHigh,
        label = stringResource(R.string.editor_layers_mask_refine),
        highlighted = false,
        highlightColor = accent,
        onClick = { onJumpToTool(MaskToolMode.REFINE) },
        modifier = Modifier.testTag("mask_subject_jump_refine")
    )

    MaskIconPill(
        icon = Icons.Rounded.Brush,
        label = stringResource(R.string.editor_mask_subject_touchup),
        highlighted = false,
        highlightColor = rubyColor,
        onClick = { onJumpToTool(MaskToolMode.BRUSH) },
        modifier = Modifier.testTag("mask_subject_jump_brush")
    )

    MaskIconPill(
        icon = Icons.Outlined.AutoFixNormal,
        label = stringResource(R.string.editor_mask_subject_erase),
        highlighted = false,
        highlightColor = Color(0xFF38BDF8),
        onClick = { onJumpToTool(MaskToolMode.ERASER) },
        modifier = Modifier.testTag("mask_subject_jump_eraser")
    )

    MaskIconPill(
        icon = Icons.Rounded.Refresh,
        label = stringResource(R.string.editor_mask_subject_rerun),
        highlighted = false,
        highlightColor = accent,
        onClick = onRegenerate,
        modifier = Modifier.testTag("mask_subject_regenerate")
    )
}

@Composable
internal fun EditorMaskToolStrip(
    activeTool: MaskToolMode,
    accent: Color,
    rubyColor: Color,
    onSelectTool: (MaskToolMode) -> Unit
) {
    val secondaryTools = remember {
        setOf(
            MaskToolMode.BRUSH,
            MaskToolMode.ERASER,
            MaskToolMode.LUMA_RANGE,
            MaskToolMode.COLOR_RANGE,
            MaskToolMode.REFINE
        )
    }
    var showMoreTools by remember(activeTool) {
        mutableStateOf(activeTool in secondaryTools)
    }

    Surface(
        shape = RoundedCornerShape(18.dp),
        color = Color(0xFF151922),
        border = BorderStroke(1.dp, Color(0xFF283040)),
        modifier = Modifier
            .widthIn(max = 580.dp)
            .fillMaxWidth()
            .testTag("editor_mask_tool_strip")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 6.dp, vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                MaskToolTabButton(
                    icon = Icons.Rounded.Person,
                    label = stringResource(R.string.editor_mask_tool_subject),
                    selected = activeTool == MaskToolMode.SUBJECT,
                    activeColor = accent,
                    onClick = { onSelectTool(MaskToolMode.SUBJECT) },
                    modifier = Modifier
                        .widthIn(min = 58.dp)
                        .testTag("mask_tool_subject")
                )
                MaskToolTabButton(
                    icon = Icons.Rounded.Landscape,
                    label = stringResource(R.string.editor_mask_tool_background),
                    selected = activeTool == MaskToolMode.BACKGROUND,
                    activeColor = Color(0xFF38BDF8),
                    onClick = { onSelectTool(MaskToolMode.BACKGROUND) },
                    modifier = Modifier
                        .widthIn(min = 58.dp)
                        .testTag("mask_tool_background")
                )
                MaskToolTabButton(
                    icon = Icons.Rounded.Cloud,
                    label = stringResource(R.string.editor_mask_tool_sky),
                    selected = activeTool == MaskToolMode.SKY,
                    activeColor = Color(0xFF60A5FA),
                    onClick = { onSelectTool(MaskToolMode.SKY) },
                    modifier = Modifier
                        .widthIn(min = 58.dp)
                        .testTag("mask_tool_sky")
                )
                MaskToolTabButton(
                    icon = Icons.Rounded.FilterTiltShift,
                    label = stringResource(R.string.editor_mask_tool_radial),
                    selected = activeTool == MaskToolMode.RADIAL,
                    activeColor = accent,
                    onClick = { onSelectTool(MaskToolMode.RADIAL) },
                    modifier = Modifier
                        .widthIn(min = 58.dp)
                        .testTag("mask_tool_radial")
                )
                MaskToolTabButton(
                    icon = Icons.Rounded.Gradient,
                    label = stringResource(R.string.editor_mask_tool_linear),
                    selected = activeTool == MaskToolMode.LINEAR,
                    activeColor = accent,
                    onClick = { onSelectTool(MaskToolMode.LINEAR) },
                    modifier = Modifier
                        .widthIn(min = 58.dp)
                        .testTag("mask_tool_linear")
                )
                MaskToolTabButton(
                    icon = if (showMoreTools) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                    label = stringResource(
                        if (showMoreTools) R.string.editor_less_toggle else R.string.editor_more_toggle
                    ),
                    selected = showMoreTools,
                    activeColor = Color(0xFFCBD2DF),
                    onClick = { showMoreTools = !showMoreTools },
                    modifier = Modifier
                        .widthIn(min = 58.dp)
                        .testTag("mask_tool_more_toggle")
                )
            }

            AnimatedVisibility(visible = showMoreTools) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    MaskToolTabButton(
                        icon = Icons.Rounded.Brush,
                        label = stringResource(R.string.editor_mask_tool_brush),
                        selected = activeTool == MaskToolMode.BRUSH,
                        activeColor = rubyColor,
                        onClick = { onSelectTool(MaskToolMode.BRUSH) },
                        modifier = Modifier
                            .widthIn(min = 60.dp)
                            .testTag("mask_tool_brush")
                    )
                    MaskToolTabButton(
                        icon = Icons.Outlined.AutoFixNormal,
                        label = stringResource(R.string.editor_mask_tool_eraser),
                        selected = activeTool == MaskToolMode.ERASER,
                        activeColor = Color(0xFF38BDF8),
                        onClick = { onSelectTool(MaskToolMode.ERASER) },
                        modifier = Modifier
                            .widthIn(min = 60.dp)
                            .testTag("mask_tool_eraser")
                    )
                    MaskToolTabButton(
                        icon = Icons.Rounded.Contrast,
                        label = stringResource(R.string.editor_mask_tool_luma),
                        selected = activeTool == MaskToolMode.LUMA_RANGE,
                        activeColor = accent,
                        onClick = { onSelectTool(MaskToolMode.LUMA_RANGE) },
                        modifier = Modifier
                            .widthIn(min = 60.dp)
                            .testTag("mask_tool_luma")
                    )
                    MaskToolTabButton(
                        icon = Icons.Rounded.Colorize,
                        label = stringResource(R.string.editor_mask_tool_color),
                        selected = activeTool == MaskToolMode.COLOR_RANGE,
                        activeColor = Color(0xFF38BDF8),
                        onClick = { onSelectTool(MaskToolMode.COLOR_RANGE) },
                        modifier = Modifier
                            .widthIn(min = 60.dp)
                            .testTag("mask_tool_color")
                    )
                    MaskToolTabButton(
                        icon = Icons.Rounded.AutoFixHigh,
                        label = stringResource(R.string.editor_mask_tool_refine),
                        selected = activeTool == MaskToolMode.REFINE,
                        activeColor = accent,
                        onClick = { onSelectTool(MaskToolMode.REFINE) },
                        modifier = Modifier
                            .widthIn(min = 60.dp)
                            .testTag("mask_tool_refine")
                    )
                }
            }
        }
    }
}

@Composable
internal fun MaskToolTabButton(
    icon: ImageVector,
    label: String,
    selected: Boolean,
    activeColor: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .minimumInteractiveComponentSize()
            .clip(RoundedCornerShape(16.dp))
            .background(if (selected) activeColor.copy(alpha = 0.16f) else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(vertical = 6.dp, horizontal = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = if (selected) activeColor else Color(0xFFD1D5DB),
            modifier = Modifier.size(20.dp)
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = if (selected) activeColor else Color(0xFFB5BDCB),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
internal fun MaskMicroPill(
    label: String,
    selected: Boolean,
    accentColor: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(999.dp),
        color = if (selected) accentColor.copy(alpha = 0.22f) else Color(0xCC161B26),
        border = BorderStroke(1.dp, if (selected) accentColor else Color(0xFF2E3646)),
        modifier = modifier.minimumInteractiveComponentSize()
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = if (selected) accentColor else Color(0xFFC5CCD9),
            modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp)
        )
    }
}

@Composable
internal fun MaskIconPill(
    icon: ImageVector,
    label: String,
    highlighted: Boolean,
    highlightColor: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(999.dp),
        color = if (highlighted) highlightColor.copy(alpha = 0.22f) else Color(0xCC161B26),
        border = BorderStroke(1.dp, if (highlighted) highlightColor else Color(0xFF2E3646)),
        modifier = modifier.minimumInteractiveComponentSize()
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = if (highlighted) highlightColor else Color(0xFFD1D5DB),
                modifier = Modifier.size(14.dp)
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = if (highlighted) highlightColor else Color(0xFFD1D5DB),
                maxLines = 1
            )
        }
    }
}

@Composable
internal fun MaskValueStepper(
    label: String,
    valueText: String,
    onDecrement: () -> Unit,
    onIncrement: () -> Unit,
    tagPrefix: String
) {
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(Color(0xFF171C27))
            .padding(horizontal = 4.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        Box(
            modifier = Modifier
                .minimumInteractiveComponentSize()
                .size(28.dp)
                .clip(CircleShape)
                .clickable(onClick = onDecrement)
                .testTag("${tagPrefix}_dec"),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Rounded.Remove,
                contentDescription = stringResource(R.string.action_decrease_param, label),
                tint = Color(0xFFD1D5DB),
                modifier = Modifier.size(14.dp)
            )
        }
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.padding(horizontal = 2.dp)
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = Color(0xFF8B94A6),
                maxLines = 1
            )
            Text(
                text = valueText,
                style = MonoBadgeStyle,
                color = Color(0xFFF3F4F6),
                maxLines = 1
            )
        }
        Box(
            modifier = Modifier
                .minimumInteractiveComponentSize()
                .size(28.dp)
                .clip(CircleShape)
                .clickable(onClick = onIncrement)
                .testTag("${tagPrefix}_inc"),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Rounded.Add,
                contentDescription = stringResource(R.string.action_increase_param, label),
                tint = Color(0xFFD1D5DB),
                modifier = Modifier.size(14.dp)
            )
        }
    }
}
