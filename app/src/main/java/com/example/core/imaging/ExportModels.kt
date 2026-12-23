package com.example.core.imaging

import com.example.core.gpu.PixelRect
import com.example.core.ai.AiRestorationParams
import com.example.core.ai.TiledAiInferenceEngine
import com.example.core.graph.EditGraph
import com.example.core.graph.EditNodeKind
import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

enum class ExportFormat(
    val displayName: String,
    val extension: String,
    val mimeType: String,
    val supportsQuality: Boolean,
    val supportsExif: Boolean
) {
    JPEG(
        displayName = "JPEG",
        extension = "jpg",
        mimeType = "image/jpeg",
        supportsQuality = true,
        supportsExif = true
    ),
    PNG(
        displayName = "PNG",
        extension = "png",
        mimeType = "image/png",
        supportsQuality = false,
        supportsExif = false
    ),
    WEBP(
        displayName = "WebP",
        extension = "webp",
        mimeType = "image/webp",
        supportsQuality = true,
        supportsExif = true
    ),
    TIFF_16(
        displayName = "TIFF 16",
        extension = "tiff",
        mimeType = "image/tiff",
        supportsQuality = false,
        supportsExif = false
    ),
    HEIC(
        displayName = "HEIC",
        extension = "heic",
        mimeType = "image/heic",
        supportsQuality = true,
        supportsExif = true
    ),
    ULTRA_HDR_JPEG(
        displayName = "Ultra HDR",
        extension = "jpg",
        mimeType = "image/jpeg",
        supportsQuality = true,
        supportsExif = true
    );

    companion object {
        fun fromStoredName(raw: String?): ExportFormat =
            entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: JPEG
    }
}

enum class ExportScaleMode(
    val displayName: String,
    val shortLabel: String,
    val maxLongEdgePx: Int?
) {
    ORIGINAL("Original Full-Res", "Original", null),
    MAX_4096("4K UHD (4096 px)", "4K", 4096),
    MAX_2048("2K Web (2048 px)", "2K", 2048),
    MAX_1080("HD (1080 px)", "1080p", 1080);

    companion object {
        fun fromStoredName(raw: String?): ExportScaleMode =
            entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: ORIGINAL
    }
}

enum class ExportColorProfileOption(
    val displayName: String,
    val shortLabel: String,
    val displayColorTarget: DisplayColorTarget
) {
    SRGB("sRGB IEC61966-2.1", "sRGB", DisplayColorTarget.SRGB_DISPLAY),
    DISPLAY_P3("Display P3 Wide Gamut", "Display P3", DisplayColorTarget.DISPLAY_P3_WIDE);

    companion object {
        fun fromStoredName(raw: String?): ExportColorProfileOption =
            entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: SRGB
    }
}

enum class ExportMetadataMode(
    val displayName: String,
    val shortLabel: String,
    val description: String
) {
    PRESERVE_ESSENTIAL(
        displayName = "Keep Camera EXIF",
        shortLabel = "Keep EXIF",
        description = "Embeds camera/exposure, date, GPS & normalized post-crop dimensions"
    ),
    STRIP_PRIVACY(
        displayName = "Strip Location & Author",
        shortLabel = "No GPS",
        description = "Retains exposure specs while removing GPS coordinates, artist & copyright"
    ),
    STRIP_ALL(
        displayName = "Strip All Metadata",
        shortLabel = "Minimal",
        description = "Exports clean pixel buffers with zero EXIF, camera, or location metadata"
    );

    companion object {
        fun fromStoredName(raw: String?): ExportMetadataMode? =
            entries.firstOrNull { it.name.equals(raw, ignoreCase = true) }
    }
}

enum class ExportDestinationMode {
    MEDIA_STORE_GALLERY,
    SAF_DOCUMENT
}

