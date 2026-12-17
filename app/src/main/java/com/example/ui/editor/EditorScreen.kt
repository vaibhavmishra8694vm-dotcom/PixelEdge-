package com.example.ui.editor

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import com.example.core.imaging.StudioLookCatalog
import com.example.core.imaging.StudioLookEngine
import com.example.core.imaging.SubjectMaskTarget
import com.example.core.imaging.SelectivePointsNodeParams
import com.example.ui.gallery.ExifInspectorBottomSheet
import com.example.ui.theme.LocalStudioSpacing
import com.example.ui.theme.MonoBadgeStyle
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

    BackHandler(enabled = !uiState.isComparingSnapshot && !uiState.isMaskEditingMode && uiState.isLooksMode) {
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

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF07080A))
    ) {
        when (val state = uiState.canvasState) {
            EditorCanvasState.Loading -> {
                Column(
                    modifier = Modifier
                        .align(Alignment.Center)
                        .testTag("editor_loading_state"),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
                    Spacer(modifier = Modifier.height(spacing.md))
                    Text(
                        text = stringResource(R.string.editor_loading),
                        style = MaterialTheme.typography.bodyMedium,
                        color = Color(0xFF9AA2B1)
                    )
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

                // Floating top-center HUD (Original badge OR Active Parameter Pill)
                Box(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .statusBarsPadding()
                        .displayCutoutPadding()
                        .padding(top = 56.dp, start = 16.dp, end = 16.dp),
                    contentAlignment = Alignment.TopCenter
                ) {
                    if (uiState.isGeneratingSmartMask) {
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = MaterialTheme.colorScheme.primaryContainer,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary),
                            modifier = Modifier.testTag("editor_smart_mask_progress_pill")
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                CircularProgressIndicator(
                                    strokeWidth = 2.dp,
                                    color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(14.dp)
                                )
                                Text(
                                    text = if (uiState.activeSmartMaskTarget == SubjectMaskTarget.SKY) {
                                        stringResource(R.string.editor_mask_sky_detecting)
                                    } else {
                                        stringResource(R.string.editor_mask_subject_detecting)
                                    },
                                    style = MonoBadgeStyle,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer
                                )
                            }
                        }
                    } else if (uiState.historyState.showBeforeOriginal) {
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = MaterialTheme.colorScheme.primaryContainer,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary),
                            modifier = Modifier.testTag("editor_original_badge")
                        ) {
                            Text(
                                text = stringResource(R.string.editor_original_badge),
                                style = MonoBadgeStyle,
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp)
                            )
                        }
                    } else if (uiState.isComparingSnapshot) {
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = MaterialTheme.colorScheme.secondaryContainer,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.secondary),
                            modifier = Modifier.testTag("editor_comparing_snapshot_badge")
                        ) {
                            Row(
                                modifier = Modifier.padding(start = 12.dp, end = 6.dp, top = 2.dp, bottom = 2.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Text(
                                    text = stringResource(
                                        R.string.editor_snapshot_comparing_badge,
                                        uiState.comparingSnapshotName ?: "Snapshot"
                                    ),
                                    style = MonoBadgeStyle,
                                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                                    maxLines = 1
                                )
                                TextButton(
                                    onClick = viewModel::clearSnapshotComparison,
                                    modifier = Modifier
                                        .minimumInteractiveComponentSize()
                                        .testTag("editor_exit_compare_snapshot_button")
                                ) {
                                    Text(stringResource(R.string.editor_snapshot_exit_compare))
                                }
                            }
                        }
                    } else {
                        val showParamOrLookPill = (!uiState.isMaskEditingMode && uiState.isLooksMode &&
                            currentGraph.activeLook != null &&
                            (uiState.gestureOverlay.showParamHud || uiState.gestureOverlay.isDragging)) ||
                            ((!uiState.isMaskEditingMode || isMaskRefineSwipeMode) &&
                                selectedNode != null &&
                                activeSpec != null &&
                                (uiState.gestureOverlay.showParamHud || uiState.gestureOverlay.isDragging))

                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            if (!uiState.isMaskEditingMode && uiState.isLooksMode) {
                                val activeLook = currentGraph.activeLook
                                AnimatedVisibility(
                                    visible = activeLook != null &&
                                        (uiState.gestureOverlay.showParamHud || uiState.gestureOverlay.isDragging),
                                    enter = fadeIn(),
                                    exit = fadeOut()
                                ) {
                                    if (activeLook != null) {
                                        EditorFloatingLookPill(
                                            lookName = activeLook.lookName,
                                            strength = activeLook.strength,
                                            isDragging = uiState.gestureOverlay.isDragging,
                                            onResetStrength = {
                                                viewModel.adjustActiveLookStrength(StudioLookEngine.DEFAULT_LOOK_STRENGTH)
                                            }
                                        )
                                    }
                                }
                            } else if ((!uiState.isMaskEditingMode || isMaskRefineSwipeMode) && selectedNode != null && activeSpec != null) {
                                val activeVal = EditorGestureEngine.readParamValue(
                                    node = selectedNode,
                                    spec = activeSpec,
                                    curveChannel = uiState.selectedCurveChannel,
                                    selectivePointIndex = uiState.selectedSelectivePointIndex
                                )
                                AnimatedVisibility(
                                    visible = uiState.gestureOverlay.showParamHud || uiState.gestureOverlay.isDragging,
                                    enter = fadeIn(),
                                    exit = fadeOut()
                                ) {
                                    EditorFloatingParamPill(
                                        node = selectedNode,
                                        spec = activeSpec,
                                        value = activeVal,
                                        isDragging = uiState.gestureOverlay.isDragging,
                                        onResetParam = if (isMaskRefineSwipeMode) {
                                            viewModel::resetActiveMaskRefinement
                                        } else {
                                            viewModel::resetActiveParameter
                                        }
                                    )
                                }
                            }

                            AnimatedVisibility(
                                visible = uiState.recoveryBanner.visible && !showParamOrLookPill,
                                enter = fadeIn(),
                                exit = fadeOut()
                            ) {
                                EditorDraftRecoveryPill(
                                    recoveryBanner = uiState.recoveryBanner,
                                    onRevertOriginal = viewModel::revertRecoveredDraftToOriginal,
                                    onDismiss = viewModel::dismissRecoveryBanner
                                )
                            }
                        }
                    }
                }

                // Center Snapseed vertical selector overlay (vertical Look switcher OR parameter switcher)
                if (!uiState.isMaskEditingMode && uiState.isLooksMode) {
                    val visibleLooks = remember(uiState.selectedLookCategory, uiState.customPresets) {
                        StudioLookCatalog.filterLooks(
                            customPresets = uiState.customPresets,
                            category = uiState.selectedLookCategory
                        )
                    }
                    AnimatedVisibility(
                        visible = uiState.gestureOverlay.isDragging &&
                            uiState.gestureOverlay.axisLock == GestureAxisLock.VERTICAL_SELECT,
                        enter = fadeIn(),
                        exit = fadeOut(),
                        modifier = Modifier.align(Alignment.Center)
                    ) {
                        EditorVerticalLookSelectorOverlay(
                            packTitle = uiState.selectedLookCategory.label,
                            looks = visibleLooks,
                            selectedLookId = currentGraph.activeLook?.lookId
                        )
                    }
                } else if (selectedNode != null && activeParams.isNotEmpty()) {
                    AnimatedVisibility(
                        visible = uiState.gestureOverlay.isDragging &&
                            uiState.gestureOverlay.axisLock == GestureAxisLock.VERTICAL_SELECT,
                        enter = fadeIn(),
                        exit = fadeOut(),
                        modifier = Modifier.align(Alignment.Center)
                    ) {
                        EditorVerticalParamSelectorOverlay(
                            node = selectedNode,
                            params = activeParams,
                            selectedParamIndex = safeParamIndex,
                            selectedCurveChannel = uiState.selectedCurveChannel,
                            selectedSelectivePointIndex = uiState.selectedSelectivePointIndex
                        )
                    }
                }

                // Floating bottom region
                Column(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth(),
                    verticalArrangement = Arrangement.Bottom,
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    if (!uiState.isMaskEditingMode && !uiState.isLooksMode && selectedNode != null && selectedNode.kind == EditNodeKind.CURVE) {
                        AnimatedVisibility(
                            visible = uiState.showCurveMiniGraph && !uiState.gestureOverlay.isDragging,
                            enter = fadeIn(),
                            exit = fadeOut(),
                            modifier = Modifier
                                .align(Alignment.End)
                                .padding(end = 12.dp, bottom = 6.dp)
                        ) {
                            EditorCurveFloatingOverlay(
                                node = selectedNode,
                                selectedChannel = uiState.selectedCurveChannel,
                                selectedParamIndex = safeParamIndex,
                                lumaHistogram = uiState.lumaHistogram,
                                onSelectChannel = viewModel::selectCurveChannel,
                                onUpsertPoint = viewModel::upsertActiveCurvePoint,
                                onRemovePoint = viewModel::removeActiveCurvePoint,
                                onResetChannel = viewModel::resetActiveCurveChannel,
                                onCollapse = viewModel::toggleCurveMiniGraph
                            )
                        }
                    }

                    AnimatedVisibility(
                        visible = !uiState.isMaskEditingMode && uiState.showTelemetryHud && !uiState.gestureOverlay.isDragging,
                        enter = fadeIn(),
                        exit = fadeOut()
                    ) {
                        EditorTelemetryHud(
                            state = state,
                            gpu = uiState.gpuTelemetry,
                            scale = uiState.viewport.scale,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)
                        )
                    }

                    AnimatedVisibility(
                        visible = !uiState.gestureOverlay.isDragging &&
                            (uiState.isMaskEditingMode || uiState.isLooksMode || !uiState.gestureOverlay.hasInteractedWithGesture) &&
                            !uiState.showTelemetryHud,
                        enter = fadeIn(),
                        exit = fadeOut()
                    ) {
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = Color(0x990D1016),
                            border = BorderStroke(1.dp, Color(0xFF282E3B)),
                            modifier = Modifier
                                .padding(horizontal = 16.dp, vertical = 4.dp)
                                .testTag("editor_gesture_hint")
                        ) {
                            val hintText = when {
                                uiState.isMaskEditingMode -> when (uiState.activeMaskTool) {
                                    MaskToolMode.RADIAL -> stringResource(R.string.editor_mask_hint_radial)
                                    MaskToolMode.LINEAR -> stringResource(R.string.editor_mask_hint_linear)
                                    MaskToolMode.BRUSH -> stringResource(R.string.editor_mask_hint_brush)
                                    MaskToolMode.ERASER -> stringResource(R.string.editor_mask_hint_eraser)
                                    MaskToolMode.LUMA_RANGE -> stringResource(R.string.editor_mask_hint_luma)
                                    MaskToolMode.COLOR_RANGE -> stringResource(R.string.editor_mask_hint_color)
                                    MaskToolMode.SUBJECT -> stringResource(R.string.editor_mask_hint_subject)
                                    MaskToolMode.BACKGROUND -> stringResource(R.string.editor_mask_hint_background)
                                    MaskToolMode.SKY -> stringResource(R.string.editor_mask_hint_sky)
                                    MaskToolMode.REFINE -> stringResource(R.string.editor_mask_hint_refine)
                                }
                                uiState.isLooksMode -> stringResource(R.string.editor_looks_hint)
                                isHealNodeSelected && uiState.interactionMode == EditorInteractionMode.TUNE ->
                                    stringResource(R.string.editor_heal_hint)
                                isSelectiveNodeSelected && uiState.interactionMode == EditorInteractionMode.TUNE ->
                                    stringResource(R.string.editor_selective_hint)
                                EditorGestureEngine.shouldSingleFingerPan(
                                    uiState.interactionMode,
                                    uiState.viewport
                                ) -> stringResource(R.string.editor_inspect_hint)
                                else -> stringResource(R.string.editor_gesture_hint)
                            }
                            Text(
                                text = hintText,
                                style = MonoBadgeStyle,
                                color = Color(0xFFC5CCD9),
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp)
                            )
                        }
                    }

                    if (!uiState.isMaskEditingMode && !uiState.isLooksMode && selectedNode != null &&
                        (selectedNode.kind == EditNodeKind.COLOR_GRADE_LUT ||
                            selectedNode.kind == EditNodeKind.HSL_MIXER)
                    ) {
                        AnimatedVisibility(
                            visible = !uiState.gestureOverlay.isDragging,
                            enter = fadeIn(),
                            exit = fadeOut(),
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)
                        ) {
                            EditorColorQuickBar(
                                selectedNode = selectedNode,
                                selectedZone = uiState.selectedColorWheelZone,
                                selectedHslBand = uiState.selectedHslBand,
                                onSelectZone = viewModel::selectColorWheelZone,
                                onSelectHslBand = viewModel::selectHslBand
                            )
                        }
                    }

                    if (!uiState.isMaskEditingMode && !uiState.isLooksMode && selectedNode != null && selectedNode.kind == EditNodeKind.CROP_TRANSFORM) {
                        val geomParams = GeometryTransformParams.fromNode(selectedNode)
                        AnimatedVisibility(
                            visible = !uiState.gestureOverlay.isDragging,
                            enter = fadeIn(),
                            exit = fadeOut(),
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)
                        ) {
                            EditorGeometryQuickBar(
                                params = geomParams,
                                showCropFrameOverlay = uiState.showCropFrameOverlay,
                                onRotate90 = viewModel::rotateGeometry90,
                                onToggleFlipH = viewModel::toggleFlipHorizontal,
                                onToggleFlipV = viewModel::toggleFlipVertical,
                                onSelectAspectRatio = viewModel::selectCropAspectRatio,
                                onSwapAspectOrientation = viewModel::swapCropAspectOrientation,
                                onToggleAutoCropFraming = viewModel::toggleAutoCropFraming,
                                onToggleCropFrameOverlay = viewModel::toggleCropFrameOverlay
                            )
                        }
                    }

                    if (!uiState.isMaskEditingMode && !uiState.isLooksMode && selectedNode != null && selectedNode.kind == EditNodeKind.HEAL_RETOUCH) {
                        val healParams = HealingNodeParams.fromNode(selectedNode)
                        AnimatedVisibility(
                            visible = !uiState.gestureOverlay.isDragging,
                            enter = fadeIn(),
                            exit = fadeOut(),
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)
                        ) {
                            EditorHealingQuickBar(
                                params = healParams,
                                showPins = uiState.showHealPinsOverlay,
                                onSelectMode = viewModel::setHealMode,
                                onAdjustRadius = { delta -> viewModel.adjustHealBrush(radiusDelta = delta) },
                                onAdjustFeather = { delta -> viewModel.adjustHealBrush(featherDelta = delta) },
                                onAdjustOpacity = { delta -> viewModel.adjustHealBrush(opacityDelta = delta) },
                                onDeleteSelectedSpot = viewModel::deleteSelectedHealStroke,
                                onTogglePins = viewModel::toggleHealPinsOverlay
                            )
                        }
                    }

                    if (!uiState.isMaskEditingMode && !uiState.isLooksMode && selectedNode != null && selectedNode.kind == EditNodeKind.SELECTIVE_POINTS) {
                        val selectiveParams = SelectivePointsNodeParams.fromNode(selectedNode)
                        AnimatedVisibility(
                            visible = !uiState.gestureOverlay.isDragging,
                            enter = fadeIn(),
                            exit = fadeOut(),
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)
                        ) {
                            EditorSelectiveQuickBar(
                                params = selectiveParams,
                                selectedPointIndex = uiState.selectedSelectivePointIndex,
                                showPins = uiState.showSelectivePinsOverlay,
                                onSelectPoint = viewModel::selectSelectivePoint,
                                onTogglePointEnabled = viewModel::toggleSelectivePointEnabled,
                                onDuplicateSelected = viewModel::duplicateSelectedSelectivePoint,
                                onDeleteSelected = viewModel::removeSelectedSelectivePoint,
                                onTogglePins = viewModel::toggleSelectivePinsOverlay
                            )
                        }
                    }

                    if (uiState.isMaskEditingMode && selectedNode != null) {
                        EditorMaskFloatingBar(
                            selectedNode = selectedNode,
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
                            activeRefinementParamIndex = uiState.activeMaskRefinementParamIndex,
                            onSelectRefinementParam = viewModel::selectMaskRefinementParam,
                            onUpdateRefinement = viewModel::updateActiveMaskRefinement,
                            onResetRefinement = viewModel::resetActiveMaskRefinement,
                            onClearMask = viewModel::clearActiveNodeMask,
                            onDone = viewModel::exitMaskMode
                        )
                    } else {
                        AnimatedVisibility(
                            visible = uiState.isLooksMode && !uiState.gestureOverlay.isDragging,
                            enter = fadeIn(),
                            exit = fadeOut()
                        ) {
                            EditorLooksStrip(
                                activeLook = currentGraph.activeLook,
                                selectedCategory = uiState.selectedLookCategory,
                                customPresets = uiState.customPresets,
                                canSaveCustomPreset = currentGraph.hasActiveAdjustments() || currentGraph.activeLook != null,
                                onSelectCategory = viewModel::selectLookPackCategory,
                                onApplyLook = viewModel::applyStudioLook,
                                onStrengthChange = viewModel::adjustActiveLookStrength,
                                onClearLook = { viewModel.clearActiveLook() },
                                onOpenSavePreset = viewModel::openSavePresetDialog,
                                onOpenPackManager = viewModel::openPresetPackDialog,
                                onManageCustomPreset = viewModel::openManageCustomPreset,
                                onDone = viewModel::exitLooksMode
                            )
                        }

                        EditorCompactBottomBar(
                            graph = currentGraph,
                            selectedNode = selectedNode,
                            isCurveNodeSelected = isCurveNodeSelected,
                            showCurveMiniGraph = uiState.showCurveMiniGraph,
                            interactionMode = uiState.interactionMode,
                            viewport = uiState.viewport,
                            showGridOverlay = uiState.showGridOverlay,
                            showTelemetryHud = uiState.showTelemetryHud,
                            isLooksMode = uiState.isLooksMode,
                            onOpenToolHub = { viewModel.openSheet(EditorActiveSheet.TOOL_HUB) },
                            onToggleLooksMode = viewModel::toggleLooksMode,
                            onApplyAuto = viewModel::applyAutoToActiveNode,
                            onOpenMaskSheet = { viewModel.enterMaskMode() },
                            onOpenLayersSheet = { viewModel.openSheet(EditorActiveSheet.LAYERS) },
                            onOpenExport = viewModel::openExportSheet,
                            onToggleCurveMiniGraph = viewModel::toggleCurveMiniGraph,
                            onToggleInteractionMode = viewModel::toggleInteractionMode,
                            onResetViewport = viewModel::resetViewport,
                            onToggleGrid = viewModel::toggleGridOverlay,
                            onToggleHud = viewModel::toggleTelemetryHud
                        )
                    }
                }
            }
        }

        EditorFloatingTopBar(
            historyState = uiState.historyState,
            hasReadyImage = readyState != null,
            isDraftPinned = uiState.isDraftPinned,
            draftSaveStatus = uiState.draftSaveStatus,
            onNavigateBack = navigateBackWithFlush,
            onUndo = viewModel::undo,
            onRedo = viewModel::redo,
            onHoldCompareChanged = viewModel::setHoldBeforeAfter,
            onToggleCompare = viewModel::toggleBeforeAfter,
            onOpenSnapshots = { viewModel.openSheet(EditorActiveSheet.SNAPSHOTS) },
            onTogglePinDraft = viewModel::togglePinDraft,
            onOpenExif = viewModel::openExifInspector,
            modifier = Modifier.align(Alignment.TopCenter)
        )

        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(bottom = 132.dp, start = 16.dp, end = 16.dp)
        )
    }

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
            exportPxeLauncher.launch("$baseName.pxe")
        },
        onImportRecipe = {
            importPxeLauncher.launch(arrayOf("application/json", "application/octet-stream", "*/*"))
        },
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
            exportImageSafLauncher.launch(suggestedName to mimeType)
        },
        onOpenBatchPicker = {
            batchPhotoPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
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
            exportPxeLauncher.launch("$baseName.pxe")
        },
        onImportRecipe = {
            importPxeLauncher.launch(arrayOf("application/json", "application/octet-stream", "*/*"))
        },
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
            exportSinglePresetLauncher.launch("${stem}.pxlook.json")
        },
        onDelete = viewModel::deleteCustomPreset,
        onDismiss = viewModel::dismissManageCustomPreset
    )

    PresetPackManagerDialog(
        visible = uiState.isPresetPackDialogVisible,
        customPresetCount = uiState.customPresets.size,
        onImportPack = {
            importPresetPackLauncher.launch(
                arrayOf("application/json", "application/octet-stream", "*/*")
            )
        },
        onBackupAll = {
            backupPresetPackLauncher.launch("PixelEdge_Presets_Backup.pxpack.json")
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

private object CreateExportDocumentContract : ActivityResultContract<Pair<String, String>, Uri?>() {
    override fun createIntent(context: Context, input: Pair<String, String>): Intent =
        Intent(Intent.ACTION_CREATE_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE)
            .setType(input.second)
            .putExtra(Intent.EXTRA_TITLE, input.first)

    override fun parseResult(resultCode: Int, intent: Intent?): Uri? =
        if (resultCode == Activity.RESULT_OK) intent?.data else null
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
