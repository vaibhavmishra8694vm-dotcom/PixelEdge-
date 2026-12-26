package com.example.ui.editor

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.EncodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.NotFoundException
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.ReaderException
import com.google.zxing.WriterException
import com.google.zxing.common.GlobalHistogramBinarizer
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Offline ZXing-based QR generator and photo decoder for shareable look codes.
 * Runs off the main thread and never requests camera or broad storage permissions.
 */
object LookQrCodec {

    /**
     * Upper character limit kept below ZXing's hard max so the rendered QR stays sparse
     * enough to scan reliably from a phone screen.
     */
    const val MAX_QR_CODE_CHARS = 1800

    private const val QR_QUIET_ZONE_MODULES = 4
    private const val DEFAULT_QR_SIZE_PX = 768
    private const val MAX_DECODE_DIMENSION_PX = 1600

    /**
     * Generates a crisp black-on-white QR [Bitmap] with a 4-module quiet zone, or returns `null`
     * if [code] is blank or too long for a reliably scannable QR code.
     */
    suspend fun generateQrBitmap(
        code: String,
        targetSizePx: Int = DEFAULT_QR_SIZE_PX
    ): Bitmap? = withContext(Dispatchers.Default) {
        if (code.isBlank() || code.length > MAX_QR_CODE_CHARS) {
            return@withContext null
        }

        val hints = mapOf(
            EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.L,
            EncodeHintType.MARGIN to QR_QUIET_ZONE_MODULES,
            EncodeHintType.CHARACTER_SET to "UTF-8"
        )

        val matrix = try {
            QRCodeWriter().encode(code, BarcodeFormat.QR_CODE, 0, 0, hints)
        } catch (_: WriterException) {
            return@withContext null
        } catch (_: IllegalArgumentException) {
            return@withContext null
        }

        val matrixWidth = matrix.width
        val matrixHeight = matrix.height
        val safeTarget = targetSizePx.coerceIn(256, 1280)
        val scale = (safeTarget / maxOf(matrixWidth, matrixHeight)).coerceAtLeast(1)
        val bitmapWidth = matrixWidth * scale
        val bitmapHeight = matrixHeight * scale

        val pixels = IntArray(bitmapWidth * bitmapHeight) { Color.WHITE }
        for (my in 0 until matrixHeight) {
            val destYStart = my * scale
            for (mx in 0 until matrixWidth) {
                if (!matrix[mx, my]) continue
                val destXStart = mx * scale
                for (sy in 0 until scale) {
                    val rowOffset = (destYStart + sy) * bitmapWidth + destXStart
                    for (sx in 0 until scale) {
                        pixels[rowOffset + sx] = Color.BLACK
                    }
                }
            }
        }

        Bitmap.createBitmap(bitmapWidth, bitmapHeight, Bitmap.Config.ARGB_8888).apply {
            setPixels(pixels, 0, bitmapWidth, 0, 0, bitmapWidth, bitmapHeight)
        }
    }

    /**
     * Decodes a QR code string from a photo selected via the system Photo Picker.
     * Images are downsampled before decoding and processed off the main thread.
     */
    suspend fun decodeQrFromPhotoUri(context: Context, uri: Uri): String? {
        val bitmap = withContext(Dispatchers.IO) {
            decodeDownsampledBitmap(context, uri, MAX_DECODE_DIMENSION_PX)
        } ?: return null

        return try {
            withContext(Dispatchers.Default) {
                decodeQrFromBitmap(bitmap)
            }
        } finally {
            bitmap.recycle()
        }
    }

    private fun decodeDownsampledBitmap(
        context: Context,
        uri: Uri,
        maxDimensionPx: Int
    ): Bitmap? {
        val resolver = context.contentResolver
        val boundsOptions = BitmapFactory.Options().apply {
            inJustDecodeBounds = true
        }
        try {
            resolver.openInputStream(uri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, boundsOptions)
            } ?: return null
        } catch (_: Exception) {
            return null
        }

        if (boundsOptions.outWidth <= 0 || boundsOptions.outHeight <= 0) {
            return null
        }

        val decodeOptions = BitmapFactory.Options().apply {
            inSampleSize = computeInSampleSize(
                boundsOptions.outWidth,
                boundsOptions.outHeight,
                maxDimensionPx
            )
            inPreferredConfig = Bitmap.Config.ARGB_8888
            inScaled = false
        }

        return try {
            resolver.openInputStream(uri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, decodeOptions)
            }
        } catch (_: Exception) {
            null
        } catch (_: OutOfMemoryError) {
            null
        }
    }

    private fun computeInSampleSize(width: Int, height: Int, maxDimensionPx: Int): Int {
        var sampleSize = 1
        var longest = maxOf(width, height)
        while (longest / sampleSize > maxDimensionPx) {
            sampleSize *= 2
        }
        return sampleSize.coerceAtLeast(1)
    }

    private fun decodeQrFromBitmap(bitmap: Bitmap): String? {
        val width = bitmap.width
        val height = bitmap.height
        if (width <= 0 || height <= 0) return null

        val pixels = IntArray(width * height)
        bitmap.getPixels(pixels, 0, width, 0, 0, width, height)

        val source = RGBLuminanceSource(width, height, pixels)
        val hints = mapOf(
            DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE),
            DecodeHintType.TRY_HARDER to true,
            DecodeHintType.CHARACTER_SET to "UTF-8"
        )
        val reader = MultiFormatReader()

        return try {
            reader.decode(BinaryBitmap(HybridBinarizer(source)), hints).text
        } catch (_: NotFoundException) {
            try {
                reader.reset()
                reader.decode(BinaryBitmap(GlobalHistogramBinarizer(source)), hints).text
            } catch (_: ReaderException) {
                null
            }
        } catch (_: ReaderException) {
            null
        }
    }
}
