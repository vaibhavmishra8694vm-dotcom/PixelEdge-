package com.example.ui.editor

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoFixHigh
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CropSquare
import androidx.compose.material.icons.rounded.Gesture
import androidx.compose.material.icons.rounded.InvertColors
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.core.graph.EditNode
import com.example.core.imaging.MaskBrushSettings
import com.example.core.imaging.MaskBrushStroke
import com.example.core.imaging.MaskCombineMode
import com.example.core.imaging.MaskComponent
import com.example.core.imaging.MaskRefinementParams
import com.example.core.imaging.MaskShapeKind
import com.example.core.imaging.MaskToolMode
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.font.FontWeight
import com.example.core.imaging.SubjectMaskTarget
import com.example.ui.theme.LocalStudioColors
import com.example.ui.theme.MonoBadgeStyle
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Compact darkroom floating mask control bar pinned above navigation insets during Mask Edit Mode.
 * Keeps the photo canvas maximally unobstructed while giving instant access to Subject, Background,
 * Radial, Linear, Brush, Eraser, Luminance, Color Range, and Edge-Aware Refine tools.
 */
@Composable
fun EditorMaskFloatingBar(
    selectedNode: EditNode,
    activeTool: MaskToolMode,
    selectedComponentId: String?,
    showMaskOverlay: Boolean,
    isGeneratingSmartMask: Boolean = false,
    activeSmartMaskTarget: SubjectMaskTarget = SubjectMaskTarget.SUBJECT,
    brushSettings: MaskBrushSettings,
    onSelectTool: (MaskToolMode) -> Unit,
    onAddComponent: () -> Unit,
    onSelectComponent: (String) -> Unit,
    onToggleOverlay: () -> Unit,
    onToggleInvert: () -> Unit,
    onSetCombineMode: (MaskCombineMode) -> Unit,
    onAdjustFeather: (Float) -> Unit,
    onAdjustOpacity: (Float) -> Unit,
    onAdjustBrushSize: (Float) -> Unit,
    onAdjustBrushFeather: (Float) -> Unit,
    onAdjustBrushFlow: (Float) -> Unit,
    onAdjustBrushOpacity: (Float) -> Unit,
    onUndoBrushStroke: () -> Unit,
    onUpdateLuminanceRange: ((MaskComponent.LuminanceRange) -> MaskComponent.LuminanceRange) -> Unit = {},
    onApplyLuminancePreset: (MaskComponent.LuminanceRange) -> Unit = {},
    onUpdateColorRange: ((MaskComponent.ColorRange) -> MaskComponent.ColorRange) -> Unit = {},
    onSelectSubjectTarget: (SubjectMaskTarget) -> Unit = {},
    onRegenerateSubjectMask: () -> Unit = {},
    lassoDraftCount: Int = 0,
    onSetLassoPolygonMode: (Boolean) -> Unit = {},
    onLassoClosePolygon: () -> Unit = {},
    onLassoUndoPoint: () -> Unit = {},
    onLassoClearDraft: () -> Unit = {},
    onUpdateShape: ((MaskComponent.Shape) -> MaskComponent.Shape) -> Unit = {},
    onUpdateMagicWandParams: (tolerance: Float?, contiguous: Boolean?, feather: Float?) -> Unit = { _, _, _ -> },
    activeRefinementParamIndex: Int = 0,
    onSelectRefinementParam: (Int) -> Unit = {},
    onUpdateRefinement: ((MaskRefinementParams) -> MaskRefinementParams) -> Unit = {},
    onResetRefinement: () -> Unit = {},
    onClearMask: () -> Unit,
    onDone: () -> Unit,
    modifier: Modifier = Modifier
) {
    val accent = MaterialTheme.colorScheme.primary
    val studioColors = LocalStudioColors.current
    val rubyColor = studioColors.maskRuby
    val maskStack = selectedNode.effectiveMaskStack()
    val components = maskStack?.components.orEmpty()
    val activeComponent = maskStack?.findComponent(selectedComponentId) ?: components.lastOrNull()
    val isActiveInverted = activeComponent?.inverted ?: (maskStack?.inverted == true)
    val activeCombine = activeComponent?.combineMode ?: MaskCombineMode.ADD
    val isBrushMode = activeTool == MaskToolMode.BRUSH || activeTool == MaskToolMode.ERASER
    val isSubjectMode = activeTool == MaskToolMode.SUBJECT ||
        activeTool == MaskToolMode.BACKGROUND ||
        activeTool == MaskToolMode.SKY
    val brushStrokeCount = (activeComponent as? MaskComponent.BrushLayer)?.strokes?.size ?: 0

    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surface)
            .verticalScroll(rememberScrollState())
            .navigationBarsPadding()
            .windowInsetsPadding(
                WindowInsets.displayCutout.only(
                    WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom
                )
            )
            .padding(horizontal = 12.dp, vertical = 6.dp)
            .testTag("editor_mask_floating_bar"),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        // Row 1: Context controls
        Surface(
            shape = RoundedCornerShape(18.dp),
            color = MaterialTheme.colorScheme.surfaceContainer,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            modifier = Modifier
                .widthIn(max = 580.dp)
                .fillMaxWidth()
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                if (activeTool == MaskToolMode.MAGIC_WAND) {
                    val wandComp = activeComponent as? MaskComponent.MagicWand
                    var sliderTolerance by remember(wandComp?.id, wandComp?.tolerance) {
                        mutableFloatStateOf(wandComp?.tolerance ?: MaskComponent.DEFAULT_WAND_TOLERANCE)
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 14.dp, end = 14.dp, top = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.editor_mask_wand_tolerance),
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Medium),
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Slider(
                            value = sliderTolerance,
                            onValueChange = { next ->
                                sliderTolerance = next
                                onUpdateMagicWandParams(next, null, null)
                            },
                            valueRange = MaskComponent.MIN_WAND_TOLERANCE..1f,
                            colors = SliderDefaults.colors(
                                thumbColor = studioColors.maskCyan,
                                activeTrackColor = studioColors.maskCyan,
                                inactiveTrackColor = MaterialTheme.colorScheme.outlineVariant
                            ),
                            modifier = Modifier
                                .weight(1f)
                                .testTag("mask_wand_tolerance_slider")
                        )
                        Text(
                            text = "${(sliderTolerance * 100f).roundToInt()}%",
                            style = MonoBadgeStyle,
                            color = studioColors.maskCyan
                        )
                    }
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                if (activeTool != MaskToolMode.REFINE) {
                    MaskCombineMode.entries.forEach { mode ->
                        val selected = activeCombine == mode
                        MaskMicroPill(
                            label = mode.shortLabel,
                            selected = selected,
                            accentColor = if (mode == MaskCombineMode.SUBTRACT) rubyColor else accent,
                            onClick = { onSetCombineMode(mode) },
                            modifier = Modifier.testTag("mask_combine_${mode.name.lowercase(Locale.US)}")
                        )
                    }
                }

                when {
                    activeTool == MaskToolMode.REFINE -> {
                        MaskRefinementControls(
                            refinement = maskStack?.refinement ?: MaskRefinementParams(),
                            activeParamIndex = activeRefinementParamIndex,
                            onSelectParam = onSelectRefinementParam,
                            onUpdateRefinement = onUpdateRefinement,
                            onResetRefinement = onResetRefinement
                        )
                    }
                    isSubjectMode -> {
                        SubjectMaskControlsRow(
                            component = activeComponent as? MaskComponent.SubjectSegmentation,
                            activeTarget = activeSmartMaskTarget,
                            isGenerating = isGeneratingSmartMask,
                            onSelectTarget = onSelectSubjectTarget,
                            onRegenerate = onRegenerateSubjectMask,
                            onJumpToTool = onSelectTool
                        )
                        val curOpacity = activeComponent?.opacity ?: (maskStack?.clampedOpacity ?: 1f)
                        MaskValueStepper(
                            label = stringResource(R.string.editor_mask_opacity),
                            valueText = "${(curOpacity * 100f).roundToInt()}%",
                            onDecrement = { onAdjustOpacity(-0.10f) },
                            onIncrement = { onAdjustOpacity(+0.10f) },
                            tagPrefix = "mask_comp_opacity"
                        )
                    }
                    isBrushMode -> {
                        val previewDotDp = (6f + ((brushSettings.size - MaskBrushStroke.MIN_BRUSH_SIZE) /
                            (MaskBrushStroke.MAX_BRUSH_SIZE - MaskBrushStroke.MIN_BRUSH_SIZE)) * 12f)
                            .coerceIn(6f, 18f).dp
                        Box(
                            modifier = Modifier
                                .size(22.dp)
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.surfaceContainerHigh),
                            contentAlignment = Alignment.Center
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(previewDotDp)
                                    .clip(CircleShape)
                                    .background(if (activeTool == MaskToolMode.ERASER) studioColors.maskCyan else rubyColor)
                            )
                        }
                        MaskValueStepper(
                            label = stringResource(R.string.editor_mask_size),
                            valueText = "${(brushSettings.size * 100f).roundToInt()}",
                            onDecrement = { onAdjustBrushSize(-0.01f) },
                            onIncrement = { onAdjustBrushSize(+0.01f) },
                            tagPrefix = "mask_brush_size"
                        )
                        MaskValueStepper(
                            label = stringResource(R.string.editor_mask_feather),
                            valueText = "${(brushSettings.feather * 100f).roundToInt()}%",
                            onDecrement = { onAdjustBrushFeather(-0.10f) },
                            onIncrement = { onAdjustBrushFeather(+0.10f) },
                            tagPrefix = "mask_brush_feather"
                        )
                        MaskValueStepper(
                            label = stringResource(R.string.editor_mask_flow),
                            valueText = "${(brushSettings.flow * 100f).roundToInt()}%",
                            onDecrement = { onAdjustBrushFlow(-0.10f) },
                            onIncrement = { onAdjustBrushFlow(+0.10f) },
                            tagPrefix = "mask_brush_flow"
                        )
                        MaskValueStepper(
                            label = stringResource(R.string.editor_mask_opacity),
                            valueText = "${(brushSettings.opacity * 100f).roundToInt()}%",
                            onDecrement = { onAdjustBrushOpacity(-0.10f) },
                            onIncrement = { onAdjustBrushOpacity(+0.10f) },
                            tagPrefix = "mask_brush_opacity"
                        )
                        if (brushStrokeCount > 0) {
                            MaskIconPill(
                                icon = Icons.AutoMirrored.Rounded.Undo,
                                label = stringResource(R.string.editor_undo),
                                highlighted = false,
                                highlightColor = accent,
                                onClick = onUndoBrushStroke,
                                modifier = Modifier.testTag("mask_brush_undo_button")
                            )
                        }
                    }
                    activeTool == MaskToolMode.LUMA_RANGE -> {
                        LuminanceRangeMaskControls(
                            component = activeComponent as? MaskComponent.LuminanceRange,
                            onApplyPreset = onApplyLuminancePreset,
                            onUpdateRange = onUpdateLuminanceRange
                        )
                        val curOpacity = activeComponent?.opacity ?: (maskStack?.clampedOpacity ?: 1f)
                        MaskValueStepper(
                            label = stringResource(R.string.editor_mask_opacity),
                            valueText = "${(curOpacity * 100f).roundToInt()}%",
                            onDecrement = { onAdjustOpacity(-0.10f) },
                            onIncrement = { onAdjustOpacity(+0.10f) },
                            tagPrefix = "mask_comp_opacity"
                        )
                    }
                    activeTool == MaskToolMode.COLOR_RANGE -> {
                        ColorRangeMaskControls(
                            component = activeComponent as? MaskComponent.ColorRange,
                            onUpdateRange = onUpdateColorRange
                        )
                        val curOpacity = activeComponent?.opacity ?: (maskStack?.clampedOpacity ?: 1f)
                        MaskValueStepper(
                            label = stringResource(R.string.editor_mask_opacity),
                            valueText = "${(curOpacity * 100f).roundToInt()}%",
                            onDecrement = { onAdjustOpacity(-0.10f) },
                            onIncrement = { onAdjustOpacity(+0.10f) },
                            tagPrefix = "mask_comp_opacity"
                        )
                    }
                    activeTool == MaskToolMode.LASSO -> {
                        val lassoComp = activeComponent as? MaskComponent.Lasso
                        val isPoly = lassoComp?.isPolygonMode == true
                        MaskMicroPill(
                            label = stringResource(R.string.editor_mask_lasso_freehand),
                            selected = !isPoly,
                            accentColor = accent,
                            onClick = { onSetLassoPolygonMode(false) },
                            modifier = Modifier.testTag("mask_lasso_mode_freehand")
                        )
                        MaskMicroPill(
                            label = stringResource(R.string.editor_mask_lasso_polygon),
                            selected = isPoly,
                            accentColor = accent,
                            onClick = { onSetLassoPolygonMode(true) },
                            modifier = Modifier.testTag("mask_lasso_mode_polygon")
                        )
                        if (isPoly && lassoDraftCount > 0) {
                            MaskIconPill(
                                icon = Icons.AutoMirrored.Rounded.Undo,
                                label = stringResource(R.string.editor_mask_lasso_undo_point),
                                highlighted = false,
                                highlightColor = accent,
                                onClick = onLassoUndoPoint,
                                modifier = Modifier.testTag("mask_lasso_undo_point")
                            )
                            if (lassoDraftCount >= 3) {
                                MaskIconPill(
                                    icon = Icons.Rounded.Check,
                                    label = stringResource(R.string.editor_mask_lasso_close),
                                    highlighted = true,
                                    highlightColor = accent,
                                    onClick = onLassoClosePolygon,
                                    modifier = Modifier.testTag("mask_lasso_close_polygon")
                                )
                            }
                            MaskIconPill(
                                icon = Icons.Rounded.Close,
                                label = stringResource(R.string.editor_mask_lasso_clear_draft),
                                highlighted = false,
                                highlightColor = MaterialTheme.colorScheme.error,
                                onClick = onLassoClearDraft,
                                modifier = Modifier.testTag("mask_lasso_clear_draft")
                            )
                        }
                        val curFeather = lassoComp?.feather ?: 0.08f
                        val curOpacity = activeComponent?.opacity ?: (maskStack?.clampedOpacity ?: 1f)
                        MaskValueStepper(
                            label = stringResource(R.string.editor_mask_feather),
                            valueText = "${(curFeather * 100f).roundToInt()}%",
                            onDecrement = { onAdjustFeather(-0.05f) },
                            onIncrement = { onAdjustFeather(+0.05f) },
                            tagPrefix = "mask_comp_feather"
                        )
                        MaskValueStepper(
                            label = stringResource(R.string.editor_mask_opacity),
                            valueText = "${(curOpacity * 100f).roundToInt()}%",
                            onDecrement = { onAdjustOpacity(-0.10f) },
                            onIncrement = { onAdjustOpacity(+0.10f) },
                            tagPrefix = "mask_comp_opacity"
                        )
                    }
                    activeTool == MaskToolMode.SHAPE -> {
                        val shapeComp = activeComponent as? MaskComponent.Shape
                        val kind = shapeComp?.shapeKind ?: MaskShapeKind.RECTANGLE
                        MaskIconPill(
                            icon = Icons.Rounded.CropSquare,
                            label = stringResource(R.string.editor_mask_shape_rect),
                            highlighted = kind == MaskShapeKind.RECTANGLE,
                            highlightColor = accent,
                            onClick = { onUpdateShape { it.copy(shapeKind = MaskShapeKind.RECTANGLE) } },
                            modifier = Modifier.testTag("mask_shape_kind_rect")
                        )
                        MaskIconPill(
                            icon = Icons.Rounded.RadioButtonUnchecked,
                            label = stringResource(R.string.editor_mask_shape_ellipse),
                            highlighted = kind == MaskShapeKind.ELLIPSE,
                            highlightColor = accent,
                            onClick = { onUpdateShape { it.copy(shapeKind = MaskShapeKind.ELLIPSE) } },
                            modifier = Modifier.testTag("mask_shape_kind_ellipse")
                        )
                        val curFeather = shapeComp?.feather ?: 0.08f
                        val curOpacity = activeComponent?.opacity ?: (maskStack?.clampedOpacity ?: 1f)
                        MaskValueStepper(
                            label = stringResource(R.string.editor_mask_feather),
                            valueText = "${(curFeather * 100f).roundToInt()}%",
                            onDecrement = { onAdjustFeather(-0.05f) },
                            onIncrement = { onAdjustFeather(+0.05f) },
                            tagPrefix = "mask_comp_feather"
                        )
                        MaskValueStepper(
                            label = stringResource(R.string.editor_mask_opacity),
                            valueText = "${(curOpacity * 100f).roundToInt()}%",
                            onDecrement = { onAdjustOpacity(-0.10f) },
                            onIncrement = { onAdjustOpacity(+0.10f) },
                            tagPrefix = "mask_comp_opacity"
                        )
                    }
                    activeTool == MaskToolMode.MAGIC_WAND -> {
                        val wandComp = activeComponent as? MaskComponent.MagicWand
                        val isContiguous = wandComp?.contiguous ?: true
                        val toggleLabel = "${stringResource(R.string.editor_mask_wand_contiguous)}: ${
                            stringResource(if (isContiguous) R.string.editor_mask_wand_on else R.string.editor_mask_wand_off)
                        }"
                        MaskMicroPill(
                            label = toggleLabel,
                            selected = isContiguous,
                            accentColor = studioColors.maskCyan,
                            onClick = { onUpdateMagicWandParams(null, !isContiguous, null) },
                            modifier = Modifier.testTag("mask_wand_contiguous_toggle")
                        )
                        val curFeather = wandComp?.feather ?: 0f
                        val curOpacity = activeComponent?.opacity ?: (maskStack?.clampedOpacity ?: 1f)
                        MaskValueStepper(
                            label = stringResource(R.string.editor_mask_feather),
                            valueText = "${(curFeather * 100f).roundToInt()}%",
                            onDecrement = { onAdjustFeather(-0.05f) },
                            onIncrement = { onAdjustFeather(+0.05f) },
                            tagPrefix = "mask_comp_feather"
                        )
                        MaskValueStepper(
                            label = stringResource(R.string.editor_mask_opacity),
                            valueText = "${(curOpacity * 100f).roundToInt()}%",
                            onDecrement = { onAdjustOpacity(-0.10f) },
                            onIncrement = { onAdjustOpacity(+0.10f) },
                            tagPrefix = "mask_comp_opacity"
                        )
                        MaskIconPill(
                            icon = Icons.Rounded.AutoFixHigh,
                            label = stringResource(R.string.editor_layers_mask_refine),
                            highlighted = false,
                            highlightColor = accent,
                            onClick = { onSelectTool(MaskToolMode.REFINE) },
                            modifier = Modifier.testTag("mask_wand_jump_refine")
                        )
                    }
                    else -> {
                        val curFeather = when (activeComponent) {
                            is MaskComponent.RadialGradient -> activeComponent.feather
                            is MaskComponent.LinearGradient -> activeComponent.feather
                            is MaskComponent.LuminanceRange -> activeComponent.feather
                            is MaskComponent.ColorRange -> activeComponent.smoothness
                            is MaskComponent.Lasso -> activeComponent.feather
                            is MaskComponent.Shape -> activeComponent.feather
                            is MaskComponent.MagicWand -> activeComponent.feather
                            else -> 0.55f
                        }
                        val curOpacity = activeComponent?.opacity ?: (maskStack?.clampedOpacity ?: 1f)
                        MaskValueStepper(
                            label = stringResource(R.string.editor_mask_feather),
                            valueText = "${(curFeather * 100f).roundToInt()}%",
                            onDecrement = { onAdjustFeather(-0.10f) },
                            onIncrement = { onAdjustFeather(+0.10f) },
                            tagPrefix = "mask_comp_feather"
                        )
                        MaskValueStepper(
                            label = stringResource(R.string.editor_mask_opacity),
                            valueText = "${(curOpacity * 100f).roundToInt()}%",
                            onDecrement = { onAdjustOpacity(-0.10f) },
                            onIncrement = { onAdjustOpacity(+0.10f) },
                            tagPrefix = "mask_comp_opacity"
                        )
                    }
                }

                MaskIconPill(
                    icon = Icons.Outlined.DeleteOutline,
                    label = stringResource(R.string.editor_mask_clear_short),
                    highlighted = false,
                    highlightColor = MaterialTheme.colorScheme.error,
                    onClick = onClearMask,
                    modifier = Modifier.testTag("mask_clear_button")
                )
                }
            }
        }

        // Row 2: Component tabs + Overlay toggle + Invert + Done
        Row(
            modifier = Modifier
                .widthIn(max = 580.dp)
                .fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .horizontalScroll(rememberScrollState()),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                components.forEachIndexed { idx, comp ->
                    val selected = comp.id == activeComponent?.id
                    val readableLabel = readableMaskComponentLabel(comp, idx)
                    MaskMicroPill(
                        label = readableLabel,
                        selected = selected,
                        accentColor = if (comp.isEnabled) accent else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                        onClick = { onSelectComponent(comp.id) },
                        modifier = Modifier.testTag("mask_comp_chip_${comp.id}")
                    )
                }
                Surface(
                    onClick = onAddComponent,
                    shape = RoundedCornerShape(999.dp),
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("mask_add_component_button")
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Add,
                            contentDescription = stringResource(R.string.editor_mask_add_component),
                            tint = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.size(15.dp)
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.width(6.dp))

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                MaskIconPill(
                    icon = if (showMaskOverlay) Icons.Outlined.Visibility else Icons.Outlined.VisibilityOff,
                    label = stringResource(R.string.editor_mask_overlay_short),
                    highlighted = showMaskOverlay,
                    highlightColor = rubyColor,
                    onClick = onToggleOverlay,
                    modifier = Modifier.testTag("mask_overlay_toggle_button")
                )
                MaskIconPill(
                    icon = Icons.Rounded.InvertColors,
                    label = stringResource(R.string.editor_mask_invert_short),
                    highlighted = isActiveInverted,
                    highlightColor = accent,
                    onClick = onToggleInvert,
                    modifier = Modifier.testTag("mask_invert_button")
                )
                Surface(
                    onClick = onDone,
                    shape = RoundedCornerShape(999.dp),
                    color = accent,
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("mask_done_button")
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Check,
                            contentDescription = stringResource(R.string.editor_mask_done),
                            tint = MaterialTheme.colorScheme.onPrimary,
                            modifier = Modifier.size(15.dp)
                        )
                        Text(
                            text = stringResource(R.string.editor_mask_done),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onPrimary
                        )
                    }
                }
            }
        }

        // Row 3: Primary mask modes + expandable More row
        EditorMaskToolStrip(
            activeTool = activeTool,
            accent = accent,
            rubyColor = rubyColor,
            onSelectTool = onSelectTool
        )
    }
}

private fun readableMaskComponentLabel(comp: MaskComponent, index: Int): String {
    val cleanLabel = comp.label.trim()
    if (cleanLabel.isNotEmpty() && !cleanLabel.matches(Regex("^[A-Z]{1,3}\\d+$"))) {
        return cleanLabel
    }
    val num = index + 1
    return when (comp) {
        is MaskComponent.RadialGradient -> "Radial $num"
        is MaskComponent.LinearGradient -> "Linear $num"
        is MaskComponent.BrushLayer -> "Brush $num"
        is MaskComponent.LuminanceRange -> "Luminance $num"
        is MaskComponent.ColorRange -> "Color $num"
        is MaskComponent.Lasso -> "Lasso $num"
        is MaskComponent.Shape -> "${comp.shapeKind.displayName} $num"
        is MaskComponent.MagicWand -> "Wand $num"
        is MaskComponent.SubjectSegmentation -> comp.target.displayName
    }
}
