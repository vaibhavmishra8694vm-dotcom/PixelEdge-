package com.example.ui.editor

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import com.example.core.graph.EditGraph
import com.example.core.graph.EditNode
import com.example.core.graph.EditNodeId
import com.example.core.imaging.StudioLookPreset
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

internal fun EditorActiveSheet.isDockedPanel(): Boolean = when (this) {
    EditorActiveSheet.TOOL_HUB,
    EditorActiveSheet.LAYERS,
    EditorActiveSheet.MASK,
    EditorActiveSheet.EXPORT,
    EditorActiveSheet.SNAPSHOTS -> true
    EditorActiveSheet.NONE,
    EditorActiveSheet.BATCH_EXPORT,
    EditorActiveSheet.HISTORY -> false
}

/**
 * Renders the active tool/layers/export/styles/snapshots/mask panel docked cleanly below the
 * resized photo viewport (never covering or dimming the photo).
 */
@Composable
internal fun EditorDockedPanelHost(
    uiState: EditorUiState,
    readyState: EditorCanvasState.Ready?,
    currentGraph: EditGraph,
    selectedNode: EditNode?,
    viewModel: EditorViewModel,
    onLaunchExportPxe: (String) -> Unit,
    onLaunchImportPxe: () -> Unit,
    onLaunchSafExport: (Pair<String, String>) -> Unit,
    onLaunchBatchPicker: (PickVisualMediaRequest) -> Unit,
    onToolSelectedFromHub: (com.example.core.graph.EditNodeKind) -> Unit = viewModel::selectToolFromHub,
    onToolIdSelectedFromHub: (StudioToolId) -> Unit = viewModel::selectToolById,
    lassoDraftCount: Int = 0,
    onLassoClosePolygon: () -> Unit = {},
    onLassoUndoPoint: () -> Unit = {},
    onLassoClearDraft: () -> Unit = {},
    onCustomizeStrip: (() -> Unit)? = null,
    onOpenImportLookCode: () -> Unit = {},
    onEditNodeFromLayers: (EditNodeId) -> Unit = viewModel::selectNode,
    modifier: Modifier = Modifier
) {
    val hasAiModel = uiState.aiRestoreState.isModelLoaded &&
        uiState.aiRestoreState.activeDelegateBadge != "CLASSIC" &&
        uiState.aiRestoreState.activeDelegateBadge != "DSP"

    val maskHostNode = uiState.activeMaskHostNode(selectedNode)
    val showMaskBar = uiState.isMaskEditingMode && maskHostNode != null
    val showDockedSheet = !showMaskBar && uiState.activeSheet.isDockedPanel() &&
        (uiState.activeSheet != EditorActiveSheet.EXPORT || readyState != null)
    val showLooks = !showMaskBar && !showDockedSheet && uiState.isLooksMode && !uiState.gestureOverlay.isDragging

    if (!showMaskBar && !showDockedSheet && !showLooks) return

    val colorScheme = MaterialTheme.colorScheme
    Surface(
        shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp),
        color = colorScheme.surfaceContainerLow,
        contentColor = colorScheme.onSurface,
        modifier = modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            HorizontalDivider(color = colorScheme.outlineVariant)
            Box(
                modifier = Modifier
                    .padding(top = 8.dp, bottom = 2.dp)
                    .width(34.dp)
                    .height(3.dp)
                    .clip(RoundedCornerShape(999.dp))
                    .background(colorScheme.outline)
            )

            when {
                showMaskBar && maskHostNode != null -> {
                    EditorMaskFloatingBar(
                        selectedNode = maskHostNode,
                        activeTool = uiState.activeMaskTool,
                        selectedComponentId = uiState.selectedMaskComponentId,
                        showMaskOverlay = uiState.showMaskOverlay,
                        isGeneratingSmartMask = uiState.isGeneratingSmartMask,
                        activeSmartMaskTarget = uiState.activeSmartMaskTarget,
                        brushSettings = uiState.maskBrushSettings,
                        onSelectTool = viewModel::selectMaskTool,
                        onAddComponent = { viewModel.addMaskComponentForActiveTool() },
                        onSelectComponent = viewModel::selectMaskComponent,
                        onToggleOverlay = viewModel::toggleMaskOverlay,
                        onToggleInvert = viewModel::toggleActiveMaskInvert,
                        onSetCombineMode = viewModel::setActiveMaskCombineMode,
                        onAdjustFeather = viewModel::adjustActiveMaskFeather,
                        onAdjustOpacity = viewModel::adjustActiveMaskOpacity,
                        onAdjustBrushSize = { d -> viewModel.adjustMaskBrushSettings(sizeDelta = d) },
                        onAdjustBrushFeather = { d -> viewModel.adjustMaskBrushSettings(featherDelta = d) },
                        onAdjustBrushFlow = { d -> viewModel.adjustMaskBrushSettings(flowDelta = d) },
                        onAdjustBrushOpacity = { d -> viewModel.adjustMaskBrushSettings(opacityDelta = d) },
                        onUndoBrushStroke = viewModel::undoLastMaskBrushStroke,
                        onUpdateLuminanceRange = viewModel::updateActiveLuminanceRange,
                        onApplyLuminancePreset = viewModel::applyLuminanceRangePreset,
                        onUpdateColorRange = viewModel::updateActiveColorRange,
                        onSelectSubjectTarget = viewModel::setActiveSubjectMaskTarget,
                        onRegenerateSubjectMask = viewModel::regenerateActiveSmartMask,
                        lassoDraftCount = lassoDraftCount,
                        onSetLassoPolygonMode = viewModel::setLassoPolygonMode,
                        onLassoClosePolygon = onLassoClosePolygon,
                        onLassoUndoPoint = onLassoUndoPoint,
                        onLassoClearDraft = onLassoClearDraft,
                        onUpdateShape = viewModel::updateActiveShapeMask,
                        onUpdateMagicWandParams = viewModel::updateMagicWandParams,
                        activeRefinementParamIndex = uiState.activeMaskRefinementParamIndex,
                        onSelectRefinementParam = viewModel::selectMaskRefinementParam,
                        onUpdateRefinement = viewModel::updateActiveMaskRefinement,
                        onResetRefinement = viewModel::resetActiveMaskRefinement,
                        onClearMask = viewModel::clearActiveNodeMask,
                        onDone = viewModel::exitMaskMode
                    )
                }
                showDockedSheet && uiState.activeSheet == EditorActiveSheet.TOOL_HUB -> {
                    EditorToolHubSheet(
                        visible = true,
                        graph = currentGraph,
                        selectedNode = selectedNode,
                        activeToolId = uiState.activeToolId,
                        isLooksActive = uiState.isLooksMode,
                        hasAiModel = hasAiModel,
                        activeLayerId = uiState.activeLayerId,
                        onSelectTool = onToolSelectedFromHub,
                        onSelectToolById = onToolIdSelectedFromHub,
                        onGlobalOnlyBlocked = viewModel::notifyGlobalOnlyBlocked,
                        onOpenLooks = viewModel::enterLooksMode,
                        onCustomizeStrip = onCustomizeStrip,
                        onDismiss = viewModel::dismissSheet
                    )
                }
                showDockedSheet && uiState.activeSheet == EditorActiveSheet.MASK -> {
                    EditorMaskSheet(
                        visible = true,
                        selectedNode = selectedNode,
                        onUpdateMask = viewModel::updateNodeMask,
                        onDismiss = viewModel::dismissSheet
                    )
                }
                showDockedSheet && uiState.activeSheet == EditorActiveSheet.LAYERS -> {
                    EditorLayersSheet(
                        visible = true,
                        graph = currentGraph,
                        selectedNode = selectedNode,
                        showBeforeOriginal = uiState.historyState.showBeforeOriginal,
                        onSelectNode = viewModel::selectNode,
                        onEditNode = onEditNodeFromLayers,
                        onToggleNodeEnabled = viewModel::toggleNodeEnabled,
                        onAdjustNodeOpacity = viewModel::adjustNodeOpacity,
                        onRemoveNode = viewModel::removeLayerNode,
                        onSetBlendMode = viewModel::setNodeBlendMode,
                        onMoveNode = viewModel::moveNode,
                        onResetNode = viewModel::resetNode,
                        onResetAll = viewModel::resetAllNodes,
                        onToggleBeforeAfter = viewModel::toggleBeforeAfter,
                        onEditNodeMask = { nodeId, compId -> viewModel.enterMaskMode(nodeId, compId) },
                        onAddSubjectMask = { nodeId, target ->
                            viewModel.generateOrSelectSmartMask(nodeId = nodeId, target = target)
                        },
                        onQuickAddToolMask = { nodeId, toolMode ->
                            viewModel.enterMaskMode(nodeId)
                            viewModel.selectMaskTool(toolMode)
                        },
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
                            val baseName = readyState?.displayName?.substringBeforeLast('.')
                                ?.ifBlank { "pixeledge_edit" } ?: "pixeledge_edit"
                            onLaunchExportPxe("$baseName.pxe")
                        },
                        onImportRecipe = onLaunchImportPxe,
                        onDismiss = viewModel::dismissSheet
                    )
                }
                showDockedSheet && uiState.activeSheet == EditorActiveSheet.EXPORT && readyState != null -> {
                    val uhdrEligibility = remember(readyState.descriptor.rawDecodePath, readyState.descriptor.dngMetadata, readyState.linearRgba16F) {
                        val isLinearRaw = readyState.descriptor.rawDecodePath.isLinearRaw &&
                            readyState.descriptor.dngMetadata?.isLossyDng != true
                        val analysis = if (isLinearRaw && readyState.linearRgba16F != null) {
                            com.example.core.imaging.UltraHdrGainMapEngine.analyzeHdrHighlights(readyState.linearRgba16F)
                        } else {
                            false to 1f
                        }
                        com.example.core.imaging.UltraHdrEligibility.evaluate(
                            sdkInt = android.os.Build.VERSION.SDK_INT,
                            isLinearRawSource = isLinearRaw,
                            hasMeaningfulHighlights = analysis.first,
                            maxHighlightRatio = analysis.second
                        )
                    }
                    EditorExportSheet(
                        visible = true,
                        displayName = readyState.displayName,
                        sourceFullWidth = readyState.descriptor.width.takeIf { it > 0 } ?: readyState.bitmap.width,
                        sourceFullHeight = readyState.descriptor.height.takeIf { it > 0 } ?: readyState.bitmap.height,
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
                            onLaunchBatchPicker(
                                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                            )
                        },
                        ultraHdrEligibility = uhdrEligibility,
                        onCancelExport = viewModel::cancelExport,
                        onClearHistory = viewModel::clearExportHistory,
                        onOpenDiagnostics = { viewModel.openSheet(EditorActiveSheet.HISTORY) },
                        onDismiss = viewModel::dismissSheet
                    )
                }
                showDockedSheet && uiState.activeSheet == EditorActiveSheet.SNAPSHOTS -> {
                    EditorSnapshotsBottomSheet(
                        visible = true,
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
                            val baseName = readyState?.displayName?.substringBeforeLast('.')
                                ?.ifBlank { "pixeledge_edit" } ?: "pixeledge_edit"
                            onLaunchExportPxe("$baseName.pxe")
                        },
                        onImportRecipe = onLaunchImportPxe,
                        onDismiss = viewModel::dismissSheet
                    )
                }
                showLooks -> {
                    EditorLooksStrip(
                        activeLook = currentGraph.activeLook,
                        selectedCategory = uiState.selectedLookCategory,
                        customPresets = uiState.customPresets,
                        favoriteIds = uiState.favoriteLookIds,
                        recentIds = uiState.recentLookIds,
                        photoBitmap = readyState?.bitmap,
                        canSaveCustomPreset = currentGraph.hasActiveAdjustments() || currentGraph.activeLook != null,
                        onSelectCategory = viewModel::selectLookPackCategory,
                        onApplyLook = viewModel::applyStudioLook,
                        onToggleFavorite = viewModel::toggleFavoriteLook,
                        onStrengthChange = viewModel::adjustActiveLookStrength,
                        onClearLook = { viewModel.clearActiveLook() },
                        onOpenSavePreset = viewModel::openSavePresetDialog,
                        onOpenPackManager = viewModel::openPresetPackDialog,
                        onOpenImportLookCode = onOpenImportLookCode,
                        onManageCustomPreset = viewModel::openManageCustomPreset,
                        onDone = viewModel::exitLooksMode
                    )
                }
            }
        }
    }
}

