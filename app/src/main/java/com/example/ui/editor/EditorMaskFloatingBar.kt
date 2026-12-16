package com.example.ui.editor

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.outlined.AutoFixNormal
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoFixHigh
import androidx.compose.material.icons.rounded.Brush
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Colorize
import androidx.compose.material.icons.rounded.Contrast
import androidx.compose.material.icons.rounded.FilterTiltShift
import androidx.compose.material.icons.rounded.Gradient
import androidx.compose.material.icons.rounded.InvertColors
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.core.graph.EditNode
import com.example.core.imaging.MaskBrushSettings
import com.example.core.imaging.MaskBrushStroke
import com.example.core.imaging.MaskCombineMode
import com.example.core.imaging.MaskComponent
import com.example.core.imaging.MaskRefinementParams
import com.example.core.imaging.MaskToolMode
import com.example.ui.theme.MonoBadgeStyle
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Compact darkroom floating mask control bar pinned above navigation insets during Mask Edit Mode.
 * Keeps the photo canvas maximally unobstructed while giving instant access to:
 * - Active mask component selector & "+" add-layer button, Show Mask ruby overlay, Invert, Done.
 * - Radial / Linear / Brush / Eraser mode tabs.
 * - Context-aware Combine mode (ADD/SUB/INT) + Feather / Opacity / Brush Size / Flow / Undo / Clear.
 */
