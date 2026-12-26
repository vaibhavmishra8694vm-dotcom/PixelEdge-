package com.example.ui.editor

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.core.graph.EditNodeId
import com.example.core.graph.EditNodeKind
import com.example.core.imaging.ExportFormat
import com.example.core.imaging.ExportPhase
import com.example.core.imaging.GeometryTransformEngine
import com.example.core.imaging.GeometryTransformParams
import com.example.core.imaging.HealingNodeParams
import com.example.core.imaging.MaskBrushPoint
import com.example.core.imaging.MaskToolMode
import com.example.core.imaging.SelectivePointsNodeParams
import com.example.ui.theme.LocalStudioColors
import com.example.ui.theme.LocalStudioSpacing
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

@Composable
fun EditorScreen(
    viewModel: EditorViewModel,
    onNavigateBack: () -> Unit
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val spacing = LocalStudioSpacing.current
    val studioColors = LocalStudioColors.current
    val colorScheme = MaterialTheme.colorScheme
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current
    val context = LocalContext.current

    var canvasSize by remember { mutableStateOf(IntSize.Zero) }
    var showHelpDialog by remember { mutableStateOf(false) }
    var showImportLookCodeDialog by remember { mutableStateOf(false) }
    var activeStrip by rememberSaveable { mutableStateOf(EditorBottomStripTab.NONE) }
    var showToolControlsBar by rememberSaveable { mutableStateOf(false) }
    var showSimpleLayersSheet by rememberSaveable { mutableStateOf(false) }
    var showMaskOptionsSheet by rememberSaveable { mutableStateOf(false) }
    var showCustomizeStripSheet by rememberSaveable { mutableStateOf(false) }
    var pendingShareAfterExport by rememberSaveable { mutableStateOf(false) }
    var lassoDraftPoints by remember { mutableStateOf<List<MaskBrushPoint>>(emptyList()) }
    LaunchedEffect(uiState.isMaskEditingMode, uiState.activeMaskTool, uiState.selectedMaskComponentId) {
        if (lassoDraftPoints.isNotEmpty()) {
            lassoDraftPoints = emptyList()
        }
    }
    val shareChooserTitle = stringResource(R.string.editor_share_chooser_title)
    val sharePreparingMessage = stringResource(R.string.editor_share_preparing)
    val saveCopyStartedMessage = stringResource(R.string.editor_export_copy_started)
    val coroutineScope = rememberCoroutineScope()

    val navigateBackWithFlush = remember(viewModel, onNavigateBack) {
        {
            viewModel.flushPendingDraftSave()
            onNavigateBack()
        }
    }

    LifecycleEventEffect(Lifecycle.Event.ON_STOP) {
        viewModel.flushPendingDraftSave()
    }

    DisposableEffect(viewModel) {
        onDispose {
            viewModel.flushPendingDraftSave()
        }
    }

    val exportPxeLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/json")
    ) { uri -> if (uri != null) viewModel.exportPxeRecipe(uri) }

    val importPxeLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri -> if (uri != null) viewModel.importPxeRecipe(uri) }

    val exportImageSafLauncher = rememberLauncherForActivityResult(
        contract = CreateExportDocumentContract
    ) { uri -> if (uri != null) viewModel.startSafExport(uri) }

    val batchPhotoPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickMultipleVisualMedia()
    ) { uris ->
        if (uris.isNotEmpty()) {
            viewModel.queueBatchPhotosForCurrentEdit(uris)
        }
    }

    val importPresetPackLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri -> if (uri != null) viewModel.inspectPresetPackUri(uri) }

    val backupPresetPackLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/json")
    ) { uri -> if (uri != null) viewModel.exportPresetBackupPack(uri) }

    val exportSinglePresetLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/json")
    ) { uri -> if (uri != null) viewModel.completeSinglePresetExport(uri) }

    val relinkPhotoLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri -> if (uri != null) viewModel.relinkCurrentProjectUri(uri) }

    val importLensXmlLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri -> if (uri != null) viewModel.importLensProfileXml(uri) }

    val doubleExposurePhotoPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) {
            val appCtx = context.applicationContext
            coroutineScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                val res = com.example.core.storage.OverlayAssetStore.importFromUri(appCtx, uri)
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                    when (res) {
                        is com.example.core.common.AppResult.Success -> viewModel.attachDoubleExposureAsset(res.data)
                        is com.example.core.common.AppResult.Error -> viewModel.showEditorMessage(res.message)
                        com.example.core.common.AppResult.Loading -> Unit
                    }
                }
            }
        }
    }

    LaunchedEffect(Unit) {
        viewModel.effects.collectLatest { effect ->
            when (effect) {
                is EditorEffect.ShowMessage -> snackbarHostState.showSnackbar(effect.message)
                is EditorEffect.ShowStringRes -> {
                    val msg = if (effect.formatArgs.isEmpty()) {
                        context.getString(effect.resId)
                    } else {
                        context.getString(effect.resId, *effect.formatArgs.toTypedArray())
                    }
                    snackbarHostState.showSnackbar(msg)
                }
            }
        }
    }

    LaunchedEffect(
        uiState.gestureOverlay.isDragging,
        uiState.gestureOverlay.showParamHud,
        uiState.selectedNodeId,
        uiState.selectedParamIndex,
        uiState.activeMaskTool,
        uiState.activeMaskRefinementParamIndex,
        uiState.historyState.currentGraph.activeLook?.lookId,
        uiState.historyState.currentGraph.activeLook?.strength
    ) {
        if (uiState.gestureOverlay.showParamHud && !uiState.gestureOverlay.isDragging) {
            delay(2000L)
            viewModel.hideParamHud()
        }
    }

    LaunchedEffect(uiState.exportState.phase, uiState.exportState.lastResult, pendingShareAfterExport) {
        if (pendingShareAfterExport && uiState.exportState.phase == ExportPhase.COMPLETE) {
            val result = uiState.exportState.lastResult
            pendingShareAfterExport = false
            if (result != null) {
                val shareMime = when (result.format) {
                    ExportFormat.JPEG -> "image/jpeg"
                    ExportFormat.PNG -> "image/png"
                    ExportFormat.WEBP -> "image/webp"
                    ExportFormat.TIFF_16 -> "image/tiff"
                    ExportFormat.HEIC -> "image/heic"
                    ExportFormat.ULTRA_HDR_JPEG -> "image/jpeg"
                }
                val shareIntent = Intent(Intent.ACTION_SEND).apply {
                    type = shareMime
                    putExtra(Intent.EXTRA_STREAM, Uri.parse(result.uriString))
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                runCatching {
                    context.startActivity(Intent.createChooser(shareIntent, shareChooserTitle))
                }
            }
        } else if (pendingShareAfterExport &&
            (uiState.exportState.phase == ExportPhase.ERROR || uiState.exportState.phase == ExportPhase.CANCELLED)
        ) {
            pendingShareAfterExport = false
        }
    }

    BackHandler(enabled = uiState.isComparingSnapshot) {
        viewModel.clearSnapshotComparison()
    }

    BackHandler(
        enabled = !uiState.isComparingSnapshot &&
            !uiState.isMaskEditingMode &&
            !uiState.activeSheet.isDockedPanel() &&
            !uiState.isLooksMode &&
            activeStrip != EditorBottomStripTab.NONE
    ) {
        activeStrip = EditorBottomStripTab.NONE
    }

    BackHandler(enabled = !uiState.isComparingSnapshot && uiState.isMaskEditingMode) {
        viewModel.exitMaskMode()
    }

    BackHandler(enabled = !uiState.isComparingSnapshot && !uiState.isMaskEditingMode && uiState.activeSheet.isDockedPanel()) {
        viewModel.dismissSheet()
    }

    BackHandler(
        enabled = !uiState.isComparingSnapshot &&
            !uiState.isMaskEditingMode &&
            !uiState.activeSheet.isDockedPanel() &&
            uiState.isLooksMode
    ) {
        viewModel.exitLooksMode()
    }

    val readyState = uiState.canvasState as? EditorCanvasState.Ready
    val currentGraph = uiState.historyState.currentGraph
    val selectedNode = currentGraph.findNode(uiState.selectedNodeId ?: EditNodeId(""))
        ?: currentGraph.nodes.firstOrNull()
    val isCurveNodeSelected = selectedNode?.kind == EditNodeKind.CURVE
    val isCropNodeSelected = selectedNode?.kind == EditNodeKind.CROP_TRANSFORM
    val isHealNodeSelected = selectedNode?.kind == EditNodeKind.HEAL_RETOUCH
    val isSelectiveNodeSelected = selectedNode?.kind == EditNodeKind.SELECTIVE_POINTS
    val maskHostNode = uiState.activeMaskHostNode(selectedNode)
    val showInteractiveMaskOverlay = uiState.isMaskEditingMode &&
        maskHostNode != null &&
        !uiState.historyState.showBeforeOriginal
    val showInteractiveCropOverlay = !uiState.isMaskEditingMode &&
        !uiState.isLooksMode &&
        isCropNodeSelected &&
        uiState.activeToolId != StudioToolId.PERSPECTIVE &&
        selectedNode?.isEnabled == true &&
        uiState.showCropFrameOverlay &&
        !uiState.historyState.showBeforeOriginal
    val showInteractiveHealOverlay = !uiState.isMaskEditingMode &&
        !uiState.isLooksMode &&
        isHealNodeSelected &&
        selectedNode?.isEnabled == true &&
        !uiState.historyState.showBeforeOriginal
    val showInteractiveSelectiveOverlay = !uiState.isMaskEditingMode &&
        !uiState.isLooksMode &&
        isSelectiveNodeSelected &&
        selectedNode?.isEnabled == true &&
        !uiState.historyState.showBeforeOriginal
    val isMaskRefineSwipeMode = uiState.isMaskEditingMode && uiState.activeMaskTool == MaskToolMode.REFINE
    val activeParams = remember(
        selectedNode,
        uiState.selectedCurveChannel,
        uiState.selectedColorWheelZone,
        uiState.selectedHslBand,
        uiState.selectedSelectivePointIndex,
        uiState.activeToolId,
        isMaskRefineSwipeMode
    ) {
        if (isMaskRefineSwipeMode) {
            EditorGestureEngine.maskRefinementParams()
        } else {
            selectedNode?.let {
                EditorGestureEngine.paramsForNode(
                    node = it,
                    curveChannel = uiState.selectedCurveChannel,
                    wheelZone = uiState.selectedColorWheelZone,
                    hslBand = uiState.selectedHslBand,
                    selectivePointIndex = uiState.selectedSelectivePointIndex,
                    activeToolId = uiState.activeToolId
                )
            }.orEmpty()
        }
    }
    val safeParamIndex = (if (isMaskRefineSwipeMode) uiState.activeMaskRefinementParamIndex else uiState.selectedParamIndex)
        .coerceIn(0, (activeParams.size - 1).coerceAtLeast(0))
    val activeSpec = activeParams.getOrNull(safeParamIndex)

    val latestState = rememberUpdatedState(uiState)
    val latestCanvasSize = rememberUpdatedState(canvasSize)

    val axisSlopPx = with(density) { EditorGestureEngine.DEFAULT_AXIS_SLOP_DP.dp.toPx() }
    val verticalStepPx = with(density) { EditorGestureEngine.DEFAULT_VERTICAL_STEP_DP.dp.toPx() }
    val doubleTapSlopPx = with(density) { 48.dp.toPx() }
    val maxHorizontalSweepWidthPx = 0f

    val activeLayerCount = currentGraph.nodes.count { it.isEnabled }
    val showActiveToolStripBar = readyState != null &&
        showToolControlsBar &&
        selectedNode != null &&
        !uiState.isMaskEditingMode &&
        !uiState.isLooksMode &&
        !uiState.activeSheet.isDockedPanel() &&
        activeStrip == EditorBottomStripTab.NONE
    val hasAiModel = uiState.aiRestoreState.isModelLoaded &&
        uiState.aiRestoreState.activeDelegateBadge != "CLASSIC" &&
        uiState.aiRestoreState.activeDelegateBadge != "DSP"
    val activeToolDescriptor = remember(uiState.activeToolId) {
        StudioToolCatalog.allCatalogEntries.firstOrNull { it.id == uiState.activeToolId }
    }
    val activeContextTitle = when {
        uiState.isMaskEditingMode -> stringResource(R.string.editor_tool_action_mask)
        uiState.isLooksMode -> stringResource(R.string.editor_tab_styles)
        showActiveToolStripBar && activeToolDescriptor != null -> stringResource(activeToolDescriptor.labelRes)
        showActiveToolStripBar && selectedNode != null -> selectedNode.label
        else -> null
    }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(studioColors.canvasBg)
    ) {
        val maxPanelHeight = if (uiState.activeSheet == EditorActiveSheet.TOOL_HUB) {
            maxHeight * 0.50f
        } else {
            maxHeight * 0.42f
        }

        Column(modifier = Modifier.fillMaxSize()) {
            EditorFloatingTopBar(
                historyState = uiState.historyState,
                hasReadyImage = readyState != null,
                isDraftPinned = uiState.isDraftPinned,
                draftSaveStatus = uiState.draftSaveStatus,
                activeLayerCount = activeLayerCount,
                showGridOverlay = uiState.showGridOverlay,
                showTelemetryHud = uiState.showTelemetryHud,
                interactionMode = uiState.interactionMode,
                isCurveNodeSelected = isCurveNodeSelected,
                showCurveMiniGraph = uiState.showCurveMiniGraph,
                isZoomed = uiState.viewport.isZoomed,
                hasCopiedEdits = uiState.editClipboard != null,
                activeContextTitle = activeContextTitle,
                onNavigateBack = navigateBackWithFlush,
                onUndo = viewModel::undo,
                onRedo = viewModel::redo,
                onHoldCompareChanged = viewModel::setHoldBeforeAfter,
                onToggleCompare = viewModel::toggleBeforeAfter,
                onOpenHelp = { showHelpDialog = true },
                onOpenLayers = { viewModel.openSheet(EditorActiveSheet.LAYERS) },
                onOpenMask = { viewModel.enterMaskMode() },
                onApplyAutoTone = viewModel::applyAutoToActiveNode,
                onCopyEdits = viewModel::openCopyEditsDialog,
                onPasteEdits = viewModel::openPasteEditsDialog,
                onSyncEdits = viewModel::openSyncEditsDialog,
                onOpenSnapshots = { viewModel.openSheet(EditorActiveSheet.SNAPSHOTS) },
                onTogglePinDraft = viewModel::togglePinDraft,
                onOpenExif = viewModel::openExifInspector,
                onToggleGrid = viewModel::toggleGridOverlay,
                onToggleHud = viewModel::toggleTelemetryHud,
                onToggleInteractionMode = viewModel::toggleInteractionMode,
                onToggleCurveMiniGraph = viewModel::toggleCurveMiniGraph,
                onResetViewport = viewModel::resetViewport
            )

            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
            ) {
                when (val state = uiState.canvasState) {
            EditorCanvasState.Loading -> {
                val rawProgress = uiState.rawDecodeProgress
                Column(
                    modifier = Modifier
                        .align(Alignment.Center)
                        .padding(horizontal = spacing.lg)
                        .testTag("editor_loading_state"),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    if (rawProgress != null) {
                        val clamped = rawProgress.fraction.coerceIn(0f, 1f)
                        CircularProgressIndicator(
                            progress = { clamped.coerceAtLeast(0.05f) },
                            color = MaterialTheme.colorScheme.primary
                        )
                        Spacer(modifier = Modifier.height(spacing.md))
                        Text(
                            text = rawProgress.stageLabel,
                            style = MaterialTheme.typography.bodyMedium,
                            color = colorScheme.onBackground,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.testTag("editor_raw_decode_stage")
                        )
                        Spacer(modifier = Modifier.height(spacing.sm))
                        LinearProgressIndicator(
                            progress = { clamped },
                            color = colorScheme.primary,
                            trackColor = colorScheme.surfaceContainerHighest,
                            modifier = Modifier
                                .width(220.dp)
                                .testTag("editor_raw_decode_progress_bar")
                        )
                        Spacer(modifier = Modifier.height(spacing.xs))
                        Text(
                            text = stringResource(
                                R.string.editor_raw_decode_progress_percent,
                                (clamped * 100f).toInt().coerceIn(0, 100)
                            ),
                            style = MaterialTheme.typography.labelSmall,
                            color = colorScheme.onSurfaceVariant
                        )
                    } else {
                        CircularProgressIndicator(color = colorScheme.primary)
                        Spacer(modifier = Modifier.height(spacing.md))
                        Text(
                            text = stringResource(R.string.editor_loading),
                            style = MaterialTheme.typography.bodyMedium,
                            color = colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
            is EditorCanvasState.Error -> {
                Column(
                    modifier = Modifier
                        .align(Alignment.Center)
                        .padding(spacing.lg)
                        .testTag("editor_error_state"),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Icon(
                        imageVector = Icons.Rounded.ErrorOutline,
                        contentDescription = null,
                        tint = colorScheme.error,
                        modifier = Modifier.size(44.dp)
                    )
                    Spacer(modifier = Modifier.height(spacing.md))
                    Text(
                        text = stringResource(R.string.editor_error_title),
                        style = MaterialTheme.typography.titleLarge,
                        color = colorScheme.onBackground
                    )
                    Spacer(modifier = Modifier.height(spacing.xs))
                    Text(
                        text = state.message,
                        style = MaterialTheme.typography.bodyMedium,
                        color = colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center
                    )
                    Spacer(modifier = Modifier.height(spacing.lg))
                    val hasSavedProject = uiState.isDraftPinned || uiState.historyState.snapshots.isNotEmpty()
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(spacing.sm)
                    ) {
                        Button(
                            onClick = navigateBackWithFlush,
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .testTag("editor_error_back_button")
                        ) {
                            Text(stringResource(R.string.editor_error_back))
                        }
                        if (hasSavedProject) {
                            OutlinedButton(
                                onClick = { relinkPhotoLauncher.launch(arrayOf("image/*")) },
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .testTag("editor_error_relink_button")
                            ) {
                                Text(stringResource(R.string.editor_error_relink_photo))
                            }
                            TextButton(
                                onClick = { exportPxeLauncher.launch("recovered_recipe.pxe") },
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .testTag("editor_error_export_pxe_button")
                            ) {
                                Text(stringResource(R.string.editor_error_export_pxe))
                            }
                        }
                    }
                }
            }
            is EditorCanvasState.Ready -> {
                val supportsGlEs3 = (uiState.hardwareProfile?.gpu?.glEsMajorVersion ?: 3) >= 3
                val activeExpandParams = remember(currentGraph) {
                    com.example.core.imaging.CanvasExpandEngine.activeExpandParams(currentGraph)
                }
                var expandedPreviewBmp by remember { mutableStateOf<android.graphics.Bitmap?>(null) }
                var expandFillProgress by remember { mutableStateOf(0f) }
                var isComputingExpandFill by remember { mutableStateOf(false) }
                val expandCancelRef = remember { java.util.concurrent.atomic.AtomicBoolean(false) }
                LaunchedEffect(state.bitmap, activeExpandParams, selectedNode?.kind) {
                    val showHandles = selectedNode?.kind == EditNodeKind.CANVAS_EXPAND
                    if (activeExpandParams == null || showHandles) {
                        expandedPreviewBmp = null
                        isComputingExpandFill = false
                        expandFillProgress = 0f
                        return@LaunchedEffect
                    }
                    expandCancelRef.set(false)
                    isComputingExpandFill = true
                    expandFillProgress = 0.05f
                    val rendered = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                        com.example.core.imaging.CanvasExpandEngine.expandBitmap(
                            source = state.bitmap,
                            params = activeExpandParams,
                            maxPixels = 4_000_000L,
                            isCancelled = { expandCancelRef.get() },
                            onProgress = { p -> expandFillProgress = p }
                        )
                    }
                    if (!expandCancelRef.get() && rendered != null) {
                        expandedPreviewBmp = rendered
                    }
                    isComputingExpandFill = false
                }

                var isDetectingFaces by remember { mutableStateOf(false) }
                var hasScannedFaces by remember { mutableStateOf(false) }
                var faceScanTrigger by remember { mutableStateOf(0) }
                var faceDetectJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
                LaunchedEffect(state.bitmap, selectedNode?.id, selectedNode?.kind, faceScanTrigger) {
                    val isPortraitSelected = selectedNode?.kind == EditNodeKind.PORTRAIT_RETOUCH
                    if (!isPortraitSelected || selectedNode == null) {
                        isDetectingFaces = false
                        return@LaunchedEffect
                    }
                    val curParams = com.example.core.imaging.PortraitRetouchParams.fromNode(selectedNode)
                    if (curParams.faces.isNotEmpty() && faceScanTrigger == 0) {
                        hasScannedFaces = true
                        isDetectingFaces = false
                        return@LaunchedEffect
                    }
                    isDetectingFaces = true
                    val job = kotlinx.coroutines.currentCoroutineContext()[kotlinx.coroutines.Job]
                    faceDetectJob = job
                    val photoKey = currentGraph.sourceUri
                    if (faceScanTrigger > 0) {
                        com.example.core.imaging.MlKitFaceDetector.clearCache()
                    }
                    val found = try {
                        com.example.core.imaging.MlKitFaceDetector.detectFaces(state.bitmap, photoKey)
                    } catch (_: kotlinx.coroutines.CancellationException) {
                        isDetectingFaces = false
                        return@LaunchedEffect
                    } catch (_: Throwable) {
                        emptyList()
                    }
                    viewModel.setPortraitFaces(found)
                    hasScannedFaces = true
                    isDetectingFaces = false
                }

                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .clipToBounds()
                        .onSizeChanged { canvasSize = it }
                        .studioCanvasGestures(
                            gestureKey = state.bitmap,
                            latestState = latestState,
                            latestCanvasSize = latestCanvasSize,
                            axisSlopPx = axisSlopPx,
                            verticalStepPx = verticalStepPx,
                            doubleTapSlopPx = doubleTapSlopPx,
                            haptic = haptic,
                            maxHorizontalSweepWidthPx = maxHorizontalSweepWidthPx,
                            onViewportChanged = viewModel::updateViewport,
                            onGestureStarted = viewModel::onGestureStarted,
                            onGestureEnded = viewModel::onGestureEnded,
                            onSelectParamIndex = viewModel::selectParameterIndex,
                            onApplyParamValue = viewModel::applyActiveParameterValue,
                            onSelectMaskRefinementParam = viewModel::selectMaskRefinementParam,
                            onApplyMaskRefinementValue = viewModel::applyActiveMaskRefinementValue,
                            onStepLookIndex = viewModel::stepLookFromCanvasGesture,
                            onApplyLookStrength = viewModel::adjustActiveLookStrength,
                            onHoldCompareChanged = viewModel::setHoldBeforeAfter
                        )
                        .testTag("editor_preview_canvas"),
                    contentAlignment = Alignment.Center
                ) {
                    val showCommonLayerOverlay = !uiState.isMaskEditingMode &&
                        uiState.showActiveLayerOverlay &&
                        uiState.activeLayerId != null
                    val effectiveMaskOverlayLayerId = when {
                        uiState.isEditingCommonLayerMask -> uiState.editingLayerMaskId
                        showCommonLayerOverlay -> uiState.activeLayerId
                        else -> null
                    }
                    val effectiveShowMaskOverlay = !uiState.historyState.showBeforeOriginal &&
                        !uiState.isComparingSnapshot &&
                        ((uiState.isMaskEditingMode && uiState.showMaskOverlay) || showCommonLayerOverlay)
                    val effectiveGlBitmap = expandedPreviewBmp?.takeIf { !it.isRecycled } ?: state.bitmap
                    EditorGlCanvas(
                        bitmap = effectiveGlBitmap,
                        displayName = state.displayName,
                        colorTransform = state.colorTransform,
                        editGraph = uiState.activeCanvasGraph,
                        showBeforeOriginal = uiState.historyState.showBeforeOriginal,
                        applyCropWindow = !showInteractiveCropOverlay,
                        maskOverlayNodeId = if (effectiveMaskOverlayLayerId == null) selectedNode?.id else null,
                        maskOverlayLayerId = effectiveMaskOverlayLayerId,
                        showMaskOverlay = effectiveShowMaskOverlay,
                        budget = state.budget,
                        supportsGlEs3 = supportsGlEs3,
                        scale = uiState.viewport.scale,
                        offset = Offset(uiState.viewport.panX, uiState.viewport.panY),
                        memoryPressureEvents = viewModel.memoryPressureEvents,
                        onTelemetryChanged = viewModel::onGpuTelemetryUpdated,
                        linearRgba16F = if (effectiveGlBitmap === state.bitmap) state.linearRgba16F else null,
                        modifier = Modifier.fillMaxSize()
                    )

                    val cropNode = currentGraph.nodes.firstOrNull {
                        it.kind == EditNodeKind.CROP_TRANSFORM && it.isEnabled
                    }
                    val displayedAspect = remember(cropNode, state.bitmap.width, state.bitmap.height) {
                        if (cropNode != null) {
                            val g = GeometryTransformParams.fromNode(cropNode)
                            if (g.isNeutral(ignoreCropWindow = false)) {
                                state.bitmap.width.toFloat() / state.bitmap.height.coerceAtLeast(1).toFloat()
                            } else {
                                val compiled = GeometryTransformEngine.compileForGpu(
                                    params = g,
                                    inputWidth = state.bitmap.width,
                                    inputHeight = state.bitmap.height,
                                    applyCropWindow = true
                                )
                                compiled.outputWidth.toFloat() / compiled.outputHeight.coerceAtLeast(1).toFloat()
                            }
                        } else {
                            state.bitmap.width.toFloat() / state.bitmap.height.coerceAtLeast(1).toFloat()
                        }
                    }

                    val frameNode = currentGraph.nodes.firstOrNull {
                        it.kind == EditNodeKind.FRAME_BORDER && it.isEnabled
                    }
                    val activeFrameParams = remember(frameNode) {
                        if (frameNode != null && frameNode.clampedOpacity > 0.001f) {
                            com.example.core.imaging.FrameBorderParams.fromNode(frameNode)
                        } else {
                            com.example.core.imaging.FrameBorderParams()
                        }
                    }
                    if (!uiState.historyState.showBeforeOriginal &&
                        !uiState.isComparingSnapshot &&
                        !activeFrameParams.isNeutral()
                    ) {
                        EditorFramePreviewOverlay(
                            frameParams = activeFrameParams,
                            displayedPhotoAspect = displayedAspect,
                            sourceBitmap = state.bitmap,
                            modifier = Modifier.fillMaxSize()
                        )
                    }

                    val textNode = currentGraph.nodes.firstOrNull {
                        it.kind == EditNodeKind.TEXT_OVERLAY && it.isEnabled
                    }
                    val activeTextItems = remember(textNode) {
                        com.example.core.imaging.TextOverlayCodec.itemsFromNode(textNode)
                    }
                    if (!uiState.historyState.showBeforeOriginal &&
                        !uiState.isComparingSnapshot &&
                        activeTextItems.isNotEmpty()
                    ) {
                        EditorTextPreviewOverlay(
                            items = activeTextItems,
                            selectedItemId = uiState.selectedTextItemId,
                            isTextToolActive = !uiState.isMaskEditingMode &&
                                !uiState.isLooksMode &&
                                selectedNode?.kind == EditNodeKind.TEXT_OVERLAY,
                            frameParams = activeFrameParams,
                            displayedPhotoAspect = displayedAspect,
                            onSelectItem = viewModel::selectTextItem,
                            onUpdateItem = viewModel::updateTextItem,
                            onDoubleTapEdit = viewModel::requestEditTextItem,
                            modifier = Modifier.fillMaxSize()
                        )
                    }

                    if (showInteractiveCropOverlay && selectedNode != null) {
                        val geomParams = GeometryTransformParams.fromNode(selectedNode)
                        EditorCropOverlay(
                            params = geomParams,
                            sourceFullWidth = state.descriptor.width.takeIf { it > 0 } ?: state.bitmap.width,
                            sourceFullHeight = state.descriptor.height.takeIf { it > 0 } ?: state.bitmap.height,
                            viewport = uiState.viewport,
                            onCropRectChanged = viewModel::updateCropRect,
                            modifier = Modifier.fillMaxSize()
                        )
                    }

                    if (!uiState.isMaskEditingMode && !uiState.isLooksMode &&
                        selectedNode?.kind == EditNodeKind.BRUSH_ADJUST &&
                        selectedNode.isEnabled &&
                        !uiState.historyState.showBeforeOriginal
                    ) {
                        val brushParams = com.example.core.imaging.BrushAdjustParams.fromNode(selectedNode)
                        EditorBrushAdjustOverlay(
                            params = brushParams,
                            displayedImageAspect = displayedAspect,
                            onAddStroke = { stroke ->
                                viewModel.updateBrushAdjustParams(
                                    brushParams.copy(strokes = brushParams.strokes + stroke)
                                )
                            },
                            modifier = Modifier.fillMaxSize()
                        )
                    }

                    if (!uiState.isMaskEditingMode && !uiState.isLooksMode &&
                        selectedNode?.kind == EditNodeKind.DOUBLE_EXPOSURE &&
                        selectedNode.isEnabled &&
                        !uiState.historyState.showBeforeOriginal
                    ) {
                        val dblParams = com.example.core.imaging.DoubleExposureParams.fromNode(selectedNode)
                        if (dblParams.hasAsset) {
                            EditorDoubleExposureOverlay(
                                params = dblParams,
                                displayedImageAspect = displayedAspect,
                                onUpdateParams = { viewModel.updateDoubleExposureParams(it, coalesce = true) },
                                modifier = Modifier.fillMaxSize()
                            )
                        }
                    }

                    if (!uiState.isMaskEditingMode && !uiState.isLooksMode &&
                        selectedNode?.kind == EditNodeKind.CANVAS_EXPAND &&
                        selectedNode.isEnabled &&
                        !uiState.historyState.showBeforeOriginal
                    ) {
                        val expParams = com.example.core.imaging.ExpandParams.fromNode(selectedNode)
                        EditorExpandOverlay(
                            params = expParams,
                            displayedImageAspect = displayedAspect,
                            onUpdateParams = { viewModel.updateExpandParams(it, coalesce = true) },
                            modifier = Modifier.fillMaxSize()
                        )
                    }

                    if (!uiState.isMaskEditingMode && !uiState.isLooksMode &&
                        selectedNode?.kind == EditNodeKind.PORTRAIT_RETOUCH &&
                        selectedNode.isEnabled &&
                        !uiState.historyState.showBeforeOriginal
                    ) {
                        val portraitParams = com.example.core.imaging.PortraitRetouchParams.fromNode(selectedNode)
                        if (portraitParams.useManualRegion) {
                            EditorPortraitManualOverlay(
                                region = portraitParams.manualRegion,
                                displayedImageAspect = displayedAspect,
                                onUpdateRegion = { reg ->
                                    viewModel.updatePortraitParams(
                                        portraitParams.copy(manualRegion = reg),
                                        coalesce = true
                                    )
                                },
                                modifier = Modifier.fillMaxSize()
                            )
                        }
                    }

                    if (showInteractiveHealOverlay && selectedNode != null) {
                        val healParams = HealingNodeParams.fromNode(selectedNode)
                        EditorHealingOverlay(
                            params = healParams,
                            displayedImageAspect = displayedAspect,
                            viewport = uiState.viewport,
                            interactionMode = uiState.interactionMode,
                            selectedStrokeIndex = uiState.selectedHealStrokeIndex,
                            showPins = uiState.showHealPinsOverlay,
                            onViewportChanged = viewModel::updateViewport,
                            onAddStroke = viewModel::addHealStroke,
                            onSelectStroke = viewModel::selectHealStroke,
                            onUpdateStrokeSource = viewModel::updateHealStrokeSource,
                            modifier = Modifier.fillMaxSize()
                        )
                    }

                    if (showInteractiveSelectiveOverlay && selectedNode != null) {
                        val selectiveParams = SelectivePointsNodeParams.fromNode(selectedNode)
                        EditorSelectiveOverlay(
                            node = selectedNode,
                            params = selectiveParams,
                            uiState = uiState,
                            displayedImageAspect = displayedAspect,
                            axisSlopPx = axisSlopPx,
                            verticalStepPx = verticalStepPx,
                            onViewportChanged = viewModel::updateViewport,
                            onAddPoint = viewModel::addSelectivePointAt,
                            onSelectPoint = viewModel::selectSelectivePoint,
                            onMovePoint = { idx, u, v -> viewModel.moveSelectivePoint(idx, u, v, resampleColor = true) },
                            onResizePoint = viewModel::resizeSelectivePoint,
                            onGestureStarted = viewModel::onGestureStarted,
                            onGestureEnded = viewModel::onGestureEnded,
                            onSelectParamIndex = viewModel::selectParameterIndex,
                            onApplyParamValue = viewModel::applyActiveParameterValue,
                            modifier = Modifier.fillMaxSize()
                        )
                    }

                    if (showInteractiveMaskOverlay && maskHostNode != null) {
                        val activeMaskStack = maskHostNode.effectiveMaskStack()
                        val activeMaskComponent = activeMaskStack?.findComponent(uiState.selectedMaskComponentId)
                            ?: activeMaskStack?.components?.lastOrNull()
                        EditorMaskOverlay(
                            activeTool = uiState.activeMaskTool,
                            activeComponent = activeMaskComponent,
                            brushSettings = uiState.maskBrushSettings,
                            displayedImageAspect = displayedAspect,
                            viewport = uiState.viewport,
                            interactionMode = uiState.interactionMode,
                            onViewportChanged = viewModel::updateViewport,
                            onUpdateRadial = viewModel::updateActiveRadialMask,
                            onUpdateLinear = viewModel::updateActiveLinearMask,
                            onAddBrushStroke = viewModel::addMaskBrushStroke,
                            onPickColorRange = viewModel::pickColorRangeSample,
                            lassoDraftPoints = lassoDraftPoints,
                            onLassoDraftChanged = { lassoDraftPoints = it },
                            onCommitLassoPoints = { pts, isPoly ->
                                viewModel.setLassoPoints(pts, isPoly)
                                lassoDraftPoints = emptyList()
                            },
                            onUpdateShape = viewModel::updateActiveShapeMask,
                            onPickMagicWand = viewModel::pickMagicWandSeed,
                            modifier = Modifier.fillMaxSize()
                        )
                    }

                    if (uiState.showGridOverlay && !showInteractiveCropOverlay) {
                        val gridLineColor = studioColors.photoOnScrim.copy(alpha = 0.24f)
                        Canvas(modifier = Modifier.fillMaxSize()) {
                            val lineColor = gridLineColor
                            val thirdW = size.width / 3f
                            val thirdH = size.height / 3f
                            drawLine(lineColor, Offset(thirdW, 0f), Offset(thirdW, size.height), strokeWidth = 1f)
                            drawLine(lineColor, Offset(thirdW * 2f, 0f), Offset(thirdW * 2f, size.height), strokeWidth = 1f)
                            drawLine(lineColor, Offset(0f, thirdH), Offset(size.width, thirdH), strokeWidth = 1f)
                            drawLine(lineColor, Offset(0f, thirdH * 2f), Offset(size.width, thirdH * 2f), strokeWidth = 1f)
                        }
                    }
                }

                EditorTopStatusHud(
                    uiState = uiState,
                    currentGraph = currentGraph,
                    selectedNode = selectedNode,
                    activeSpec = activeSpec,
                    isMaskRefineSwipeMode = isMaskRefineSwipeMode,
                    viewModel = viewModel,
                    showActiveParamHud = !(showActiveToolStripBar && activeSpec != null)
                )

                EditorCenterSelectorOverlay(
                    uiState = uiState,
                    currentGraph = currentGraph,
                    selectedNode = selectedNode,
                    activeParams = activeParams,
                    safeParamIndex = safeParamIndex
                )

                EditorFloatingBottomControls(
                    uiState = uiState,
                    readyState = state,
                    currentGraph = currentGraph,
                    selectedNode = selectedNode,
                    safeParamIndex = safeParamIndex,
                    isCurveNodeSelected = isCurveNodeSelected,
                    isHealNodeSelected = isHealNodeSelected,
                    isSelectiveNodeSelected = isSelectiveNodeSelected,
                    viewModel = viewModel,
                    onPickDoubleExposurePhoto = {
                        doubleExposurePhotoPicker.launch(
                            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                        )
                    },
                    isComputingExpandFill = isComputingExpandFill,
                    expandFillProgress = expandFillProgress,
                    onCancelExpandFill = {
                        expandCancelRef.set(true)
                        isComputingExpandFill = false
                    },
                    isDetectingFaces = isDetectingFaces,
                    hasScannedFaces = hasScannedFaces,
                    onCancelFaceDetect = {
                        faceDetectJob?.cancel()
                        isDetectingFaces = false
                    },
                    onRescanFaces = {
                        faceScanTrigger++
                    },
                    onImportLensXml = {
                        importLensXmlLauncher.launch(arrayOf("text/xml", "application/xml", "*/*"))
                    }
                )
            }
                }

                SnackbarHost(
                    hostState = snackbarHostState,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = 12.dp, start = 16.dp, end = 16.dp)
                )
            }

            if (readyState != null) {
                val activeCommonLayer = uiState.activeLayer
                if (activeCommonLayer != null && !uiState.isEditingCommonLayerMask) {
                    ActiveLayerIndicatorBar(
                        layer = activeCommonLayer,
                        showOverlay = uiState.showActiveLayerOverlay,
                        onToggleOverlay = viewModel::toggleActiveLayerOverlay,
                        onClearActiveLayer = { viewModel.selectActiveLayer(null) }
                    )
                }

                if (showActiveToolStripBar && selectedNode != null) {
                    val toolMaskStack = selectedNode.effectiveMaskStack()
                    val toolMaskComponents = toolMaskStack?.components.orEmpty()
                    val activeToolMaskComponent = toolMaskStack?.findComponent(uiState.selectedMaskComponentId)
                        ?: toolMaskComponents.lastOrNull()
                    EditorToolActionBar(
                        selectedNode = selectedNode,
                        activeSpec = activeSpec,
                        selectedCurveChannel = uiState.selectedCurveChannel,
                        selectedSelectivePointIndex = uiState.selectedSelectivePointIndex,
                        activeMaskComponent = activeToolMaskComponent,
                        maskCount = toolMaskComponents.size,
                        paramIndex = safeParamIndex,
                        paramCount = activeParams.size,
                        onParamValueChange = viewModel::applyActiveParameterValue,
                        onResetParam = viewModel::resetActiveParameter,
                        onCancel = {
                            viewModel.cancelToolSession()
                            showSimpleLayersSheet = false
                            showMaskOptionsSheet = false
                            showToolControlsBar = false
                            activeStrip = EditorBottomStripTab.TOOLS
                        },
                        onOpenMaskOptions = {
                            showSimpleLayersSheet = false
                            showMaskOptionsSheet = true
                        },
                        onOpenSimpleLayers = {
                            showMaskOptionsSheet = false
                            showSimpleLayersSheet = true
                        },
                        onApply = {
                            viewModel.applyToolSession()
                            showSimpleLayersSheet = false
                            showMaskOptionsSheet = false
                            showToolControlsBar = false
                        }
                    )
                }

                EditorDockedPanelHost(
                    uiState = uiState,
                    readyState = readyState,
                    currentGraph = currentGraph,
                    selectedNode = selectedNode,
                    viewModel = viewModel,
                    onLaunchExportPxe = { exportPxeLauncher.launch(it) },
                    onLaunchImportPxe = {
                        importPxeLauncher.launch(arrayOf("application/json", "application/octet-stream", "*/*"))
                    },
                    onLaunchSafExport = { exportImageSafLauncher.launch(it) },
                    onLaunchBatchPicker = { batchPhotoPicker.launch(it) },
                    onToolSelectedFromHub = { kind ->
                        viewModel.selectToolFromHub(kind)
                        activeStrip = EditorBottomStripTab.NONE
                        showToolControlsBar = true
                    },
                    onToolIdSelectedFromHub = { toolId ->
                        viewModel.selectToolById(toolId)
                        activeStrip = EditorBottomStripTab.NONE
                        showToolControlsBar = true
                    },
                    lassoDraftCount = lassoDraftPoints.size,
                    onOpenImportLookCode = { showImportLookCodeDialog = true },
                    onLassoClosePolygon = {
                        if (lassoDraftPoints.size >= 3) {
                            viewModel.setLassoPoints(lassoDraftPoints, true)
                            lassoDraftPoints = emptyList()
                        }
                    },
                    onLassoUndoPoint = {
                        if (lassoDraftPoints.isNotEmpty()) {
                            lassoDraftPoints = lassoDraftPoints.dropLast(1)
                        }
                    },
                    onLassoClearDraft = { lassoDraftPoints = emptyList() },
                    onCustomizeStrip = { showCustomizeStripSheet = true },
                    modifier = Modifier.heightIn(max = maxPanelHeight)
                )

                if (!uiState.isMaskEditingMode && !uiState.activeSheet.isDockedPanel() && !uiState.isLooksMode) {
                    EditorBottomStrip(
                        activeStrip = activeStrip,
                        graph = currentGraph,
                        selectedNode = selectedNode,
                        activeToolId = uiState.activeToolId,
                        pinnedToolIds = uiState.pinnedToolIds,
                        activeLook = currentGraph.activeLook,
                        customPresets = uiState.customPresets,
                        favoriteIds = uiState.favoriteLookIds,
                        recentIds = uiState.recentLookIds,
                        selectedLookCategory = uiState.selectedLookCategory,
                        hasAiModel = hasAiModel,
                        activeLayerId = uiState.activeLayerId,
                        photoBitmap = readyState.bitmap,
                        onSelectLayer = viewModel::selectActiveLayer,
                        onNewLayerClick = viewModel::showNewLayerMenu,
                        onRenameLayer = viewModel::requestRenameLayer,
                        onToggleLayerInvert = viewModel::toggleLayerInverted,
                        onToggleLayerVisibility = viewModel::toggleLayerVisibility,
                        onOpenLayerOpacity = viewModel::requestOpacityDialog,
                        onEditLayerMask = viewModel::editLayerMask,
                        onDuplicateLayer = viewModel::duplicateLayer,
                        onRequestDeleteLayer = viewModel::requestDeleteLayer,
                        onReorderLayers = viewModel::reorderLayers,
                        onGlobalOnlyBlocked = viewModel::notifyGlobalOnlyBlocked,
                        onSelectTool = { kind ->
                            viewModel.selectToolFromHub(kind)
                            activeStrip = EditorBottomStripTab.NONE
                            showToolControlsBar = true
                        },
                        onSelectToolById = { toolId ->
                            viewModel.selectToolById(toolId)
                            activeStrip = EditorBottomStripTab.NONE
                            showToolControlsBar = true
                        },
                        onExpandToolGrid = {
                            activeStrip = EditorBottomStripTab.NONE
                            showToolControlsBar = false
                            if (uiState.isLooksMode) viewModel.exitLooksMode()
                            viewModel.openSheet(EditorActiveSheet.TOOL_HUB)
                        },
                        onCustomizeStrip = { showCustomizeStripSheet = true },
                        onSelectLookCategory = viewModel::selectLookPackCategory,
                        onApplyLook = { look ->
                            viewModel.applyStudioLook(look)
                        },
                        onToggleFavoriteLook = viewModel::toggleFavoriteLook,
                        onLookStrengthChange = viewModel::adjustActiveLookStrength,
                        onSaveCurrentLook = viewModel::openSavePresetDialog,
                        onClearLook = {
                            viewModel.clearActiveLook()
                        },
                        onOpenFullStyles = {
                            activeStrip = EditorBottomStripTab.NONE
                            showToolControlsBar = false
                            viewModel.enterLooksMode()
                        },
                        onExportFullRes = {
                            activeStrip = EditorBottomStripTab.NONE
                            showToolControlsBar = false
                            viewModel.openExportSheet()
                        },
                        onShare = {
                            activeStrip = EditorBottomStripTab.NONE
                            pendingShareAfterExport = true
                            coroutineScope.launch { snackbarHostState.showSnackbar(sharePreparingMessage) }
                            viewModel.startMediaStoreExport()
                        },
                        onSaveCopy = {
                            activeStrip = EditorBottomStripTab.NONE
                            coroutineScope.launch { snackbarHostState.showSnackbar(saveCopyStartedMessage) }
                            viewModel.startMediaStoreExport()
                        },
                        onBatchExport = {
                            activeStrip = EditorBottomStripTab.NONE
                            batchPhotoPicker.launch(
                                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                            )
                        },
                        onExportPxe = {
                            activeStrip = EditorBottomStripTab.NONE
                            val baseName = readyState.displayName.substringBeforeLast('.')
                                .ifBlank { "pixeledge_edit" }
                            exportPxeLauncher.launch("$baseName.pxe")
                        }
                    )
                }

                if (!uiState.isMaskEditingMode && !showActiveToolStripBar) {
                    EditorCompactBottomBar(
                        isStylesSelected = activeStrip == EditorBottomStripTab.STYLES ||
                            (uiState.isLooksMode && !uiState.activeSheet.isDockedPanel()),
                        isLayersSelected = activeStrip == EditorBottomStripTab.LAYERS,
                        isToolsSelected = activeStrip == EditorBottomStripTab.TOOLS ||
                            uiState.activeSheet == EditorActiveSheet.TOOL_HUB,
                        isExportSelected = activeStrip == EditorBottomStripTab.EXPORT ||
                            uiState.activeSheet == EditorActiveSheet.EXPORT,
                        onOpenStyles = {
                            if (uiState.activeSheet.isDockedPanel()) {
                                viewModel.dismissSheet()
                            }
                            if (uiState.isLooksMode) {
                                viewModel.exitLooksMode()
                                activeStrip = EditorBottomStripTab.NONE
                            } else {
                                showToolControlsBar = false
                                activeStrip = if (activeStrip == EditorBottomStripTab.STYLES) {
                                    EditorBottomStripTab.NONE
                                } else {
                                    EditorBottomStripTab.STYLES
                                }
                            }
                        },
                        onOpenLayers = {
                            if (uiState.isLooksMode) viewModel.exitLooksMode()
                            if (uiState.activeSheet.isDockedPanel()) viewModel.dismissSheet()
                            showToolControlsBar = false
                            activeStrip = if (activeStrip == EditorBottomStripTab.LAYERS) {
                                EditorBottomStripTab.NONE
                            } else {
                                EditorBottomStripTab.LAYERS
                            }
                        },
                        onOpenTools = {
                            if (uiState.isLooksMode) viewModel.exitLooksMode()
                            if (uiState.activeSheet == EditorActiveSheet.TOOL_HUB) {
                                viewModel.dismissSheet()
                                activeStrip = EditorBottomStripTab.NONE
                            } else {
                                if (uiState.activeSheet.isDockedPanel()) viewModel.dismissSheet()
                                showToolControlsBar = false
                                activeStrip = if (activeStrip == EditorBottomStripTab.TOOLS) {
                                    EditorBottomStripTab.NONE
                                } else {
                                    EditorBottomStripTab.TOOLS
                                }
                            }
                        },
                        onOpenExport = {
                            if (uiState.isLooksMode) viewModel.exitLooksMode()
                            if (uiState.activeSheet == EditorActiveSheet.EXPORT) {
                                viewModel.dismissSheet()
                                activeStrip = EditorBottomStripTab.NONE
                            } else {
                                if (uiState.activeSheet.isDockedPanel()) viewModel.dismissSheet()
                                showToolControlsBar = false
                                activeStrip = if (activeStrip == EditorBottomStripTab.EXPORT) {
                                    EditorBottomStripTab.NONE
                                } else {
                                    EditorBottomStripTab.EXPORT
                                }
                            }
                        },
                        onExpandToolGrid = {
                            activeStrip = EditorBottomStripTab.NONE
                            showToolControlsBar = false
                            if (uiState.isLooksMode) viewModel.exitLooksMode()
                            if (uiState.activeSheet == EditorActiveSheet.TOOL_HUB) {
                                viewModel.dismissSheet()
                            } else {
                                viewModel.openSheet(EditorActiveSheet.TOOL_HUB)
                            }
                        },
                        showToolsExpandCaret = true
                    )
                }
            }
        }

        if (readyState != null && selectedNode != null) {
            EditorSimpleLayersSheet(
                visible = showSimpleLayersSheet && !uiState.isMaskEditingMode,
                node = selectedNode,
                photoBitmap = readyState.bitmap,
                onSelectMask = { compId ->
                    showSimpleLayersSheet = false
                    viewModel.enterMaskMode(selectedNode.id, compId)
                },
                onToggleMaskEnabled = { compId ->
                    viewModel.toggleMaskComponentEnabled(selectedNode.id, compId)
                },
                onInvertMask = { compId ->
                    viewModel.toggleMaskComponentInverted(selectedNode.id, compId)
                },
                onRenameMask = { compId, newLabel ->
                    viewModel.renameMaskComponent(selectedNode.id, compId, newLabel)
                },
                onDeleteMask = { compId ->
                    viewModel.removeMaskComponent(selectedNode.id, compId)
                },
                onCreateSubjectMask = { target ->
                    showSimpleLayersSheet = false
                    viewModel.generateOrSelectSmartMask(selectedNode.id, target)
                },
                onCreateToolMask = { toolMode ->
                    showSimpleLayersSheet = false
                    viewModel.enterMaskMode(selectedNode.id)
                    viewModel.selectMaskTool(toolMode)
                },
                onDismiss = { showSimpleLayersSheet = false }
            )

            EditorMaskOptionsSheet(
                visible = showMaskOptionsSheet && !uiState.isMaskEditingMode,
                onCreateSubjectMask = { target ->
                    showMaskOptionsSheet = false
                    viewModel.generateOrSelectSmartMask(selectedNode.id, target)
                },
                onCreateToolMask = { toolMode ->
                    showMaskOptionsSheet = false
                    viewModel.enterMaskMode(selectedNode.id)
                    viewModel.selectMaskTool(toolMode)
                },
                onDismiss = { showMaskOptionsSheet = false }
            )
        }
    }

    EditorScreenSheetsHost(
        uiState = uiState,
        readyState = readyState,
        currentGraph = currentGraph,
        showHelpDialog = showHelpDialog,
        onDismissHelpDialog = { showHelpDialog = false },
        showImportLookCodeDialog = showImportLookCodeDialog,
        onDismissImportLookCodeDialog = { showImportLookCodeDialog = false },
        viewModel = viewModel,
        onLaunchExportSinglePreset = { exportSinglePresetLauncher.launch(it) },
        onLaunchImportPresetPack = {
            importPresetPackLauncher.launch(arrayOf("application/json", "application/octet-stream", "*/*"))
        },
        onLaunchBackupPresetPack = { backupPresetPackLauncher.launch(it) }
    )

    CustomizeToolStripSheet(
        visible = showCustomizeStripSheet,
        pinnedToolIds = uiState.pinnedToolIds,
        onSavePinnedToolIds = viewModel::setPinnedToolIds,
        onResetToDefault = viewModel::resetPinnedToolIds,
        onDismiss = { showCustomizeStripSheet = false }
    )

    CommonLayerDialogsHost(
        isNewLayerMenuVisible = uiState.isNewLayerMenuVisible,
        renameLayer = currentGraph.findLayer(uiState.pendingRenameLayerId),
        opacityLayer = currentGraph.findLayer(uiState.pendingOpacityLayerId),
        deleteLayer = currentGraph.findLayer(uiState.pendingDeleteLayerId),
        onDismissNewLayerMenu = viewModel::dismissNewLayerMenu,
        onCreateSubjectLayer = viewModel::createLayerWithSubjectMask,
        onCreateToolLayer = viewModel::createLayerWithToolMask,
        onDismissRename = viewModel::dismissRenameLayer,
        onConfirmRename = viewModel::confirmRenameLayer,
        onDismissOpacity = viewModel::dismissOpacityDialog,
        onChangeOpacity = viewModel::setLayerOpacity,
        onDismissDelete = viewModel::dismissDeleteLayer,
        onConfirmDelete = viewModel::confirmDeleteLayer
    )

    val editingTextItem = remember(uiState.editingTextItemId, currentGraph) {
        val targetId = uiState.editingTextItemId ?: return@remember null
        val textNode = currentGraph.nodes.firstOrNull { it.kind == EditNodeKind.TEXT_OVERLAY }
        com.example.core.imaging.TextOverlayCodec.itemsFromNode(textNode)
            .firstOrNull { it.id == targetId }
    }
    if (editingTextItem != null) {
        var draftText by remember(editingTextItem.id) { mutableStateOf(editingTextItem.text) }
        AlertDialog(
            onDismissRequest = viewModel::dismissEditTextItem,
            title = { Text(stringResource(R.string.editor_text_edit_title)) },
            text = {
                OutlinedTextField(
                    value = draftText,
                    onValueChange = { draftText = it.take(240) },
                    label = { Text(stringResource(R.string.editor_text_content_label)) },
                    minLines = 2,
                    maxLines = 5,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("text_edit_dialog_input")
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        viewModel.updateTextItem(editingTextItem.copy(text = draftText))
                        viewModel.dismissEditTextItem()
                    },
                    modifier = Modifier.testTag("text_edit_dialog_done")
                ) {
                    Text(stringResource(R.string.editor_text_done))
                }
            },
            dismissButton = {
                TextButton(onClick = viewModel::dismissEditTextItem) {
                    Text(stringResource(R.string.editor_common_layer_cancel))
                }
            }
        )
    }

    CopyEditsOptionsDialog(
        visible = uiState.isCopyEditsDialogVisible,
        initialOptions = uiState.copyEditsOptions,
        onConfirmCopy = viewModel::confirmCopyEdits,
        onDismiss = viewModel::dismissCopyEditsDialog
    )

    PasteEditsDialog(
        visible = uiState.isPasteEditsDialogVisible,
        clipboard = uiState.editClipboard,
        onConfirmPaste = viewModel::confirmPasteEdits,
        onDismiss = viewModel::dismissPasteEditsDialog
    )

    SyncEditsPickerDialog(
        visible = uiState.isSyncEditsDialogVisible,
        drafts = uiState.syncDraftCandidates,
        currentPhotoUri = uiState.uriString,
        onSelectDraft = viewModel::syncEditsFromDraft,
        onDismiss = viewModel::dismissSyncEditsDialog
    )
}
