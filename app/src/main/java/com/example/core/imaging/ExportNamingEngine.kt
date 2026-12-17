package com.example.core.imaging

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class ExportNamingTemplate(
    val id: String,
    val shortLabel: String,
    val description: String
) {
    ORIGINAL_SUFFIX(
        id = "orig_suffix",
        shortLabel = "Name + Suffix",
        description = "Original photo name followed by suffix"
    ),
    PREFIX_ORIGINAL(
        id = "prefix_orig",
        shortLabel = "Prefix + Name",
        description = "Custom prefix before original photo name"
    ),
    PREFIX_DATE_SEQUENCE(
        id = "prefix_date_seq",
        shortLabel = "Date + Seq",
        description = "Prefix, capture/export timestamp, and sequence"
    ),
    ORIGINAL_DATE_PRESET(
        id = "orig_date_preset",
        shortLabel = "Name + Date + Preset",
        description = "Original name with compact date and active preset tag"
    );

    companion object {
        fun fromStoredId(raw: String?): ExportNamingTemplate =
            entries.firstOrNull {
                it.id.equals(raw, ignoreCase = true) || it.name.equals(raw, ignoreCase = true)
            } ?: ORIGINAL_SUFFIX
    }
}

data class ExportNamingConfig(
    val template: ExportNamingTemplate = ExportNamingTemplate.ORIGINAL_SUFFIX,
    val prefix: String = "",
    val suffix: String = DEFAULT_SUFFIX,
    val includeSequence: Boolean = false,
    val sequenceStart: Int = 1,
    val zeroPadDigits: Int = 3,
    val outputSubfolder: String = DEFAULT_SUBFOLDER
) {
    fun mediaStoreRelativePath(): String = "Pictures/${ExportNamingEngine.sanitizeSubfolder(outputSubfolder)}"

    fun sanitized(): ExportNamingConfig = copy(
        prefix = ExportNamingEngine.sanitizeAffinityToken(prefix, maxLength = 24),
        suffix = ExportNamingEngine.sanitizeAffinityToken(suffix, maxLength = 24),
        sequenceStart = sequenceStart.coerceIn(1, 99_999),
        zeroPadDigits = zeroPadDigits.coerceIn(2, 5),
        outputSubfolder = ExportNamingEngine.sanitizeSubfolder(outputSubfolder)
    )

    companion object {
        const val DEFAULT_SUFFIX = "_PixelEdge"
        const val DEFAULT_SUBFOLDER = "PixelEdge"
        val SUBFOLDER_PRESETS = listOf(
            "PixelEdge",
            "PixelEdge/Exports",
            "PixelEdge/Social",
            "PixelEdge/Archival"
        )
    }
}

/**
 * Pure-Kotlin, 100% offline export file naming, invalid-character sanitization, subfolder
 * path hardening, and collision-safe filename generator.
 */
object ExportNamingEngine {

    private val INVALID_FILE_CHARS = Regex("""[\\/:*?"<>|\u0000-\u001F]""")
    private val MULTI_UNDERSCORES = Regex("""_+""")
    private val MULTI_WHITESPACE = Regex("""\s+""")

    fun sanitizeAffinityToken(raw: String?, maxLength: Int = 24): String {
        if (raw.isNullOrBlank()) return ""
        val cleaned = raw
            .replace("..", "")
            .replace(INVALID_FILE_CHARS, "_")
            .replace(MULTI_WHITESPACE, "_")
            .replace(MULTI_UNDERSCORES, "_")
            .trim('.', ' ')
        return cleaned.take(maxLength)
    }

    fun sanitizeFileStem(raw: String?, fallback: String = "PixelEdge_Photo", maxLength: Int = 64): String {
        val noExt = raw.orEmpty().substringBeforeLast('.')
        val cleaned = noExt
            .replace("..", "_")
            .replace(INVALID_FILE_CHARS, "_")
            .replace(MULTI_WHITESPACE, "_")
            .replace(MULTI_UNDERSCORES, "_")
            .trim('_', '.', '-', ' ')
        return cleaned.ifBlank { fallback }.take(maxLength)
    }

    fun sanitizeSubfolder(raw: String?): String {
        if (raw.isNullOrBlank()) return ExportNamingConfig.DEFAULT_SUBFOLDER
        val segments = raw
            .replace('\\', '/')
            .split('/')
            .mapNotNull { seg ->
                val clean = seg
                    .replace("..", "")
                    .replace(INVALID_FILE_CHARS, "")
                    .replace(MULTI_WHITESPACE, " ")
                    .trim('.', ' ', '_')
                if (clean.isBlank() || clean == "." || clean == "..") null
                else clean.take(28)
            }
            .take(2)
        return if (segments.isEmpty()) {
            ExportNamingConfig.DEFAULT_SUBFOLDER
        } else {
            segments.joinToString("/")
        }
    }

