package com.example.ui.editor

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.core.graph.EditGraph
import com.example.core.graph.EditNode
import com.example.core.graph.EditNodeKind
import com.example.core.imaging.BrushAdjustParams
import com.example.core.imaging.CanvasExpandEngine
import com.example.core.imaging.DoubleExposureParams
import com.example.core.imaging.ExpandParams
import com.example.core.imaging.FrameBorderParams
import com.example.core.imaging.GeometryTransformEngine
import com.example.core.imaging.GeometryTransformParams
import com.example.core.imaging.HealingNodeParams
import com.example.core.imaging.MaskBrushPoint
import com.example.core.imaging.MlKitFaceDetector
import com.example.core.imaging.PortraitRetouchParams
import com.example.core.imaging.SelectivePointsNodeParams
import com.example.core.imaging.TextOverlayCodec
import com.example.ui.theme.LocalStudioColors
import com.example.ui.theme.LocalStudioSpacing
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Immutable snapshot passed into the editor's [androidx.compose.runtime.movableContentOf]
 * photo canvas slot so switching between compact and wide layouts preserves the GL canvas
 * and overlays without tearing down or capturing stale state.
 */
internal data class EditorCanvasSlotModel(
    val uiState: EditorUiState,
    val currentGraph: EditGraph,
    val selectedNode: EditNode?,
    val maskHostNode: EditNode?,
    val activeParams: List<AdjustableParamSpec>,
    val safeParamIndex: Int,
    val activeSpec: AdjustableParamSpec?,
    val isCurveNodeSelected: Boolean,
    val isHealNodeSelected: Boolean,
    val isSelectiveNodeSelected: Boolean,
    val showInteractiveCropOverlay: Boolean,
    val showInteractiveHealOverlay: Boolean,
    val showInteractiveSelectiveOverlay: Boolean,
    val showInteractiveMaskOverlay: Boolean,
    val isMaskRefineSwipeMode: Boolean,
    val showActiveToolStripBar: Boolean,
    val isToolPanelExpanded: Boolean = true,
    val lassoDraftPoints: List<MaskBrushPoint>,
    val axisSlopPx: Float,
    val verticalStepPx: Float,
    val doubleTapSlopPx: Float,
    val maxHorizontalSweepWidthPx: Float
)

