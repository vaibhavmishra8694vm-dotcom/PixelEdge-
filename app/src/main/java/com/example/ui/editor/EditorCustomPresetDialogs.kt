package com.example.ui.editor

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.core.graph.EditGraph
import com.example.core.imaging.StudioLookEngine
import com.example.core.imaging.StudioLookPreset

@Composable
fun SaveCustomPresetDialog(
    visible: Boolean,
    graph: EditGraph,
    onSave: (name: String, subtitle: String) -> Unit,
    onDismiss: () -> Unit
) {
    if (!visible) return

    var name by rememberSaveable { mutableStateOf(graph.activeLook?.lookName?.let { "$it Custom" } ?: "") }
    var subtitle by rememberSaveable { mutableStateOf("") }
    val previewSwatch = remember(graph) { StudioLookEngine.deriveSwatchFromGraph(graph) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        titleContentColor = MaterialTheme.colorScheme.onSurface,
        textContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
        title = {
            Text(
                text = stringResource(R.string.editor_preset_save_title),
                style = MaterialTheme.typography.titleMedium
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("save_custom_preset_dialog"),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                LookSwatchStrip(swatch = previewSwatch)
                OutlinedTextField(
                    value = name,
                    onValueChange = { if (it.length <= 36) name = it },
                    singleLine = true,
                    label = { Text(stringResource(R.string.editor_preset_name_label)) },
                    placeholder = { Text(stringResource(R.string.editor_preset_name_hint)) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("custom_preset_name_input")
                )
                OutlinedTextField(
                    value = subtitle,
                    onValueChange = { if (it.length <= 60) subtitle = it },
                    singleLine = true,
                    label = { Text(stringResource(R.string.editor_preset_note_label)) },
                    placeholder = { Text(stringResource(R.string.editor_preset_note_hint)) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("custom_preset_note_input")
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { onSave(name.trim(), subtitle.trim()) },
                enabled = name.trim().isNotEmpty(),
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .testTag("save_custom_preset_confirm")
            ) {
                Text(stringResource(R.string.editor_preset_save_confirm))
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.minimumInteractiveComponentSize()
            ) {
                Text(stringResource(R.string.editor_export_cancel))
            }
        }
    )
}

@Composable
fun ManageCustomPresetDialog(
    preset: StudioLookPreset?,
    onRename: (presetId: String, newName: String) -> Unit,
    onUpdateFromCurrent: (presetId: String) -> Unit,
    onExportPreset: (StudioLookPreset) -> Unit,
    onShareLookCode: (StudioLookPreset) -> Unit = {},
    onDelete: (presetId: String) -> Unit,
    onDismiss: () -> Unit
) {
    if (preset == null) return

    var editedName by rememberSaveable(preset.id) { mutableStateOf(preset.name) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        titleContentColor = MaterialTheme.colorScheme.onSurface,
        textContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
        title = {
            Text(
                text = stringResource(R.string.editor_preset_manage_title),
                style = MaterialTheme.typography.titleMedium
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("manage_custom_preset_dialog"),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                LookSwatchStrip(swatch = preset.swatch)
                OutlinedTextField(
                    value = editedName,
                    onValueChange = { if (it.length <= 36) editedName = it },
                    singleLine = true,
                    label = { Text(stringResource(R.string.editor_preset_name_label)) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("manage_preset_name_input")
                )
                OutlinedButton(
                    onClick = { onUpdateFromCurrent(preset.id) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .minimumInteractiveComponentSize()
                        .testTag("manage_preset_update_button")
                ) {
                    Text(stringResource(R.string.editor_preset_update_current))
                }
                OutlinedButton(
                    onClick = { onExportPreset(preset) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .minimumInteractiveComponentSize()
                        .testTag("manage_preset_export_button")
                ) {
                    Text(stringResource(R.string.editor_preset_export_single))
                }
                OutlinedButton(
                    onClick = { onShareLookCode(preset) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .minimumInteractiveComponentSize()
                        .testTag("manage_preset_share_code_button")
                ) {
                    Text(stringResource(R.string.editor_look_share_menu_button))
                }
                OutlinedButton(
                    onClick = { onDelete(preset.id) },
                    colors = ButtonDefaults.outlinedButtonColors(
                        contentColor = MaterialTheme.colorScheme.error
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .minimumInteractiveComponentSize()
                        .testTag("manage_preset_delete_button")
                ) {
                    Text(stringResource(R.string.editor_preset_delete))
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onRename(preset.id, editedName.trim()) },
                enabled = editedName.trim().isNotEmpty(),
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .testTag("manage_preset_rename_confirm")
            ) {
                Text(stringResource(R.string.editor_preset_rename_confirm))
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .padding(end = 4.dp)
            ) {
                Text(stringResource(R.string.editor_export_cancel))
            }
        }
    )
}
