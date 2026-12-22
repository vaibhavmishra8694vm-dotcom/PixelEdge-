package com.example.ui.editor

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.BookmarkAdd
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.FormatAlignCenter
import androidx.compose.material.icons.rounded.FormatAlignLeft
import androidx.compose.material.icons.rounded.FormatAlignRight
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.core.imaging.StudioFontFamily
import com.example.core.imaging.TextHorizontalAlign
import com.example.core.imaging.TextOverlayItem
import com.example.core.imaging.TextStyleCatalog
import com.example.core.imaging.TextStylePreset
import com.example.ui.theme.MonoSpecStyle
import java.util.UUID
import kotlin.math.roundToInt

private val textSwatches = listOf(
    0xFFFFFFFFL,
    0xFF141416L,
    0xFFFFE082L,
    0xFFFF9A3CL,
    0xFFFF6B6BL,
    0xFF7CF7FFL,
    0xFF9DE6B8L,
    0xFFD8B4FEL
)

/**
 * Compact docked quick-bar for the multi-item Text Overlay tool.
 * Supports adding/duplicating/deleting items, 16+ ready styles, Save as Style,
 * 10 bundled fonts (incl. Hindi Devanagari), size/opacity/spacing/outline/shadow/BG box.
 */
@Composable
fun EditorTextQuickBar(
    items: List<TextOverlayItem>,
    selectedItemId: String?,
    customStyles: List<TextStylePreset>,
    onSelectItem: (String?) -> Unit,
    onAddItem: (TextOverlayItem) -> Unit,
    onUpdateItem: (TextOverlayItem) -> Unit,
    onDuplicateItem: (String) -> Unit,
    onDeleteItem: (String) -> Unit,
    onSaveStyle: (TextStylePreset) -> Unit,
    onRequestEditText: (TextOverlayItem) -> Unit,
    modifier: Modifier = Modifier
) {
    val colorScheme = MaterialTheme.colorScheme
    val accent = colorScheme.primary
    val active = items.firstOrNull { it.id == selectedItemId } ?: items.firstOrNull()
    var showSaveStyleDialog by remember { mutableStateOf(false) }

    Surface(
        shape = RoundedCornerShape(18.dp),
        color = colorScheme.surfaceContainerLow.copy(alpha = 0.96f),
        border = BorderStroke(1.dp, colorScheme.outlineVariant),
        modifier = modifier
            .fillMaxWidth()
            .testTag("editor_text_quick_bar")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            // Top action row: Title + Add / Edit / Duplicate / Save Style / Delete
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = stringResource(R.string.editor_text_title),
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = colorScheme.onSurface
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(
                        onClick = { onAddItem(TextOverlayItem(text = "PixelEdge")) },
                        modifier = Modifier.testTag("text_add_button")
                    ) {
                        Icon(Icons.Rounded.Add, stringResource(R.string.editor_text_add), tint = accent, modifier = Modifier.size(20.dp))
                    }
                    if (active != null) {
                        IconButton(
                            onClick = { onRequestEditText(active) },
                            modifier = Modifier.testTag("text_edit_button")
                        ) {
                            Icon(Icons.Outlined.Edit, stringResource(R.string.editor_text_edit), modifier = Modifier.size(18.dp))
                        }
                        IconButton(
                            onClick = { onDuplicateItem(active.id) },
                            modifier = Modifier.testTag("text_duplicate_button")
                        ) {
                            Icon(Icons.Outlined.ContentCopy, stringResource(R.string.editor_text_duplicate), modifier = Modifier.size(18.dp))
                        }
                        IconButton(
                            onClick = { showSaveStyleDialog = true },
                            modifier = Modifier.testTag("text_save_style_button")
                        ) {
                            Icon(Icons.Outlined.BookmarkAdd, stringResource(R.string.editor_text_save_style), modifier = Modifier.size(18.dp))
                        }
                        IconButton(
                            onClick = { onDeleteItem(active.id) },
                            modifier = Modifier.testTag("text_delete_button")
                        ) {
                            Icon(Icons.Outlined.DeleteOutline, stringResource(R.string.editor_text_delete), tint = colorScheme.error, modifier = Modifier.size(18.dp))
                        }
                    }
                }
            }

            // Style presets strip (16 built-in + custom saved watermarks/styles)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                (customStyles + TextStyleCatalog.builtInStyles).forEach { preset ->
                    FilterChip(
                        selected = false,
                        onClick = {
                            val fresh = preset.template.copy(
                                id = "txt_${UUID.randomUUID().toString().take(8)}",
                                text = active?.text?.takeIf { preset.isCustom.not() && it.isNotBlank() } ?: preset.template.text
                            )
                            if (active != null) {
                                onUpdateItem(
                                    fresh.copy(
                                        id = active.id,
                                        posX = if (preset.isCustom) preset.template.posX else active.posX,
                                        posY = if (preset.isCustom) preset.template.posY else active.posY
                                    )
                                )
                            } else {
                                onAddItem(fresh)
                            }
                        },
                        label = {
                            Text(
                                text = preset.name,
                                style = MaterialTheme.typography.labelSmall,
                                maxLines = 1
                            )
                        },
                        colors = FilterChipDefaults.filterChipColors(
                            containerColor = if (preset.isCustom) accent.copy(alpha = 0.14f) else colorScheme.surfaceContainer
                        ),
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("text_style_${preset.id}")
                    )
                }
            }

            if (active != null) {
                // Font selector (10 bundled fonts incl. Hindi)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    StudioFontFamily.entries.forEach { font ->
                        val selected = active.font == font
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = if (selected) accent.copy(alpha = 0.18f) else colorScheme.surfaceContainer,
                            border = BorderStroke(1.dp, if (selected) accent else colorScheme.outlineVariant),
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .clip(RoundedCornerShape(8.dp))
                                .clickable { onUpdateItem(active.copy(font = font)) }
                                .testTag("text_font_${font.name.lowercase()}")
                        ) {
                            Text(
                                text = font.displayName,
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
                                ),
                                color = if (selected) accent else colorScheme.onSurface,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                            )
                        }
                    }
                }

                // Color swatches + Alignment
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    textSwatches.forEach { argb ->
                        val selected = active.colorArgb == argb
                        Box(
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .clickable { onUpdateItem(active.copy(colorArgb = argb)) },
                            contentAlignment = Alignment.Center
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(22.dp)
                                    .clip(CircleShape)
                                    .background(Color(argb))
                                    .border(
                                        width = if (selected) 2.5.dp else 1.dp,
                                        color = if (selected) accent else colorScheme.outline,
                                        shape = CircleShape
                                    )
                            )
                        }
                    }
                    IconButton(onClick = { onUpdateItem(active.copy(align = TextHorizontalAlign.LEFT)) }) {
                        Icon(
                            Icons.Rounded.FormatAlignLeft,
                            stringResource(R.string.editor_text_align_left),
                            tint = if (active.align == TextHorizontalAlign.LEFT) accent else colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                    IconButton(onClick = { onUpdateItem(active.copy(align = TextHorizontalAlign.CENTER)) }) {
                        Icon(
                            Icons.Rounded.FormatAlignCenter,
                            stringResource(R.string.editor_text_align_center),
                            tint = if (active.align == TextHorizontalAlign.CENTER) accent else colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                    IconButton(onClick = { onUpdateItem(active.copy(align = TextHorizontalAlign.RIGHT)) }) {
                        Icon(
                            Icons.Rounded.FormatAlignRight,
                            stringResource(R.string.editor_text_align_right),
                            tint = if (active.align == TextHorizontalAlign.RIGHT) accent else colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }

                // Size, Opacity, Outline sliders
                TextSliderRow(
                    label = stringResource(R.string.editor_text_size),
                    valueText = "${(active.sizePct * 100f).roundToInt()}%",
                    value = active.sizePct,
                    valueRange = 0.02f..0.24f,
                    onValueChange = { onUpdateItem(active.copy(sizePct = it)) }
                )
                TextSliderRow(
                    label = stringResource(R.string.editor_text_opacity),
                    valueText = "${(active.opacity * 100f).roundToInt()}%",
                    value = active.opacity,
                    valueRange = 0.05f..1f,
                    onValueChange = { onUpdateItem(active.copy(opacity = it)) }
                )
                TextSliderRow(
                    label = stringResource(R.string.editor_text_outline),
                    valueText = "${(active.outlineWidthPct * 1000f).roundToInt()}",
                    value = active.outlineWidthPct,
                    valueRange = 0f..0.02f,
                    onValueChange = { onUpdateItem(active.copy(outlineWidthPct = it)) }
                )

                // Shadow & Background box toggles
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(stringResource(R.string.editor_text_shadow), style = MaterialTheme.typography.labelSmall)
                        Switch(
                            checked = active.shadowEnabled,
                            onCheckedChange = { onUpdateItem(active.copy(shadowEnabled = it)) }
                        )
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(stringResource(R.string.editor_text_bg_box), style = MaterialTheme.typography.labelSmall)
                        Switch(
                            checked = active.bgEnabled,
                            onCheckedChange = { onUpdateItem(active.copy(bgEnabled = it)) }
                        )
                    }
                }
            } else {
                Text(
                    text = stringResource(R.string.editor_text_empty_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 4.dp)
                )
            }
        }
    }

    if (showSaveStyleDialog && active != null) {
        var styleName by remember { mutableStateOf("My Style") }
        AlertDialog(
            onDismissRequest = { showSaveStyleDialog = false },
            title = { Text(stringResource(R.string.editor_text_save_style)) },
            text = {
                OutlinedTextField(
                    value = styleName,
                    onValueChange = { styleName = it },
                    label = { Text(stringResource(R.string.editor_text_style_name)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val cleanName = styleName.trim().ifBlank { "My Style" }
                        onSaveStyle(
                            TextStylePreset(
                                id = "custom_${UUID.randomUUID().toString().take(8)}",
                                name = cleanName,
                                isCustom = true,
                                template = active
                            )
                        )
                        showSaveStyleDialog = false
                    }
                ) {
                    Text(stringResource(R.string.editor_common_layer_save))
                }
            },
            dismissButton = {
                TextButton(onClick = { showSaveStyleDialog = false }) {
                    Text(stringResource(R.string.editor_common_layer_cancel))
                }
            }
        )
    }
}

@Composable
private fun TextSliderRow(
    label: String,
    valueText: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    onValueChange: (Float) -> Unit
) {
    val colorScheme = MaterialTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(32.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = colorScheme.onSurfaceVariant,
            modifier = Modifier.width(58.dp)
        )
        Slider(
            value = value.coerceIn(valueRange.start, valueRange.endInclusive),
            onValueChange = onValueChange,
            valueRange = valueRange,
            colors = SliderDefaults.colors(
                thumbColor = colorScheme.primary,
                activeTrackColor = colorScheme.primary
            ),
            modifier = Modifier.weight(1f)
        )
        Text(
            text = valueText,
            style = MonoSpecStyle,
            color = colorScheme.primary,
            modifier = Modifier.width(38.dp),
            textAlign = TextAlign.End
        )
    }
}