@Composable
internal fun EditorPhotoCanvasSlot(
    model: EditorCanvasSlotModel,
    viewModel: EditorViewModel,
    snackbarHostState: SnackbarHostState,
    latestState: State<EditorUiState>,
    latestCanvasSize: State<IntSize>,
    canvasPaneDesc: String,
    onCanvasSizeChanged: (IntSize) -> Unit,
    onLassoDraftChanged: (List<MaskBrushPoint>) -> Unit,
    onNavigateBackWithFlush: () -> Unit,
    onRelinkPhoto: () -> Unit,
    onExportRecoveredPxe: () -> Unit,
    onPickDoubleExposurePhoto: () -> Unit,
    onImportLensXml: () -> Unit
) {
    val uiState = model.uiState
    val currentGraph = model.currentGraph
    val selectedNode = model.selectedNode
    val maskHostNode = model.maskHostNode
    val activeParams = model.activeParams
    val safeParamIndex = model.safeParamIndex
    val activeSpec = model.activeSpec
    val spacing = LocalStudioSpacing.current
    val studioColors = LocalStudioColors.current
    val colorScheme = MaterialTheme.colorScheme
    val haptic = LocalHapticFeedback.current

    Box(
        modifier = Modifier
            .fillMaxSize()
            .semantics { contentDescription = canvasPaneDesc }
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
                            onClick = onNavigateBackWithFlush,
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .testTag("editor_error_back_button")
                        ) {
                            Text(stringResource(R.string.editor_error_back))
                        }
                        if (hasSavedProject) {
                            OutlinedButton(
                                onClick = onRelinkPhoto,
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .testTag("editor_error_relink_button")
                            ) {
                                Text(stringResource(R.string.editor_error_relink_photo))
                            }
                            TextButton(
                                onClick = onExportRecoveredPxe,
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
                    CanvasExpandEngine.activeExpandParams(currentGraph)
                }
                var expandedPreviewBmp by remember { mutableStateOf<android.graphics.Bitmap?>(null) }
                var expandFillProgress by remember { mutableStateOf(0f) }
                var isComputingExpandFill by remember { mutableStateOf(false) }
                val expandCancelRef = remember { mutableStateOf(AtomicBoolean(false)) }
                LaunchedEffect(state.bitmap, activeExpandParams, selectedNode?.kind) {
                    val showHandles = selectedNode?.kind == EditNodeKind.CANVAS_EXPAND
                    if (activeExpandParams == null || showHandles) {
                        expandCancelRef.value.set(true)
                        expandedPreviewBmp = null
                        isComputingExpandFill = false
                        expandFillProgress = 0f
                        return@LaunchedEffect
                    }
                    val runCancel = AtomicBoolean(false)
                    expandCancelRef.value.set(true)
                    expandCancelRef.value = runCancel
                    currentCoroutineContext()[Job]?.invokeOnCompletion {
                        runCancel.set(true)
                    }
                    isComputingExpandFill = true
                    expandFillProgress = 0.05f
                    val rendered = withContext(Dispatchers.Default) {
                        CanvasExpandEngine.expandBitmap(
                            source = state.bitmap,
                            params = activeExpandParams,
                            maxPixels = 4_000_000L,
                            isCancelled = { runCancel.get() },
                            onProgress = { p ->
                                if (!runCancel.get()) {
                                    expandFillProgress = p
                                }
                            }
                        )
                    }
                    if (!runCancel.get() && rendered != null) {
                        expandedPreviewBmp = rendered
                    }
                    if (!runCancel.get()) {
                        isComputingExpandFill = false
                    }
                }

                var isDetectingFaces by remember { mutableStateOf(false) }
                var hasScannedFaces by remember { mutableStateOf(false) }
                var faceScanTrigger by remember { mutableStateOf(0) }
                var faceDetectJob by remember { mutableStateOf<Job?>(null) }
                LaunchedEffect(state.bitmap, selectedNode?.id, selectedNode?.kind, faceScanTrigger) {
                    val isPortraitSelected = selectedNode?.kind == EditNodeKind.PORTRAIT_RETOUCH
                    if (!isPortraitSelected || selectedNode == null) {
                        isDetectingFaces = false
                        return@LaunchedEffect
                    }
                    val curParams = PortraitRetouchParams.fromNode(selectedNode)
                    if (curParams.faces.isNotEmpty() && faceScanTrigger == 0) {
                        hasScannedFaces = true
                        isDetectingFaces = false
                        return@LaunchedEffect
                    }
                    isDetectingFaces = true
                    val job = currentCoroutineContext()[Job]
                    faceDetectJob = job
                    val photoKey = currentGraph.sourceUri
                    if (faceScanTrigger > 0) {
                        MlKitFaceDetector.clearCache()
                    }
                    val found = try {
                        MlKitFaceDetector.detectFaces(state.bitmap, photoKey)
                    } catch (_: CancellationException) {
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
                        .onSizeChanged(onCanvasSizeChanged)
                        .studioCanvasGestures(
                            gestureKey = state.bitmap,
                            latestState = latestState,
                            latestCanvasSize = latestCanvasSize,
                            axisSlopPx = model.axisSlopPx,
                            verticalStepPx = model.verticalStepPx,
                            doubleTapSlopPx = model.doubleTapSlopPx,
                            haptic = haptic,
                            maxHorizontalSweepWidthPx = model.maxHorizontalSweepWidthPx,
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
                        applyCropWindow = !model.showInteractiveCropOverlay,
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
                        showTelemetryHud = uiState.showTelemetryHud,
                        isInteracting = uiState.gestureOverlay.isDragging,
                        modifier = Modifier.fillMaxSize()
                    )

                    val cropNode = remember(currentGraph) {
                        currentGraph.nodes.firstOrNull {
                            it.kind == EditNodeKind.CROP_TRANSFORM && it.isEnabled
                        }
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

                    val frameNode = remember(currentGraph) {
                        currentGraph.nodes.firstOrNull {
                            it.kind == EditNodeKind.FRAME_BORDER && it.isEnabled
                        }
                    }
                    val activeFrameParams = remember(frameNode) {
                        if (frameNode != null && frameNode.clampedOpacity > 0.001f) {
                            FrameBorderParams.fromNode(frameNode)
                        } else {
                            FrameBorderParams()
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

                    val textNode = remember(currentGraph) {
                        currentGraph.nodes.firstOrNull {
                            it.kind == EditNodeKind.TEXT_OVERLAY && it.isEnabled
                        }
                    }
                    val activeTextItems = remember(textNode) {
                        TextOverlayCodec.itemsFromNode(textNode)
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

                    if (model.showInteractiveCropOverlay && selectedNode != null) {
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
                        val brushParams = BrushAdjustParams.fromNode(selectedNode)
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
                        val dblParams = DoubleExposureParams.fromNode(selectedNode)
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
                        val expParams = ExpandParams.fromNode(selectedNode)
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
                        val portraitParams = PortraitRetouchParams.fromNode(selectedNode)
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

                    if (model.showInteractiveHealOverlay && selectedNode != null) {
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

                    if (model.showInteractiveSelectiveOverlay && selectedNode != null) {
                        val selectiveParams = SelectivePointsNodeParams.fromNode(selectedNode)
                        EditorSelectiveOverlay(
                            node = selectedNode,
                            params = selectiveParams,
                            uiState = uiState,
                            displayedImageAspect = displayedAspect,
                            axisSlopPx = model.axisSlopPx,
                            verticalStepPx = model.verticalStepPx,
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

                    if (model.showInteractiveMaskOverlay && maskHostNode != null) {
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
                            lassoDraftPoints = model.lassoDraftPoints,
                            onLassoDraftChanged = onLassoDraftChanged,
                            onCommitLassoPoints = { pts, isPoly ->
                                viewModel.setLassoPoints(pts, isPoly)
                                onLassoDraftChanged(emptyList())
                            },
                            onUpdateShape = viewModel::updateActiveShapeMask,
                            onPickMagicWand = viewModel::pickMagicWandSeed,
                            modifier = Modifier.fillMaxSize()
                        )
                    }

                    if (uiState.showGridOverlay && !model.showInteractiveCropOverlay) {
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
                    isMaskRefineSwipeMode = model.isMaskRefineSwipeMode,
                    viewModel = viewModel,
                    showActiveParamHud = !(model.showActiveToolStripBar && model.isToolPanelExpanded && activeSpec != null)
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
                    isCurveNodeSelected = model.isCurveNodeSelected,
                    isHealNodeSelected = model.isHealNodeSelected,
                    isSelectiveNodeSelected = model.isSelectiveNodeSelected,
                    viewModel = viewModel,
                    onPickDoubleExposurePhoto = onPickDoubleExposurePhoto,
                    isComputingExpandFill = isComputingExpandFill,
                    expandFillProgress = expandFillProgress,
                    onCancelExpandFill = {
                        expandCancelRef.value.set(true)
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
                    onImportLensXml = onImportLensXml,
                    isToolPanelExpanded = model.isToolPanelExpanded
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
}
