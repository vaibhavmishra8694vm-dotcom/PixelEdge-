package com.example.ui.editor

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.core.ai.AiRestorationParams
import com.example.core.graph.EditGraph
import com.example.core.graph.EditNode
import com.example.core.graph.EditNodeKind
import com.example.core.imaging.GeometryTransformParams
import com.example.core.imaging.HealingNodeParams
import com.example.core.imaging.MaskToolMode
import com.example.core.imaging.SelectivePointsNodeParams
import com.example.core.imaging.StudioLookCatalog
import com.example.core.imaging.StudioLookEngine
import com.example.core.imaging.SubjectMaskTarget
import com.example.core.imaging.raw.RawDecodePath
import com.example.ui.theme.MonoBadgeStyle

@Composable
internal fun BoxScope.EditorTopStatusHud(
    uiState: EditorUiState,
    currentGraph: EditGraph,
    selectedNode: EditNode?,
    activeSpec: AdjustableParamSpec?,
    isMaskRefineSwipeMode: Boolean,
    viewModel: EditorViewModel
) {
    Box(
        modifier = Modifier
            .align(Alignment.TopCenter)
            .statusBarsPadding()
            .displayCutoutPadding()
            .padding(top = 56.dp, start = 16.dp, end = 16.dp),
        contentAlignment = Alignment.TopCenter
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

                val readyCanvas = uiState.canvasState as? EditorCanvasState.Ready
                val rawPath = readyCanvas?.descriptor?.rawDecodePath ?: RawDecodePath.STANDARD
                if (readyCanvas != null &&
                    rawPath != RawDecodePath.STANDARD &&
                    !showParamOrLookPill &&
                    !uiState.recoveryBanner.visible
                ) {
                    val isLinear = rawPath.isLinearRaw
                    val container = if (isLinear) {
                        MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.86f)
                    } else {
                        Color(0xD93B2A14)
                    }
                    val border = if (isLinear) {
                        MaterialTheme.colorScheme.primary.copy(alpha = 0.55f)
                    } else {
                        Color(0xFFF59E0B).copy(alpha = 0.7f)
                    }
                    val contentColor = if (isLinear) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        Color(0xFFFBBF24)
                    }
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = container,
                        border = BorderStroke(1.dp, border),
                        modifier = Modifier.testTag("editor_raw_path_pill")
                    ) {
                        Text(
                            text = if (isLinear) {
                                "${stringResource(R.string.editor_raw_badge_linear)} • ${readyCanvas.descriptor.bitDepth.label}"
                            } else {
                                stringResource(R.string.editor_raw_badge_fallback)
                            },
                            style = MonoBadgeStyle,
                            color = contentColor,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                        )
                    }
                }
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
    viewModel: EditorViewModel
) {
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
                state = readyState,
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
                    onToggleBypass = viewModel::toggleAiRestoreBypass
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