@Composable
internal fun EditorScreenSheetsHost(
    uiState: EditorUiState,
    readyState: EditorCanvasState.Ready?,
    currentGraph: EditGraph,
    showHelpDialog: Boolean,
    onDismissHelpDialog: () -> Unit,
    showImportLookCodeDialog: Boolean = false,
    onDismissImportLookCodeDialog: () -> Unit = {},
    viewModel: EditorViewModel,
    onLaunchExportSinglePreset: (String) -> Unit,
    onLaunchImportPresetPack: () -> Unit,
    onLaunchBackupPresetPack: (String) -> Unit
) {
    var sharingLookPreset by remember { mutableStateOf<StudioLookPreset?>(null) }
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
        onShareLookCode = { preset ->
            viewModel.dismissManageCustomPreset()
            sharingLookPreset = preset
        },
        onDelete = viewModel::deleteCustomPreset,
        onDismiss = viewModel::dismissManageCustomPreset
    )

    ShareLookCodeDialog(
        preset = sharingLookPreset,
        onDismiss = { sharingLookPreset = null }
    )

    ImportLookCodeDialog(
        visible = showImportLookCodeDialog,
        existingPresets = uiState.customPresets,
        onImport = viewModel::importLookFromVerifiedJson,
        onDismiss = onDismissImportLookCodeDialog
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

    EditorHelpDialog(
        visible = showHelpDialog,
        onDismiss = onDismissHelpDialog
    )
}
