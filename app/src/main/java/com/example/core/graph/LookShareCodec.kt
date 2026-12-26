package com.example.core.graph

import com.example.core.common.AppResult
import com.example.core.imaging.LookPackCategory
import com.example.core.imaging.StudioLookPreset
import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.zip.CRC32
import java.util.zip.DataFormatException
import java.util.zip.Deflater
import java.util.zip.Inflater

/**
 * Distinct, user-facing failure categories when decoding a shared look code.
 */
enum class LookShareError {
    NOT_A_LOOK,
    NEWER_VERSION,
    CORRUPT_OR_TRUNCATED,
    INVALID_PRESET
}

/**
 * Successfully decoded look share payload, carrying both the parsed [preset] and the
 * verified uncompressed [json] so callers can pass it through the repository's standard
 * import validation path.
 */
data class DecodedLookShare(
    val preset: StudioLookPreset,
    val json: String
)

sealed interface LookShareDecodeResult {
    data class Success(val data: DecodedLookShare) : LookShareDecodeResult
    data class Failure(val error: LookShareError, val detail: String) : LookShareDecodeResult
}

/**
 * Pure-Kotlin codec for offline shareable look codes.
 *
 * Binary format:
 *   `"PXE1:" + base64url_no_padding(deflate(compactPresetJsonUtf8) + crc32BigEndian4Bytes(compactPresetJsonUtf8))`
 *
 * - Tolerates codes pasted inside chat messages and wrapped across line breaks.
 * - Strictly caps decompressed size at [MAX_DECOMPRESSED_BYTES] (256 KB) to guard against
 *   malformed or malicious payloads.
 * - Never performs partial imports: CRC32, JSON syntax, version, and preset schema must
 *   all pass before returning [LookShareDecodeResult.Success].
 */
object LookShareCodec {

    const val HEADER_PREFIX = "PXE1:"
    const val CURRENT_CODE_VERSION = 1
    const val MAX_DECOMPRESSED_BYTES = 256 * 1024

    private const val CRC_BYTE_LENGTH = 4
    private const val IO_BUFFER_BYTES = 4096

    private val HEADER_REGEX = Regex("PXE([0-9]+):")

    fun encode(preset: StudioLookPreset): String {
        val shareablePreset = preset.copy(
            isBuiltIn = false,
            category = LookPackCategory.CUSTOM
        )
        val json = StudioLookCodec.encode(shareablePreset, pretty = false)
        val rawBytes = json.toByteArray(Charsets.UTF_8)
        require(rawBytes.size <= MAX_DECOMPRESSED_BYTES) {
            "Preset JSON exceeds maximum share size of $MAX_DECOMPRESSED_BYTES bytes."
        }

        val compressed = deflate(rawBytes)
        val crcValue = computeCrc32(rawBytes)

        val payload = ByteArray(compressed.size + CRC_BYTE_LENGTH)
        System.arraycopy(compressed, 0, payload, 0, compressed.size)
        writeUInt32BE(payload, compressed.size, crcValue)

        return HEADER_PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(payload)
    }

    fun decode(raw: String): LookShareDecodeResult {
        if (raw.isBlank()) {
            return LookShareDecodeResult.Failure(
                LookShareError.NOT_A_LOOK,
                "Input is empty."
            )
        }

        val matches = HEADER_REGEX.findAll(raw).toList()
        if (matches.isEmpty()) {
            return LookShareDecodeResult.Failure(
                LookShareError.NOT_A_LOOK,
                "No PXE1: look code found."
            )
        }

        val supportedMatches = matches.filter { it.groupValues[1].toIntOrNull() == CURRENT_CODE_VERSION }
        if (supportedMatches.isEmpty()) {
            val versions = matches.mapNotNull { it.groupValues[1].toIntOrNull() }
            val maxFound = versions.maxOrNull()
            return if (maxFound != null && maxFound > CURRENT_CODE_VERSION) {
                LookShareDecodeResult.Failure(
                    LookShareError.NEWER_VERSION,
                    "Look code version PXE$maxFound is newer than supported PXE$CURRENT_CODE_VERSION."
                )
            } else {
                LookShareDecodeResult.Failure(
                    LookShareError.NOT_A_LOOK,
                    "Unsupported look code prefix."
                )
            }
        }

        var lastFailure: LookShareDecodeResult.Failure? = null
        for (match in supportedMatches) {
            val candidates = extractTokenCandidates(raw, match.range.last + 1)
            if (candidates.isEmpty()) {
                lastFailure = LookShareDecodeResult.Failure(
                    LookShareError.CORRUPT_OR_TRUNCATED,
                    "Look code payload is missing."
                )
                continue
            }

            // Try longest wrapped token first; fall back to shorter line-bounded segments so
            // trailing chat lines like "PXE1:...\nEnjoy!" still decode cleanly.
            for (token in candidates) {
                when (val result = decodeTokenPayload(token)) {
                    is LookShareDecodeResult.Success -> return result
                    is LookShareDecodeResult.Failure -> {
                        if (result.error != LookShareError.CORRUPT_OR_TRUNCATED) {
                            return result
                        }
                        lastFailure = result
                    }
                }
            }
        }

        return lastFailure ?: LookShareDecodeResult.Failure(
            LookShareError.CORRUPT_OR_TRUNCATED,
            "Look code is cut off or corrupted."
        )
    }