@Composable
fun EditorMaskFloatingBar(
    selectedNode: EditNode,
    activeTool: MaskToolMode,
    selectedComponentId: String?,
    showMaskOverlay: Boolean,
    brushSettings: MaskBrushSettings,
    onSelectTool: (MaskToolMode) -> Unit,
    onAddComponent: () -> Unit,
    onSelectComponent: (String) -> Unit,
    onToggleOverlay: () -> Unit,
    onToggleInvert: () -> Unit,
    onSetCombineMode: (MaskCombineMode) -> Unit,
    onAdjustFeather: (Float) -> Unit,
    onAdjustOpacity: (Float) -> Unit,
    onAdjustBrushSize: (Float) -> Unit,
    onAdjustBrushFeather: (Float) -> Unit,
    onAdjustBrushFlow: (Float) -> Unit,
    onAdjustBrushOpacity: (Float) -> Unit,
    onUndoBrushStroke: () -> Unit,
    onUpdateLuminanceRange: ((MaskComponent.LuminanceRange) -> MaskComponent.LuminanceRange) -> Unit = {},
    onApplyLuminancePreset: (MaskComponent.LuminanceRange) -> Unit = {},
    onUpdateColorRange: ((MaskComponent.ColorRange) -> MaskComponent.ColorRange) -> Unit = {},
    activeRefinementParamIndex: Int = 0,
    onSelectRefinementParam: (Int) -> Unit = {},
    onUpdateRefinement: ((MaskRefinementParams) -> MaskRefinementParams) -> Unit = {},
    onResetRefinement: () -> Unit = {},
    onClearMask: () -> Unit,
    onDone: () -> Unit,
    modifier: Modifier = Modifier
) {
    val accent = MaterialTheme.colorScheme.primary
    val rubyColor = Color(0xFFFF4D6D)
    val maskStack = selectedNode.effectiveMaskStack()
    val components = maskStack?.components.orEmpty()
    val activeComponent = maskStack?.findComponent(selectedComponentId) ?: components.lastOrNull()
    val isActiveInverted = activeComponent?.inverted ?: (maskStack?.inverted == true)
    val activeCombine = activeComponent?.combineMode ?: MaskCombineMode.ADD
    val isBrushMode = activeTool == MaskToolMode.BRUSH || activeTool == MaskToolMode.ERASER
    val brushStrokeCount = (activeComponent as? MaskComponent.BrushLayer)?.strokes?.size ?: 0

    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(
                Brush.verticalGradient(
                    colors = listOf(Color.Transparent, Color(0xC207080A), Color(0xF207080A))
                )
            )
            .navigationBarsPadding()
            .displayCutoutPadding()
            .padding(horizontal = 12.dp, vertical = 6.dp)
            .testTag("editor_mask_floating_bar"),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        // Row 1: Context controls (Combine mode + Feather/Opacity or Brush settings + Clear)
        Surface(
            shape = RoundedCornerShape(18.dp),
            color = Color(0xE011151E),
            border = BorderStroke(1.dp, Color(0xFF283040)),
            modifier = Modifier
                .widthIn(max = 580.dp)
                .fillMaxWidth()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                if (activeTool != MaskToolMode.REFINE) {
                    // Boolean combine chips (ADD / SUB / INT)
                    MaskCombineMode.entries.forEach { mode ->
                        val selected = activeCombine == mode
                        MaskMicroPill(
                            label = mode.shortLabel,
                            selected = selected,
                            accentColor = if (mode == MaskCombineMode.SUBTRACT) rubyColor else accent,
                            onClick = { onSetCombineMode(mode) },
                            modifier = Modifier.testTag("mask_combine_${mode.name.lowercase(Locale.US)}")
                        )
                    }
                }

                if (activeTool == MaskToolMode.REFINE) {
                    MaskRefinementControls(
                        refinement = maskStack?.refinement ?: MaskRefinementParams(),
                        activeParamIndex = activeRefinementParamIndex,
                        onSelectParam = onSelectRefinementParam,
                        onUpdateRefinement = onUpdateRefinement,
                        onResetRefinement = onResetRefinement
                    )
                } else if (isBrushMode) {
                    val previewDotDp = (6f + ((brushSettings.size - MaskBrushStroke.MIN_BRUSH_SIZE) /
                        (MaskBrushStroke.MAX_BRUSH_SIZE - MaskBrushStroke.MIN_BRUSH_SIZE)) * 12f)
                        .coerceIn(6f, 18f).dp
                    Box(
                        modifier = Modifier
                            .size(22.dp)
                            .clip(CircleShape)
                            .background(Color(0xFF1A202D)),
                        contentAlignment = Alignment.Center
                    ) {
                        Box(
                            modifier = Modifier
                                .size(previewDotDp)
                                .clip(CircleShape)
                                .background(if (activeTool == MaskToolMode.ERASER) Color(0xFF38BDF8) else rubyColor)
                        )
                    }
                    MaskValueStepper(
                        label = stringResource(R.string.editor_mask_size),
                        valueText = "${(brushSettings.size * 100f).roundToInt()}",
                        onDecrement = { onAdjustBrushSize(-0.01f) },
                        onIncrement = { onAdjustBrushSize(+0.01f) },
                        tagPrefix = "mask_brush_size"
                    )
                    MaskValueStepper(
                        label = stringResource(R.string.editor_mask_feather),
                        valueText = "${(brushSettings.feather * 100f).roundToInt()}%",
                        onDecrement = { onAdjustBrushFeather(-0.10f) },
                        onIncrement = { onAdjustBrushFeather(+0.10f) },
                        tagPrefix = "mask_brush_feather"
                    )
                    MaskValueStepper(
                        label = stringResource(R.string.editor_mask_flow),
                        valueText = "${(brushSettings.flow * 100f).roundToInt()}%",
                        onDecrement = { onAdjustBrushFlow(-0.10f) },
                        onIncrement = { onAdjustBrushFlow(+0.10f) },
                        tagPrefix = "mask_brush_flow"
                    )
                    MaskValueStepper(
                        label = stringResource(R.string.editor_mask_opacity),
                        valueText = "${(brushSettings.opacity * 100f).roundToInt()}%",
                        onDecrement = { onAdjustBrushOpacity(-0.10f) },
                        onIncrement = { onAdjustBrushOpacity(+0.10f) },
                        tagPrefix = "mask_brush_opacity"
                    )
                    if (brushStrokeCount > 0) {
                        MaskIconPill(
                            icon = Icons.AutoMirrored.Rounded.Undo,
                            label = stringResource(R.string.editor_undo),
                            highlighted = false,
                            highlightColor = accent,
                            onClick = onUndoBrushStroke,
                            modifier = Modifier.testTag("mask_brush_undo_button")
                        )
                    }
                } else if (activeTool == MaskToolMode.LUMA_RANGE) {
                    LuminanceRangeMaskControls(
                        component = activeComponent as? MaskComponent.LuminanceRange,
                        onApplyPreset = onApplyLuminancePreset,
                        onUpdateRange = onUpdateLuminanceRange
                    )
                    val curOpacity = activeComponent?.opacity ?: (maskStack?.clampedOpacity ?: 1f)
                    MaskValueStepper(
                        label = stringResource(R.string.editor_mask_opacity),
                        valueText = "${(curOpacity * 100f).roundToInt()}%",
                        onDecrement = { onAdjustOpacity(-0.10f) },
                        onIncrement = { onAdjustOpacity(+0.10f) },
                        tagPrefix = "mask_comp_opacity"
                    )
                } else if (activeTool == MaskToolMode.COLOR_RANGE) {
                    ColorRangeMaskControls(
                        component = activeComponent as? MaskComponent.ColorRange,
                        onUpdateRange = onUpdateColorRange
                    )
                    val curOpacity = activeComponent?.opacity ?: (maskStack?.clampedOpacity ?: 1f)
                    MaskValueStepper(
                        label = stringResource(R.string.editor_mask_opacity),
                        valueText = "${(curOpacity * 100f).roundToInt()}%",
                        onDecrement = { onAdjustOpacity(-0.10f) },
                        onIncrement = { onAdjustOpacity(+0.10f) },
                        tagPrefix = "mask_comp_opacity"
                    )
                } else {
                    val curFeather = when (activeComponent) {
                        is MaskComponent.RadialGradient -> activeComponent.feather
                        is MaskComponent.LinearGradient -> activeComponent.feather
                        is MaskComponent.LuminanceRange -> activeComponent.feather
                        is MaskComponent.ColorRange -> activeComponent.smoothness
                        else -> 0.55f
                    }
                    val curOpacity = activeComponent?.opacity ?: (maskStack?.clampedOpacity ?: 1f)
                    MaskValueStepper(
                        label = stringResource(R.string.editor_mask_feather),
                        valueText = "${(curFeather * 100f).roundToInt()}%",
                        onDecrement = { onAdjustFeather(-0.10f) },
                        onIncrement = { onAdjustFeather(+0.10f) },
                        tagPrefix = "mask_comp_feather"
                    )
                    MaskValueStepper(
                        label = stringResource(R.string.editor_mask_opacity),
                        valueText = "${(curOpacity * 100f).roundToInt()}%",
                        onDecrement = { onAdjustOpacity(-0.10f) },
                        onIncrement = { onAdjustOpacity(+0.10f) },
                        tagPrefix = "mask_comp_opacity"
                    )
                }

                MaskIconPill(
                    icon = Icons.Outlined.DeleteOutline,
                    label = stringResource(R.string.editor_mask_clear_short),
                    highlighted = false,
                    highlightColor = MaterialTheme.colorScheme.error,
                    onClick = onClearMask,
                    modifier = Modifier.testTag("mask_clear_button")
                )
            }
        }

        // Row 2: Component tabs + Overlay toggle + Invert + Done
        Row(
            modifier = Modifier
                .widthIn(max = 580.dp)
                .fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .horizontalScroll(rememberScrollState()),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                components.forEachIndexed { idx, comp ->
                    val selected = comp.id == activeComponent?.id
                    val shortTag = when (comp) {
                        is MaskComponent.RadialGradient -> "R${idx + 1}"
                        is MaskComponent.LinearGradient -> "L${idx + 1}"
                        is MaskComponent.BrushLayer -> "B${idx + 1}"
                        is MaskComponent.LuminanceRange -> "LM${idx + 1}"
                        is MaskComponent.ColorRange -> "CL${idx + 1}"
                    }
                    MaskMicroPill(
                        label = shortTag,
                        selected = selected,
                        accentColor = if (comp.isEnabled) accent else Color(0xFF6B7280),
                        onClick = { onSelectComponent(comp.id) },
                        modifier = Modifier.testTag("mask_comp_chip_${comp.id}")
                    )
                }
                Surface(
                    onClick = onAddComponent,
                    shape = RoundedCornerShape(999.dp),
                    color = Color(0xD9151922),
                    border = BorderStroke(1.dp, Color(0xFF334155)),
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("mask_add_component_button")
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Add,
                            contentDescription = stringResource(R.string.editor_mask_add_component),
                            tint = Color(0xFFE5E7EB),
                            modifier = Modifier.size(15.dp)
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.width(6.dp))

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                MaskIconPill(
                    icon = if (showMaskOverlay) Icons.Outlined.Visibility else Icons.Outlined.VisibilityOff,
                    label = stringResource(R.string.editor_mask_overlay_short),
                    highlighted = showMaskOverlay,
                    highlightColor = rubyColor,
                    onClick = onToggleOverlay,
                    modifier = Modifier.testTag("mask_overlay_toggle_button")
                )
                MaskIconPill(
                    icon = Icons.Rounded.InvertColors,
                    label = stringResource(R.string.editor_mask_invert_short),
                    highlighted = isActiveInverted,
                    highlightColor = accent,
                    onClick = onToggleInvert,
                    modifier = Modifier.testTag("mask_invert_button")
                )
                Surface(
                    onClick = onDone,
                    shape = RoundedCornerShape(999.dp),
                    color = accent,
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("mask_done_button")
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Check,
                            contentDescription = stringResource(R.string.editor_mask_done),
                            tint = Color(0xFF07080A),
                            modifier = Modifier.size(15.dp)
                        )
                        Text(
                            text = stringResource(R.string.editor_mask_done),
                            style = MonoBadgeStyle,
                            color = Color(0xFF07080A)
                        )
                    }
                }
            }
        }

        // Row 3: Horizontally scrollable 6-tool mask strip (Radial, Linear, Brush, Eraser, Luma, Color)
        Surface(
            shape = RoundedCornerShape(22.dp),
            color = Color(0xE8131720),
            border = BorderStroke(1.dp, Color(0xFF283040)),
            modifier = Modifier
                .widthIn(max = 580.dp)
                .fillMaxWidth()
                .testTag("editor_mask_tool_strip")
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 6.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                MaskToolTabButton(
                    icon = Icons.Rounded.FilterTiltShift,
                    label = stringResource(R.string.editor_mask_tool_radial),
                    selected = activeTool == MaskToolMode.RADIAL,
                    activeColor = accent,
                    onClick = { onSelectTool(MaskToolMode.RADIAL) },
                    modifier = Modifier
                        .widthIn(min = 66.dp)
                        .testTag("mask_tool_radial")
                )
                MaskToolTabButton(
                    icon = Icons.Rounded.Gradient,
                    label = stringResource(R.string.editor_mask_tool_linear),
                    selected = activeTool == MaskToolMode.LINEAR,
                    activeColor = accent,
                    onClick = { onSelectTool(MaskToolMode.LINEAR) },
                    modifier = Modifier
                        .widthIn(min = 66.dp)
                        .testTag("mask_tool_linear")
                )
                MaskToolTabButton(
                    icon = Icons.Rounded.Brush,
                    label = stringResource(R.string.editor_mask_tool_brush),
                    selected = activeTool == MaskToolMode.BRUSH,
                    activeColor = rubyColor,
                    onClick = { onSelectTool(MaskToolMode.BRUSH) },
                    modifier = Modifier
                        .widthIn(min = 66.dp)
                        .testTag("mask_tool_brush")
                )
                MaskToolTabButton(
                    icon = Icons.Outlined.AutoFixNormal,
                    label = stringResource(R.string.editor_mask_tool_eraser),
                    selected = activeTool == MaskToolMode.ERASER,
                    activeColor = Color(0xFF38BDF8),
                    onClick = { onSelectTool(MaskToolMode.ERASER) },
                    modifier = Modifier
                        .widthIn(min = 66.dp)
                        .testTag("mask_tool_eraser")
                )
                MaskToolTabButton(
                    icon = Icons.Rounded.Contrast,
                    label = stringResource(R.string.editor_mask_tool_luma),
                    selected = activeTool == MaskToolMode.LUMA_RANGE,
                    activeColor = accent,
                    onClick = { onSelectTool(MaskToolMode.LUMA_RANGE) },
                    modifier = Modifier
                        .widthIn(min = 66.dp)
                        .testTag("mask_tool_luma")
                )
                MaskToolTabButton(
                    icon = Icons.Rounded.Colorize,
                    label = stringResource(R.string.editor_mask_tool_color),
                    selected = activeTool == MaskToolMode.COLOR_RANGE,
                    activeColor = Color(0xFF38BDF8),
                    onClick = { onSelectTool(MaskToolMode.COLOR_RANGE) },
                    modifier = Modifier
                        .widthIn(min = 66.dp)
                        .testTag("mask_tool_color")
                )
                MaskToolTabButton(
                    icon = Icons.Rounded.AutoFixHigh,
                    label = stringResource(R.string.editor_mask_tool_refine),
                    selected = activeTool == MaskToolMode.REFINE,
                    activeColor = accent,
                    onClick = { onSelectTool(MaskToolMode.REFINE) },
                    modifier = Modifier
                        .widthIn(min = 66.dp)
                        .testTag("mask_tool_refine")
                )
            }
        }
    }
}

@Composable
private fun MaskToolTabButton(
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
private fun MaskMicroPill(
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
            style = MonoBadgeStyle,
            color = if (selected) accentColor else Color(0xFFC5CCD9),
            modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp)
        )
    }
}

@Composable
private fun MaskIconPill(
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
                style = MonoBadgeStyle,
                color = if (highlighted) highlightColor else Color(0xFFD1D5DB),
                maxLines = 1
            )
        }
    }
}

@Composable
private fun MaskValueStepper(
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
                contentDescription = "Decrease $label",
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
                style = MonoBadgeStyle,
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
                contentDescription = "Increase $label",
                tint = Color(0xFFD1D5DB),
                modifier = Modifier.size(14.dp)
            )
        }
    }
}
