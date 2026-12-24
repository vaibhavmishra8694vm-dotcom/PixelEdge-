package com.example.ui.editor

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.core.gpu.GpuRenderTelemetry
import com.example.core.gpu.RenderTargetPrecision
import com.example.core.imaging.raw.RawDecodePath
import com.example.ui.theme.LocalStudioColors
import com.example.ui.theme.MonoSpecStyle
import java.util.Locale
import kotlin.math.roundToInt

@Composable
fun EditorTelemetryHud(
    state: EditorCanvasState.Ready,
    gpu: GpuRenderTelemetry,
    scale: Float,
    modifier: Modifier = Modifier
) {
    val precisionTag = if (gpu.isInitialized) {
        gpu.activePrecision.label
    } else if (state.budget.useHalfFloat16Bit) {
        RenderTargetPrecision.RGBA16F_LINEAR.label
    } else {
        RenderTargetPrecision.RGBA8_FALLBACK.label
    }
    val colorRoute = "${state.colorTransform.inputProfile.displayName} → FP16 → ${state.colorTransform.outputTarget.displayName}"
    val tileSummary = "${state.tileGridPlan.columns}×${state.tileGridPlan.rows} tiles • ${state.tileGridPlan.overlapHaloPx}px halo"
    val cacheSummary = if (gpu.activeNodeCount > 0) {
        " • ${gpu.cachedNodeHits}/${gpu.activeNodeCount} nodes cached"
    } else {
        ""
    }
    val proxySummary = "Proxy ${state.descriptor.decodedWidth}×${state.descriptor.decodedHeight} (L${state.pyramidPlan.interactivePreviewLevelIndex}/${state.pyramidPlan.levels.size})"
    val studioColors = LocalStudioColors.current

    Surface(
        shape = RoundedCornerShape(12.dp),
        color = studioColors.overlaySurface,
        border = BorderStroke(1.dp, studioColors.overlayBorder),
        modifier = modifier.testTag("editor_telemetry_hud")
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "${state.descriptor.width}×${state.descriptor.height}",
                    style = MonoSpecStyle,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = precisionTag,
                    style = MonoSpecStyle,
                    color = MaterialTheme.colorScheme.primary
                )
                Text(
                    text = stringResource(R.string.editor_zoom_percent, (scale * 100f).roundToInt()),
                    style = MonoSpecStyle,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (gpu.lastFrameDurationMs > 0f) {
                    Text(
                        text = String.format(Locale.US, "%.1fms", gpu.lastFrameDurationMs),
                        style = MonoSpecStyle,
                        color = MaterialTheme.colorScheme.tertiary
                    )
                }
            }
            Text(
                text = colorRoute,
                style = MonoSpecStyle,
                color = MaterialTheme.colorScheme.secondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = "$proxySummary • $tileSummary$cacheSummary",
                style = MonoSpecStyle,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (state.descriptor.rawDecodePath != RawDecodePath.STANDARD) {
                val badgeColor = if (state.descriptor.rawDecodePath.isLinearRaw) {
                    MaterialTheme.colorScheme.primary
                } else {
                    studioColors.warning
                }
                val rawInfo = buildString {
                    val camInfo = state.descriptor.rawCameraInfo
                    val pathLabel = when {
                        camInfo?.isXTrans == true -> stringResource(R.string.editor_raw_badge_libraw_xtrans)
                        state.descriptor.rawDecodePath == RawDecodePath.RAW_LINEAR_CAMERA ->
                            stringResource(R.string.editor_raw_badge_linear_camera)
                        state.descriptor.rawDecodePath == RawDecodePath.RAW_LINEAR ->
                            stringResource(R.string.editor_raw_badge_bayer)
                        else -> state.descriptor.rawDecodePath.hudBadge
                    }
                    append(pathLabel)
                    append(" • ")
                    append(state.descriptor.bitDepth.label)
                    if (camInfo != null) {
                        camInfo.engineLabel?.let { engine ->
                            append(" • ")
                            append(engine)
                        }
                        camInfo.fullCameraName?.let { cam ->
                            append(" • ")
                            append(cam)
                        }
                        camInfo.lens?.let { lens ->
                            append(" • ")
                            append(lens)
                        }
                    } else {
                        state.descriptor.dngMetadata?.let { meta ->
                            if (!meta.isLinearDng) {
                                append(" • ")
                                append(meta.cfaPattern.label)
                            }
                            append(" • ")
                            append(meta.compression.displayName)
                            if (meta.ignoredExtraChannel) {
                                append(" • ")
                                append(stringResource(R.string.editor_raw_ignored_extra_channel))
                            }
                            if (meta.hasProfileToneCurve) {
                                append(" • ")
                                append(stringResource(R.string.editor_raw_has_profile_tone_curve))
                            }
                        }
                    }
                }
                Text(
                    text = rawInfo,
                    style = MonoSpecStyle,
                    color = badgeColor,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.testTag("editor_raw_decode_badge")
                )
            }
        }
    }
}