    /**
     * Quick check used for clipboard prefill (exact `"PXE1:"` marker presence).
     */
    fun containsLookCodePrefix(text: String?): Boolean =
        text != null && text.contains(HEADER_PREFIX)

    private fun decodeTokenPayload(token: String): LookShareDecodeResult {
        val payload = try {
            Base64.getUrlDecoder().decode(token)
        } catch (_: IllegalArgumentException) {
            return LookShareDecodeResult.Failure(
                LookShareError.CORRUPT_OR_TRUNCATED,
                "Invalid base64url encoding."
            )
        }

        if (payload.size <= CRC_BYTE_LENGTH) {
            return LookShareDecodeResult.Failure(
                LookShareError.CORRUPT_OR_TRUNCATED,
                "Look code payload is truncated."
            )
        }

        val compressedLength = payload.size - CRC_BYTE_LENGTH
        val expectedCrc = readUInt32BE(payload, compressedLength)

        val uncompressed = inflateBounded(payload, compressedLength, MAX_DECOMPRESSED_BYTES)
            ?: return LookShareDecodeResult.Failure(
                LookShareError.CORRUPT_OR_TRUNCATED,
                "Look code could not be decompressed or exceeded ${MAX_DECOMPRESSED_BYTES / 1024} KB."
            )

        val actualCrc = computeCrc32(uncompressed)
        if (actualCrc != expectedCrc) {
            return LookShareDecodeResult.Failure(
                LookShareError.CORRUPT_OR_TRUNCATED,
                "Look code checksum mismatch."
            )
        }

        val json = uncompressed.toString(Charsets.UTF_8)
        return classifyAndDecodeJson(json)
    }

    private fun classifyAndDecodeJson(json: String): LookShareDecodeResult {
        if (json.isBlank()) {
            return LookShareDecodeResult.Failure(
                LookShareError.CORRUPT_OR_TRUNCATED,
                "Decoded JSON is empty."
            )
        }

        val root = try {
            JsonParser(json).parseRoot() as? Map<*, *>
        } catch (t: Throwable) {
            return LookShareDecodeResult.Failure(
                LookShareError.CORRUPT_OR_TRUNCATED,
                "Decoded JSON syntax error: ${t.message ?: "parse error"}"
            )
        } ?: return LookShareDecodeResult.Failure(
            LookShareError.CORRUPT_OR_TRUNCATED,
            "Decoded JSON root is not an object."
        )

        val format = root["format"] as? String
        if (format != StudioLookCodec.FORMAT_TAG) {
            return LookShareDecodeResult.Failure(
                LookShareError.NOT_A_LOOK,
                "Decoded data is not a PixelEdge look."
            )
        }

        val version = (root["version"] as? Number)?.toInt()
            ?: return LookShareDecodeResult.Failure(
                LookShareError.INVALID_PRESET,
                "Look preset is missing schema version."
            )
        if (version > StudioLookCodec.CURRENT_VERSION) {
            return LookShareDecodeResult.Failure(
                LookShareError.NEWER_VERSION,
                "Look format v$version requires a newer version of PixelEdge."
            )
        }
        if (version < StudioLookCodec.MIN_SUPPORTED_VERSION) {
            return LookShareDecodeResult.Failure(
                LookShareError.INVALID_PRESET,
                "Unsupported look format version v$version."
            )
        }

        val minAppSchema = (root["minAppSchemaVersion"] as? Number)?.toInt()
        if (minAppSchema != null && minAppSchema > EditGraph.CURRENT_SCHEMA_VERSION) {
            return LookShareDecodeResult.Failure(
                LookShareError.NEWER_VERSION,
                "Look requires EditGraph schema v$minAppSchema (this app supports v${EditGraph.CURRENT_SCHEMA_VERSION})."
            )
        }

        return when (val decoded = StudioLookCodec.decodeFromMap(root, requireFormatHeader = true)) {
            is AppResult.Success -> LookShareDecodeResult.Success(
                DecodedLookShare(
                    preset = decoded.data,
                    json = json
                )
            )
            is AppResult.Error -> LookShareDecodeResult.Failure(
                LookShareError.INVALID_PRESET,
                decoded.message
            )
            AppResult.Loading -> LookShareDecodeResult.Failure(
                LookShareError.INVALID_PRESET,
                "Unexpected loading state."
            )
        }
    }

