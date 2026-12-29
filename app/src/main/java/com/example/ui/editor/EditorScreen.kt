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
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.VerticalDivider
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
import androidx.compose.runtime.movableContentOf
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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.core.graph.EditGraph
import com.example.core.graph.EditNode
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
    var isToolPanelExpanded by rememberSaveable { mutableStateOf(false) }
    var showSimpleLayersSheet by rememberSaveable { mutableStateOf(false) }
    var showMaskOptionsSheet by rememberSaveable { mutableStateOf(false) }
    var showExportActionSheet by rememberSaveable { mutableStateOf(false) }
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

    LaunchedEffect(canvasSize, uiState.gestureOverlay.isDragging) {
        val clamped = EditorWindowLayout.clampViewportForCanvasResize(
            viewport = uiState.viewport,
            canvasWidthPx = canvasSize.width.toFloat(),
            canvasHeightPx = canvasSize.height.toFloat(),
            isDragging = uiState.gestureOverlay.isDragging
        )
        if (clamped != uiState.viewport) {
            viewModel.updateViewport(clamped)
        }
    }

    val axisSlopPx = remember(density) { with(density) { EditorGestureEngine.DEFAULT_AXIS_SLOP_DP.dp.toPx() } }
    val verticalStepPx = remember(density) { with(density) { EditorGestureEngine.DEFAULT_VERTICAL_STEP_DP.dp.toPx() } }
    val doubleTapSlopPx = remember(density) { with(density) { 48.dp.toPx() } }
    val maxHorizontalSweepWidthPx = 0f

    val activeLayerCount = remember(currentGraph) { currentGraph.nodes.count { it.isEnabled } }
    val showActiveToolStripBar = readyState != null &&
        showToolControlsBar &&
        selectedNode != null &&
        !uiState.isMaskEditingMode &&
        !uiState.isLooksMode &&
        !uiState.activeSheet.isDockedPanel() &&
        activeStrip == EditorBottomStripTab.NONE
    val toolSupportsLayers = selectedNode != null &&
        selectedNode.kind != EditNodeKind.CHROMATIC_ABERRATION &&
        (!com.example.core.graph.EditLayer.isGlobalOnly(selectedNode.kind) ||
            selectedNode.kind == EditNodeKind.AI_RESTORE)
    val activeToolMaskCount = if (toolSupportsLayers && selectedNode != null) {
        selectedNode.effectiveMaskStack()?.components?.size ?: 0
    } else {
        0
    }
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

    val canvasPaneDesc = stringResource(R.string.editor_canvas_pane_desc)
    val sidePanelDesc = stringResource(R.string.editor_side_panel_desc)

    val latestPickDoubleExposure = rememberUpdatedState {
        doubleExposurePhotoPicker.launch(
            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
        )
    }
    val latestImportLensXml = rememberUpdatedState {
        importLensXmlLauncher.launch(arrayOf("text/xml", "application/xml", "*/*"))
    }
    val latestRelinkPhoto = rememberUpdatedState {
        relinkPhotoLauncher.launch(arrayOf("image/*"))
    }
    val latestExportRecoveredPxe = rememberUpdatedState {
        exportPxeLauncher.launch("recovered_recipe.pxe")
    }

    val canvasSlotModel = EditorCanvasSlotModel(
        uiState = uiState,
        currentGraph = currentGraph,
        selectedNode = selectedNode,
        maskHostNode = maskHostNode,
        activeParams = activeParams,
        safeParamIndex = safeParamIndex,
        activeSpec = activeSpec,
        isCurveNodeSelected = isCurveNodeSelected,
        isHealNodeSelected = isHealNodeSelected,
        isSelectiveNodeSelected = isSelectiveNodeSelected,
        showInteractiveCropOverlay = showInteractiveCropOverlay,
        showInteractiveHealOverlay = showInteractiveHealOverlay,
        showInteractiveSelectiveOverlay = showInteractiveSelectiveOverlay,
        showInteractiveMaskOverlay = showInteractiveMaskOverlay,
        isMaskRefineSwipeMode = isMaskRefineSwipeMode,
        showActiveToolStripBar = showActiveToolStripBar,
        isToolPanelExpanded = isToolPanelExpanded,
        lassoDraftPoints = lassoDraftPoints,
        axisSlopPx = axisSlopPx,
        verticalStepPx = verticalStepPx,
        doubleTapSlopPx = doubleTapSlopPx,
        maxHorizontalSweepWidthPx = maxHorizontalSweepWidthPx
    )

    val photoCanvasSlot = remember {
        movableContentOf { model: EditorCanvasSlotModel ->
            EditorPhotoCanvasSlot(
                model = model,
                viewModel = viewModel,
                snackbarHostState = snackbarHostState,
                latestState = latestState,
                latestCanvasSize = latestCanvasSize,
                canvasPaneDesc = canvasPaneDesc,
                onCanvasSizeChanged = { canvasSize = it },
                onLassoDraftChanged = { lassoDraftPoints = it },
                onNavigateBackWithFlush = navigateBackWithFlush,
                onRelinkPhoto = { latestRelinkPhoto.value() },
                onExportRecoveredPxe = { latestExportRecoveredPxe.value() },
                onPickDoubleExposurePhoto = { latestPickDoubleExposure.value() },
                onImportLensXml = { latestImportLensXml.value() }
            )
        }
    }

    val controlsContent: @Composable ColumnScope.(isWideLayout: Boolean, maxPanelHeight: androidx.compose.ui.unit.Dp) -> Unit =
        { isWideLayout, maxPanelHeight ->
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
                        activeParams = activeParams,
                        onSelectParamIndex = viewModel::selectParameterIndex,
                        onDragSessionBoundary = viewModel::endParameterDragSession,
                        onDragStart = viewModel::beginParameterDragSession,
                        onDragEnd = viewModel::endParameterDragSession,
                        onParamValueChange = viewModel::applyActiveParameterValue,
                        onResetParam = viewModel::resetActiveParameter,
                        isPanelExpanded = isToolPanelExpanded,
                        usesStylesToggleLabel = EditorToolPanelPolicy.usesStylesToggleLabelForNode(
                            nodeKind = selectedNode.kind,
                            activeToolId = uiState.activeToolId
                        ),
                        onTogglePanel = { isToolPanelExpanded = !isToolPanelExpanded },
                        onCancel = {
                            viewModel.cancelToolSession()
                            showSimpleLayersSheet = false
                            showMaskOptionsSheet = false
                            showToolControlsBar = false
                            isToolPanelExpanded = false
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
                            isToolPanelExpanded = false
                        }
                    )
                }

                val dockedPanelModifier = if (isWideLayout) {
                    Modifier
                        .weight(1f, fill = false)
                        .let { mod ->
                            if (uiState.isMaskEditingMode && !showActiveToolStripBar) {
                                mod.navigationBarsPadding().windowInsetsPadding(
                                    WindowInsets.displayCutout.only(
                                        WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom
                                    )
                                )
                            } else {
                                mod
                            }
                        }
                } else {
                    Modifier.heightIn(max = maxPanelHeight)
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
                        isToolPanelExpanded = EditorToolPanelPolicy.autoOpensControlPanelForNode(kind)
                    },
                    onToolIdSelectedFromHub = { toolId ->
                        viewModel.selectToolById(toolId)
                        activeStrip = EditorBottomStripTab.NONE
                        showToolControlsBar = true
                        isToolPanelExpanded = EditorToolPanelPolicy.autoOpensControlPanel(toolId)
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
                    onEditNodeFromLayers = { nodeId ->
                        val nodeKind = currentGraph.findNode(nodeId)?.kind
                        viewModel.selectNode(nodeId)
                        viewModel.dismissSheet()
                        activeStrip = EditorBottomStripTab.NONE
                        showToolControlsBar = true
                        isToolPanelExpanded = nodeKind?.let {
                            EditorToolPanelPolicy.autoOpensControlPanelForNode(it)
                        } ?: false
                    },
                    modifier = dockedPanelModifier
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
                            isToolPanelExpanded = EditorToolPanelPolicy.autoOpensControlPanelForNode(kind)
                        },
                        onSelectToolById = { toolId ->
                            viewModel.selectToolById(toolId)
                            activeStrip = EditorBottomStripTab.NONE
                            showToolControlsBar = true
                            isToolPanelExpanded = EditorToolPanelPolicy.autoOpensControlPanel(toolId)
                        },
                        onExpandToolGrid = {
                            activeStrip = EditorBottomStripTab.NONE
                            showToolControlsBar = false
                            isToolPanelExpanded = false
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
                            isToolPanelExpanded = false
                            viewModel.enterLooksMode()
                        },
                        onExportFullRes = {
                            activeStrip = EditorBottomStripTab.NONE
                            showToolControlsBar = false
                            isToolPanelExpanded = false
                            viewModel.openExportSheet()
                        },
                        onShare = {
                            activeStrip = EditorBottomStripTab.NONE
                            viewModel.startMediaStoreExport()
                            pendingShareAfterExport = true
                            coroutineScope.launch { snackbarHostState.showSnackbar(sharePreparingMessage) }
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
                        isExportSelected = showExportActionSheet ||
                            uiState.activeSheet == EditorActiveSheet.EXPORT,
                        onOpenStyles = {
                            showExportActionSheet = false
                            if (uiState.activeSheet.isDockedPanel()) {
                                viewModel.dismissSheet()
                            }
                            if (uiState.isLooksMode) {
                                viewModel.exitLooksMode()
                                activeStrip = EditorBottomStripTab.NONE
                            } else {
                                showToolControlsBar = false
                                isToolPanelExpanded = false
                                activeStrip = if (activeStrip == EditorBottomStripTab.STYLES) {
                                    EditorBottomStripTab.NONE
                                } else {
                                    EditorBottomStripTab.STYLES
                                }
                            }
                        },
                        onOpenLayers = {
                            showExportActionSheet = false
                            if (uiState.isLooksMode) viewModel.exitLooksMode()
                            if (uiState.activeSheet.isDockedPanel()) viewModel.dismissSheet()
                            showToolControlsBar = false
                            isToolPanelExpanded = false
                            activeStrip = if (activeStrip == EditorBottomStripTab.LAYERS) {
                                EditorBottomStripTab.NONE
                            } else {
                                EditorBottomStripTab.LAYERS
                            }
                        },
                        onOpenTools = {
                            showExportActionSheet = false
                            if (uiState.isLooksMode) viewModel.exitLooksMode()
                            if (uiState.activeSheet == EditorActiveSheet.TOOL_HUB) {
                                viewModel.dismissSheet()
                                activeStrip = EditorBottomStripTab.NONE
                            } else {
                                if (uiState.activeSheet.isDockedPanel()) viewModel.dismissSheet()
                                showToolControlsBar = false
                                isToolPanelExpanded = false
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
                                showExportActionSheet = false
                            } else {
                                if (uiState.activeSheet.isDockedPanel()) viewModel.dismissSheet()
                                showToolControlsBar = false
                                isToolPanelExpanded = false
                                activeStrip = EditorBottomStripTab.NONE
                                showExportActionSheet = !showExportActionSheet
                            }
                        },
                        onExpandToolGrid = {
                            activeStrip = EditorBottomStripTab.NONE
                            showToolControlsBar = false
                            isToolPanelExpanded = false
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

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(studioColors.canvasBg)
    ) {
        val layoutMode = EditorWindowLayout.classify(maxWidth.value, maxHeight.value)
        val isWideLayout = layoutMode == EditorWindowLayoutMode.WIDE
        val sidePanelWidth = EditorWindowLayout.sidePanelWidthDp(maxWidth.value).dp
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
                showToolLayersButton = showActiveToolStripBar && toolSupportsLayers,
                toolMaskCount = activeToolMaskCount,
                onOpenToolLayers = {
                    showMaskOptionsSheet = false
                    showSimpleLayersSheet = true
                },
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

            if (isWideLayout) {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                ) {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .semantics { contentDescription = canvasPaneDesc }
                            .testTag("editor_wide_canvas_pane")
                    ) {
                        photoCanvasSlot(canvasSlotModel)
                    }
                    VerticalDivider(color = colorScheme.outlineVariant)
                    Surface(
                        color = colorScheme.surfaceContainerLowest,
                        modifier = Modifier
                            .width(sidePanelWidth)
                            .fillMaxHeight()
                            .semantics { contentDescription = sidePanelDesc }
                            .testTag("editor_wide_side_panel")
                    ) {
                        Column(
                            modifier = Modifier.fillMaxSize(),
                            verticalArrangement = Arrangement.Bottom
                        ) {
                            controlsContent(true, maxPanelHeight)
                        }
                    }
                }
            } else {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .semantics { contentDescription = canvasPaneDesc }
                ) {
                    photoCanvasSlot(canvasSlotModel)
                }
                controlsContent(false, maxPanelHeight)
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

        if (readyState != null) {
            EditorExportActionSheet(
                visible = showExportActionSheet &&
                    !uiState.isMaskEditingMode &&
                    uiState.activeSheet != EditorActiveSheet.EXPORT,
                sourceBitmap = readyState.bitmap,
                sourceFullWidth = readyState.descriptor.width.takeIf { it > 0 } ?: readyState.bitmap.width,
                sourceFullHeight = readyState.descriptor.height.takeIf { it > 0 } ?: readyState.bitmap.height,
                colorTransform = readyState.colorTransform,
                graph = currentGraph,
                options = uiState.exportOptions,
                hardwareSupports16Bit = uiState.hardwareProfile?.gpu?.supports16BitPipeline ?: true,
                onSaveCopy = {
                    showExportActionSheet = false
                    coroutineScope.launch { snackbarHostState.showSnackbar(saveCopyStartedMessage) }
                    viewModel.startMediaStoreExport()
                },
                onExportFullRes = {
                    showExportActionSheet = false
                    showToolControlsBar = false
                    isToolPanelExpanded = false
                    activeStrip = EditorBottomStripTab.NONE
                    viewModel.openExportSheet()
                },
                onBatchExport = {
                    showExportActionSheet = false
                    batchPhotoPicker.launch(
                        PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                    )
                },
                onExportPxe = {
                    showExportActionSheet = false
                    val baseName = readyState.displayName.substringBeforeLast('.')
                        .ifBlank { "pixeledge_edit" }
                    exportPxeLauncher.launch("$baseName.pxe")
                },
                onShare = {
                    showExportActionSheet = false
                    viewModel.startMediaStoreExport()
                    pendingShareAfterExport = true
                    coroutineScope.launch { snackbarHostState.showSnackbar(sharePreparingMessage) }
                },
                onDismiss = { showExportActionSheet = false }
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