enum class ExportPresetProfile(
    val id: String,
    val displayName: String,
    val shortLabel: String,
    val subtitle: String,
    val format: ExportFormat,
    val quality: Int,
    val scaleMode: ExportScaleMode,
    val colorProfile: ExportColorProfileOption,
    val metadataMode: ExportMetadataMode,
    val use16BitPipeline: Boolean
) {
    ARCHIVAL_HIGH_QUALITY(
        id = "archival_hq",
        displayName = "Archival High-Quality",
        shortLabel = "Archival HQ",
        subtitle = "Original • JPEG 98% • 16-bit • Full EXIF",
        format = ExportFormat.JPEG,
        quality = 98,
        scaleMode = ExportScaleMode.ORIGINAL,
        colorProfile = ExportColorProfileOption.SRGB,
        metadataMode = ExportMetadataMode.PRESERVE_ESSENTIAL,
        use16BitPipeline = true
    ),
    SOCIAL_WEB_BALANCED(
        id = "social_web",
        displayName = "Social / Web Balanced",
        shortLabel = "Social / Web",
        subtitle = "2K • JPEG 88% • No GPS",
        format = ExportFormat.JPEG,
        quality = 88,
        scaleMode = ExportScaleMode.MAX_2048,
        colorProfile = ExportColorProfileOption.SRGB,
        metadataMode = ExportMetadataMode.STRIP_PRIVACY,
        use16BitPipeline = true
    ),
    COMPACT_SHARE(
        id = "compact_share",
        displayName = "Compact",
        shortLabel = "Compact",
        subtitle = "1080p • WebP 80% • Stripped EXIF",
        format = ExportFormat.WEBP,
        quality = 80,
        scaleMode = ExportScaleMode.MAX_1080,
        colorProfile = ExportColorProfileOption.SRGB,
        metadataMode = ExportMetadataMode.STRIP_ALL,
        use16BitPipeline = true
    ),
    LOSSLESS_PNG(
        id = "lossless_png",
        displayName = "Lossless PNG",
        shortLabel = "Lossless PNG",
        subtitle = "Original • Lossless PNG • Stripped EXIF",
        format = ExportFormat.PNG,
        quality = 100,
        scaleMode = ExportScaleMode.ORIGINAL,
        colorProfile = ExportColorProfileOption.SRGB,
        metadataMode = ExportMetadataMode.STRIP_ALL,
        use16BitPipeline = true
    ),
    ARCHIVAL_TIFF_16(
        id = "archival_tiff_16",
        displayName = "Archival 16-bit TIFF",
        shortLabel = "TIFF 16-bit",
        subtitle = "Original • 16-bit RGB TIFF • Deflate",
        format = ExportFormat.TIFF_16,
        quality = 100,
        scaleMode = ExportScaleMode.ORIGINAL,
        colorProfile = ExportColorProfileOption.SRGB,
        metadataMode = ExportMetadataMode.STRIP_ALL,
        use16BitPipeline = true
    );

    fun toExportOptions(): ExportOptions = ExportOptions(
        format = format,
        quality = quality,
        scaleMode = scaleMode,
        colorProfile = colorProfile,
        preserveExif = metadataMode != ExportMetadataMode.STRIP_ALL,
        metadataMode = metadataMode,
        use16BitPipeline = use16BitPipeline,
        activePresetId = id,
        tiffDeflateCompression = true
    ).sanitized()

    fun matches(options: ExportOptions): Boolean {
        val clean = options.sanitized()
        if (format != clean.format ||
            scaleMode != clean.scaleMode ||
            colorProfile != clean.colorProfile ||
            use16BitPipeline != clean.use16BitPipeline
        ) {
            return false
        }
        if (format.supportsQuality && quality != clean.quality) {
            return false
        }
        if (format.supportsExif && metadataMode != clean.effectiveMetadataMode) {
            return false
        }
        if (format == ExportFormat.TIFF_16 && !clean.tiffDeflateCompression) {
            return false
        }
        return true
    }

    companion object {
        fun fromStoredId(raw: String?): ExportPresetProfile? =
            entries.firstOrNull { it.id.equals(raw, ignoreCase = true) || it.name.equals(raw, ignoreCase = true) }

        fun matchBuiltIn(options: ExportOptions): ExportPresetProfile? =
            entries.firstOrNull { it.matches(options) }
    }
}