    /**
     * Extracts base64url segments immediately following `"PXE1:"`.
     * Tolerates line breaks (`\r`, `\n`) between wrapped lines while stopping at spaces,
     * blank lines, or punctuation. Returns candidate joined tokens from longest to shortest.
     */
    private fun extractTokenCandidates(raw: String, startIndex: Int): List<String> {
        var i = startIndex
        // Allow optional line break right after "PXE1:"
        while (i < raw.length && (raw[i] == '\r' || raw[i] == '\n')) {
            i++
        }

        val segments = ArrayList<String>()
        while (i < raw.length) {
            val segStart = i
            while (i < raw.length && isBase64UrlChar(raw[i])) {
                i++
            }
            if (i == segStart) {
                break
            }
            segments.add(raw.substring(segStart, i))

            // Continue only across a single line break (not a blank line or space).
            var j = i
            var sawLineBreak = false
            var lineBreakCount = 0
            while (j < raw.length && (raw[j] == '\r' || raw[j] == '\n')) {
                if (raw[j] == '\n') lineBreakCount++
                sawLineBreak = true
                j++
            }
            if (!sawLineBreak || lineBreakCount > 1) {
                break
            }
            // Skip horizontal indentation on wrapped continuation line if present.
            while (j < raw.length && (raw[j] == ' ' || raw[j] == '\t')) {
                j++
            }
            if (j < raw.length && isBase64UrlChar(raw[j])) {
                i = j
            } else {
                break
            }
        }

        if (segments.isEmpty()) return emptyList()

        val candidates = ArrayList<String>(segments.size)
        for (endCount in segments.size downTo 1) {
            val sb = StringBuilder()
            for (k in 0 until endCount) {
                sb.append(segments[k])
            }
            candidates.add(sb.toString())
        }
        return candidates
    }

    private fun isBase64UrlChar(c: Char): Boolean =
        (c in 'A'..'Z') || (c in 'a'..'z') || (c in '0'..'9') || c == '-' || c == '_'

    private fun deflate(input: ByteArray): ByteArray {
        val deflater = Deflater(Deflater.BEST_COMPRESSION)
        return try {
            deflater.setInput(input)
            deflater.finish()
            val out = ByteArrayOutputStream(input.size.coerceAtLeast(64))
            val buffer = ByteArray(IO_BUFFER_BYTES)
            while (!deflater.finished()) {
                val count = deflater.deflate(buffer)
                if (count > 0) {
                    out.write(buffer, 0, count)
                } else if (deflater.needsInput()) {
                    break
                }
            }
            out.toByteArray()
        } finally {
            deflater.end()
        }
    }

    private fun inflateBounded(
        payload: ByteArray,
        compressedLength: Int,
        maxBytes: Int
    ): ByteArray? {
        val inflater = Inflater(false)
        return try {
            inflater.setInput(payload, 0, compressedLength)
            val out = ByteArrayOutputStream(minOf(compressedLength * 4, maxBytes).coerceAtLeast(64))
            val buffer = ByteArray(IO_BUFFER_BYTES)
            var total = 0
            while (!inflater.finished()) {
                val count = inflater.inflate(buffer)
                if (count == 0) {
                    if (inflater.needsInput() || inflater.needsDictionary()) {
                        return null
                    }
                    continue
                }
                total += count
                if (total > maxBytes) {
                    return null
                }
                out.write(buffer, 0, count)
            }
            if (inflater.remaining != 0) {
                return null
            }
            out.toByteArray()
        } catch (_: DataFormatException) {
            null
        } finally {
            inflater.end()
        }
    }

    private fun computeCrc32(bytes: ByteArray): Long {
        val crc = CRC32()
        crc.update(bytes)
        return crc.value and 0xFFFFFFFFL
    }

    private fun writeUInt32BE(target: ByteArray, offset: Int, value: Long) {
        target[offset] = ((value ushr 24) and 0xFFL).toByte()
        target[offset + 1] = ((value ushr 16) and 0xFFL).toByte()
        target[offset + 2] = ((value ushr 8) and 0xFFL).toByte()
        target[offset + 3] = (value and 0xFFL).toByte()
    }

    private fun readUInt32BE(source: ByteArray, offset: Int): Long {
        val b0 = source[offset].toLong() and 0xFFL
        val b1 = source[offset + 1].toLong() and 0xFFL
        val b2 = source[offset + 2].toLong() and 0xFFL
        val b3 = source[offset + 3].toLong() and 0xFFL
        return (b0 shl 24) or (b1 shl 16) or (b2 shl 8) or b3
    }
}
