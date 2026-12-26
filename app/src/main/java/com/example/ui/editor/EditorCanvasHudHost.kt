package com.example.ui.editor

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.core.ai.AiRestorationParams
import com.example.core.graph.EditGraph
import com.example.core.graph.EditNode
import com.example.core.graph.EditNodeKind
import com.example.core.imaging.GeometryTransformParams
import com.example.core.imaging.HealingNodeParams
import com.example.core.imaging.MaskComponent
import com.example.core.imaging.MaskToolMode
import com.example.core.imaging.SelectivePointsNodeParams
import com.example.core.imaging.StudioLookCatalog
import com.example.core.imaging.StudioLookEngine
import com.example.core.imaging.SubjectMaskTarget
import com.example.core.imaging.raw.RawDecodePath
import com.example.ui.theme.LocalStudioColors
import com.example.ui.theme.MonoBadgeStyle
import com.example.ui.theme.MonoSpecStyle

@Composable
internal fun BoxScope.EditorTopStatusHud(
    uiState: EditorUiState,
    currentGraph: EditGraph,
    selectedNode: EditNode?,
    activeSpec: AdjustableParamSpec?,
    isMaskRefineSwipeMode: Boolean,
    viewModel: EditorViewModel,
    showActiveParamHud: Boolean = false
) {
    Column(
        modifier = Modifier
            .align(Alignment.TopCenter)
            .padding(top = 12.dp, start = 16.dp, end = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        if (uiState.aiRestoreState.isRunning) {
            Surface(
                shape = RoundedCornerShape(999.dp),
                color = MaterialTheme.colorScheme.primaryContainer,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary),
                modifier = Modifier.testTag("editor_ai_restore_progress_pill")
            ) {
                Row(
                    modifier = Modifier.padding(start = 12.dp, end = 6.dp, top = 2.dp, bottom = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    CircularProgressIndicator(
                        progress = { uiState.aiRestoreState.progress.coerceIn(0.05f, 1f) },
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(14.dp)
                    )
                    Text(
                        text = stringResource(
                            R.string.editor_ai_restore_running,
                            (uiState.aiRestoreState.progress * 100f).toInt().coerceIn(0, 100)
                        ),
                        style = MonoBadgeStyle,
                        color = MaterialTheme.colorScheme.onPrimaryContainer
                    )
                    TextButton(
                        onClick = viewModel::cancelAiRestorePass,
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("editor_ai_restore_hud_cancel_button")
                    ) {
                        Text(stringResource(R.string.editor_ai_restore_cancel))
                    }
                }
            }
        } else if (uiState.isGeneratingSmartMask) {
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
                            uiState.comparingSnapshotName ?: stringResource(R.string.editor_snapshot_default_name)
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
            val studioColors = LocalStudioColors.current
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                AnimatedVisibility(
                    visible = uiState.recoveryBanner.visible,
                    enter = fadeIn(),
                    exit = fadeOut()
                ) {
                    EditorDraftRecoveryPill(
                        recoveryBanner = uiState.recoveryBanner,
                        onRevertOriginal = viewModel::revertRecoveredDraftToOriginal,
                        onDismiss = viewModel::dismissRecoveryBanner
                    )
                }

                val readyCanvas = uiState.canvasState as? EditorCanvasState.Ready
                val rawPath = readyCanvas?.descriptor?.rawDecodePath ?: RawDecodePath.STANDARD
                if (readyCanvas != null &&
                    rawPath != RawDecodePath.STANDARD &&
                    !uiState.recoveryBanner.visible
                ) {
                    val isLinear = rawPath.isLinearRaw
                    val container = if (isLinear) {
                        MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.90f)
                    } else {
                        studioColors.warningContainer
                    }
                    val border = if (isLinear) {
                        MaterialTheme.colorScheme.primary.copy(alpha = 0.55f)
                    } else {
                        studioColors.warning.copy(alpha = 0.7f)
                    }
                    val contentColor = if (isLinear) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        studioColors.warning
                    }
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = container,
                        border = BorderStroke(1.dp, border),
                        modifier = Modifier.testTag("editor_raw_path_pill")
                    ) {
                        val meta = readyCanvas.descriptor.dngMetadata
                        val camInfo = readyCanvas.descriptor.rawCameraInfo
                        val labelText = when {
                            camInfo?.isXTrans == true ->
                                "${stringResource(R.string.editor_raw_badge_libraw_xtrans)} • ${readyCanvas.descriptor.bitDepth.label}"
                            camInfo != null && rawPath == RawDecodePath.RAW_LINEAR ->
                                "${stringResource(R.string.editor_raw_badge_libraw_bayer)} • ${readyCanvas.descriptor.bitDepth.label}"
                            rawPath == RawDecodePath.RAW_LINEAR_CAMERA -> buildString {
                                append(stringResource(R.string.editor_raw_badge_linear_camera))
                                append(" • ")
                                append(readyCanvas.descriptor.bitDepth.label)
                                if (meta?.isLossyDng == true) {
                                    append(" • ")
                                    append(meta.compression.displayName)
                                }
                            }
                            isLinear -> "${stringResource(R.string.editor_raw_badge_bayer)} • ${readyCanvas.descriptor.bitDepth.label}"
                            else -> stringResource(R.string.editor_raw_badge_fallback)
                        }
                        Text(
                            text = labelText,
                            style = MonoBadgeStyle,
                            color = contentColor,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                        )
                    }
                }
            }
        }
        if (showActiveParamHud) {
            EditorActiveParamHudBar(
                uiState = uiState,
                currentGraph = currentGraph,
                selectedNode = selectedNode,
                activeSpec = activeSpec,
                isMaskRefineSwipeMode = isMaskRefineSwipeMode,
                viewModel = viewModel
            )
        }
    }
}

