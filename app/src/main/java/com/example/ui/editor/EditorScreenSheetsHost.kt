package com.example.ui.editor

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import com.example.core.graph.EditGraph
import com.example.core.graph.EditNode
import com.example.ui.gallery.ExifInspectorBottomSheet

internal object CreateExportDocumentContract : ActivityResultContract<Pair<String, String>, Uri?>() {
    override fun createIntent(context: Context, input: Pair<String, String>): Intent =
        Intent(Intent.ACTION_CREATE_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE)
            .setType(input.second)
            .putExtra(Intent.EXTRA_TITLE, input.first)

    override fun parseResult(resultCode: Int, intent: Intent?): Uri? =
        if (resultCode == Activity.RESULT_OK) intent?.data else null
}

@Composable
internal fun EditorScreenSheetsHost(
    uiState: EditorUiState,
    readyState: EditorCanvasState.Ready?,
    currentGraph: EditGraph,
    selectedNode: EditNode?,
    viewModel: EditorViewModel,
    onLaunchExportPxe: (String) -> Unit,
    onLaunchImportPxe: () -> Unit,
    onLaunchSafExport: (Pair<String, String>) -> Unit,
    onLaunchBatchPicker: (PickVisualMediaRequest) -> Unit,
    onLaunchExportSinglePreset: (String) -> Unit,
    onLaunchImportPresetPack: () -> Unit,
    onLaunchBackupPresetPack: (String) -> Unit
) {
    EditorToolHubSheet(
        visible = uiState.activeSheet == EditorActiveSheet.TOOL_HUB,
        graph = currentGraph,
        selectedNode = selectedNode,
        isLooksActive = uiState.isLooksMode,
        onSelectTool = viewModel::selectToolFromHub,
        onOpenLooks = viewModel::enterLooksMode,
        onDismiss = viewModel::dismissSheet
    )

    EditorMaskSheet(
        visible = uiState.activeSheet == EditorActiveSheet.MASK,
        selectedNode = selectedNode,
        onUpdateMask = viewModel::updateNodeMask,
        onDismiss = viewModel::dismissSheet
    )

    EditorLayersSheet(
        visible = uiState.activeSheet == EditorActiveSheet.LAYERS,
        graph = currentGraph,
        selectedNode = selectedNode,
        showBeforeOriginal = uiState.historyState.showBeforeOriginal,
        onSelectNode = viewModel::selectNode,
        onToggleNodeEnabled = viewModel::toggleNodeEnabled,
        onAdjustNodeOpacity = viewModel::adjustNodeOpacity,
        onRemoveNode = viewModel::removeLayerNode,
        onSetBlendMode = viewModel::setNodeBlendMode,
        onMoveNode = viewModel::moveNode,
        onResetNode = viewModel::resetNode,
        onResetAll = viewModel::resetAllNodes,
        onToggleBeforeAfter = viewModel::toggleBeforeAfter,
        onEditNodeMask = { nodeId, compId -> viewModel.enterMaskMode(nodeId, compId) },
        onAddSubjectMask = { nodeId, target -> viewModel.generateOrSelectSmartMask(nodeId = nodeId, target = target) },
        onRefineNodeMask = { nodeId -> viewModel.enterMaskRefineMode(nodeId) },
        onToggleMaskComponentEnabled = viewModel::toggleMaskComponentEnabled,
        onToggleMaskComponentInverted = viewModel::toggleMaskComponentInverted,
        onSetMaskComponentCombineMode = viewModel::setMaskComponentCombineMode,
        onDuplicateMaskComponent = viewModel::duplicateMaskComponent,
        onRemoveMaskComponent = viewModel::removeMaskComponent,
        onToggleGlobalMaskInverted = viewModel::toggleGlobalMaskInverted,
        onAdjustGlobalMaskOpacity = viewModel::adjustGlobalMaskOpacity,
        onClearNodeMask = viewModel::clearNodeMask,
        onExportRecipe = {
            val baseName = readyState?.displayName?.substringBeforeLast('.')?.ifBlank { "pixeledge_edit" }
                ?: "pixeledge_edit"
            onLaunchExportPxe("$baseName.pxe")
        },
        onImportRecipe = onLaunchImportPxe,
        onOpenExportSheet = viewModel::openExportSheet,
        onDismiss = viewModel::dismissSheet
    )

    EditorExportSheet(
        visible = uiState.activeSheet == EditorActiveSheet.EXPORT && readyState != null,
        displayName = readyState?.displayName ?: "PixelEdge_Photo",
        sourceFullWidth = readyState?.descriptor?.width?.takeIf { it > 0 } ?: readyState?.bitmap?.width ?: 1,
        sourceFullHeight = readyState?.descriptor?.height?.takeIf { it > 0 } ?: readyState?.bitmap?.height ?: 1,
        hardwareSupports16Bit = uiState.hardwareProfile?.gpu?.supports16BitPipeline ?: true,
        graph = currentGraph,
        activePreset = uiState.activeExportPreset,
        options = uiState.exportOptions,
        exportState = uiState.exportState,
        exportHistory = uiState.exportHistory,
        onSelectPreset = viewModel::selectExportPreset,
        onUpdateOptions = viewModel::updateExportOptions,
        onStartMediaStoreExport = viewModel::startMediaStoreExport,
        onStartSafExport = { suggestedName, mimeType ->
            onLaunchSafExport(suggestedName to mimeType)
        },
        onOpenBatchPicker = {
            onLaunchBatchPicker(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
        },
        onCancelExport = viewModel::cancelExport,
        onClearHistory = viewModel::clearExportHistory,
        onOpenDiagnostics = { viewModel.openSheet(EditorActiveSheet.HISTORY) },
        onDismiss = viewModel::dismissSheet
    )

    BatchExportBottomSheet(
        visible = uiState.activeSheet == EditorActiveSheet.BATCH_EXPORT && readyState != null,
        queuedItems = uiState.batchQueuedItems,
        hardwareSupports16Bit = uiState.hardwareProfile?.gpu?.supports16BitPipeline ?: true,
        activePreset = uiState.activeExportPreset,
        options = uiState.exportOptions,
        batchState = uiState.batchExportState,
        exportHistory = uiState.exportHistory,
        showRecipeSourceControls = false,
        onSelectPreset = viewModel::selectExportPreset,
        onUpdateOptions = viewModel::updateExportOptions,
        onStartBatch = viewModel::startBatchApplyExport,
        onCancelBatch = viewModel::cancelBatchExport,
        onClearHistory = viewModel::clearExportHistory,
        onOpenDiagnostics = { viewModel.openSheet(EditorActiveSheet.HISTORY) },
        onDismiss = viewModel::dismissSheet
    )

    ExportHistoryDiagnosticsSheet(
        visible = uiState.activeSheet == EditorActiveSheet.HISTORY,
        history = uiState.exportHistory,
        selectedFilter = uiState.historyFilter,
        onSelectFilter = viewModel::selectHistoryFilter,
        onDeleteEntry = viewModel::deleteExportHistoryEntry,
        onClearAll = viewModel::clearExportHistory,
        onDismiss = viewModel::dismissSheet
    )

    EditorSnapshotsBottomSheet(
        visible = uiState.activeSheet == EditorActiveSheet.SNAPSHOTS,
        snapshots = uiState.historyState.snapshots,
        currentGraph = currentGraph,
        comparingSnapshotId = uiState.comparingSnapshotId,
        onCreateSnapshot = viewModel::createSnapshot,
        onRenameSnapshot = viewModel::renameSnapshot,
        onCompareSnapshot = viewModel::compareSnapshot,
        onClearComparison = viewModel::clearSnapshotComparison,
        onRestoreSnapshot = viewModel::restoreSnapshot,
        onDeleteSnapshot = viewModel::deleteSnapshot,
        onExportRecipe = {
            val baseName = readyState?.displayName?.substringBeforeLast('.')?.ifBlank { "pixeledge_edit" }
                ?: "pixeledge_edit"
            onLaunchExportPxe("$baseName.pxe")
        },
        onImportRecipe = onLaunchImportPxe,
        onDismiss = viewModel::dismissSheet
    )

    ExifInspectorBottomSheet(
        state = uiState.exifInspector,
        onOpenInEditor = { viewModel.dismissExifInspector() },
        onDismiss = viewModel::dismissExifInspector
    )

    SaveCustomPresetDialog(
        visible = uiState.isSavePresetDialogVisible,
        graph = currentGraph,
        onSave = viewModel::saveCurrentAsCustomPreset,
        onDismiss = viewModel::dismissSavePresetDialog
    )

    ManageCustomPresetDialog(
        preset = uiState.managingCustomPreset,
        onRename = viewModel::renameCustomPreset,
        onUpdateFromCurrent = viewModel::updateCustomPresetFromCurrent,
        onExportPreset = { preset ->
            viewModel.prepareSinglePresetExport(preset)
            val stem = preset.name.trim()
                .replace(Regex("[^A-Za-z0-9._-]+"), "_")
                .trim('_')
                .take(40)
                .ifBlank { "pixeledge_preset" }
            onLaunchExportSinglePreset("${stem}.pxlook.json")
        },
        onDelete = viewModel::deleteCustomPreset,
        onDismiss = viewModel::dismissManageCustomPreset
    )

    PresetPackManagerDialog(
        visible = uiState.isPresetPackDialogVisible,
        customPresetCount = uiState.customPresets.size,
        onImportPack = onLaunchImportPresetPack,
        onBackupAll = {
            onLaunchBackupPresetPack("PixelEdge_Presets_Backup.pxpack.json")
        },
        onDismiss = viewModel::dismissPresetPackDialog
    )

    PresetImportConflictDialog(
        preview = uiState.pendingPresetImportPreview,
        selectedStrategy = uiState.selectedPresetImportStrategy,
        onSelectStrategy = viewModel::selectPresetImportStrategy,
        onConfirmImport = viewModel::confirmPresetImport,
        onDismiss = viewModel::dismissPresetImportPreview
    )
}
