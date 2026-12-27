package com.example.core.imaging

import android.graphics.Bitmap
import android.os.Build
import androidx.heifwriter.HeifWriter
import java.io.File
import java.util.concurrent.TimeoutException

/**
 * Encodes an sRGB upright [Bitmap] to a `.heic` file using `androidx.heifwriter:heifwriter:1.2.0`
 * in `INPUT_MODE_BITMAP` with grid tiling enabled for high-resolution photos.
 *
 * Note on color profile honesty: `androidx.heifwriter` writes through Android's `MediaMuxer`
 * (`MUXER_OUTPUT_HEIF`), which does not expose a public API for embedding custom ICC `colr`
 * boxes. Callers should render or convert HEIC bitmaps to sRGB and inform the user honestly.
 */
object HeicEncoder {

    private const val ENCODE_TIMEOUT_MS = 20_000L
    const val MAX_HEIF_DIMENSION_PX = 16_383

    fun alignEvenDimensions(width: Int, height: Int): Pair<Int, Int> {
        val w = (width and 1.inv()).coerceAtLeast(2)
        val h = (height and 1.inv()).coerceAtLeast(2)
        return w to h
    }

    internal fun needsPaddingForEvenDimensions(
        srcWidth: Int,
        srcHeight: Int,
        targetWidth: Int,
        targetHeight: Int
    ): Boolean = targetWidth > srcWidth || targetHeight > srcHeight

    /**
     * Extracts the raw APP1 EXIF payload starting with `"Exif\0\0"` (without JPEG marker or length)
     * from a JPEG byte array, suitable for passing directly to [HeifWriter.addExifData].
     */
    fun extractJpegApp1ExifPayload(jpegBytes: ByteArray): ByteArray? {
        if (jpegBytes.size < 4 || jpegBytes[0] != 0xFF.toByte() || jpegBytes[1] != 0xD8.toByte()) {
            return null
        }
        val exifHeader = "Exif\u0000\u0000".toByteArray(Charsets.US_ASCII)
        var pos = 2
        while (pos + 4 <= jpegBytes.size) {
            if (jpegBytes[pos] != 0xFF.toByte()) return null
            val marker = jpegBytes[pos + 1].toInt() and 0xFF
            if (marker == 0xDA || marker == 0xD9) return null
            val segLen = ((jpegBytes[pos + 2].toInt() and 0xFF) shl 8) or
                (jpegBytes[pos + 3].toInt() and 0xFF)
            val payloadStart = pos + 4
            val segEnd = pos + 2 + segLen
            if (segLen < 2 || segEnd > jpegBytes.size) return null
            if (marker == 0xE1 && segEnd - payloadStart >= exifHeader.size + 8) {
                val matches = exifHeader.indices.all { jpegBytes[payloadStart + it] == exifHeader[it] }
                if (matches) {
                    return jpegBytes.copyOfRange(payloadStart, segEnd)
                }
            }
            pos = segEnd
        }
        return null
    }

    fun encodeBitmapToFile(
        bitmap: Bitmap,
        outputFile: File,
        quality: Int,
        exifPayload: ByteArray? = null,
        capability: HeicCapability = HeicCapability.detect()
    ) {
        if (Build.VERSION.SDK_INT < HeicCapability.MIN_HEIC_API || !capability.supported) {
            throw IllegalStateException(
                capability.unsupportedReason ?: "HEIC export is not supported on this device."
            )
        }
        if (bitmap.width <= 0 || bitmap.height <= 0) {
            throw IllegalArgumentException("Cannot encode empty bitmap (${bitmap.width}×${bitmap.height}) as HEIC.")
        }
        val (evenW, evenH) = alignEvenDimensions(bitmap.width, bitmap.height)
        val maxEdge = maxOf(evenW, evenH)
        if (maxEdge > MAX_HEIF_DIMENSION_PX || maxEdge > capability.effectiveMaxLongEdgePx) {
            val limit = minOf(MAX_HEIF_DIMENSION_PX, capability.effectiveMaxLongEdgePx)
            throw IllegalArgumentException(
                "Photo (${evenW}×${evenH}) exceeds this device's HEIC encoder limit ($limit px long edge). Choose 4K or 2K scale."
            )
        }

        val inputBitmap = if (needsPaddingForEvenDimensions(bitmap.width, bitmap.height, evenW, evenH)) {
            Bitmap.createBitmap(evenW, evenH, Bitmap.Config.ARGB_8888).also { padded ->
                val canvas = android.graphics.Canvas(padded)
                val destRect = android.graphics.Rect(0, 0, evenW, evenH)
                val srcRect = android.graphics.Rect(0, 0, bitmap.width, bitmap.height)
                canvas.drawBitmap(bitmap, srcRect, destRect, null)
            }
        } else if (evenW != bitmap.width || evenH != bitmap.height) {
            Bitmap.createBitmap(bitmap, 0, 0, evenW, evenH)
        } else {
            bitmap
        }
        val ownsInputBitmap = inputBitmap !== bitmap
        try {
            val safeQuality = quality.coerceIn(ExportOptions.MIN_QUALITY, ExportOptions.MAX_QUALITY)
            Api29HeicBridge.encode(
                bitmap = inputBitmap,
                outputFile = outputFile,
                quality = safeQuality,
                exifPayload = exifPayload,
                timeoutMs = ENCODE_TIMEOUT_MS
            )
        } catch (te: TimeoutException) {
            runCatching { outputFile.delete() }
            throw IllegalStateException("HEIC encoder timed out. Try a smaller resolution or JPEG/WebP.", te)
        } catch (t: Throwable) {
            runCatching { outputFile.delete() }
            throw t
        } finally {
            if (ownsInputBitmap) {
                runCatching { inputBitmap.recycle() }
            }
        }
    }

    @androidx.annotation.RequiresApi(Build.VERSION_CODES.Q)
    private object Api29HeicBridge {
        fun encode(
            bitmap: Bitmap,
            outputFile: File,
            quality: Int,
            exifPayload: ByteArray?,
            timeoutMs: Long
        ) {
            var writer: HeifWriter? = null
            try {
                writer = HeifWriter.Builder(
                    outputFile.absolutePath,
                    bitmap.width,
                    bitmap.height,
                    HeifWriter.INPUT_MODE_BITMAP
                )
                    .setQuality(quality)
                    .setGridEnabled(true)
                    .setRotation(0)
                    .build()

                writer.start()
                if (exifPayload != null && exifPayload.size >= 14) {
                    writer.addExifData(0, exifPayload, 0, exifPayload.size)
                }
                writer.addBitmap(bitmap)
                writer.stop(timeoutMs)
            } finally {
                runCatching { writer?.close() }
            }
        }
    }
}
