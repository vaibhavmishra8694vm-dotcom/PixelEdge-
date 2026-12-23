package com.example.ui.editor

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.core.graph.BulkConflictPolicy
import com.example.core.graph.CopyEditsOptions
import com.example.core.graph.EditClipboardPayload
import com.example.core.graph.EditPasteMode
import com.example.core.imaging.StudioLookPreset
import com.example.domain.model.ProjectDraft
import com.example.ui.theme.MonoBadgeStyle

data class BulkApplyProgressState(
    val isRunning: Boolean = false,
    val completedCount: Int = 0,
    val totalCount: Int = 0,
    val appliedCount: Int = 0,
    val skippedCount: Int = 0,
    val failedCount: Int = 0,
    val wasCancelled: Boolean = false,
    val isFinished: Boolean = false
)

@Composable
fun CopyEditsOptionsDialog(
    visible: Boolean,
    initialOptions: CopyEditsOptions,
    onConfirmCopy: (CopyEditsOptions) -> Unit,
    onDismiss: () -> Unit
) {
    if (!visible) return
    var options by remember(initialOptions) { mutableStateOf(initialOptions) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.copy_edits_title)) },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 380.dp)
                    .verticalScroll(rememberScrollState())
                    .testTag("copy_edits_dialog"),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                CopyGroupRow(
                    label = stringResource(R.string.copy_group_tone_color),
                    checked = options.includeToneAndColor,
                    onCheckedChange = { options = options.copy(includeToneAndColor = it) },
                    testTag = "copy_opt_tone_color"
                )
                CopyGroupRow(
                    label = stringResource(R.string.copy_group_detail_optics),
                    checked = options.includeDetailAndOptics,
                    onCheckedChange = { options = options.copy(includeDetailAndOptics = it) },
                    testTag = "copy_opt_detail_optics"
                )
                CopyGroupRow(
                    label = stringResource(R.string.copy_group_looks_style),
                    checked = options.includeLooksAndStyle,
                    onCheckedChange = { options = options.copy(includeLooksAndStyle = it) },
                    testTag = "copy_opt_looks_style"
                )
                CopyGroupRow(
                    label = stringResource(R.string.copy_group_auto_masks),
                    subtitle = stringResource(R.string.copy_group_auto_masks_note),
                    checked = options.includeAutoMasks,
                    onCheckedChange = { options = options.copy(includeAutoMasks = it) },
                    testTag = "copy_opt_auto_masks"
                )
                CopyGroupRow(
                    label = stringResource(R.string.copy_group_global_masks),
                    checked = options.includeGlobalGradientMasks,
                    onCheckedChange = { options = options.copy(includeGlobalGradientMasks = it) },
                    testTag = "copy_opt_global_masks"
                )
                HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp), color = MaterialTheme.colorScheme.outlineVariant)
                CopyGroupRow(
                    label = stringResource(R.string.copy_group_crop_perspective),
                    checked = options.includeCropAndPerspective,
                    onCheckedChange = { options = options.copy(includeCropAndPerspective = it) },
                    testTag = "copy_opt_crop"
                )
                CopyGroupRow(
                    label = stringResource(R.string.copy_group_frames_text),
                    checked = options.includeFramesAndText,
                    onCheckedChange = { options = options.copy(includeFramesAndText = it) },
                    testTag = "copy_opt_frames_text"
                )
                CopyGroupRow(
                    label = stringResource(R.string.copy_group_photo_specific),
                    subtitle = stringResource(R.string.copy_group_photo_specific_note),
                    checked = options.includePhotoSpecific,
                    onCheckedChange = { options = options.copy(includePhotoSpecific = it) },
                    testTag = "copy_opt_photo_specific"
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { onConfirmCopy(options) },
                enabled = options.selectedGroupCount > 0,
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .testTag("copy_edits_confirm_button")
            ) {
                Text(stringResource(R.string.copy_edits_action))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.gallery_albums_cancel))
            }
        }
    )
}