/**
 * Active parameter/look readout overlaid inside the top of the stable photo canvas Box
 * whenever the user is dragging or recently changed a parameter (never shifting canvas bounds).
 */
@Composable
internal fun EditorActiveParamHudBar(
    uiState: EditorUiState,
    currentGraph: EditGraph,
    selectedNode: EditNode?,
    activeSpec: AdjustableParamSpec?,
    isMaskRefineSwipeMode: Boolean,
    viewModel: EditorViewModel,
    modifier: Modifier = Modifier
) {
    val activeLook = currentGraph.activeLook
    val showLookPill = !uiState.isMaskEditingMode && uiState.isLooksMode &&
        activeLook != null && (uiState.gestureOverlay.showParamHud || uiState.gestureOverlay.isDragging)
    val showParamPill = (!uiState.isMaskEditingMode || isMaskRefineSwipeMode) &&
        !(uiState.isLooksMode && !uiState.isMaskEditingMode) &&
        selectedNode != null && activeSpec != null &&
        (uiState.gestureOverlay.showParamHud || uiState.gestureOverlay.isDragging)

    AnimatedVisibility(
        visible = showLookPill || showParamPill,
        enter = fadeIn() + scaleIn(initialScale = 0.94f),
        exit = fadeOut() + scaleOut(targetScale = 0.96f),
        modifier = modifier.fillMaxWidth()
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 6.dp),
            contentAlignment = Alignment.Center
        ) {
            if (showLookPill && activeLook != null) {
                EditorFloatingLookPill(
                    lookName = activeLook.lookName,
                    strength = activeLook.strength,
                    isDragging = uiState.gestureOverlay.isDragging,
                    onResetStrength = {
                        viewModel.adjustActiveLookStrength(StudioLookEngine.DEFAULT_LOOK_STRENGTH)
                    }
                )
            } else if (showParamPill && selectedNode != null && activeSpec != null) {
                val activeVal = EditorGestureEngine.readParamValue(
                    node = selectedNode,
                    spec = activeSpec,
                    curveChannel = uiState.selectedCurveChannel,
                    selectivePointIndex = uiState.selectedSelectivePointIndex
                )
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
    }
}

/**
 * Hint bar placed BETWEEN the photo and the bottom strip (never overlapping the photo).
 * Uses normal sans-serif (Inter) font and auto-hides the general gesture hint after 3 uses.
 */
