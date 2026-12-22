package com.example.ui.editor

import android.graphics.Bitmap
import android.graphics.Color
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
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
import androidx.compose.material.icons.rounded.Casino
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.graphics.scale
import com.example.R
import com.example.core.graph.EditGraph
import com.example.core.graph.EditNode
import com.example.core.graph.EditNodeKind
import com.example.core.imaging.StyleToolCatalog
import com.example.core.imaging.StyleToolEngine
import com.example.core.imaging.StyleToolPreset
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale

private val styleThumbCache = object : LinkedHashMap<String, Bitmap>(64, 0.75f, true) {
    override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Bitmap>?): Boolean {
        val evict = size > 96
        if (evict) eldest?.value?.let { if (!it.isRecycled) it.recycle() }
        return evict
    }
}

/**
 * Compact Snapseed-style preset thumbnail strip shared by Drama, Vintage, Retro Lux, Grunge,
 * Noir, Glamour Glow, and Black & White. Thumbnails render lazily on Dispatchers.Default and
 * cancel automatically if the item scrolls out of the LazyRow viewport.
 */
@Composable
internal fun EditorStyleToolBar(
    node: EditNode,
    sourceBitmap: Bitmap?,
    onSelectStyle: (String) -> Unit,
    onRandomizeSeed: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val presets = remember(node.kind, context) {
        StyleToolCatalog.stylesForKind(node.kind, context)
    }
    if (presets.isEmpty()) return

    val activeStyleId = StyleToolEngine.styleIdFromNode(node)
    val showSeedButton = node.kind == EditNodeKind.RETRO_LUX || node.kind == EditNodeKind.GRUNGE
    val seedValue = node.intParam(EditGraph.PARAM_STYLE_SEED, StyleToolEngine.DEFAULT_SEED)

    val tinyBase = remember(sourceBitmap) {
        if (sourceBitmap == null || sourceBitmap.isRecycled || sourceBitmap.width <= 0 || sourceBitmap.height <= 0) {
            null
        } else {
            val target = 88
            val aspect = sourceBitmap.width.toFloat() / sourceBitmap.height.toFloat()
            val w = if (aspect >= 1f) target else (target * aspect).toInt().coerceAtLeast(16)
            val h = if (aspect >= 1f) (target / aspect).toInt().coerceAtLeast(16) else target
            runCatching { sourceBitmap.scale(w, h, filter = true) }.getOrNull()
        }
    }

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.96f),
        tonalElevation = 2.dp,
        modifier = modifier
            .fillMaxWidth()
            .testTag("style_tool_bar_${node.kind.name.lowercase(Locale.US)}")
    ) {
        Column(
            modifier = Modifier.padding(top = 8.dp, bottom = 10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = stringResource(R.string.editor_style_strip_hint),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                if (showSeedButton) {
                    Spacer(Modifier.width(8.dp))
                    AssistChip(
                        onClick = onRandomizeSeed,
                        label = {
                            Text(
                                text = if (node.kind == EditNodeKind.RETRO_LUX) {
                                    stringResource(R.string.editor_style_strip_randomize)
                                } else {
                                    stringResource(R.string.editor_style_strip_seed)
                                },
                                style = MaterialTheme.typography.labelSmall
                            )
                        },
                        leadingIcon = {
                            Icon(
                                imageVector = if (node.kind == EditNodeKind.RETRO_LUX) {
                                    Icons.Rounded.Casino
                                } else {
                                    Icons.Rounded.Refresh
                                },
                                contentDescription = if (node.kind == EditNodeKind.RETRO_LUX) {
                                    stringResource(R.string.editor_style_strip_randomize)
                                } else {
                                    stringResource(R.string.editor_style_strip_seed)
                                },
                                modifier = Modifier.size(16.dp)
                            )
                        },
                        modifier = Modifier.testTag("style_randomize_seed_button")
                    )
                }
            }

            LazyRow(
                contentPadding = PaddingValues(horizontal = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(presets, key = { it.id }) { preset ->
                    StylePresetThumbChip(
                        kind = node.kind,
                        preset = preset,
                        tinyBase = tinyBase,
                        seed = seedValue,
                        selected = preset.id == activeStyleId,
                        onClick = { onSelectStyle(preset.id) }
                    )
                }
            }
        }
    }
}