data class ExportOptions(
    val format: ExportFormat = ExportFormat.JPEG,
    val quality: Int = DEFAULT_QUALITY,
    val scaleMode: ExportScaleMode = ExportScaleMode.ORIGINAL,
    val colorProfile: ExportColorProfileOption = ExportColorProfileOption.SRGB,
    val preserveExif: Boolean = true,
    val metadataMode: ExportMetadataMode = if (preserveExif) {
        ExportMetadataMode.PRESERVE_ESSENTIAL
    } else {
        ExportMetadataMode.STRIP_ALL
    },
    val use16BitPipeline: Boolean = true,
    val activePresetId: String? = null,
    val namingConfig: ExportNamingConfig = ExportNamingConfig(),
    val tiffDeflateCompression: Boolean = true,
    val socialPresetId: String? = null,
    val targetWidthPx: Int? = null,
    val targetHeightPx: Int? = null,
    val fitMode: ExportFitMode = ExportFitMode.CROP_TO_FILL,
    val focusX: Float = 0.5f,
    val focusY: Float = 0.5f,
    val padColorArgb: Long = 0xFF000000L,
    val targetFileSizeKb: Int = 0,
    val outputSharpeningEnabled: Boolean = true,
    val watermark: WatermarkConfig = WatermarkConfig()
) {
    val effectiveMetadataMode: ExportMetadataMode
        get() = if (!preserveExif && metadataMode == ExportMetadataMode.PRESERVE_ESSENTIAL) {
            ExportMetadataMode.STRIP_ALL
        } else {
            metadataMode
        }

    fun withMetadataMode(mode: ExportMetadataMode): ExportOptions = copy(
        metadataMode = mode,
        preserveExif = mode != ExportMetadataMode.STRIP_ALL
    ).withAutoMatchedPreset()

    fun withNamingConfig(transform: (ExportNamingConfig) -> ExportNamingConfig): ExportOptions = copy(
        namingConfig = transform(namingConfig).sanitized()
    )

    fun withManualMutation(transform: (ExportOptions) -> ExportOptions): ExportOptions =
        transform(this).sanitized().withAutoMatchedPreset()

    fun withAutoMatchedPreset(): ExportOptions {
        val clean = sanitized()
        val matched = ExportPresetProfile.matchBuiltIn(clean)
        return clean.copy(activePresetId = matched?.id)
    }

    fun sanitized(): ExportOptions {
        val effMode = effectiveMetadataMode
        return copy(
            quality = quality.coerceIn(MIN_QUALITY, MAX_QUALITY),
            metadataMode = effMode,
            preserveExif = effMode != ExportMetadataMode.STRIP_ALL,
            namingConfig = namingConfig.sanitized(),
            focusX = focusX.coerceIn(0f, 1f),
            focusY = focusY.coerceIn(0f, 1f),
            targetFileSizeKb = targetFileSizeKb.coerceAtLeast(0),
            watermark = watermark.sanitized()
        )
    }

    companion object {
        const val MIN_QUALITY = 40
        const val MAX_QUALITY = 100
        const val DEFAULT_QUALITY = 92
    }
}

data class ExportDimensionPlan(
    val sourceWidth: Int,
    val sourceHeight: Int,
    val croppedWidth: Int,
    val croppedHeight: Int,
    val outputWidth: Int,
    val outputHeight: Int,
    val scaleFactor: Float
) {
    val megapixels: Double
        get() = (outputWidth.toLong() * outputHeight.toLong()) / 1_000_000.0
}

data class ExportSuccessResult(
    val uriString: String,
    val displayName: String,
    val format: ExportFormat,
    val outputWidth: Int,
    val outputHeight: Int,
    val fileSizeBytes: Long,
    val colorProfile: ExportColorProfileOption,
    val durationMs: Long,
    val destinationMode: ExportDestinationMode,
    val outputSubfolder: String = ExportNamingConfig.DEFAULT_SUBFOLDER
)

enum class ExportPhase {
    IDLE,
    PREPARING,
    RENDERING_TILES,
    ENCODING,
    COMPLETE,
    CANCELLED,
    ERROR
}

