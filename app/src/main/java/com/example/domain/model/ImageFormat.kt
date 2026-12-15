package com.example.domain.model

import com.example.core.common.UriFileHelper
import java.util.Locale

enum class ImageFormat(
    val badgeLabel: String?,
    val displayLabel: String,
    val isRaw: Boolean,
    val canonicalMimeType: String?
) {
    JPEG(badgeLabel = null, displayLabel = "JPEG", isRaw = false, canonicalMimeType = "image/jpeg"),
    PNG(badgeLabel = "PNG", displayLabel = "PNG", isRaw = false, canonicalMimeType = "image/png"),
    WEBP(badgeLabel = "WEBP", displayLabel = "WebP", isRaw = false, canonicalMimeType = "image/webp"),
    HEIC(badgeLabel = "HEIC", displayLabel = "HEIC / HEIF", isRaw = false, canonicalMimeType = "image/heic"),
    DNG(badgeLabel = "DNG", displayLabel = "Adobe DNG RAW", isRaw = true, canonicalMimeType = "image/x-adobe-dng"),
    ARW(badgeLabel = "RAW", displayLabel = "Sony ARW", isRaw = true, canonicalMimeType = "image/x-sony-arw"),
    CR2(badgeLabel = "RAW", displayLabel = "Canon CR2", isRaw = true, canonicalMimeType = "image/x-canon-cr2"),
    CR3(badgeLabel = "RAW", displayLabel = "Canon CR3", isRaw = true, canonicalMimeType = "image/x-canon-cr3"),
    NEF(badgeLabel = "RAW", displayLabel = "Nikon NEF", isRaw = true, canonicalMimeType = "image/x-nikon-nef"),
    ORF(badgeLabel = "RAW", displayLabel = "Olympus ORF", isRaw = true, canonicalMimeType = "image/x-olympus-orf"),
    RAF(badgeLabel = "RAW", displayLabel = "Fujifilm RAF", isRaw = true, canonicalMimeType = "image/x-fuji-raf"),
    RW2(badgeLabel = "RAW", displayLabel = "Panasonic RW2", isRaw = true, canonicalMimeType = "image/x-panasonic-rw2"),
    UNKNOWN(badgeLabel = null, displayLabel = "Image", isRaw = false, canonicalMimeType = null);

    companion object {
        val ALL_RAW_EXTENSIONS = setOf("dng", "arw", "cr2", "cr3", "nef", "orf", "raf", "rw2")

        fun detect(mimeType: String?, fileName: String?): ImageFormat {
            val ext = UriFileHelper.extractExtension(fileName)
            fromExtension(ext)?.let { return it }

            val normalizedMime = mimeType?.trim()?.lowercase(Locale.ROOT) ?: return UNKNOWN
            return when {
                normalizedMime.contains("dng") -> DNG
                normalizedMime.contains("arw") || normalizedMime.contains("sony") -> ARW
                normalizedMime.contains("cr3") -> CR3
                normalizedMime.contains("cr2") || normalizedMime.contains("canon") -> CR2
                normalizedMime.contains("nef") || normalizedMime.contains("nikon") -> NEF
                normalizedMime.contains("orf") || normalizedMime.contains("olympus") -> ORF
                normalizedMime.contains("raf") || normalizedMime.contains("fuji") -> RAF
                normalizedMime.contains("rw2") || normalizedMime.contains("panasonic") -> RW2
                normalizedMime == "image/heic" || normalizedMime == "image/heif" ||
                    normalizedMime == "image/heic-sequence" || normalizedMime == "image/heif-sequence" -> HEIC
                normalizedMime == "image/webp" -> WEBP
                normalizedMime == "image/png" -> PNG
                normalizedMime == "image/jpeg" || normalizedMime == "image/jpg" -> JPEG
                else -> UNKNOWN
            }
        }

        private fun fromExtension(ext: String): ImageFormat? = when (ext) {
            "jpg", "jpeg", "jpe" -> JPEG
            "png" -> PNG
            "webp" -> WEBP
            "heic", "heif", "hif" -> HEIC
            "dng" -> DNG
            "arw" -> ARW
            "cr2" -> CR2
            "cr3" -> CR3
            "nef" -> NEF
            "orf" -> ORF
            "raf" -> RAF
            "rw2" -> RW2
            else -> null
        }
    }
}