@Composable
private fun StylePresetThumbChip(
    kind: EditNodeKind,
    preset: StyleToolPreset,
    tinyBase: Bitmap?,
    seed: Int,
    selected: Boolean,
    onClick: () -> Unit
) {
    val cacheKey = "${kind.name}:${preset.id}:${tinyBase?.generationId ?: 0}:$seed"
    var thumbBitmap by remember(cacheKey) { mutableStateOf(styleThumbCache[cacheKey]) }

    LaunchedEffect(cacheKey) {
        if (thumbBitmap != null || tinyBase == null || tinyBase.isRecycled) return@LaunchedEffect
        val rendered = withContext(Dispatchers.Default) {
            renderStyleThumbnail(tinyBase, kind, preset, seed)
        }
        if (rendered != null) {
            styleThumbCache[cacheKey] = rendered
            thumbBitmap = rendered
        }
    }

    val borderColor = if (selected) {
        MaterialTheme.colorScheme.primary
    } else {
        MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
    }

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(2.dp)
            .testTag("style_preset_${preset.id}")
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(width = 62.dp, height = 50.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(MaterialTheme.colorScheme.surfaceContainerHighest)
                .border(
                    width = if (selected) 2.dp else 1.dp,
                    color = borderColor,
                    shape = RoundedCornerShape(8.dp)
                )
        ) {
            val img = thumbBitmap ?: tinyBase
            if (img != null && !img.isRecycled) {
                Image(
                    bitmap = img.asImageBitmap(),
                    contentDescription = preset.name,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.matchParentSize()
                )
            }
        }
        Spacer(Modifier.height(4.dp))
        Text(
            text = preset.name,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.width(64.dp)
        )
    }
}

private fun renderStyleThumbnail(
    src: Bitmap,
    kind: EditNodeKind,
    preset: StyleToolPreset,
    seed: Int
): Bitmap? {
    if (src.isRecycled) return null
    val w = src.width
    val h = src.height
    val pixels = IntArray(w * h)
    src.getPixels(pixels, 0, w, 0, 0, w, h)
    val out = IntArray(w * h)
    val rgb = FloatArray(3)
    val invW = if (w > 1) 1f / (w - 1) else 1f
    val invH = if (h > 1) 1f / (h - 1) else 1f
    for (y in 0 until h) {
        val v = y * invH
        for (x in 0 until w) {
            val idx = y * w + x
            val c = pixels[idx]
            // Approximate sRGB -> linear -> eval -> linear -> sRGB for crisp preview thumbs
            val r = Color.red(c) / 255f
            val g = Color.green(c) / 255f
            val b = Color.blue(c) / 255f
            rgb[0] = r * r
            rgb[1] = g * g
            rgb[2] = b * b
            val res = StyleToolEngine.evalPixelReference(
                kind = kind,
                rgb = rgb,
                fullU = x * invW,
                fullV = v,
                preset = preset,
                strength = 0.85f,
                extraA = if (kind == EditNodeKind.RETRO_LUX) 0.15f else if (kind == EditNodeKind.GRUNGE) 0.35f else 0f,
                extraB = if (kind == EditNodeKind.RETRO_LUX) 0.25f else if (kind == EditNodeKind.VINTAGE) 0.25f else 0f,
                seed = seed
            )
            val or = (kotlin.math.sqrt(res[0].coerceIn(0f, 1f)) * 255f).toInt().coerceIn(0, 255)
            val og = (kotlin.math.sqrt(res[1].coerceIn(0f, 1f)) * 255f).toInt().coerceIn(0, 255)
            val ob = (kotlin.math.sqrt(res[2].coerceIn(0f, 1f)) * 255f).toInt().coerceIn(0, 255)
            out[idx] = Color.rgb(or, og, ob)
        }
    }
    return runCatching { Bitmap.createBitmap(out, w, h, Bitmap.Config.ARGB_8888) }.getOrNull()
}
