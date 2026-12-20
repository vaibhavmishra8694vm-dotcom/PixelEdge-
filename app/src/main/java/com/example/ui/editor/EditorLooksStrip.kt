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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.RestartAlt
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ImportExport
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.core.imaging.ActiveLookMetadata
import com.example.core.imaging.LookPackCategory
import com.example.core.imaging.LookPreviewSwatch
import com.example.core.imaging.StudioLookCatalog
import com.example.core.imaging.StudioLookEngine
import com.example.core.imaging.StudioLookPreset
import com.example.ui.theme.LocalStudioColors
import com.example.ui.theme.MonoBadgeStyle
import com.example.ui.theme.MonoSpecStyle
import java.util.Locale

/**
 * Floating darkroom filmstrip for Style Packs, Film Simulations, and user-created Custom Presets.
 * Supports 1-tap non-destructive application, continuous 0%–150% Look Strength scaling,
 * and quick preset saving/management while keeping the canvas visible.
 */
@Composable
fun EditorLooksStrip(
    activeLook: ActiveLookMetadata?,
    selectedCategory: LookPackCategory,
    customPresets: List<StudioLookPreset>,
    canSaveCustomPreset: Boolean,
    onSelectCategory: (LookPackCategory) -> Unit,
    onApplyLook: (StudioLookPreset) -> Unit,
    onStrengthChange: (Float) -> Unit,
    onClearLook: () -> Unit,
    onOpenSavePreset: () -> Unit,
    onOpenPackManager: () -> Unit,
    onManageCustomPreset: (StudioLookPreset) -> Unit,
    onDone: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colorScheme = MaterialTheme.colorScheme
    val accent = colorScheme.primary
    val visibleLooks = remember(selectedCategory, customPresets) {
        StudioLookCatalog.filterLooks(customPresets = customPresets, category = selectedCategory)
    }

    Surface(
        color = colorScheme.surfaceContainerLow,
        modifier = modifier
            .fillMaxWidth()
            .testTag("editor_looks_strip")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            // Header: active look attribution + Save + Reset + Done
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.AutoAwesome,
                        contentDescription = null,
                        tint = accent,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = activeLook?.lookName ?: stringResource(R.string.editor_looks_title),
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (activeLook != null) {
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = accent.copy(alpha = 0.16f),
                            border = BorderStroke(1.dp, accent.copy(alpha = 0.55f))
                        ) {
                            Text(
                                text = StudioLookEngine.formatStrengthPercent(activeLook.strength),
                                style = MonoBadgeStyle,
                                color = accent,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                            )
                        }
                    }
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton(
                        onClick = onOpenSavePreset,
                        enabled = canSaveCustomPreset,
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("editor_looks_save_preset_button")
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Add,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(3.dp))
                        Text(
                            text = stringResource(R.string.editor_looks_save_preset),
                            style = MaterialTheme.typography.labelMedium
                        )
                    }

                    IconButton(
                        onClick = onOpenPackManager,
                        modifier = Modifier.testTag("editor_looks_pack_button")
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.ImportExport,
                            contentDescription = stringResource(R.string.editor_looks_pack_backup),
                            tint = colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(19.dp)
                        )
                    }

                    if (activeLook != null) {
                        IconButton(
                            onClick = onClearLook,
                            modifier = Modifier.testTag("editor_looks_reset_button")
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.RestartAlt,
                                contentDescription = stringResource(R.string.editor_looks_reset),
                                tint = colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(19.dp)
                            )
                        }
                    }

                    Surface(
                        onClick = onDone,
                        shape = RoundedCornerShape(999.dp),
                        color = accent,
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("editor_looks_done_button")
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Check,
                                contentDescription = null,
                                tint = colorScheme.onPrimary,
                                modifier = Modifier.size(15.dp)
                            )
                            Text(
                                text = stringResource(R.string.editor_looks_done),
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                                color = colorScheme.onPrimary
                            )
                        }
                    }
                }
            }

            // Style Pack category chips
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                LookPackCategory.entries.forEach { cat ->
                    val label = if (cat == LookPackCategory.CUSTOM && customPresets.isNotEmpty()) {
                        "${cat.label} (${customPresets.size})"
                    } else {
                        cat.label
                    }
                    val selected = selectedCategory == cat
                    FilterChip(
                        selected = selected,
                        onClick = { onSelectCategory(cat) },
                        label = {
                            Text(
                                text = label,
                                style = MaterialTheme.typography.labelSmall,
                                maxLines = 1
                            )
                        },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = accent.copy(alpha = 0.18f),
                            selectedLabelColor = colorScheme.onSurface,
                            containerColor = colorScheme.surfaceContainer,
                            labelColor = colorScheme.onSurfaceVariant
                        ),
                        border = FilterChipDefaults.filterChipBorder(
                            enabled = true,
                            selected = selected,
                            borderColor = colorScheme.outlineVariant,
                            selectedBorderColor = accent.copy(alpha = 0.7f)
                        ),
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("look_pack_cat_${cat.name.lowercase(Locale.US)}")
                    )
                }
            }

            // Look Strength slider (0%..150%) when a look is active
            if (activeLook != null) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = stringResource(R.string.editor_looks_strength),
                        style = MaterialTheme.typography.labelSmall,
                        color = colorScheme.onSurfaceVariant
                    )
                    Slider(
                        value = activeLook.strength.coerceIn(
                            StudioLookEngine.MIN_LOOK_STRENGTH,
                            StudioLookEngine.MAX_LOOK_STRENGTH
                        ),
                        onValueChange = onStrengthChange,
                        valueRange = StudioLookEngine.MIN_LOOK_STRENGTH..StudioLookEngine.MAX_LOOK_STRENGTH,
                        colors = SliderDefaults.colors(
                            thumbColor = accent,
                            activeTrackColor = accent,
                            inactiveTrackColor = colorScheme.surfaceContainerHighest
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .testTag("editor_look_strength_slider")
                    )
                    Surface(
                        onClick = { onStrengthChange(StudioLookEngine.DEFAULT_LOOK_STRENGTH) },
                        shape = RoundedCornerShape(8.dp),
                        color = colorScheme.surfaceContainerHigh,
                        modifier = Modifier.minimumInteractiveComponentSize()
                    ) {
                        Text(
                            text = StudioLookEngine.formatStrengthPercent(activeLook.strength),
                            style = MonoSpecStyle,
                            color = accent,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                    }
                }
            }

            // Filmstrip of looks & custom presets
            if (selectedCategory == LookPackCategory.CUSTOM && visibleLooks.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 12.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = stringResource(R.string.editor_looks_empty_custom),
                        style = MaterialTheme.typography.bodySmall,
                        color = colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center
                    )
                }
            } else {
                LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    contentPadding = PaddingValues(vertical = 2.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("editor_looks_carousel")
                ) {
                    item(key = "look_neutral") {
                        LookNeutralCard(
                            isSelected = activeLook == null,
                            onClick = onClearLook
                        )
                    }
                    items(visibleLooks, key = { it.id }) { look ->
                        LookPresetCard(
                            look = look,
                            isSelected = activeLook?.lookId == look.id,
                            onClick = { onApplyLook(look) },
                            onManageCustom = if (!look.isBuiltIn) {
                                { onManageCustomPreset(look) }
                            } else {
                                null
                            }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun LookNeutralCard(
    isSelected: Boolean,
    onClick: () -> Unit
) {
    val colorScheme = MaterialTheme.colorScheme
    val accent = colorScheme.primary
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = if (isSelected) accent.copy(alpha = 0.16f) else colorScheme.surfaceContainer,
        border = BorderStroke(1.dp, if (isSelected) accent else colorScheme.outlineVariant),
        modifier = Modifier
            .width(84.dp)
            .minimumInteractiveComponentSize()
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
            .testTag("look_card_neutral")
    ) {
        Column(
            modifier = Modifier.padding(8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(38.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(
                        Brush.linearGradient(
                            colors = listOf(
                                colorScheme.outline,
                                colorScheme.onSurfaceVariant,
                                colorScheme.surfaceContainerHighest
                            )
                        )
                    )
            )
            Text(
                text = stringResource(R.string.editor_looks_none),
                style = MaterialTheme.typography.labelMedium,
                color = if (isSelected) accent else colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = stringResource(R.string.editor_look_raw_tag),
                style = MaterialTheme.typography.labelSmall,
                color = colorScheme.onSurfaceVariant,
                maxLines = 1
            )
        }
    }
}

@Composable
private fun LookPresetCard(
    look: StudioLookPreset,
    isSelected: Boolean,
    onClick: () -> Unit,
    onManageCustom: (() -> Unit)?
) {
    val colorScheme = MaterialTheme.colorScheme
    val studioColors = LocalStudioColors.current
    val accent = colorScheme.primary
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = if (isSelected) accent.copy(alpha = 0.16f) else colorScheme.surfaceContainer,
        border = BorderStroke(1.dp, if (isSelected) accent else colorScheme.outlineVariant),
        modifier = Modifier
            .width(106.dp)
            .minimumInteractiveComponentSize()
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
            .testTag("look_card_${look.id}")
    ) {
        Box(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(8.dp),
                verticalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                LookSwatchStrip(swatch = look.swatch)
                Text(
                    text = look.name,
                    style = MaterialTheme.typography.labelMedium.copy(
                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium
                    ),
                    color = colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = if (look.isBuiltIn) {
                        look.category.label
                    } else {
                        stringResource(R.string.editor_look_custom_tag)
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = if (!look.isBuiltIn) studioColors.maskCyan else colorScheme.onSurfaceVariant,
                    maxLines = 1
                )
            }
            if (onManageCustom != null) {
                IconButton(
                    onClick = onManageCustom,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .testTag("look_manage_${look.id}")
                ) {
                    Box(
                        modifier = Modifier
                            .size(22.dp)
                            .clip(CircleShape)
                            .background(studioColors.photoScrim),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.MoreHoriz,
                            contentDescription = stringResource(R.string.editor_looks_manage_desc),
                            tint = studioColors.photoOnScrim,
                            modifier = Modifier.size(15.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun LookSwatchStrip(
    swatch: LookPreviewSwatch,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(38.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(
                Brush.linearGradient(
                    colors = listOf(
                        Color(swatch.shadowArgb),
                        Color(swatch.midtoneArgb),
                        Color(swatch.highlightArgb)
                    )
                )
            )
    )
}
