package com.example.ui.editor

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.RestartAlt
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.core.imaging.MaskRefinementEngine
import com.example.core.imaging.MaskRefinementParams
import com.example.ui.theme.MonoBadgeStyle

/**
 * Compact darkroom controls rendered inside Row 1 of [EditorMaskFloatingBar] when
 * [com.example.core.imaging.MaskToolMode.REFINE] is active. Supports selecting any of the 4
 * edge-aware mask refinement channels (`Edge Snap`, `Feather`, `Shift Edge`, `Density`),
 * micro-stepping the active channel, and 1-tap resetting to neutral.
 */
@Composable
fun MaskRefinementControls(
    refinement: MaskRefinementParams,
    activeParamIndex: Int,
    onSelectParam: (Int) -> Unit,
    onUpdateRefinement: ((MaskRefinementParams) -> MaskRefinementParams) -> Unit,
    onResetRefinement: () -> Unit,
    modifier: Modifier = Modifier
) {
    val accent = MaterialTheme.colorScheme.primary
    val clean = refinement.sanitized()
    val safeIdx = activeParamIndex.coerceIn(0, MaskRefinementParams.PARAM_COUNT - 1)
    val shortLabels = listOf(
        stringResource(R.string.editor_mask_refine_edge_snap),
        stringResource(R.string.editor_mask_refine_feather),
        stringResource(R.string.editor_mask_refine_shift),
        stringResource(R.string.editor_mask_refine_density)
    )

    Row(
        modifier = modifier.testTag("mask_refine_controls"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        for (idx in 0 until MaskRefinementParams.PARAM_COUNT) {
            val selected = idx == safeIdx
            val valText = MaskRefinementEngine.formatParamValue(clean, idx)
            Surface(
                onClick = { onSelectParam(idx) },
                shape = RoundedCornerShape(999.dp),
                color = if (selected) accent.copy(alpha = 0.22f) else MaterialTheme.colorScheme.surfaceContainerLow,
                border = BorderStroke(1.dp, if (selected) accent else MaterialTheme.colorScheme.outlineVariant),
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .testTag("mask_refine_param_$idx")
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = shortLabels[idx],
                        style = MonoBadgeStyle,
                        color = if (selected) accent else MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1
                    )
                    Text(
                        text = valText,
                        style = MonoBadgeStyle,
                        color = if (selected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1
                    )
                }
            }
        }

        // Precision stepper for the active refinement parameter
        val step = if (safeIdx == MaskRefinementParams.PARAM_SHIFT_EDGE) 0.10f else 0.08f
        Row(
            modifier = Modifier
                .clip(RoundedCornerShape(999.dp))
                .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                .padding(horizontal = 4.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Box(
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .size(28.dp)
                    .clip(CircleShape)
                    .clickable {
                        onUpdateRefinement { cur ->
                            MaskRefinementEngine.withParamValue(
                                cur,
                                safeIdx,
                                MaskRefinementEngine.paramValue(cur, safeIdx) - step
                            )
                        }
                    }
                    .testTag("mask_refine_dec"),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.Remove,
                    contentDescription = stringResource(
                        R.string.action_decrease_param,
                        MaskRefinementEngine.paramLabel(safeIdx)
                    ),
                    tint = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.size(14.dp)
                )
            }
            Box(
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .size(28.dp)
                    .clip(CircleShape)
                    .clickable {
                        onUpdateRefinement { cur ->
                            MaskRefinementEngine.withParamValue(
                                cur,
                                safeIdx,
                                MaskRefinementEngine.paramValue(cur, safeIdx) + step
                            )
                        }
                    }
                    .testTag("mask_refine_inc"),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.Add,
                    contentDescription = stringResource(
                        R.string.action_increase_param,
                        MaskRefinementEngine.paramLabel(safeIdx)
                    ),
                    tint = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.size(14.dp)
                )
            }
        }

        if (!clean.isNeutral()) {
            Surface(
                onClick = onResetRefinement,
                shape = RoundedCornerShape(999.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .testTag("mask_refine_reset")
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.RestartAlt,
                        contentDescription = stringResource(R.string.editor_mask_refine_reset),
                        tint = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.size(14.dp)
                    )
                    Text(
                        text = stringResource(R.string.editor_mask_refine_reset),
                        style = MonoBadgeStyle,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1
                    )
                }
            }
        }
    }
}