data class ExportProgressState(
    val phase: ExportPhase = ExportPhase.IDLE,
    val completedTiles: Int = 0,
    val totalTiles: Int = 0,
    val statusMessage: String = "",
    val lastResult: ExportSuccessResult? = null,
    val errorMessage: String? = null
) {
    val isRunning: Boolean
        get() = phase == ExportPhase.PREPARING ||
            phase == ExportPhase.RENDERING_TILES ||
            phase == ExportPhase.ENCODING

    val fraction: Float
        get() = when (phase) {
            ExportPhase.IDLE -> 0f
            ExportPhase.PREPARING -> 0.06f
            ExportPhase.RENDERING_TILES -> {
                if (totalTiles <= 0) 0.10f
                else (0.08f + 0.80f * (completedTiles.toFloat() / totalTiles.toFloat())).coerceIn(0.08f, 0.88f)
            }
            ExportPhase.ENCODING -> 0.94f
            ExportPhase.COMPLETE -> 1f
            ExportPhase.CANCELLED, ExportPhase.ERROR -> 0f
        }
}

/**
 * Pure-Kotlin export dimension, filename, size-estimation, and color-pipeline planner.
 */
object ExportPlanner {

    fun computeDimensionPlan(
        sourceWidth: Int,
        sourceHeight: Int,
        graph: EditGraph?,
        scaleMode: ExportScaleMode
    ): ExportDimensionPlan {
        val safeSrcW = sourceWidth.coerceAtLeast(1)
        val safeSrcH = sourceHeight.coerceAtLeast(1)
        val geomNode = graph?.nodes?.firstOrNull { it.kind == EditNodeKind.CROP_TRANSFORM && it.isEnabled }
        val (croppedW, croppedH) = if (geomNode != null) {
            val geom = GeometryTransformParams.fromNode(geomNode)
            GeometryTransformEngine.computeOutputDimensions(
                inputWidth = safeSrcW,
                inputHeight = safeSrcH,
                params = geom,
                applyCropWindow = true
            )
        } else {
            safeSrcW to safeSrcH
        }

        val aiNode = graph?.nodes?.firstOrNull { it.kind == EditNodeKind.AI_RESTORE && it.isEnabled }
        val aiScaleFactor = if (aiNode != null && aiNode.clampedOpacity > 0.001f) {
            AiRestorationParams.fromNode(aiNode).effectiveScaleFactor()
        } else {
            1
        }
        val croppedLongEdge = max(croppedW, croppedH)
        val (effectiveW, effectiveH, aiAppliedScale) = if (aiScaleFactor > 1 && croppedLongEdge > 0) {
            val maxUpscaledEdge = max(TiledAiInferenceEngine.MAX_UPSCALE_OUTPUT_EDGE_PX, croppedLongEdge)
            val targetLong = (croppedLongEdge.toLong() * aiScaleFactor.toLong())
                .coerceAtMost(maxUpscaledEdge.toLong())
                .toInt()
            val mult = targetLong.toDouble() / croppedLongEdge.toDouble()
            Triple(
                (croppedW * mult).roundToInt().coerceAtLeast(croppedW),
                (croppedH * mult).roundToInt().coerceAtLeast(croppedH),
                mult.toFloat()
            )
        } else {
            Triple(croppedW, croppedH, 1f)
        }

        val expandParams = CanvasExpandEngine.activeExpandParams(graph)
        val (expandedW, expandedH) = if (expandParams != null) {
            val expLayout = CanvasExpandEngine.computeExpandedSize(effectiveW, effectiveH, expandParams)
            expLayout.newW to expLayout.newH
        } else {
            effectiveW to effectiveH
        }

        val frameNode = graph?.nodes?.firstOrNull { it.kind == EditNodeKind.FRAME_BORDER && it.isEnabled }
        val (framedW, framedH) = if (frameNode != null && frameNode.clampedOpacity > 0.001f) {
            val frameParams = FrameBorderParams.fromNode(frameNode)
            FrameBorderLayoutEngine.computeOutputDimensions(
                photoWidth = expandedW,
                photoHeight = expandedH,
                params = frameParams
            )
        } else {
            expandedW to expandedH
        }

        val maxEdgeCap = scaleMode.maxLongEdgePx
        val longEdge = max(framedW, framedH)
        if (maxEdgeCap == null || longEdge <= maxEdgeCap) {
            return ExportDimensionPlan(
                sourceWidth = safeSrcW,
                sourceHeight = safeSrcH,
                croppedWidth = croppedW,
                croppedHeight = croppedH,
                outputWidth = framedW,
                outputHeight = framedH,
                scaleFactor = aiAppliedScale
            )
        }

        val scale = (maxEdgeCap.toDouble() / longEdge.toDouble()).coerceIn(0.01, 1.0)
        val outW = (framedW * scale).roundToInt().coerceAtLeast(16)
        val outH = (framedH * scale).roundToInt().coerceAtLeast(16)
        return ExportDimensionPlan(
            sourceWidth = safeSrcW,
            sourceHeight = safeSrcH,
            croppedWidth = croppedW,
            croppedHeight = croppedH,
            outputWidth = outW,
            outputHeight = outH,
            scaleFactor = (aiAppliedScale * scale.toFloat())
        )
    }

