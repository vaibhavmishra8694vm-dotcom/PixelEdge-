package com.example.ui.editor

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.DriveFileRenameOutline
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.core.imaging.ExportNamingConfig
import com.example.core.imaging.ExportNamingTemplate
import com.example.core.imaging.ExportOptions
import com.example.core.imaging.ExportPlanner
import com.example.ui.theme.MonoBadgeStyle
import com.example.ui.theme.MonoSpecStyle

@Composable
internal fun ExportNamingAndFolderSection(
    sampleDisplayName: String,
    options: ExportOptions,
    enabled: Boolean,
    onUpdateOptions: ((ExportOptions) -> ExportOptions) -> Unit
) {
    var expanded by remember { mutableStateOf(false) }
    val cleanNaming = options.namingConfig.sanitized()
    val previewFile = remember(sampleDisplayName, options) {
        ExportPlanner.buildSuggestedFileName(
            sourceDisplayName = sampleDisplayName,
            options = options,
            itemSequence = cleanNaming.sequenceStart
        )
    }

    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("export_naming_card")
    ) {
        Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
            Surface(
                onClick = { expanded = !expanded },
                color = Color.Transparent,
                modifier = Modifier
                    .fillMaxWidth()
                    .minimumInteractiveComponentSize()
                    .testTag("export_naming_toggle_button")
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        modifier = Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.DriveFileRenameOutline,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(18.dp)
                        )
                        Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                            Text(
                                text = stringResource(R.string.editor_export_naming_section),
                                style = MonoBadgeStyle,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = "Pictures/${cleanNaming.outputSubfolder}/$previewFile",
                                style = MonoSpecStyle,
                                color = MaterialTheme.colorScheme.primary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.testTag("export_naming_preview_path")
                            )
                        }
                    }
                    Icon(
                        imageVector = if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }

            AnimatedVisibility(visible = expanded) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 4.dp, bottom = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    LazyRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        contentPadding = PaddingValues(end = 4.dp),
                        modifier = Modifier.testTag("export_naming_templates_row")
                    ) {
                        items(ExportNamingTemplate.entries, key = { it.id }) { tpl ->
                            val selected = cleanNaming.template == tpl
                            val accent = MaterialTheme.colorScheme.primary
                            Surface(
                                onClick = {
                                    onUpdateOptions { opts ->
                                        opts.withNamingConfig { it.copy(template = tpl) }
                                    }
                                },
                                enabled = enabled,
                                shape = RoundedCornerShape(10.dp),
                                color = if (selected) accent.copy(alpha = 0.16f) else MaterialTheme.colorScheme.surfaceContainerLow,
                                border = BorderStroke(1.dp, if (selected) accent else MaterialTheme.colorScheme.outlineVariant),
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .testTag("export_naming_template_${tpl.id}")
                            ) {
                                Text(
                                    text = tpl.shortLabel,
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                    color = if (selected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)
                                )
                            }
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedTextField(
                            value = options.namingConfig.prefix,
                            onValueChange = { raw ->
                                onUpdateOptions { opts ->
                                    opts.withNamingConfig { it.copy(prefix = raw) }
                                }
                            },
                            enabled = enabled,
                            singleLine = true,
                            label = { Text(stringResource(R.string.editor_export_naming_prefix)) },
                            colors = namingFieldColors(),
                            modifier = Modifier
                                .weight(1f)
                                .testTag("export_naming_prefix_input")
                        )
                        OutlinedTextField(
                            value = options.namingConfig.suffix,
                            onValueChange = { raw ->
                                onUpdateOptions { opts ->
                                    opts.withNamingConfig { it.copy(suffix = raw) }
                                }
                            },
                            enabled = enabled,
                            singleLine = true,
                            label = { Text(stringResource(R.string.editor_export_naming_suffix)) },
                            colors = namingFieldColors(),
                            modifier = Modifier
                                .weight(1f)
                                .testTag("export_naming_suffix_input")
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = stringResource(R.string.editor_export_naming_sequence),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.weight(1f)
                        )
                        Switch(
                            checked = cleanNaming.includeSequence ||
                                cleanNaming.template == ExportNamingTemplate.PREFIX_DATE_SEQUENCE,
                            onCheckedChange = { checked ->
                                onUpdateOptions { opts ->
                                    opts.withNamingConfig { it.copy(includeSequence = checked) }
                                }
                            },
                            enabled = enabled &&
                                cleanNaming.template != ExportNamingTemplate.PREFIX_DATE_SEQUENCE,
                            modifier = Modifier.testTag("export_naming_sequence_switch")
                        )
                    }

                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Folder,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(16.dp)
                            )
                            Text(
                                text = stringResource(R.string.editor_export_naming_folder),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }

                        LazyRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.testTag("export_subfolder_presets_row")
                        ) {
                            items(ExportNamingConfig.SUBFOLDER_PRESETS, key = { it }) { preset ->
                                val selected = cleanNaming.outputSubfolder.equals(preset, ignoreCase = true)
                                val accent = MaterialTheme.colorScheme.primary
                                Surface(
                                    onClick = {
                                        onUpdateOptions { opts ->
                                            opts.withNamingConfig { it.copy(outputSubfolder = preset) }
                                        }
                                    },
                                    enabled = enabled,
                                    shape = RoundedCornerShape(10.dp),
                                    color = if (selected) accent.copy(alpha = 0.16f) else MaterialTheme.colorScheme.surfaceContainerLow,
                                    border = BorderStroke(1.dp, if (selected) accent else MaterialTheme.colorScheme.outlineVariant),
                                    modifier = Modifier
                                        .minimumInteractiveComponentSize()
                                        .testTag("export_subfolder_preset_${preset.replace('/', '_').lowercase()}")
                                ) {
                                    Text(
                                        text = preset,
                                        style = MonoBadgeStyle,
                                        color = if (selected) accent else MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 10.dp)
                                    )
                                }
                            }
                        }

                        OutlinedTextField(
                            value = options.namingConfig.outputSubfolder,
                            onValueChange = { raw ->
                                onUpdateOptions { opts ->
                                    opts.withNamingConfig { it.copy(outputSubfolder = raw) }
                                }
                            },
                            enabled = enabled,
                            singleLine = true,
                            placeholder = {
                                Text(stringResource(R.string.editor_export_naming_folder_hint))
                            },
                            colors = namingFieldColors(),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("export_subfolder_input")
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun namingFieldColors() = OutlinedTextFieldDefaults.colors(
    focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
    unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
    focusedBorderColor = MaterialTheme.colorScheme.primary,
    unfocusedBorderColor = MaterialTheme.colorScheme.outlineVariant,
    focusedTextColor = MaterialTheme.colorScheme.onSurface,
    unfocusedTextColor = MaterialTheme.colorScheme.onSurface,
    focusedLabelColor = MaterialTheme.colorScheme.primary,
    unfocusedLabelColor = MaterialTheme.colorScheme.onSurfaceVariant
)