@Composable
private fun CopyGroupRow(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    testTag: String,
    subtitle: String? = null
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .clickable { onCheckedChange(!checked) }
            .padding(vertical = 4.dp, horizontal = 2.dp)
            .testTag(testTag),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Checkbox(checked = checked, onCheckedChange = onCheckedChange)
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
            if (subtitle != null) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
fun PasteEditsDialog(
    visible: Boolean,
    clipboard: EditClipboardPayload?,
    onConfirmPaste: (EditPasteMode) -> Unit,
    onDismiss: () -> Unit
) {
    if (!visible || clipboard == null) return
    var mode by remember { mutableStateOf(EditPasteMode.MERGE) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.paste_edits_title)) },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = stringResource(R.string.paste_edits_source_summary, clipboard.sourceLabel, clipboard.nodeCount),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                ModeRadioRow(
                    label = stringResource(R.string.paste_mode_merge),
                    subtitle = stringResource(R.string.paste_mode_merge_desc),
                    selected = mode == EditPasteMode.MERGE,
                    onClick = { mode = EditPasteMode.MERGE },
                    testTag = "paste_mode_merge"
                )
                ModeRadioRow(
                    label = stringResource(R.string.paste_mode_replace),
                    subtitle = stringResource(R.string.paste_mode_replace_desc),
                    selected = mode == EditPasteMode.REPLACE,
                    onClick = { mode = EditPasteMode.REPLACE },
                    testTag = "paste_mode_replace"
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { onConfirmPaste(mode) },
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .testTag("paste_edits_confirm_button")
            ) {
                Text(stringResource(R.string.paste_edits_action))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.gallery_albums_cancel))
            }
        }
    )
}

@Composable
fun SyncEditsPickerDialog(
    visible: Boolean,
    drafts: List<ProjectDraft>,
    currentPhotoUri: String,
    onSelectDraft: (ProjectDraft) -> Unit,
    onDismiss: () -> Unit
) {
    if (!visible) return
    val candidates = remember(drafts, currentPhotoUri) {
        drafts.filter { it.photoUri != currentPhotoUri }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.sync_edits_title)) },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 320.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (candidates.isEmpty()) {
                    Text(
                        text = stringResource(R.string.sync_edits_empty),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    candidates.forEach { draft ->
                        Surface(
                            onClick = { onSelectDraft(draft) },
                            shape = MaterialTheme.shapes.small,
                            color = MaterialTheme.colorScheme.surfaceContainer,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
                                Text(
                                    text = draft.displayName,
                                    style = MaterialTheme.typography.titleSmall,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = draft.formatName,
                                    style = MonoBadgeStyle,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.action_close))
            }
        }
    )
}

