package com.example.ui.editor

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.activity.compose.rememberLauncherForActivityResult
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
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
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
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.core.graph.EditNodeId
import com.example.core.graph.EditNodeKind
import com.example.core.imaging.GeometryTransformParams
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
        uiState.selectedParamIndex
    ) {
        if (uiState.gestureOverlay.showParamHud && !uiState.gestureOverlay.isDragging) {
            delay(2000L)
            viewModel.hideParamHud()
        }
    }

    val readyState = uiState.canvasState as? EditorCanvasState.Ready
    val currentGraph = uiState.historyState.currentGraph
    val selectedNode = currentGraph.findNode(uiState.selectedNodeId ?: EditNodeId(""))
        ?: currentGraph.nodes.firstOrNull()
    val isCurveNodeSelected = selectedNode?.kind == EditNodeKind.CURVE
    val isCropNodeSelected = selectedNode?.kind == EditNodeKind.CROP_TRANSFORM
    val showInteractiveCropOverlay = isCropNodeSelected &&
        selectedNode?.isEnabled == true &&
        uiState.showCropFrameOverlay &&
        !uiState.historyState.showBeforeOriginal
    val activeParams = remember(
        selectedNode,
        uiState.selectedCurveChannel,
        uiState.selectedColorWheelZone,
        uiState.selectedHslBand
    ) {
        selectedNode?.let {
            EditorGestureEngine.paramsForNode(
                node = it,
                curveChannel = uiState.selectedCurveChannel,
                wheelZone = uiState.selectedColorWheelZone,
                hslBand = uiState.selectedHslBand
            )
        }.orEmpty()
    }
    val safeParamIndex = uiState.selectedParamIndex.coerceIn(0, (activeParams.size - 1).coerceAtLeast(0))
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
                    Button(
                        onClick = onNavigateBack,
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("editor_error_back_button")
                    ) {
                        Text(stringResource(R.string.editor_error_back))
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
                            onApplyParamValue = viewModel::applyActiveParameterValue
                        )
                        .testTag("editor_preview_canvas"),
                    contentAlignment = Alignment.Center
                ) {
                    EditorGlCanvas(
                        bitmap = state.bitmap,
                        displayName = state.displayName,
                        colorTransform = state.colorTransform,
                        editGraph = uiState.historyState.currentGraph,
                        showBeforeOriginal = uiState.historyState.showBeforeOriginal,
                        applyCropWindow = !showInteractiveCropOverlay,
                        budget = state.budget,
                        supportsGlEs3 = supportsGlEs3,
                        scale = uiState.viewport.scale,
                        offset = Offset(uiState.viewport.panX, uiState.viewport.panY),
                        memoryPressureEvents = viewModel.memoryPressureEvents,
                        onTelemetryChanged = viewModel::onGpuTelemetryUpdated,
                        modifier = Modifier.fillMaxSize()
                    )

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
                    if (uiState.historyState.showBeforeOriginal) {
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
                    } else if (selectedNode != null && activeSpec != null) {
                        val activeVal = EditorGestureEngine.readParamValue(
                            selectedNode,
                            activeSpec,
                            uiState.selectedCurveChannel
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
                                onResetParam = viewModel::resetActiveParameter
                            )
                        }
                    }
                }

                // Center Snapseed vertical parameter selector overlay (ONLY while dragging vertically)
                if (selectedNode != null && activeParams.isNotEmpty()) {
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
                            selectedCurveChannel = uiState.selectedCurveChannel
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
                    if (selectedNode != null && selectedNode.kind == EditNodeKind.CURVE) {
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
                        visible = uiState.showTelemetryHud && !uiState.gestureOverlay.isDragging,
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
                            !uiState.gestureOverlay.hasInteractedWithGesture &&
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
                            val hintText = if (EditorGestureEngine.shouldSingleFingerPan(
                                    uiState.interactionMode,
                                    uiState.viewport
                                )
                            ) {
                                stringResource(R.string.editor_inspect_hint)
                            } else {
                                stringResource(R.string.editor_gesture_hint)
                            }
                            Text(
                                text = hintText,
                                style = MonoBadgeStyle,
                                color = Color(0xFFC5CCD9),
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp)
                            )
                        }
                    }

                    if (selectedNode != null &&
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

                    if (selectedNode != null && selectedNode.kind == EditNodeKind.CROP_TRANSFORM) {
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

                    EditorCompactBottomBar(
                        graph = currentGraph,
                        selectedNode = selectedNode,
                        isCurveNodeSelected = isCurveNodeSelected,
                        showCurveMiniGraph = uiState.showCurveMiniGraph,
                        interactionMode = uiState.interactionMode,
                        viewport = uiState.viewport,
                        showGridOverlay = uiState.showGridOverlay,
                        showTelemetryHud = uiState.showTelemetryHud,
                        onOpenToolHub = { viewModel.openSheet(EditorActiveSheet.TOOL_HUB) },
                        onApplyAuto = viewModel::applyAutoToActiveNode,
                        onOpenMaskSheet = { viewModel.openSheet(EditorActiveSheet.MASK) },
                        onOpenLayersSheet = { viewModel.openSheet(EditorActiveSheet.LAYERS) },
                        onToggleCurveMiniGraph = viewModel::toggleCurveMiniGraph,
                        onToggleInteractionMode = viewModel::toggleInteractionMode,
                        onResetViewport = viewModel::resetViewport,
                        onToggleGrid = viewModel::toggleGridOverlay,
                        onToggleHud = viewModel::toggleTelemetryHud
                    )
                }
            }
        }

        EditorFloatingTopBar(
            historyState = uiState.historyState,
            hasReadyImage = readyState != null,
            isDraftPinned = uiState.isDraftPinned,
            onNavigateBack = onNavigateBack,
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
        onSelectTool = viewModel::selectToolFromHub,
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
        onSetBlendMode = viewModel::setNodeBlendMode,
        onMoveNode = viewModel::moveNode,
        onResetNode = viewModel::resetNode,
        onResetAll = viewModel::resetAllNodes,
        onToggleBeforeAfter = viewModel::toggleBeforeAfter,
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

    EditorSnapshotsBottomSheet(
        visible = uiState.activeSheet == EditorActiveSheet.SNAPSHOTS,
        snapshots = uiState.historyState.snapshots,
        onCreateSnapshot = viewModel::createSnapshot,
        onRestoreSnapshot = viewModel::restoreSnapshot,
        onDeleteSnapshot = viewModel::deleteSnapshot,
        onDismiss = viewModel::dismissSheet
    )

    ExifInspectorBottomSheet(
        state = uiState.exifInspector,
        onOpenInEditor = { viewModel.dismissExifInspector() },
        onDismiss = viewModel::dismissExifInspector
    )
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
