package com.example.ui.editor

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.example.core.graph.EditGraph
import com.example.core.graph.EditNode
import com.example.core.graph.EditNodeKind
import com.example.core.imaging.ColorGradingEngine
import com.example.core.imaging.ColorWheelZone
import com.example.core.imaging.HslBand
import com.example.ui.theme.LocalStudioColors
import com.example.ui.theme.MonoBadgeStyle
import java.util.Locale
import kotlin.math.abs

/**
 * Compact translucent selector strip floated cleanly above the bottom bar ONLY when
 * [EditNodeKind.COLOR_GRADE_LUT] (3-way Shadows/Midtones/Highlights wheels) or
 * [EditNodeKind.HSL_MIXER] (8 selective hue bands) is active, so vertical/horizontal
 * canvas swipes remain the sole tuning interaction without bulky slider stacks.
 */
@Composable
fun EditorColorQuickBar(
    selectedNode: EditNode?,
    selectedZone: ColorWheelZone,
    selectedHslBand: HslBand,
    onSelectZone: (ColorWheelZone) -> Unit,
    onSelectHslBand: (HslBand) -> Unit,
    modifier: Modifier = Modifier
) {
    if (selectedNode == null) return

    val studioColors = LocalStudioColors.current
    when (selectedNode.kind) {
        EditNodeKind.COLOR_GRADE_LUT -> {
            Surface(
                shape = RoundedCornerShape(999.dp),
                color = studioColors.overlaySurface,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                modifier = modifier.testTag("editor_color_wheel_bar")
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    ColorWheelZone.entries.forEach { zone ->
                        val active = zone == selectedZone
                        val edited = abs(selectedNode.floatParam(zone.satParamKey, 0f)) > 0.005f ||
                            abs(selectedNode.floatParam(zone.lumParamKey, 0f)) > 0.005f
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = if (active) {
                                MaterialTheme.colorScheme.primary.copy(alpha = 0.28f)
                            } else {
                                Color.Transparent
                            },
                            border = BorderStroke(
                                1.dp,
                                if (active) MaterialTheme.colorScheme.primary else Color.Transparent
                            ),
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .clip(RoundedCornerShape(999.dp))
                                .clickable { onSelectZone(zone) }
                                .testTag("wheel_zone_${zone.name.lowercase(Locale.US)}")
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp)
                            ) {
                                Text(
                                    text = zone.displayName,
                                    style = MonoBadgeStyle,
                                    color = if (active) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                if (edited) {
                                    Box(
                                        modifier = Modifier
                                            .size(5.dp)
                                            .clip(CircleShape)
                                            .background(MaterialTheme.colorScheme.primary)
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        EditNodeKind.HSL_MIXER -> {
            val bands = ColorGradingEngine.decodeHslBands(
                selectedNode.floatListParam(EditGraph.PARAM_HSL_BANDS)
            )
            Surface(
                shape = RoundedCornerShape(999.dp),
                color = studioColors.overlaySurface,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                modifier = modifier.testTag("editor_hsl_band_bar")
            ) {
                Row(
                    modifier = Modifier
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    HslBand.entries.forEach { band ->
                        val active = band == selectedHslBand
                        val edited = !bands[band.ordinal].isNeutral()
                        val swatchColor = Color(band.swatchArgb)
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .clip(CircleShape)
                                .clickable { onSelectHslBand(band) }
                                .testTag("hsl_band_${band.name.lowercase(Locale.US)}")
                        ) {
                            Surface(
                                shape = CircleShape,
                                color = if (active) swatchColor.copy(alpha = 0.28f) else Color.Transparent,
                                border = BorderStroke(
                                    width = if (active) 1.5.dp else 1.dp,
                                    color = if (active) swatchColor else MaterialTheme.colorScheme.outlineVariant
                                ),
                                modifier = Modifier.size(32.dp)
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Box(
                                        modifier = Modifier
                                            .size(if (active) 16.dp else 13.dp)
                                            .clip(CircleShape)
                                            .background(swatchColor)
                                    )
                                    if (edited) {
                                        Box(
                                            modifier = Modifier
                                                .align(Alignment.TopEnd)
                                                .padding(3.dp)
                                                .size(5.dp)
                                                .clip(CircleShape)
                                                .background(MaterialTheme.colorScheme.onSurface)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        else -> Unit
    }
}
