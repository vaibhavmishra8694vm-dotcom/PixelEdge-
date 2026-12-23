package com.example.core.imaging

import android.media.MediaCodecList
import android.media.MediaFormat
import android.os.Build

/**
 * Runtime capability snapshot describing whether this device can encode HEIC still images
 * using Android's platform `MediaMuxer` / `MediaCodec` stack via `androidx.heifwriter`.
 */
data class HeicCapability(
    val supported: Boolean,
    val hasHardwareHeicEncoder: Boolean = false,
    val hasHevcEncoder: Boolean = false,
    val encoderName: String? = null,
    val maxWidthPx: Int = 0,
    val maxHeightPx: Int = 0,
    val unsupportedReason: String? = null
) {
    /**
     * With HEIF grid tiling enabled, typical encoders handle up to 16,383 px per side even
     * when a single codec frame is capped at 4K/8K. Return a conservative honest cap.
     */
    val effectiveMaxLongEdgePx: Int
        get() = when {
            !supported -> 0
            hasHardwareHeicEncoder && maxWidthPx > 0 -> maxOf(maxWidthPx, maxHeightPx).coerceAtLeast(DEFAULT_GRID_MAX_EDGE_PX)
            maxWidthPx > 0 -> maxOf(maxWidthPx, maxHeightPx).coerceAtLeast(DEFAULT_GRID_MAX_EDGE_PX)
            else -> DEFAULT_GRID_MAX_EDGE_PX
        }

    companion object {
        const val MIN_HEIC_API = Build.VERSION_CODES.Q // API 29 (androidx.heifwriter:1.2.0 minSdk)
        const val DEFAULT_GRID_MAX_EDGE_PX = 8192

        fun detect(): HeicCapability {
            val sdkInt = Build.VERSION.SDK_INT
            if (sdkInt < MIN_HEIC_API) {
                return evaluate(
                    sdkInt = sdkInt,
                    hasHeicImageEncoder = false,
                    hasHevcVideoEncoder = false,
                    encoderName = null,
                    maxWidthPx = 0,
                    maxHeightPx = 0
                )
            }
            return runCatching {
                val codecList = MediaCodecList(MediaCodecList.REGULAR_CODECS)
                var bestHeicName: String? = null
                var bestHeicMaxW = 0
                var bestHeicMaxH = 0
                var bestHevcName: String? = null
                var bestHevcMaxW = 0
                var bestHevcMaxH = 0

                for (info in codecList.codecInfos) {
                    if (!info.isEncoder) continue
                    for (type in info.supportedTypes) {
                        if (type.equals(MediaFormat.MIMETYPE_IMAGE_ANDROID_HEIC, ignoreCase = true)) {
                            val caps = runCatching { info.getCapabilitiesForType(type) }.getOrNull()
                            val vid = caps?.videoCapabilities
                            val w = vid?.supportedWidths?.upper ?: 0
                            val h = vid?.supportedHeights?.upper ?: 0
                            if (bestHeicName == null || w * h > bestHeicMaxW * bestHeicMaxH) {
                                bestHeicName = info.name
                                bestHeicMaxW = w
                                bestHeicMaxH = h
                            }
                        } else if (type.equals(MediaFormat.MIMETYPE_VIDEO_HEVC, ignoreCase = true)) {
                            val caps = runCatching { info.getCapabilitiesForType(type) }.getOrNull()
                            val vid = caps?.videoCapabilities
                            val w = vid?.supportedWidths?.upper ?: 0
                            val h = vid?.supportedHeights?.upper ?: 0
                            if (bestHevcName == null || w * h > bestHevcMaxW * bestHevcMaxH) {
                                bestHevcName = info.name
                                bestHevcMaxW = w
                                bestHevcMaxH = h
                            }
                        }
                    }
                }

                evaluate(
                    sdkInt = sdkInt,
                    hasHeicImageEncoder = bestHeicName != null,
                    hasHevcVideoEncoder = bestHevcName != null,
                    encoderName = bestHeicName ?: bestHevcName,
                    maxWidthPx = if (bestHeicName != null) bestHeicMaxW else bestHevcMaxW,
                    maxHeightPx = if (bestHeicName != null) bestHeicMaxH else bestHevcMaxH
                )
            }.getOrElse {
                evaluate(
                    sdkInt = sdkInt,
                    hasHeicImageEncoder = false,
                    hasHevcVideoEncoder = false,
                    encoderName = null,
                    maxWidthPx = 0,
                    maxHeightPx = 0
                )
            }
        }

        fun evaluate(
            sdkInt: Int,
            hasHeicImageEncoder: Boolean,
            hasHevcVideoEncoder: Boolean,
            encoderName: String?,
            maxWidthPx: Int,
            maxHeightPx: Int
        ): HeicCapability = when {
            sdkInt < MIN_HEIC_API -> HeicCapability(
                supported = false,
                unsupportedReason = "HEIC export requires Android 10 (API 29) or newer."
            )
            !hasHeicImageEncoder && !hasHevcVideoEncoder -> HeicCapability(
                supported = false,
                unsupportedReason = "This device does not provide an HEVC/HEIC hardware or system encoder."
            )
            else -> HeicCapability(
                supported = true,
                hasHardwareHeicEncoder = hasHeicImageEncoder,
                hasHevcEncoder = hasHevcVideoEncoder,
                encoderName = encoderName,
                maxWidthPx = maxWidthPx,
                maxHeightPx = maxHeightPx,
                unsupportedReason = null
            )
        }
    }
}

/**
 * Pure-Kotlin helper describing AVIF export availability without NDK/native codecs.
 */
object AvifExportCapability {
    fun statusSummary(sdkInt: Int): String = if (sdkInt < 34) {
        "AVIF export is unavailable on this Android version without bundling a native libavif encoder."
    } else {
        "AVIF encoding is not enabled in this build (requires a device AV1 still-image encoder or native libavif)."
    }

    const val IS_AVAILABLE_IN_BUILD = false
}
