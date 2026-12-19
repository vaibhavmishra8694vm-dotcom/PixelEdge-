package com.example.ui.editor

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.core.graph.EditNodeId
import com.example.core.graph.EditNodeKind
import com.example.core.imaging.GeometryTransformEngine
import com.example.core.imaging.GeometryTransformParams
import com.example.core.imaging.HealingNodeParams
import com.example.core.imaging.MaskToolMode
import com.example.core.imaging.SelectivePointsNodeParams
import com.example.ui.theme.LocalStudioSpacing
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest

@Composable
fun EditorScreen(
    viewModel: EditorViewModel,
    onNavigateBack: () -> Unit
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val spacing = LocalStudioSpacing.current
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current
    val view = LocalView.current

    var canvasSize by remember { mutableStateOf(IntSize.Zero) }
    var showHelpDialog by remember { mutableStateOf(false) }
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

    // Ensure crisp light system-bar icons while over the darkroom full-screen canvas
    DisposableEffect(view) {
        val window = view.context.findActivity()?.window
        val controller = window?.let { WindowCompat.getInsetsController(it, view) }
        val prevLightStatus = controller?.isAppearanceLightStatusBars
        val prevLightNav = controller?.isAppearanceLightNavigationBars
        controller?.isAppearanceLightStatusBars = false
        controller?.isAppearanceLightNavigationBars = false
        onDispose {
            if (controller != null) {
                if (prevLightStatus != null) controller.isAppearanceLightStatusBars = prevLightStatus
                if (prevLightNav != null) controller.isAppearanceLightNavigationBars = prevLightNav
            }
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

    LaunchedEffect(Unit) {
        viewModel.effects.collectLatest { effect ->
            when (effect) {
                is EditorEffect.ShowMessage -> snackbarHostState.showSnackbar(effect.message)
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

    BackHandler(enabled = uiState.isComparingSnapshot) {
        viewModel.clearSnapshotComparison()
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
    val showInteractiveMaskOverlay = uiState.isMaskEditingMode &&
        selectedNode != null &&
        !uiState.historyState.showBeforeOriginal
    val showInteractiveCropOverlay = !uiState.isMaskEditingMode &&
        !uiState.isLooksMode &&
        isCropNodeSelected &&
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
                    selectivePointIndex = uiState.selectedSelectivePointIndex
                )
            }.orEmpty()
        }
    }
    val safeParamIndex = (if (isMaskRefineSwipeMode) uiState.activeMaskRefinementParamIndex else uiState.selectedParamIndex)
        .coerceIn(0, (activeParams.size - 1).coerceAtLeast(0))
    val activeSpec = activeParams.getOrNull(safeParamIndex)

    val latestState = rememberUpdatedState(uiState)
    val latestCanvasSize = rememberUpdatedState(canvasSize)

    val axisSlopPx = with(density) { 10.dp.toPx() }
    val verticalStepPx = with(density) { 38.dp.toPx() }
    val doubleTapSlopPx = with(density) { 48.dp.toPx() }
    val maxHorizontalSweepWidthPx = with(density) { 520.dp.toPx() }

    val activeLayerCount = currentGraph.nodes.count { it.isEnabled }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF07080A))
    ) {
        val maxPanelHeight = maxHeight * 0.40f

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
                onNavigateBack = navigateBackWithFlush,
                onUndo = viewModel::undo,
                onRedo = viewModel::redo,
                onHoldCompareChanged = viewModel::setHoldBeforeAfter,
                onToggleCompare = viewModel::toggleBeforeAfter,
                onOpenHelp = { showHelpDialog = true },
                onOpenLayers = { viewModel.openSheet(EditorActiveSheet.LAYERS) },
                onOpenMask = { viewModel.enterMaskMode() },
                onApplyAutoTone = viewModel::applyAutoToActiveNode,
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
                            color = Color(0xFFF3F4F6),
                            textAlign = TextAlign.Center,
                            modifier = Modifier.testTag("editor_raw_decode_stage")
                        )
                        Spacer(modifier = Modifier.height(spacing.sm))
                        LinearProgressIndicator(
                            progress = { clamped },
                            color = MaterialTheme.colorScheme.primary,
                            trackColor = Color(0xFF232834),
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
                            color = Color(0xFF9AA2B1)
                        )
                    } else {
                        CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
                        Spacer(modifier = Modifier.height(spacing.md))
                        Text(
                            text = stringResource(R.string.editor_loading),
                            style = MaterialTheme.typography.bodyMedium,
                            color = Color(0xFF9AA2B1)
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
                        tint = MaterialTheme.colorScheme.error,
                        modifier = Modifier.size(44.dp)
                    )
                    Spacer(modifier = Modifier.height(spacing.md))
                    Text(
                        text = stringResource(R.string.editor_error_title),
                        style = MaterialTheme.typography.titleLarge,
                        color = Color(0xFFF3F4F6)
                    )
                    Spacer(modifier = Modifier.height(spacing.xs))
                    Text(
                        text = state.message,
                        style = MaterialTheme.typography.bodyMedium,
                        color = Color(0xFF9AA2B1),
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
                            onApplyLookStrength = viewModel::adjustActiveLookStrength
                        )
                        .testTag("editor_preview_canvas"),
                    contentAlignment = Alignment.Center
                ) {
                    EditorGlCanvas(
                        bitmap = state.bitmap,
                        displayName = state.displayName,
                        colorTransform = state.colorTransform,
                        editGraph = uiState.activeCanvasGraph,
                        showBeforeOriginal = uiState.historyState.showBeforeOriginal,
                        applyCropWindow = !showInteractiveCropOverlay,
                        maskOverlayNodeId = selectedNode?.id,
                        showMaskOverlay = uiState.isMaskEditingMode &&
                            uiState.showMaskOverlay &&
                            !uiState.historyState.showBeforeOriginal &&
                            !uiState.isComparingSnapshot,
                        budget = state.budget,
                        supportsGlEs3 = supportsGlEs3,
                        scale = uiState.viewport.scale,
                        offset = Offset(uiState.viewport.panX, uiState.viewport.panY),
                        memoryPressureEvents = viewModel.memoryPressureEvents,
                        onTelemetryChanged = viewModel::onGpuTelemetryUpdated,
                        linearRgba16F = state.linearRgba16F,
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

                    if (showInteractiveMaskOverlay && selectedNode != null) {
                        val activeMaskStack = selectedNode.effectiveMaskStack()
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
                            modifier = Modifier.fillMaxSize()
                        )
                    }

                    if (uiState.showGridOverlay && !showInteractiveCropOverlay) {
                        Canvas(modifier = Modifier.fillMaxSize()) {
                            val lineColor = Color.White.copy(alpha = 0.24f)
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
                    viewModel = viewModel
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
                    viewModel = viewModel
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
                    modifier = Modifier.heightIn(max = maxPanelHeight)
                )

                if (!uiState.isMaskEditingMode) {
                    EditorCompactBottomBar(
                        isStylesSelected = uiState.isLooksMode && !uiState.activeSheet.isDockedPanel(),
                        isToolsSelected = uiState.activeSheet == EditorActiveSheet.TOOL_HUB,
                        isExportSelected = uiState.activeSheet == EditorActiveSheet.EXPORT,
                        onOpenStyles = {
                            if (uiState.activeSheet.isDockedPanel()) {
                                viewModel.dismissSheet()
                            }
                            viewModel.toggleLooksMode()
                        },
                        onOpenTools = {
                            if (uiState.activeSheet == EditorActiveSheet.TOOL_HUB) {
                                viewModel.dismissSheet()
                            } else {
                                if (uiState.isLooksMode) viewModel.exitLooksMode()
                                viewModel.openSheet(EditorActiveSheet.TOOL_HUB)
                            }
                        },
                        onOpenExport = {
                            if (uiState.activeSheet == EditorActiveSheet.EXPORT) {
                                viewModel.dismissSheet()
                            } else {
                                if (uiState.isLooksMode) viewModel.exitLooksMode()
                                viewModel.openExportSheet()
                            }
                        }
                    )
                }
            }
        }
    }

    EditorScreenSheetsHost(
        uiState = uiState,
        readyState = readyState,
        currentGraph = currentGraph,
        showHelpDialog = showHelpDialog,
        onDismissHelpDialog = { showHelpDialog = false },
        viewModel = viewModel,
        onLaunchExportSinglePreset = { exportSinglePresetLauncher.launch(it) },
        onLaunchImportPresetPack = {
            importPresetPackLauncher.launch(arrayOf("application/json", "application/octet-stream", "*/*"))
        },
        onLaunchBackupPresetPack = { backupPresetPackLauncher.launch(it) }
    )
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