    fun formatDateToken(timestampMillis: Long): String =
        SimpleDateFormat("yyyyMMdd", Locale.US).format(Date(timestampMillis))

    fun formatTimestampToken(timestampMillis: Long): String =
        SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date(timestampMillis))

    fun formatSequenceToken(sequenceNumber: Int, zeroPadDigits: Int = 3): String {
        val safeSeq = sequenceNumber.coerceAtLeast(1)
        val width = zeroPadDigits.coerceIn(2, 5)
        return safeSeq.toString().padStart(width, '0')
    }

    fun buildBaseName(
        sourceDisplayName: String,
        config: ExportNamingConfig,
        presetShortTag: String? = null,
        itemSequence: Int = config.sequenceStart,
        timestampMillis: Long = System.currentTimeMillis()
    ): String {
        val clean = config.sanitized()
        val stem = sanitizeFileStem(sourceDisplayName, fallback = "PixelEdge_Photo", maxLength = 42)
        val prefixPart = clean.prefix
            .trim('_')
            .let { if (it.isNotEmpty()) "${it}_" else "" }
        val suffixPart = clean.suffix
            .let { s ->
                when {
                    s.isBlank() -> ""
                    s.startsWith("_") || s.startsWith("-") -> s
                    else -> "_$s"
                }
            }
        val seqToken = if (clean.includeSequence || clean.template == ExportNamingTemplate.PREFIX_DATE_SEQUENCE) {
            "_${formatSequenceToken(itemSequence, clean.zeroPadDigits)}"
        } else {
            ""
        }

        val rawBase = when (clean.template) {
            ExportNamingTemplate.ORIGINAL_SUFFIX -> {
                val stemWithoutDupSuffix = if (suffixPart.isNotEmpty() && stem.endsWith(suffixPart, ignoreCase = true)) {
                    stem
                } else {
                    "$stem$suffixPart"
                }
                "$prefixPart$stemWithoutDupSuffix$seqToken"
            }
            ExportNamingTemplate.PREFIX_ORIGINAL -> {
                val effectivePrefix = if (prefixPart.isNotEmpty()) prefixPart else "Studio_"
                "$effectivePrefix$stem$seqToken$suffixPart"
            }
            ExportNamingTemplate.PREFIX_DATE_SEQUENCE -> {
                val effectivePrefix = if (prefixPart.isNotEmpty()) prefixPart else "PixelEdge_"
                val ts = formatTimestampToken(timestampMillis)
                "$effectivePrefix${ts}_${formatSequenceToken(itemSequence, clean.zeroPadDigits)}"
            }
            ExportNamingTemplate.ORIGINAL_DATE_PRESET -> {
                val date = formatDateToken(timestampMillis)
                val tag = sanitizeAffinityToken(presetShortTag ?: "Studio", maxLength = 14)
                    .trim('_')
                    .ifBlank { "Studio" }
                "$prefixPart${stem}_${date}_$tag$seqToken"
            }
        }

        val safeBase = rawBase
            .replace(INVALID_FILE_CHARS, "_")
            .replace(MULTI_UNDERSCORES, "_")
            .trim('_', '.', ' ')
            .ifBlank { "PixelEdge_Photo" }
            .take(80)
        return safeBase
    }

    fun resolveCollisionSafeFileName(
        sourceDisplayName: String,
        config: ExportNamingConfig,
        format: ExportFormat,
        existingNamesLower: MutableSet<String>? = null,
        presetShortTag: String? = null,
        itemSequence: Int = config.sequenceStart,
        timestampMillis: Long = System.currentTimeMillis()
    ): String {
        val base = buildBaseName(
            sourceDisplayName = sourceDisplayName,
            config = config,
            presetShortTag = presetShortTag,
            itemSequence = itemSequence,
            timestampMillis = timestampMillis
        )
        val ext = format.extension
        val initialCandidate = "$base.$ext"
        if (existingNamesLower == null) {
            return initialCandidate
        }

        if (initialCandidate.lowercase(Locale.US) !in existingNamesLower) {
            existingNamesLower += initialCandidate.lowercase(Locale.US)
            return initialCandidate
        }

        var counter = 2
        while (counter < 10_000) {
            val numbered = "${base}_$counter.$ext"
            val key = numbered.lowercase(Locale.US)
            if (key !in existingNamesLower) {
                existingNamesLower += key
                return numbered
            }
            counter++
        }
        val fallback = "${base}_${System.currentTimeMillis()}.$ext"
        existingNamesLower += fallback.lowercase(Locale.US)
        return fallback
    }
}