    fun computeDimensionPlan(
        sourceWidth: Int,
        sourceHeight: Int,
        graph: EditGraph?,
        options: ExportOptions
    ): ExportDimensionPlan {
        val tw = options.targetWidthPx
        val th = options.targetHeightPx
        val base = computeDimensionPlan(sourceWidth, sourceHeight, graph, options.scaleMode)
        if (tw != null && th != null && tw > 0 && th > 0) {
            val scale = min(
                tw.toFloat() / base.croppedWidth.coerceAtLeast(1).toFloat(),
                th.toFloat() / base.croppedHeight.coerceAtLeast(1).toFloat()
            )
            return base.copy(outputWidth = tw, outputHeight = th, scaleFactor = scale)
        }
        return base
    }

    fun buildExportColorTransform(
        inputProfile: InputColorProfile,
        options: ExportOptions
    ): ColorPipelineTransform {
        // androidx.heifwriter uses MediaMuxer without public ICC colr box embedding,
        // so HEIC exports honestly render in sRGB so colors match all viewers.
        val effectiveTarget = if (options.format == ExportFormat.HEIC) {
            DisplayColorTarget.SRGB_DISPLAY
        } else {
            options.colorProfile.displayColorTarget
        }
        return ColorSpaceManager.buildTransform(
            inputProfile = inputProfile,
            outputTarget = effectiveTarget,
            enableSceneToneMapping = true
        )
    }

    fun estimateOutputBytes(
        outputWidth: Int,
        outputHeight: Int,
        format: ExportFormat,
        quality: Int,
        tiffDeflateCompression: Boolean = true
    ): Long {
        val pixels = outputWidth.toLong().coerceAtLeast(1L) * outputHeight.toLong().coerceAtLeast(1L)
        val q = quality.coerceIn(ExportOptions.MIN_QUALITY, ExportOptions.MAX_QUALITY)
        val bpp = when (format) {
            ExportFormat.PNG -> 1.85
            ExportFormat.TIFF_16 -> if (tiffDeflateCompression) 4.2 else 6.0
            ExportFormat.JPEG -> {
                val t = (q - 40) / 60.0
                0.14 + 0.68 * t * t
            }
            ExportFormat.WEBP -> {
                val t = (q - 40) / 60.0
                if (q >= 100) 1.35 else (0.10 + 0.48 * t * t)
            }
            ExportFormat.HEIC -> {
                val t = (q - 40) / 60.0
                0.08 + 0.36 * t * t
            }
            ExportFormat.ULTRA_HDR_JPEG -> {
                val t = (q - 40) / 60.0
                (0.14 + 0.68 * t * t) * 1.18
            }
        }
        return (pixels * bpp).toLong().coerceAtLeast(4_096L)
    }

    fun formatEstimatedSize(bytes: Long): String {
        val safe = bytes.coerceAtLeast(0L)
        return when {
            safe >= 1024L * 1024L -> String.format(Locale.US, "~%.1f MB", safe / (1024.0 * 1024.0))
            else -> String.format(Locale.US, "~%d KB", (safe / 1024.0).roundToInt().coerceAtLeast(1))
        }
    }

