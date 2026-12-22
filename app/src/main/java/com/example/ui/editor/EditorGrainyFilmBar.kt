package com.example.ui.editor

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.core.graph.EditGraph
import com.example.core.graph.EditNode
import com.example.core.graph.NodeParamValue
import com.example.core.imaging.GrainyFilmCatalog
import com.example.core.imaging.GrainyFilmStyle
import kotlin.math.roundToInt

/**
 * Reworked Grainy Film tool bar featuring:
 * - Top `Style strength` slider
 * - Strip of 12 procedural film-box thumbnails (made-up codes, zero image assets, zero brand names)
 * - `Grain amount` and `Grain size` sliders
 * - Expandable "More" section with Roughness, tonal weights, and Seed controls
 */
@Composable
internal fun EditorGrainyFilmBar(
    node: EditNode,
    onSelectFilmStyle: (GrainyFilmStyle) -> Unit,
    onUpdateParam: (String, NodeParamValue) -> Unit,
    modifier: Modifier = Modifier
) {
    var showMore by remember { mutableStateOf(false) }

    val activeStyleId = (node.parameters[EditGraph.PARAM_GRAIN_FILM_STYLE_ID] as? NodeParamValue.StringValue)?.value.orEmpty()
    val styleStrength = node.floatParam(EditGraph.PARAM_GRAIN_STYLE_STRENGTH, 0f).coerceIn(0f, 1f)
    val grainAmount = node.floatParam(EditGraph.PARAM_GRAIN_AMOUNT, 0f).coerceIn(0f, 1f)
    val grainSize = node.floatParam(EditGraph.PARAM_GRAIN_SIZE, 1f).coerceIn(0.5f, 3f)
    val roughness = node.floatParam(EditGraph.PARAM_GRAIN_ROUGHNESS, 0.35f).coerceIn(0f, 1f)
    val shWeight = node.floatParam(EditGraph.PARAM_GRAIN_SHADOW_WEIGHT, 0.85f).coerceIn(0f, 1.5f)
    val midWeight = node.floatParam(EditGraph.PARAM_GRAIN_MIDTONE_WEIGHT, 0.6f).coerceIn(0f, 1.5f)
    val hiWeight = node.floatParam(EditGraph.PARAM_GRAIN_HIGHLIGHT_WEIGHT, 0.25f).coerceIn(0f, 1.5f)
    val seed = node.intParam(EditGraph.PARAM_GRAIN_SEED, 42)

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.96f),
        tonalElevation = 2.dp,
        modifier = modifier
            .fillMaxWidth()
            .testTag("grainy_film_bar")
    ) {
        Column(
            modifier = Modifier.padding(top = 8.dp, bottom = 8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            LabeledCompactSlider(
                label = stringResource(R.string.editor_grainy_film_style_strength),
                valueText = "${(styleStrength * 100f).roundToInt()}%",
                value = styleStrength,
                range = 0f..1f,
                tag = "grainy_style_strength_slider",
                onChange = { onUpdateParam(EditGraph.PARAM_GRAIN_STYLE_STRENGTH, NodeParamValue.FloatValue(it)) }
            )

            LazyRow(
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(GrainyFilmCatalog.styles, key = { it.id }) { style ->
                    ProceduralFilmBoxChip(
                        style = style,
                        selected = style.id == activeStyleId,
                        onClick = { onSelectFilmStyle(style) }
                    )
                }
            }

            LabeledCompactSlider(
                label = stringResource(R.string.editor_grainy_film_amount),
                valueText = "${(grainAmount * 100f).roundToInt()}%",
                value = grainAmount,
                range = 0f..1f,
                tag = "grainy_amount_slider",
                onChange = { onUpdateParam(EditGraph.PARAM_GRAIN_AMOUNT, NodeParamValue.FloatValue(it)) }
            )
            LabeledCompactSlider(
                label = stringResource(R.string.editor_grainy_film_size),
                valueText = String.format("%.2fx", grainSize),
                value = grainSize,
                range = 0.5f..3f,
                tag = "grainy_size_slider",
                onChange = { onUpdateParam(EditGraph.PARAM_GRAIN_SIZE, NodeParamValue.FloatValue(it)) }
            )

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                TextButton(
                    onClick = { showMore = !showMore },
                    modifier = Modifier.testTag("grainy_more_toggle")
                ) {
                    Text(
                        text = stringResource(R.string.editor_grainy_film_more),
                        style = MaterialTheme.typography.labelMedium
                    )
                    Icon(
                        imageVector = if (showMore) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                        contentDescription = stringResource(R.string.editor_grainy_film_more),
                        modifier = Modifier.size(18.dp)
                    )
                }
                if (showMore) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = stringResource(R.string.editor_style_strip_seed_value, seed),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        IconButton(
                            onClick = {
                                val nextSeed = ((seed * 1103515245L + 12345L) and 0x7FFFFFFFL).toInt().coerceAtLeast(1)
                                onUpdateParam(EditGraph.PARAM_GRAIN_SEED, NodeParamValue.IntValue(nextSeed))
                            },
                            modifier = Modifier.testTag("grainy_seed_button")
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Refresh,
                                contentDescription = stringResource(R.string.editor_style_strip_seed),
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }
            }

            AnimatedVisibility(visible = showMore) {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    LabeledCompactSlider(
                        label = stringResource(R.string.editor_grainy_film_roughness),
                        valueText = "${(roughness * 100f).roundToInt()}%",
                        value = roughness,
                        range = 0f..1f,
                        tag = "grainy_roughness_slider",
                        onChange = { onUpdateParam(EditGraph.PARAM_GRAIN_ROUGHNESS, NodeParamValue.FloatValue(it)) }
                    )
                    LabeledCompactSlider(
                        label = stringResource(R.string.editor_grainy_film_shadows),
                        valueText = "${(shWeight * 100f).roundToInt()}%",
                        value = shWeight,
                        range = 0f..1.5f,
                        tag = "grainy_shadow_weight_slider",
                        onChange = { onUpdateParam(EditGraph.PARAM_GRAIN_SHADOW_WEIGHT, NodeParamValue.FloatValue(it)) }
                    )
                    LabeledCompactSlider(
                        label = stringResource(R.string.editor_grainy_film_midtones),
                        valueText = "${(midWeight * 100f).roundToInt()}%",
                        value = midWeight,
                        range = 0f..1.5f,
                        tag = "grainy_midtone_weight_slider",
                        onChange = { onUpdateParam(EditGraph.PARAM_GRAIN_MIDTONE_WEIGHT, NodeParamValue.FloatValue(it)) }
                    )
                    LabeledCompactSlider(
                        label = stringResource(R.string.editor_grainy_film_highlights),
                        valueText = "${(hiWeight * 100f).roundToInt()}%",
                        value = hiWeight,
                        range = 0f..1.5f,
                        tag = "grainy_highlight_weight_slider",
                        onChange = { onUpdateParam(EditGraph.PARAM_GRAIN_HIGHLIGHT_WEIGHT, NodeParamValue.FloatValue(it)) }
                    )
                }
            }
        }
    }
}

