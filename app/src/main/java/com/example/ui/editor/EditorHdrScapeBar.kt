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
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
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
import com.example.core.graph.EditNode
import com.example.core.imaging.HdrScapeCatalog
import com.example.core.imaging.HdrScapeEngine
import com.example.core.imaging.HdrScapeParams
import com.example.core.imaging.HdrScapeStyle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.sqrt

private val hdrThumbCache = object : LinkedHashMap<String, Bitmap>(16, 0.75f, true) {
    override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Bitmap>?): Boolean {
        val evict = size > 32
        if (evict) eldest?.value?.let { if (!it.isRecycled) it.recycle() }
        return evict
    }
}

/**
 * Compact HDR Scape preset strip with lazily rendered photo thumbnails for
 * Natural, People, Fine, and Strong.
 */
@Composable
internal fun EditorHdrScapeBar(
    node: EditNode,
    sourceBitmap: Bitmap?,
    onSelectStyle: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val styles = remember(context) { HdrScapeCatalog.styles(context) }
    val activeParams = remember(node) { HdrScapeParams.fromNode(node) }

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
            .testTag("hdr_scape_style_bar")
    ) {
        Column(
            modifier = Modifier.padding(top = 8.dp, bottom = 10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(
                text = stringResource(R.string.editor_hdr_scape_hint),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 12.dp)
            )
            LazyRow(
                contentPadding = PaddingValues(horizontal = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(styles, key = { it.id }) { style ->
                    HdrScapeThumbChip(
                        style = style,
                        tinyBase = tinyBase,
                        selected = style.id == activeParams.styleId,
                        onClick = { onSelectStyle(style.id) }
                    )
                }
            }
        }
    }
}

@Composable
private fun HdrScapeThumbChip(
    style: HdrScapeStyle,
    tinyBase: Bitmap?,
    selected: Boolean,
    onClick: () -> Unit
) {
    val cacheKey = "hdr:${style.id}:${tinyBase?.generationId ?: 0}"
    var thumbBitmap by remember(cacheKey) { mutableStateOf(hdrThumbCache[cacheKey]) }

    LaunchedEffect(cacheKey) {
        if (thumbBitmap != null || tinyBase == null || tinyBase.isRecycled) return@LaunchedEffect
        val rendered = withContext(Dispatchers.Default) {
            renderHdrScapeThumbnail(tinyBase, style)
        }
        if (rendered != null) {
            hdrThumbCache[cacheKey] = rendered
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
            .testTag("hdr_style_${style.id}")
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(width = 68.dp, height = 50.dp)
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
                    contentDescription = style.name,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.matchParentSize()
                )
            }
        }
        Spacer(Modifier.height(4.dp))
        Text(
            text = style.name,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.width(68.dp)
        )
    }
}

private fun renderHdrScapeThumbnail(src: Bitmap, style: HdrScapeStyle): Bitmap? {
    if (src.isRecycled) return null
    val w = src.width
    val h = src.height
    val pixels = IntArray(w * h)
    src.getPixels(pixels, 0, w, 0, 0, w, h)
    val luma = FloatArray(w * h)
    for (i in pixels.indices) {
        val c = pixels[i]
        val r = (Color.red(c) / 255f).let { it * it }
        val g = (Color.green(c) / 255f).let { it * it }
        val b = (Color.blue(c) / 255f).let { it * it }
        luma[i] = 0.2126f * r + 0.7152f * g + 0.0722f * b
    }
    val out = IntArray(w * h)
    val params = HdrScapeParams(styleId = style.id, strength = 0.8f)
    val rgb = FloatArray(3)
    for (y in 0 until h) {
        for (x in 0 until w) {
            val idx = y * w + x
            val c = pixels[idx]
            rgb[0] = (Color.red(c) / 255f).let { it * it }
            rgb[1] = (Color.green(c) / 255f).let { it * it }
            rgb[2] = (Color.blue(c) / 255f).let { it * it }
            val fine = boxMean(luma, w, h, x, y, 1)
            val med = boxMean(luma, w, h, x, y, 3)
            val coarse = boxMean(luma, w, h, x, y, 6)
            val res = HdrScapeEngine.applyPixelReference(rgb, fine, med, coarse, style, params)
            val or = (sqrt(res[0].coerceIn(0f, 1f)) * 255f).toInt().coerceIn(0, 255)
            val og = (sqrt(res[1].coerceIn(0f, 1f)) * 255f).toInt().coerceIn(0, 255)
            val ob = (sqrt(res[2].coerceIn(0f, 1f)) * 255f).toInt().coerceIn(0, 255)
            out[idx] = Color.rgb(or, og, ob)
        }
    }
    return runCatching { Bitmap.createBitmap(out, w, h, Bitmap.Config.ARGB_8888) }.getOrNull()
}

private fun boxMean(luma: FloatArray, w: Int, h: Int, cx: Int, cy: Int, r: Int): Float {
    var sum = 0f
    var count = 0
    for (dy in -r..r step maxOf(1, r / 2)) {
        val y = (cy + dy).coerceIn(0, h - 1)
        for (dx in -r..r step maxOf(1, r / 2)) {
            val x = (cx + dx).coerceIn(0, w - 1)
            sum += luma[y * w + x]
            count++
        }
    }
    return sum / count.coerceAtLeast(1)
}
