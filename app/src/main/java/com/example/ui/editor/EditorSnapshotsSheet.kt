package com.example.ui.editor

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Compare
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.FileDownload
import androidx.compose.material.icons.outlined.FileUpload
import androidx.compose.material.icons.outlined.Info
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Restore
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.core.graph.EditGraph
import com.example.core.graph.EditSnapshot
import com.example.core.graph.SnapshotComparisonEngine
import com.example.core.graph.SnapshotInspectionSummary
import com.example.ui.theme.MonoBadgeStyle
import com.example.ui.theme.MonoSpecStyle
import java.text.DateFormat
import java.util.Date

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun EditorSnapshotsBottomSheet(
    visible: Boolean,
    snapshots: List<EditSnapshot>,
    currentGraph: EditGraph,
    comparingSnapshotId: String?,
    onCreateSnapshot: (String) -> Unit,
    onRenameSnapshot: (String, String) -> Unit,
    onCompareSnapshot: (String) -> Unit,
    onClearComparison: () -> Unit,
    onRestoreSnapshot: (String) -> Unit,
    onDeleteSnapshot: (String) -> Unit,
    onExportRecipe: () -> Unit = {},
    onImportRecipe: () -> Unit = {},
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    if (!visible) return
    var snapshotName by remember { mutableStateOf("") }
    var inspectedSnapshotId by remember { mutableStateOf<String?>(null) }
    var renamingSnapshot by remember { mutableStateOf<EditSnapshot?>(null) }
    var renameText by remember { mutableStateOf("") }
    val timeFormatter = remember { DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT) }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 6.dp)
            .testTag("editor_snapshots_sheet"),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = stringResource(R.string.editor_snapshots_title),
                style = MaterialTheme.typography.titleSmall
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (comparingSnapshotId != null) {
                    TextButton(
                        onClick = onClearComparison,
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("editor_snapshot_clear_compare_button")
                    ) {
                        Text(stringResource(R.string.editor_snapshot_exit_compare))
                    }
                }
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier.testTag("snapshots_close_button")
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = stringResource(R.string.action_close),
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
        }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = snapshotName,
                    onValueChange = { snapshotName = it },
                    placeholder = { Text(stringResource(R.string.editor_snapshot_name_hint)) },
                    singleLine = true,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("editor_snapshot_name_input")
                )
                Button(
                    onClick = {
                        onCreateSnapshot(snapshotName)
                        snapshotName = ""
                    },
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("editor_snapshot_create_button")
                ) {
                    Text(stringResource(R.string.editor_snapshot_save))
                }
            }

            if (snapshots.isEmpty()) {
                Text(
                    text = stringResource(R.string.editor_snapshots_empty),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 16.dp)
                )
            } else {
                LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 120.dp, max = 320.dp)
                ) {
                    items(snapshots, key = { it.id }) { snap ->
                        val summary = remember(snap, currentGraph) {
                            SnapshotComparisonEngine.inspect(snap, currentGraph)
                        }
                        val isInspecting = inspectedSnapshotId == snap.id
                        val isComparing = comparingSnapshotId == snap.id
                        SnapshotItemCard(
                            snapshot = snap,
                            summary = summary,
                            formattedTime = timeFormatter.format(Date(snap.createdAtMillis)),
                            isComparing = isComparing,
                            isInspecting = isInspecting,
                            onToggleInspect = {
                                inspectedSnapshotId = if (isInspecting) null else snap.id
                            },
                            onCompare = { onCompareSnapshot(snap.id) },
                            onRestore = { onRestoreSnapshot(snap.id) },
                            onStartRename = {
                                renamingSnapshot = snap
                                renameText = snap.name
                            },
                            onDelete = { onDeleteSnapshot(snap.id) }
                        )
                    }
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = {
                        onDismiss()
                        onExportRecipe()
                    },
                    modifier = Modifier
                        .weight(1f)
                        .minimumInteractiveComponentSize()
                        .testTag("snapshots_export_pxe_button")
                ) {
                    Icon(Icons.Outlined.FileUpload, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.size(6.dp))
                    Text(stringResource(R.string.editor_export_pxe), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                OutlinedButton(
                    onClick = {
                        onDismiss()
                        onImportRecipe()
                    },
                    modifier = Modifier
                        .weight(1f)
                        .minimumInteractiveComponentSize()
                        .testTag("snapshots_import_pxe_button")
                ) {
                    Icon(Icons.Outlined.FileDownload, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.size(6.dp))
                    Text(stringResource(R.string.editor_import_pxe), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }

            Spacer(modifier = Modifier.height(6.dp))
    }

    val renameTarget = renamingSnapshot
    if (renameTarget != null) {
        AlertDialog(
            onDismissRequest = { renamingSnapshot = null },
            title = { Text(stringResource(R.string.editor_snapshot_rename_title)) },
            text = {
                OutlinedTextField(
                    value = renameText,
                    onValueChange = { renameText = it },
                    label = { Text(stringResource(R.string.editor_snapshot_rename_label)) },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("editor_snapshot_rename_input")
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        onRenameSnapshot(renameTarget.id, renameText)
                        renamingSnapshot = null
                    },
                    enabled = renameText.isNotBlank(),
                    modifier = Modifier.testTag("editor_snapshot_rename_confirm")
                ) {
                    Text(stringResource(R.string.editor_preset_rename_confirm))
                }
            },
            dismissButton = {
                TextButton(onClick = { renamingSnapshot = null }) {
                    Text(stringResource(R.string.editor_export_cancel))
                }
            }
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SnapshotItemCard(
    snapshot: EditSnapshot,
    summary: SnapshotInspectionSummary,
    formattedTime: String,
    isComparing: Boolean,
    isInspecting: Boolean,
    onToggleInspect: () -> Unit,
    onCompare: () -> Unit,
    onRestore: () -> Unit,
    onStartRename: () -> Unit,
    onDelete: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = if (isComparing) {
            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
        } else {
            MaterialTheme.colorScheme.surfaceContainer
        },
        border = BorderStroke(
            width = if (isComparing) 1.5.dp else 1.dp,
            color = if (isComparing) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant
        ),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("editor_snapshot_item_${snapshot.id}")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 14.dp, end = 6.dp, top = 10.dp, bottom = 8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = snapshot.name,
                            style = MaterialTheme.typography.titleSmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        if (summary.matchesCurrentGraph) {
                            Surface(
                                shape = RoundedCornerShape(4.dp),
                                color = MaterialTheme.colorScheme.tertiaryContainer
                            ) {
                                Text(
                                    text = stringResource(R.string.editor_snapshot_matches_current),
                                    style = MonoBadgeStyle,
                                    color = MaterialTheme.colorScheme.onTertiaryContainer,
                                    modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
                                )
                            }
                        }
                    }
                    val diffLabel = if (summary.matchesCurrentGraph) {
                        "No diff vs current"
                    } else {
                        "${summary.diffCount} change(s) vs current"
                    }
                    val layerSuffix = if (summary.layerCount > 0) {
                        " • " + stringResource(R.string.editor_snapshot_layers_count, summary.layerCount)
                    } else ""
                    Text(
                        text = "$formattedTime • ${summary.editedNodeCount} edited$layerSuffix • $diffLabel",
                        style = MonoSpecStyle,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(
                        onClick = onToggleInspect,
                        modifier = Modifier.testTag("editor_snapshot_inspect_${snapshot.id}")
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Info,
                            contentDescription = stringResource(R.string.editor_snapshot_inspect),
                            tint = if (isInspecting) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    IconButton(
                        onClick = onCompare,
                        modifier = Modifier.testTag("editor_snapshot_compare_${snapshot.id}")
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Compare,
                            contentDescription = stringResource(R.string.editor_snapshot_compare),
                            tint = if (isComparing) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    IconButton(
                        onClick = onStartRename,
                        modifier = Modifier.testTag("editor_snapshot_rename_${snapshot.id}")
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Edit,
                            contentDescription = stringResource(R.string.editor_snapshot_rename)
                        )
                    }
                    IconButton(
                        onClick = onDelete,
                        modifier = Modifier.testTag("editor_snapshot_delete_${snapshot.id}")
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.DeleteOutline,
                            contentDescription = stringResource(R.string.editor_snapshot_delete),
                            tint = MaterialTheme.colorScheme.error
                        )
                    }
                }
            }

            AnimatedVisibility(visible = isInspecting) {
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(end = 8.dp)
                ) {
                    Column(
                        modifier = Modifier.padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        val tags = buildList {
                            add("${summary.activeNodeCount}/${summary.totalNodeCount} nodes active")
                            if (summary.maskedNodeCount > 0) add("${summary.maskedNodeCount} masked")
                            summary.activeLookLabel?.let { add("Look: $it") }
                            if (summary.hasCropOrTransform) add("Crop/Geom")
                            if (summary.hasHealSpots) add("Heal")
                            if (summary.hasSelectivePoints) add("U-Point")
                        }
                        Text(
                            text = tags.joinToString(" • "),
                            style = MonoSpecStyle,
                            color = MaterialTheme.colorScheme.primary
                        )
                        if (summary.nodeChangesVsCurrent.isNotEmpty()) {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                summary.nodeChangesVsCurrent.forEach { ch ->
                                    Surface(
                                        shape = RoundedCornerShape(4.dp),
                                        color = MaterialTheme.colorScheme.surfaceContainerHighest
                                    ) {
                                        Text(
                                            text = "${ch.label}: ${ch.changeType.badgeLabel}",
                                            style = MonoBadgeStyle,
                                            color = MaterialTheme.colorScheme.onSurface,
                                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                        )
                                    }
                                }
                            }
                        }
                        if (summary.lookDiffersFromCurrent) {
                            Text(
                                text = "Look differs from active canvas edit",
                                style = MonoSpecStyle,
                                color = MaterialTheme.colorScheme.secondary
                            )
                        }
                    }
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(end = 8.dp),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedButton(
                    onClick = onRestore,
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("editor_snapshot_restore_${snapshot.id}")
                ) {
                    Icon(Icons.Rounded.Restore, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.size(6.dp))
                    Text(stringResource(R.string.editor_snapshot_restore))
                }
            }
        }
    }
}