@Composable
private fun LabeledCompactSlider(
    label: String,
    valueText: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    tag: String,
    onChange: (Float) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.width(86.dp),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Slider(
            value = value.coerceIn(range.start, range.endInclusive),
            onValueChange = onChange,
            valueRange = range,
            modifier = Modifier
                .weight(1f)
                .height(28.dp)
                .testTag(tag)
        )
        Text(
            text = valueText,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Medium,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.width(38.dp)
        )
    }
}

@Composable
private fun ProceduralFilmBoxChip(
    style: GrainyFilmStyle,
    selected: Boolean,
    onClick: () -> Unit
) {
    val borderColor = if (selected) {
        MaterialTheme.colorScheme.primary
    } else {
        MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)
    }
    val boxColor = Color(style.boxColorArgb)
    val stripeColor = Color(style.stripeColorArgb)
    val textColor = Color(style.textColorArgb)

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(2.dp)
            .testTag("grainy_style_${style.id}")
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(width = 58.dp, height = 44.dp)
                .clip(RoundedCornerShape(7.dp))
                .border(if (selected) 2.dp else 1.dp, borderColor, RoundedCornerShape(7.dp))
        ) {
            Canvas(modifier = Modifier.matchParentSize()) {
                // Box background
                drawRoundRect(color = boxColor, cornerRadius = CornerRadius(6.dp.toPx()))
                // Decorative film canister accent band
                drawRect(
                    color = stripeColor,
                    topLeft = Offset(0f, size.height * 0.68f),
                    size = Size(size.width, size.height * 0.22f)
                )
                // Perforation notches along top
                val notchCount = 5
                val step = size.width / (notchCount + 1)
                for (i in 1..notchCount) {
                    drawCircle(
                        color = textColor.copy(alpha = 0.25f),
                        radius = 2.dp.toPx(),
                        center = Offset(step * i, 6.dp.toPx())
                    )
                }
            }
            Text(
                text = style.code,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Bold,
                color = textColor,
                modifier = Modifier.padding(bottom = 4.dp)
            )
        }
        Spacer(Modifier.height(3.dp))
        Text(
            text = style.label,
            style = MaterialTheme.typography.labelSmall,
            color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.width(62.dp)
        )
    }
}