@Composable
internal fun EditorGestureHintBar(
    uiState: EditorUiState,
    selectedNode: EditNode?,
    isHealNodeSelected: Boolean,
    isSelectiveNodeSelected: Boolean,
    modifier: Modifier = Modifier
) {
    val isContextualHint = uiState.isMaskEditingMode ||
        isHealNodeSelected && uiState.interactionMode == EditorInteractionMode.TUNE ||
        isSelectiveNodeSelected && uiState.interactionMode == EditorInteractionMode.TUNE ||
        selectedNode?.kind == EditNodeKind.AI_RESTORE && uiState.interactionMode == EditorInteractionMode.TUNE ||
        EditorGestureEngine.shouldSingleFingerPan(uiState.interactionMode, uiState.viewport)
    val generalHintStillAllowed = uiState.gestureHintUseCount < 3 && !uiState.gestureOverlay.hasInteractedWithGesture
    val shouldShow = !uiState.gestureOverlay.isDragging &&
        !uiState.showTelemetryHud &&
        (isContextualHint || generalHintStillAllowed)

    AnimatedVisibility(
        visible = shouldShow,
        enter = fadeIn(),
        exit = fadeOut(),
        modifier = modifier.fillMaxWidth()
    ) {
        val colorScheme = MaterialTheme.colorScheme
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 4.dp),
            contentAlignment = Alignment.Center
        ) {
            Surface(
                shape = RoundedCornerShape(999.dp),
                color = colorScheme.surfaceContainer,
                border = BorderStroke(1.dp, colorScheme.outlineVariant),
                modifier = Modifier.testTag("editor_gesture_hint")
            ) {
                val hintText = when {
                    uiState.isMaskEditingMode -> when (uiState.activeMaskTool) {
                        MaskToolMode.RADIAL -> stringResource(R.string.editor_mask_hint_radial)
                        MaskToolMode.LINEAR -> stringResource(R.string.editor_mask_hint_linear)
                        MaskToolMode.BRUSH -> stringResource(R.string.editor_mask_hint_brush)
                        MaskToolMode.ERASER -> stringResource(R.string.editor_mask_hint_eraser)
                        MaskToolMode.LUMA_RANGE -> stringResource(R.string.editor_mask_hint_luma)
                        MaskToolMode.COLOR_RANGE -> stringResource(R.string.editor_mask_hint_color)
                        MaskToolMode.SUBJECT -> {
                            val activeSeg = selectedNode?.effectiveMaskStack()
                                ?.findComponent(uiState.selectedMaskComponentId) as? MaskComponent.SubjectSegmentation
                            when {
                                activeSeg?.usedMlModel == true -> stringResource(R.string.editor_mask_hint_subject_ml)
                                activeSeg != null && !activeSeg.needsGeneration -> stringResource(R.string.editor_mask_hint_subject_classic)
                                else -> stringResource(R.string.editor_mask_hint_subject)
                            }
                        }
                        MaskToolMode.BACKGROUND -> {
                            val activeSeg = selectedNode?.effectiveMaskStack()
                                ?.findComponent(uiState.selectedMaskComponentId) as? MaskComponent.SubjectSegmentation
                            when {
                                activeSeg?.usedMlModel == true -> stringResource(R.string.editor_mask_hint_background_ml)
                                activeSeg != null && !activeSeg.needsGeneration -> stringResource(R.string.editor_mask_hint_background_classic)
                                else -> stringResource(R.string.editor_mask_hint_background)
                            }
                        }
                        MaskToolMode.SKY -> stringResource(R.string.editor_mask_hint_sky)
                        MaskToolMode.LASSO -> stringResource(R.string.editor_mask_hint_lasso)
                        MaskToolMode.SHAPE -> stringResource(R.string.editor_mask_hint_shape)
                        MaskToolMode.MAGIC_WAND -> stringResource(R.string.editor_mask_hint_wand)
                        MaskToolMode.REFINE -> stringResource(R.string.editor_mask_hint_refine)
                    }
                    uiState.isLooksMode -> stringResource(R.string.editor_looks_hint)
                    isHealNodeSelected && uiState.interactionMode == EditorInteractionMode.TUNE ->
                        stringResource(R.string.editor_heal_hint)
                    isSelectiveNodeSelected && uiState.interactionMode == EditorInteractionMode.TUNE ->
                        stringResource(R.string.editor_selective_hint)
                    selectedNode?.kind == EditNodeKind.AI_RESTORE && uiState.interactionMode == EditorInteractionMode.TUNE ->
                        stringResource(R.string.editor_ai_restore_hint)
                    EditorGestureEngine.shouldSingleFingerPan(
                        uiState.interactionMode,
                        uiState.viewport
                    ) -> stringResource(R.string.editor_inspect_hint)
                    else -> stringResource(R.string.editor_gesture_hint)
                }
                Text(
                    text = hintText,
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Normal),
                    color = colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp)
                )
            }
        }
    }
}

