package com.example.core.imaging

import android.graphics.Bitmap
import android.net.Uri
import com.example.core.common.AppResult
import com.example.domain.model.ImageFormat

enum class BitDepth(val label: String, val bitsPerChannel: Int) {
    BIT_8("8-bit / ch", 8),
    BIT_10("10-bit / ch", 10),
    BIT_12("12-bit RAW", 12),
    BIT_14("14-bit RAW", 14),
    BIT_16_FLOAT("16-bit FP16", 16)
}

data class ColorSpaceDescriptor(
    val name: String,
    val isWideGamut: Boolean,
    val transferFunction: String
)

data class ImageMetadataDescriptor(
    val width: Int,
    val height: Int,
    val format: ImageFormat,
    val bitDepth: BitDepth,
    val colorSpace: ColorSpaceDescriptor,
    val decodedWidth: Int,
    val decodedHeight: Int,
    val isSubsampledForPreview: Boolean
)

data class DecodedPreviewImage(
    val bitmap: Bitmap,
    val descriptor: ImageMetadataDescriptor
)

interface ImageDecoderContract {
    suspend fun decodePreview(
        uri: Uri,
        maxTextureDimension: Int,
        lowMemoryMode: Boolean
    ): AppResult<DecodedPreviewImage>
}