    fun buildSuggestedFileName(
        sourceDisplayName: String,
        format: ExportFormat
    ): String = buildSuggestedFileName(
        sourceDisplayName = sourceDisplayName,
        options = ExportOptions(format = format)
    )

    fun buildSuggestedFileName(
        sourceDisplayName: String,
        options: ExportOptions,
        itemSequence: Int = options.namingConfig.sequenceStart,
        timestampMillis: Long = System.currentTimeMillis()
    ): String {
        val presetTag = ExportPresetProfile.fromStoredId(options.activePresetId)?.shortLabel
            ?: ExportPresetProfile.matchBuiltIn(options)?.shortLabel
        return ExportNamingEngine.resolveCollisionSafeFileName(
            sourceDisplayName = sourceDisplayName,
            config = options.namingConfig,
            format = options.format,
            existingNamesLower = null,
            presetShortTag = presetTag,
            itemSequence = itemSequence,
            timestampMillis = timestampMillis
        )
    }
}

/**
 * Pure-Kotlin coordinate mapper between EXIF-oriented image space (used across EditGraph) and
 * raw sensor coordinates (used by Android's `BitmapRegionDecoder`).
 */
object ExifRegionMapper {
    // Matches androidx.exifinterface.media.ExifInterface constants cleanly for JVM tests
    const val ORIENTATION_NORMAL = 1
    const val ORIENTATION_FLIP_HORIZONTAL = 2
    const val ORIENTATION_ROTATE_180 = 3
    const val ORIENTATION_FLIP_VERTICAL = 4
    const val ORIENTATION_TRANSPOSE = 5
    const val ORIENTATION_ROTATE_90 = 6
    const val ORIENTATION_TRANSVERSE = 7
    const val ORIENTATION_ROTATE_270 = 8

    fun orientedDimensions(rawWidth: Int, rawHeight: Int, exifOrientation: Int): Pair<Int, Int> {
        val w = rawWidth.coerceAtLeast(1)
        val h = rawHeight.coerceAtLeast(1)
        return when (exifOrientation) {
            ORIENTATION_TRANSPOSE,
            ORIENTATION_ROTATE_90,
            ORIENTATION_TRANSVERSE,
            ORIENTATION_ROTATE_270 -> h to w
            else -> w to h
        }
    }

    fun orientedRectToRawRect(
        orientedRect: PixelRect,
        rawWidth: Int,
        rawHeight: Int,
        exifOrientation: Int
    ): PixelRect {
        val rw = rawWidth.coerceAtLeast(1)
        val rh = rawHeight.coerceAtLeast(1)
        val (ow, oh) = orientedDimensions(rw, rh, exifOrientation)
        val ol = orientedRect.left.coerceIn(0, ow - 1)
        val ot = orientedRect.top.coerceIn(0, oh - 1)
        val or = orientedRect.right.coerceIn(ol + 1, ow)
        val ob = orientedRect.bottom.coerceIn(ot + 1, oh)

        val (rl, rt, rr, rb) = when (exifOrientation) {
            ORIENTATION_FLIP_HORIZONTAL -> listOf(rw - or, ot, rw - ol, ob)
            ORIENTATION_ROTATE_180 -> listOf(rw - or, rh - ob, rw - ol, rh - ot)
            ORIENTATION_FLIP_VERTICAL -> listOf(ol, rh - ob, or, rh - ot)
            ORIENTATION_TRANSPOSE -> listOf(ot, ol, ob, or)
            ORIENTATION_ROTATE_90 -> listOf(ot, rh - or, ob, rh - ol)
            ORIENTATION_TRANSVERSE -> listOf(rw - ob, rh - or, rw - ot, rh - ol)
            ORIENTATION_ROTATE_270 -> listOf(rw - ob, ol, rw - ot, or)
            else -> listOf(ol, ot, or, ob)
        }
        val cleanL = min(rl, rr).coerceIn(0, rw - 1)
        val cleanT = min(rt, rb).coerceIn(0, rh - 1)
        val cleanR = max(rl, rr).coerceIn(cleanL + 1, rw)
        val cleanB = max(rt, rb).coerceIn(cleanT + 1, rh)
        return PixelRect(cleanL, cleanT, cleanR, cleanB)
    }
}