@Composable
internal fun BoxScope.EditorCenterSelectorOverlay(
    uiState: EditorUiState,
    currentGraph: EditGraph,
    selectedNode: EditNode?,
    activeParams: List<AdjustableParamSpec>,
    safeParamIndex: Int
) {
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
}

@Composable
internal fun BoxScope.EditorFloatingBottomControls(
    uiState: EditorUiState,
    readyState: EditorCanvasState.Ready,
    currentGraph: EditGraph,
    selectedNode: EditNode?,
    safeParamIndex: Int,
    isCurveNodeSelected: Boolean,
    isHealNodeSelected: Boolean,
    isSelectiveNodeSelected: Boolean,
    viewModel: EditorViewModel,
    onPickDoubleExposurePhoto: () -> Unit = {},
    isComputingExpandFill: Boolean = false,
    expandFillProgress: Float = 0f,
    onCancelExpandFill: () -> Unit = {},
    isDetectingFaces: Boolean = false,
    hasScannedFaces: Boolean = false,
    onCancelFaceDetect: () -> Unit = {},
    onRescanFaces: () -> Unit = {},
    onImportLensXml: () -> Unit = {},
    isToolPanelExpanded: Boolean = true
) {
    Column(
        modifier = Modifier
            .align(Alignment.BottomCenter)
            .fillMaxWidth(),
        verticalArrangement = Arrangement.Bottom,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        if (!uiState.activeSheet.isDockedPanel() && !uiState.isLooksMode) {
            EditorGestureHintBar(
                uiState = uiState,
                selectedNode = selectedNode,
                isHealNodeSelected = isHealNodeSelected,
                isSelectiveNodeSelected = isSelectiveNodeSelected
            )
        }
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
                state = readyState,
                gpu = uiState.gpuTelemetry,
                scale = uiState.viewport.scale,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)
            )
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
                    isPerspectiveMode = uiState.activeToolId == StudioToolId.PERSPECTIVE,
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

        if (!uiState.isMaskEditingMode && !uiState.isLooksMode && selectedNode != null && selectedNode.kind == EditNodeKind.AI_RESTORE) {
            val aiParams = AiRestorationParams.fromNode(selectedNode)
            AnimatedVisibility(
                visible = !uiState.gestureOverlay.isDragging,
                enter = fadeIn(),
                exit = fadeOut(),
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)
            ) {
                EditorAiRestoreQuickBar(
                    params = aiParams,
                    sessionState = uiState.aiRestoreState,
                    onSelectMode = viewModel::selectAiRestoreMode,
                    onRunRestore = viewModel::runAiRestorePass,
                    onCancelRestore = viewModel::cancelAiRestorePass,
                    onToggleBypass = viewModel::toggleAiRestoreBypass,
                    onConfirmBenchmarkRun = viewModel::confirmAiRestoreBenchmarkRun,
                    onDismissBenchmarkRun = viewModel::dismissAiRestoreBenchmarkRun
                )
            }
        }

        if (!uiState.isMaskEditingMode && !uiState.isLooksMode && selectedNode != null && selectedNode.kind == EditNodeKind.CHROMATIC_ABERRATION) {
            val cropNode = currentGraph.nodes.firstOrNull { it.kind == EditNodeKind.CROP_TRANSFORM }
            val vignetteNode = currentGraph.nodes.firstOrNull { it.kind == EditNodeKind.VIGNETTE_OPTICS }
            val lensDistortion = cropNode?.floatParam(EditGraph.PARAM_LENS_DISTORTION, 0f) ?: 0f
            val vignetteAmount = vignetteNode?.floatParam(EditGraph.PARAM_VIGNETTE_AMOUNT, 0f) ?: 0f
            val lensProfile = readyState.descriptor.dngMetadata?.lensProfile
            androidx.compose.runtime.LaunchedEffect(uiState.uriString, selectedNode.id) {
                viewModel.refreshLensProfileMatch()
            }
            AnimatedVisibility(
                visible = !uiState.gestureOverlay.isDragging,
                enter = fadeIn(),
                exit = fadeOut(),
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)
            ) {
                EditorOpticsQuickBar(
                    opticsNode = selectedNode,
                    lensDistortion = lensDistortion,
                    vignetteAmount = vignetteAmount,
                    lensProfile = lensProfile,
                    lensProfileState = uiState.lensProfileState,
                    isAnalyzingCa = uiState.isAnalyzingChromaticAberration,
                    mode = if (uiState.activeToolId == StudioToolId.OPTICS) {
                        OpticsPanelMode.OPTICS_ONLY
                    } else {
                        OpticsPanelMode.CA_ONLY
                    },
                    onToggleAutoCa = viewModel::toggleAutoChromaticAberration,
                    onCaParamChange = viewModel::setOpticsCaParam,
                    onToggleLensProfile = viewModel::toggleEmbeddedLensProfile,
                    onOpenLensPicker = viewModel::openLensProfilePicker,
                    onDismissLensPicker = viewModel::dismissLensProfilePicker,
                    onSearchLensProfiles = viewModel::searchLensProfiles,
                    onSelectLensProfile = viewModel::selectLensProfile,
                    onClearLensProfile = viewModel::clearLensProfileSelection,
                    onImportLensXml = onImportLensXml,
                    onRemoveImportedXml = viewModel::removeImportedLensProfile,
                    onDistortionChange = viewModel::setLensDistortion,
                    onVignetteChange = viewModel::setOpticsVignette,
                    onReset = viewModel::resetOptics
                )
            }
        }

        if (!uiState.isMaskEditingMode && !uiState.isLooksMode && selectedNode != null && selectedNode.kind == EditNodeKind.FRAME_BORDER) {
            val frameParams = com.example.core.imaging.FrameBorderParams.fromNode(selectedNode)
            AnimatedVisibility(
                visible = !uiState.gestureOverlay.isDragging,
                enter = fadeIn(),
                exit = fadeOut(),
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)
            ) {
                EditorFrameQuickBar(
                    params = frameParams,
                    onUpdateParams = viewModel::updateFrameParams,
                    onReset = viewModel::resetFrameParams
                )
            }
        }

        if (!uiState.isMaskEditingMode && !uiState.isLooksMode && selectedNode != null && selectedNode.kind == EditNodeKind.TEXT_OVERLAY) {
            val textItems = remember(selectedNode) {
                com.example.core.imaging.TextOverlayCodec.itemsFromNode(selectedNode)
            }
            AnimatedVisibility(
                visible = !uiState.gestureOverlay.isDragging,
                enter = fadeIn(),
                exit = fadeOut(),
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)
            ) {
                EditorTextQuickBar(
                    items = textItems,
                    selectedItemId = uiState.selectedTextItemId,
                    customStyles = uiState.customTextStyles,
                    onSelectItem = viewModel::selectTextItem,
                    onAddItem = viewModel::addTextItem,
                    onUpdateItem = viewModel::updateTextItem,
                    onDuplicateItem = viewModel::duplicateTextItem,
                    onDeleteItem = viewModel::deleteTextItem,
                    onSaveStyle = viewModel::saveCustomTextStyle,
                    onRequestEditText = viewModel::requestEditTextItem
                )
            }
        }

        if (!uiState.isMaskEditingMode && !uiState.isLooksMode && selectedNode != null &&
            selectedNode.kind == EditNodeKind.LENS_BLUR &&
            EditorToolPanelPolicy.shouldShowFloatingQuickPanel(
                nodeKind = selectedNode.kind,
                activeToolId = uiState.activeToolId,
                isPanelExpanded = isToolPanelExpanded
            )
        ) {
            val lensBlurParams = remember(selectedNode) {
                com.example.core.imaging.LensBlurParams.fromNode(selectedNode)
            }
            AnimatedVisibility(
                visible = !uiState.gestureOverlay.isDragging,
                enter = fadeIn(),
                exit = fadeOut(),
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)
            ) {
                EditorLensBlurQuickBar(
                    params = lensBlurParams,
                    onUpdateParams = viewModel::updateLensBlurParams,
                    onReset = viewModel::resetLensBlurParams
                )
            }
        }

        if (!uiState.isMaskEditingMode && !uiState.isLooksMode && selectedNode != null &&
            selectedNode.kind == EditNodeKind.MOTION_BLUR &&
            EditorToolPanelPolicy.shouldShowFloatingQuickPanel(
                nodeKind = selectedNode.kind,
                activeToolId = uiState.activeToolId,
                isPanelExpanded = isToolPanelExpanded
            )
        ) {
            val motionBlurParams = remember(selectedNode) {
                com.example.core.imaging.MotionBlurParams.fromNode(selectedNode)
            }
            AnimatedVisibility(
                visible = !uiState.gestureOverlay.isDragging,
                enter = fadeIn(),
                exit = fadeOut(),
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)
            ) {
                EditorMotionBlurQuickBar(
                    params = motionBlurParams,
                    onUpdateParams = viewModel::updateMotionBlurParams,
                    onReset = viewModel::resetMotionBlurParams
                )
            }
        }

        if (!uiState.isMaskEditingMode && !uiState.isLooksMode && selectedNode != null &&
            com.example.core.imaging.StyleToolEngine.isStyleToolKind(selectedNode.kind) &&
            EditorToolPanelPolicy.shouldShowFloatingQuickPanel(
                nodeKind = selectedNode.kind,
                activeToolId = uiState.activeToolId,
                isPanelExpanded = isToolPanelExpanded
            )
        ) {
            AnimatedVisibility(
                visible = !uiState.gestureOverlay.isDragging,
                enter = fadeIn(),
                exit = fadeOut(),
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)
            ) {
                EditorStyleToolBar(
                    node = selectedNode,
                    sourceBitmap = readyState.bitmap,
                    onSelectStyle = viewModel::selectStylePreset,
                    onRandomizeSeed = viewModel::randomizeStyleSeed
                )
            }
        }

        if (!uiState.isMaskEditingMode && !uiState.isLooksMode && selectedNode != null &&
            selectedNode.kind == EditNodeKind.HDR_SCAPE &&
            EditorToolPanelPolicy.shouldShowFloatingQuickPanel(
                nodeKind = selectedNode.kind,
                activeToolId = uiState.activeToolId,
                isPanelExpanded = isToolPanelExpanded
            )
        ) {
            AnimatedVisibility(
                visible = !uiState.gestureOverlay.isDragging,
                enter = fadeIn(),
                exit = fadeOut(),
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)
            ) {
                EditorHdrScapeBar(
                    node = selectedNode,
                    sourceBitmap = readyState.bitmap,
                    onSelectStyle = viewModel::selectStylePreset
                )
            }
        }

        if (!uiState.isMaskEditingMode && !uiState.isLooksMode && selectedNode != null &&
            selectedNode.kind == EditNodeKind.DOUBLE_EXPOSURE
        ) {
            AnimatedVisibility(
                visible = !uiState.gestureOverlay.isDragging,
                enter = fadeIn(),
                exit = fadeOut(),
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)
            ) {
                EditorDoubleExposureBar(
                    node = selectedNode,
                    onPickPhoto = onPickDoubleExposurePhoto,
                    onSelectBlendMode = viewModel::setDoubleExposureBlendMode,
                    onUpdateParams = { viewModel.updateDoubleExposureParams(it, coalesce = false) }
                )
            }
        }

        if (!uiState.isMaskEditingMode && !uiState.isLooksMode && selectedNode != null &&
            selectedNode.kind == EditNodeKind.CANVAS_EXPAND
        ) {
            val expParams = remember(selectedNode) {
                com.example.core.imaging.ExpandParams.fromNode(selectedNode)
            }
            val srcW = readyState.descriptor.width.takeIf { it > 0 } ?: readyState.bitmap.width
            val srcH = readyState.descriptor.height.takeIf { it > 0 } ?: readyState.bitmap.height
            AnimatedVisibility(
                visible = !uiState.gestureOverlay.isDragging,
                enter = fadeIn(),
                exit = fadeOut(),
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)
            ) {
                EditorExpandBar(
                    params = expParams,
                    sourceWidth = srcW,
                    sourceHeight = srcH,
                    isComputingSmartFill = isComputingExpandFill,
                    smartFillProgress = expandFillProgress,
                    onUpdateParams = { viewModel.updateExpandParams(it, coalesce = false) },
                    onCancelSmartFill = onCancelExpandFill,
                    onReset = viewModel::resetExpandParams,
                    onApply = { viewModel.applyExpandWithRemap(srcW, srcH) }
                )
            }
        }

        if (!uiState.isMaskEditingMode && !uiState.isLooksMode && selectedNode != null &&
            selectedNode.kind == EditNodeKind.PORTRAIT_RETOUCH &&
            EditorToolPanelPolicy.shouldShowFloatingQuickPanel(
                nodeKind = selectedNode.kind,
                activeToolId = uiState.activeToolId,
                isPanelExpanded = isToolPanelExpanded
            )
        ) {
            val portraitParams = remember(selectedNode) {
                com.example.core.imaging.PortraitRetouchParams.fromNode(selectedNode)
            }
            AnimatedVisibility(
                visible = !uiState.gestureOverlay.isDragging,
                enter = fadeIn(),
                exit = fadeOut(),
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)
            ) {
                EditorPortraitBar(
                    params = portraitParams,
                    isDetecting = isDetectingFaces,
                    hasScannedOnce = hasScannedFaces,
                    onSelectStyle = viewModel::selectPortraitStyle,
                    onSelectFaceIndex = viewModel::selectPortraitFaceIndex,
                    onToggleManualRegion = viewModel::setPortraitUseManualRegion,
                    onCancelDetect = onCancelFaceDetect,
                    onRescanFaces = onRescanFaces
                )
            }
        }

        if (!uiState.isMaskEditingMode && !uiState.isLooksMode && selectedNode != null &&
            selectedNode.kind == EditNodeKind.BRUSH_ADJUST
        ) {
            val brushParams = remember(selectedNode) {
                com.example.core.imaging.BrushAdjustParams.fromNode(selectedNode)
            }
            AnimatedVisibility(
                visible = !uiState.gestureOverlay.isDragging,
                enter = fadeIn(),
                exit = fadeOut(),
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)
            ) {
                EditorBrushAdjustQuickBar(
                    params = brushParams,
                    onUpdateParams = viewModel::updateBrushAdjustParams,
                    onUndoStroke = viewModel::undoBrushAdjustStroke
                )
            }
        }

        if (!uiState.isMaskEditingMode && !uiState.isLooksMode && selectedNode != null &&
            selectedNode.kind == EditNodeKind.FILM_GRAIN &&
            EditorToolPanelPolicy.shouldShowFloatingQuickPanel(
                nodeKind = selectedNode.kind,
                activeToolId = uiState.activeToolId,
                isPanelExpanded = isToolPanelExpanded
            )
        ) {
            AnimatedVisibility(
                visible = !uiState.gestureOverlay.isDragging,
                enter = fadeIn(),
                exit = fadeOut(),
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)
            ) {
                EditorGrainyFilmBar(
                    node = selectedNode,
                    onSelectFilmStyle = viewModel::selectGrainyFilmStyle,
                    onUpdateParam = viewModel::updateGrainyFilmParam
                )
            }
        }
    }
}
