package com.example.ui.editor

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoFixHigh
import androidx.compose.material.icons.rounded.Brush
import androidx.compose.material.icons.rounded.Cloud
import androidx.compose.material.icons.rounded.Colorize
import androidx.compose.material.icons.rounded.Contrast
import androidx.compose.material.icons.rounded.FilterTiltShift
import androidx.compose.material.icons.rounded.Gradient
import androidx.compose.material.icons.rounded.InvertColors
import androidx.compose.material.icons.rounded.Landscape
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.core.graph.EditNode
import com.example.core.imaging.MaskCombineMode
import com.example.core.imaging.MaskComponent
import com.example.core.imaging.NodeMaskStack
import com.example.core.imaging.SubjectMaskTarget
import com.example.ui.theme.MonoBadgeStyle
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Modular selective-masks management section inside [EditorLayersSheet].
 * Displays global mask invert/opacity, quick jump to canvas Mask Refine mode, and individual
 * ordered mask components with combine-mode cycling, visibility, invert, duplicate, and delete.
 */
@Composable
internal fun NodeMasksSection(
    node: EditNode,
    maskStack: NodeMaskStack?,
    onEditMask: (String?) -> Unit,
    onQuickAddSubjectMask: (SubjectMaskTarget) -> Unit = {},
    onRefineMask: () -> Unit,
    onToggleComponentEnabled: (String) -> Unit,
    onToggleComponentInverted: (String) -> Unit,
    onCycleCombineMode: (MaskComponent) -> Unit,
    onDuplicateComponent: (String) -> Unit,
    onRemoveComponent: (String) -> Unit,
    onToggleGlobalInverted: () -> Unit,
    onAdjustGlobalOpacity: (Float) -> Unit,
    onClearMask: () -> Unit
) {
    val accent = MaterialTheme.colorScheme.primary
    val hasComponents = maskStack != null && !maskStack.isEmpty

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("layers_mask_section"),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "${node.label.uppercase(Locale.US)}  •  ${stringResource(R.string.editor_layers_masks_section)}",
                style = MonoBadgeStyle,
                color = if (hasComponents) Color(0xFF38BDF8) else Color(0xFF9AA2B1),
                modifier = Modifier.weight(1f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (hasComponents) {
                    TextButton(
                        onClick = onRefineMask,
                        modifier = Modifier.testTag("layers_refine_mask_button")
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.AutoFixHigh,
                            contentDescription = null,
                            modifier = Modifier
                                .padding(end = 4.dp)
                                .size(15.dp)
                        )
                        Text(stringResource(R.string.editor_layers_mask_refine))
                    }
                }
                TextButton(
                    onClick = { onEditMask(null) },
                    modifier = Modifier.testTag("layers_edit_mask_button")
                ) {
                    Text(
                        if (hasComponents) stringResource(R.string.editor_layers_edit_mask)
                        else stringResource(R.string.editor_layers_add_mask)
                    )
                }
            }
        }

        // Quick 1-tap offline Subject & Background smart mask actions
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            FilterChip(
                selected = maskStack?.components?.any {
                    it is MaskComponent.SubjectSegmentation && it.target == SubjectMaskTarget.SUBJECT && it.isEnabled
                } == true,
                onClick = { onQuickAddSubjectMask(SubjectMaskTarget.SUBJECT) },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Rounded.Person,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                },
                label = {
                    Text(
                        text = stringResource(R.string.editor_layers_mask_subject),
                        style = MaterialTheme.typography.labelSmall
                    )
                },
                modifier = Modifier.testTag("layers_quick_mask_subject")
            )
            FilterChip(
                selected = maskStack?.components?.any {
                    it is MaskComponent.SubjectSegmentation && it.target == SubjectMaskTarget.BACKGROUND && it.isEnabled
                } == true,
                onClick = { onQuickAddSubjectMask(SubjectMaskTarget.BACKGROUND) },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Rounded.Landscape,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                },
                label = {
                    Text(
                        text = stringResource(R.string.editor_layers_mask_background),
                        style = MaterialTheme.typography.labelSmall
                    )
                },
                modifier = Modifier.testTag("layers_quick_mask_background")
            )
            FilterChip(
                selected = maskStack?.components?.any {
                    it is MaskComponent.SubjectSegmentation && it.target == SubjectMaskTarget.SKY && it.isEnabled
                } == true,
                onClick = { onQuickAddSubjectMask(SubjectMaskTarget.SKY) },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Rounded.Cloud,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                },
                label = {
                    Text(
                        text = stringResource(R.string.editor_layers_mask_sky),
                        style = MaterialTheme.typography.labelSmall
                    )
                },
                modifier = Modifier.testTag("layers_quick_mask_sky")
            )
        }

        if (hasComponents && maskStack != null) {
            if (!maskStack.refinement.isNeutral()) {
                Surface(
                    onClick = onRefineMask,
                    shape = RoundedCornerShape(10.dp),
                    color = accent.copy(alpha = 0.14f),
                    border = BorderStroke(1.dp, accent.copy(alpha = 0.55f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .minimumInteractiveComponentSize()
                        .testTag("layers_mask_refinement_badge")
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.AutoFixHigh,
                            contentDescription = null,
                            tint = accent,
                            modifier = Modifier.size(15.dp)
                        )
                        Text(
                            text = maskStack.refinement.summaryBadge(),
                            style = MonoBadgeStyle,
                            color = Color(0xFFE5E7EB),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }

            // Global mask opacity, global invert, and clear all
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                FilterChip(
                    selected = maskStack.inverted,
                    onClick = onToggleGlobalInverted,
                    label = { Text(stringResource(R.string.editor_mask_invert), style = MaterialTheme.typography.labelSmall) },
                    modifier = Modifier.testTag("layers_mask_global_invert")
                )
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = Color(0xFF171B24),
                    border = BorderStroke(1.dp, Color(0xFF282F3D))
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        IconButton(
                            onClick = { onAdjustGlobalOpacity(-0.10f) },
                            modifier = Modifier.testTag("layers_mask_opacity_dec")
                        ) {
                            Icon(
                                Icons.Rounded.Remove,
                                contentDescription = stringResource(
                                    R.string.action_decrease_param,
                                    stringResource(R.string.editor_mask_opacity)
                                ),
                                modifier = Modifier.size(16.dp)
                            )
                        }
                        Text(
                            text = "${stringResource(R.string.editor_mask_opacity)} ${(maskStack.clampedOpacity * 100f).roundToInt()}%",
                            style = MonoBadgeStyle,
                            color = Color(0xFFE5E7EB)
                        )
                        IconButton(
                            onClick = { onAdjustGlobalOpacity(+0.10f) },
                            modifier = Modifier.testTag("layers_mask_opacity_inc")
                        ) {
                            Icon(
                                Icons.Rounded.Add,
                                contentDescription = stringResource(
                                    R.string.action_increase_param,
                                    stringResource(R.string.editor_mask_opacity)
                                ),
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                }
                TextButton(
                    onClick = onClearMask,
                    modifier = Modifier.testTag("layers_mask_clear_all")
                ) {
                    Text(stringResource(R.string.editor_mask_clear_short), color = MaterialTheme.colorScheme.error)
                }
            }

            // Individual mask component rows
            maskStack.components.forEach { comp ->
                MaskComponentLayerRow(
                    component = comp,
                    accent = accent,
                    onEdit = { onEditMask(comp.id) },
                    onToggleEnabled = { onToggleComponentEnabled(comp.id) },
                    onToggleInverted = { onToggleComponentInverted(comp.id) },
                    onCycleCombine = { onCycleCombineMode(comp) },
                    onDuplicate = { onDuplicateComponent(comp.id) },
                    onDelete = { onRemoveComponent(comp.id) }
                )
            }
        } else {
            Text(
                text = stringResource(R.string.editor_layers_mask_empty_hint),
                style = MaterialTheme.typography.bodySmall,
                color = Color(0xFF8B94A6)
            )
        }
    }
}

@Composable
private fun MaskComponentLayerRow(
    component: MaskComponent,
    accent: Color,
    onEdit: () -> Unit,
    onToggleEnabled: () -> Unit,
    onToggleInverted: () -> Unit,
    onCycleCombine: () -> Unit,
    onDuplicate: () -> Unit,
    onDelete: () -> Unit
) {
    val icon = when (component) {
        is MaskComponent.RadialGradient -> Icons.Rounded.FilterTiltShift
        is MaskComponent.LinearGradient -> Icons.Rounded.Gradient
        is MaskComponent.BrushLayer -> Icons.Rounded.Brush
        is MaskComponent.LuminanceRange -> Icons.Rounded.Contrast
        is MaskComponent.ColorRange -> Icons.Rounded.Colorize
        is MaskComponent.SubjectSegmentation -> when (component.target) {
            SubjectMaskTarget.SUBJECT -> Icons.Rounded.Person
            SubjectMaskTarget.BACKGROUND -> Icons.Rounded.Landscape
            SubjectMaskTarget.SKY -> Icons.Rounded.Cloud
        }
    }
    val subtitle = when (component) {
        is MaskComponent.RadialGradient -> "Feather ${(component.feather * 100f).roundToInt()}% • Op ${(component.opacity * 100f).roundToInt()}%"
        is MaskComponent.LinearGradient -> "Feather ${(component.feather * 100f).roundToInt()}% • Op ${(component.opacity * 100f).roundToInt()}%"
        is MaskComponent.BrushLayer -> "${component.strokes.size} strokes • Op ${(component.opacity * 100f).roundToInt()}%"
        is MaskComponent.LuminanceRange -> "${(component.minLuminance * 100f).roundToInt()}–${(component.maxLuminance * 100f).roundToInt()}% • Op ${(component.opacity * 100f).roundToInt()}%"
        is MaskComponent.ColorRange -> "Tol ${(component.colorTolerance * 100f).roundToInt()}% • Sm ${(component.smoothness * 100f).roundToInt()}% • Op ${(component.opacity * 100f).roundToInt()}%"
        is MaskComponent.SubjectSegmentation -> {
            val qual = if (component.isFallback) "Fallback" else "${(component.confidence * 100f).roundToInt()}% fit"
            "${component.target.displayName} • $qual • Op ${(component.opacity * 100f).roundToInt()}%"
        }
    }

    Surface(
        shape = RoundedCornerShape(12.dp),
        color = Color(0xFF171B24),
        border = BorderStroke(1.dp, if (component.isEnabled) Color(0xFF2D3546) else Color(0xFF1F2430)),
        modifier = Modifier
            .fillMaxWidth()
            .minimumInteractiveComponentSize()
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onEdit)
            .testTag("layers_mask_row_${component.id}")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (component.isEnabled) Color(0xFF38BDF8) else Color(0xFF4B5563),
                modifier = Modifier.size(18.dp)
            )
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = component.label,
                        style = MaterialTheme.typography.labelMedium,
                        color = if (component.isEnabled) Color(0xFFF3F4F6) else Color(0xFF6B7280),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Surface(
                        onClick = onCycleCombine,
                        shape = RoundedCornerShape(6.dp),
                        color = if (component.combineMode == MaskCombineMode.SUBTRACT) {
                            Color(0x33FF4D6D)
                        } else {
                            accent.copy(alpha = 0.18f)
                        },
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("layers_mask_combine_${component.id}")
                    ) {
                        Text(
                            text = component.combineMode.shortLabel,
                            style = MonoBadgeStyle,
                            color = if (component.combineMode == MaskCombineMode.SUBTRACT) Color(0xFFFF4D6D) else accent,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                }
                Text(
                    text = if (component.inverted) "$subtitle • Inv" else subtitle,
                    style = MonoBadgeStyle,
                    color = Color(0xFF8B94A6),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            IconButton(
                onClick = onToggleEnabled,
                modifier = Modifier.testTag("layers_mask_toggle_${component.id}")
            ) {
                Icon(
                    imageVector = if (component.isEnabled) Icons.Outlined.Visibility else Icons.Outlined.VisibilityOff,
                    contentDescription = stringResource(R.string.editor_layers_mask_toggle),
                    tint = if (component.isEnabled) Color(0xFFE5E7EB) else Color(0xFF4B5563),
                    modifier = Modifier.size(18.dp)
                )
            }
            IconButton(
                onClick = onToggleInverted,
                modifier = Modifier.testTag("layers_mask_invert_${component.id}")
            ) {
                Icon(
                    imageVector = Icons.Rounded.InvertColors,
                    contentDescription = stringResource(R.string.editor_mask_invert),
                    tint = if (component.inverted) accent else Color(0xFF8B94A6),
                    modifier = Modifier.size(18.dp)
                )
            }
            IconButton(
                onClick = onDuplicate,
                modifier = Modifier.testTag("layers_mask_dup_${component.id}")
            ) {
                Icon(
                    imageVector = Icons.Outlined.ContentCopy,
                    contentDescription = stringResource(R.string.editor_layers_mask_duplicate),
                    tint = Color(0xFF9AA2B1),
                    modifier = Modifier.size(17.dp)
                )
            }
            IconButton(
                onClick = onDelete,
                modifier = Modifier.testTag("layers_mask_del_${component.id}")
            ) {
                Icon(
                    imageVector = Icons.Outlined.DeleteOutline,
                    contentDescription = stringResource(R.string.editor_layers_mask_delete),
                    tint = MaterialTheme.colorScheme.error,
                    modifier = Modifier.size(18.dp)
                )
            }
        }
    }
}