@Composable
fun BulkApplyEditsDialog(
    visible: Boolean,
    selectedCount: Int,
    clipboard: EditClipboardPayload?,
    customPresets: List<StudioLookPreset>,
    onApplyClipboard: (BulkConflictPolicy) -> Unit,
    onApplyPreset: (StudioLookPreset, BulkConflictPolicy) -> Unit,
    onDismiss: () -> Unit
) {
    if (!visible) return
    var conflictPolicy by remember { mutableStateOf(BulkConflictPolicy.MERGE) }
    var selectedPresetId by remember(clipboard, customPresets) {
        mutableStateOf(if (clipboard != null) null else customPresets.firstOrNull()?.id)
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.bulk_apply_title, selectedCount)) },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 380.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = stringResource(R.string.bulk_apply_source_label),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface
                )
                if (clipboard != null) {
                    ModeRadioRow(
                        label = stringResource(R.string.bulk_apply_source_clipboard, clipboard.sourceLabel),
                        subtitle = stringResource(R.string.paste_edits_source_summary, clipboard.sourceLabel, clipboard.nodeCount),
                        selected = selectedPresetId == null,
                        onClick = { selectedPresetId = null },
                        testTag = "bulk_source_clipboard"
                    )
                }
                customPresets.forEach { preset ->
                    ModeRadioRow(
                        label = preset.name,
                        subtitle = preset.subtitle.ifBlank { null },
                        selected = selectedPresetId == preset.id,
                        onClick = { selectedPresetId = preset.id },
                        testTag = "bulk_source_preset_${preset.id}"
                    )
                }
                if (clipboard == null && customPresets.isEmpty()) {
                    Text(
                        text = stringResource(R.string.bulk_apply_no_sources),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Text(
                    text = stringResource(R.string.bulk_apply_conflict_label),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface
                )
                ModeRadioRow(
                    label = stringResource(R.string.bulk_conflict_merge),
                    selected = conflictPolicy == BulkConflictPolicy.MERGE,
                    onClick = { conflictPolicy = BulkConflictPolicy.MERGE },
                    testTag = "bulk_conflict_merge"
                )
                ModeRadioRow(
                    label = stringResource(R.string.bulk_conflict_replace),
                    selected = conflictPolicy == BulkConflictPolicy.REPLACE,
                    onClick = { conflictPolicy = BulkConflictPolicy.REPLACE },
                    testTag = "bulk_conflict_replace"
                )
                ModeRadioRow(
                    label = stringResource(R.string.bulk_conflict_skip),
                    selected = conflictPolicy == BulkConflictPolicy.SKIP_EXISTING,
                    onClick = { conflictPolicy = BulkConflictPolicy.SKIP_EXISTING },
                    testTag = "bulk_conflict_skip"
                )
                if (clipboard?.options?.includeAutoMasks == true) {
                    Text(
                        text = stringResource(R.string.bulk_apply_auto_mask_note),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        },
        confirmButton = {
            val chosenPreset = selectedPresetId?.let { id -> customPresets.firstOrNull { it.id == id } }
            val canApply = (selectedPresetId == null && clipboard != null) || chosenPreset != null
            Button(
                onClick = {
                    if (chosenPreset != null) {
                        onApplyPreset(chosenPreset, conflictPolicy)
                    } else if (clipboard != null) {
                        onApplyClipboard(conflictPolicy)
                    }
                },
                enabled = canApply && selectedCount > 0,
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .testTag("bulk_apply_confirm_button")
            ) {
                Text(stringResource(R.string.bulk_apply_cta))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.gallery_albums_cancel))
            }
        }
    )
}

@Composable
fun BulkApplyProgressDialog(
    state: BulkApplyProgressState,
    onCancel: () -> Unit,
    onDismiss: () -> Unit
) {
    if (!state.isRunning && !state.isFinished) return
    AlertDialog(
        onDismissRequest = { if (!state.isRunning) onDismiss() },
        title = {
            Text(
                stringResource(
                    if (state.isRunning) R.string.bulk_progress_title
                    else if (state.wasCancelled) R.string.bulk_progress_cancelled
                    else R.string.bulk_progress_done
                )
            )
        },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                if (state.isRunning) {
                    val progress = if (state.totalCount > 0) {
                        state.completedCount.toFloat() / state.totalCount.toFloat()
                    } else 0f
                    LinearProgressIndicator(
                        progress = { progress.coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth()
                    )
                    Text(
                        text = stringResource(R.string.bulk_progress_count, state.completedCount, state.totalCount),
                        style = MaterialTheme.typography.bodyMedium
                    )
                } else {
                    Text(
                        text = stringResource(
                            R.string.bulk_progress_summary,
                            state.appliedCount,
                            state.skippedCount,
                            state.failedCount
                        ),
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
            }
        },
        confirmButton = {
            if (state.isRunning) {
                OutlinedButton(
                    onClick = onCancel,
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("bulk_progress_cancel_button")
                ) {
                    Text(stringResource(R.string.gallery_albums_cancel))
                }
            } else {
                Button(
                    onClick = onDismiss,
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("bulk_progress_done_button")
                ) {
                    Text(stringResource(R.string.gallery_filters_done))
                }
            }
        }
    )
}

@Composable
private fun ModeRadioRow(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    testTag: String,
    subtitle: String? = null
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 2.dp, horizontal = 2.dp)
            .testTag(testTag),
        verticalAlignment = Alignment.CenterVertically
    ) {
        RadioButton(selected = selected, onClick = onClick)
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
            if (subtitle != null) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}
