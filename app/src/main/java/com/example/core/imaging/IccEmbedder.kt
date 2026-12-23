package com.example.core.imaging

import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32
import java.util.zip.Deflater

/**
 * Result of embedding an ICC color profile into an encoded image container.
 */
data class IccEmbedResult(
    val bytes: ByteArray,
    val embedded: Boolean,
    val fallbackNote: String? = null
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is IccEmbedResult) return false
        return embedded == other.embedded &&
            fallbackNote == other.fallbackNote &&
            bytes.contentEquals(other.bytes)
    }

    override fun hashCode(): Int {
        var r = bytes.contentHashCode()
        r = 31 * r + embedded.hashCode()
        r = 31 * r + (fallbackNote?.hashCode() ?: 0)
        return r
    }
}

/**
 * Pure-Kotlin ICC color profile embedder for JPEG, PNG, and WebP containers.
 *
 * Reuses [IccProfileBuilder] so embedded profiles match PixelEdge's rendered pixel space
 * (`sRGB IEC61966-2.1` or `Display P3`). TIFF 16-bit embeds ICC directly via tag `34675`
 * inside `Tiff16Writer`.
 *
 * Format rules:
 * - **JPEG:** APP2 (`0xFFE2`) segments with `ICC_PROFILE\0` signature, 1-based sequence & total
 *   chunk count, max 65,519 bytes of ICC payload per segment. Placed after APP0/APP1 markers.
 * - **PNG:** `iCCP` chunk (`"ICC Profile\0"`, compression method `0`, zlib-deflated ICC payload,
 *   CRC32) placed right after `IHDR`, plus optional `cICP` chunk matching primaries & sRGB TRC.
 *   Replaces any conflicting `iCCP`, `sRGB`, `gAMA`, `cHRM`, or `cICP` chunks.
 * - **WebP:** `ICCP` chunk inside RIFF/`VP8X` container with ICC flag bit `0x20` set, even-byte
 *   RIFF padding, and updated RIFF payload size. Upgrades simple `VP8 `/`VP8L` containers to
 *   `VP8X` when canvas dimensions can be parsed; otherwise returns `embedded = false`.
 */
object IccEmbedder {

    const val JPEG_APP2_ICC_CHUNK_MAX_BYTES = 65_519
    private val JPEG_ICC_HEADER = "ICC_PROFILE\u0000".toByteArray(Charsets.US_ASCII)
    private val PNG_SIGNATURE = byteArrayOf(
        0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A
    )
    private val PNG_ICC_NAME = "ICC Profile\u0000".toByteArray(Charsets.ISO_8859_1)

    // WebP VP8X flag bits (byte 0 of the 10-byte VP8X payload)
    const val WEBP_VP8X_FLAG_ICCP = 0x20
    const val WEBP_VP8X_FLAG_ALPHA = 0x10
    const val WEBP_VP8X_FLAG_EXIF = 0x08
    const val WEBP_VP8X_FLAG_XMP = 0x04

    fun embedInFile(
        file: File,
        format: ExportFormat,
        colorTarget: DisplayColorTarget,
        includePngCicp: Boolean = true
    ): IccEmbedResult {
        if (format == ExportFormat.TIFF_16) {
            return IccEmbedResult(ByteArray(0), embedded = true)
        }
        if (format == ExportFormat.HEIC) {
            return IccEmbedResult(
                ByteArray(0),
                embedded = false,
                fallbackNote = "HEIC via androidx.heifwriter outputs sRGB without a custom ICC colr box."
            )
        }
        val original = file.readBytes()
        val icc = IccProfileBuilder.forColorTarget(colorTarget)
        val result = when (format) {
            ExportFormat.JPEG -> embedInJpeg(original, icc)
            ExportFormat.PNG -> embedInPng(
                pngBytes = original,
                iccProfile = icc,
                colorTarget = if (includePngCicp) colorTarget else null
            )
            ExportFormat.WEBP -> embedInWebp(original, icc)
            ExportFormat.TIFF_16 -> IccEmbedResult(original, embedded = true)
            ExportFormat.HEIC -> IccEmbedResult(original, embedded = false)
            ExportFormat.ULTRA_HDR_JPEG -> embedInJpeg(original, icc)
        }
        if (result.embedded && result.bytes !== original) {
            file.writeBytes(result.bytes)
        }
        return result
    }

    fun embedInJpeg(jpegBytes: ByteArray, iccProfile: ByteArray): IccEmbedResult {
        if (jpegBytes.size < 4 || jpegBytes[0] != 0xFF.toByte() || jpegBytes[1] != 0xD8.toByte()) {
            return IccEmbedResult(jpegBytes, embedded = false, fallbackNote = "Invalid JPEG header")
        }
        if (iccProfile.isEmpty()) {
            return IccEmbedResult(jpegBytes, embedded = false, fallbackNote = "Empty ICC profile")
        }

        val chunkCount = ((iccProfile.size + JPEG_APP2_ICC_CHUNK_MAX_BYTES - 1) / JPEG_APP2_ICC_CHUNK_MAX_BYTES)
        if (chunkCount > 255) {
            return IccEmbedResult(jpegBytes, embedded = false, fallbackNote = "ICC profile too large for JPEG APP2")
        }

        val out = ByteArrayOutputStream(jpegBytes.size + iccProfile.size + chunkCount * 20)
        // SOI marker
        out.write(0xFF)
        out.write(0xD8)

        val headSegments = ByteArrayOutputStream(256)
        val tailSegments = ByteArrayOutputStream(jpegBytes.size)
        var pos = 2
        var reachedEntropy = false

        while (pos < jpegBytes.size) {
            if (jpegBytes[pos] != 0xFF.toByte()) {
                tailSegments.write(jpegBytes, pos, jpegBytes.size - pos)
                reachedEntropy = true
                break
            }
            // Skip fill bytes 0xFF
            var markerPos = pos
            while (markerPos < jpegBytes.size && jpegBytes[markerPos] == 0xFF.toByte()) {
                markerPos++
            }
            if (markerPos >= jpegBytes.size) {
                tailSegments.write(jpegBytes, pos, jpegBytes.size - pos)
                break
            }
            val marker = jpegBytes[markerPos].toInt() and 0xFF
            // Standalone markers (TEM, RST0..7, SOI, EOI)
            if (marker == 0x01 || marker in 0xD0..0xD9) {
                if (marker == 0xD9) {
                    tailSegments.write(jpegBytes, pos, jpegBytes.size - pos)
                    break
                }
                tailSegments.write(jpegBytes, pos, markerPos + 1 - pos)
                pos = markerPos + 1
                continue
            }
            if (markerPos + 2 >= jpegBytes.size) {
                tailSegments.write(jpegBytes, pos, jpegBytes.size - pos)
                break
            }
            val segLen = ((jpegBytes[markerPos + 1].toInt() and 0xFF) shl 8) or
                (jpegBytes[markerPos + 2].toInt() and 0xFF)
            val segEnd = markerPos + 1 + segLen
            if (segLen < 2 || segEnd > jpegBytes.size) {
                tailSegments.write(jpegBytes, pos, jpegBytes.size - pos)
                break
            }

            // SOS starts compressed image scan; copy remainder verbatim
            if (marker == 0xDA) {
                tailSegments.write(jpegBytes, pos, jpegBytes.size - pos)
                reachedEntropy = true
                break
            }

            // Drop existing ICC_PROFILE APP2 segments to avoid duplicates
            if (marker == 0xE2 && isJpegIccSegment(jpegBytes, markerPos + 3, segEnd)) {
                pos = segEnd
                continue
            }

            // Keep APP0 (JFIF) and APP1 (EXIF/XMP) before our APP2 ICC segments
            if (!reachedEntropy && tailSegments.size() == 0 && (marker == 0xE0 || marker == 0xE1)) {
                headSegments.write(jpegBytes, pos, segEnd - pos)
            } else {
                tailSegments.write(jpegBytes, pos, segEnd - pos)
            }
            pos = segEnd
        }

        headSegments.writeTo(out)
        writeJpegIccSegments(out, iccProfile, chunkCount)
        tailSegments.writeTo(out)
        return IccEmbedResult(out.toByteArray(), embedded = true)
    }

    private fun isJpegIccSegment(bytes: ByteArray, payloadStart: Int, segEnd: Int): Boolean {
        if (segEnd - payloadStart < JPEG_ICC_HEADER.size + 2) return false
        for (i in JPEG_ICC_HEADER.indices) {
            if (bytes[payloadStart + i] != JPEG_ICC_HEADER[i]) return false
        }
        return true
    }

    private fun writeJpegIccSegments(out: ByteArrayOutputStream, icc: ByteArray, chunkCount: Int) {
        for (chunkIdx in 0 until chunkCount) {
            val offset = chunkIdx * JPEG_APP2_ICC_CHUNK_MAX_BYTES
            val len = minOf(JPEG_APP2_ICC_CHUNK_MAX_BYTES, icc.size - offset)
            val segmentLength = 2 + JPEG_ICC_HEADER.size + 2 + len
            out.write(0xFF)
            out.write(0xE2)
            out.write((segmentLength ushr 8) and 0xFF)
            out.write(segmentLength and 0xFF)
            out.write(JPEG_ICC_HEADER)
            out.write(chunkIdx + 1) // 1-based sequence number
            out.write(chunkCount)   // total chunk count
            out.write(icc, offset, len)
        }
    }

    fun embedInPng(
        pngBytes: ByteArray,
        iccProfile: ByteArray,
        colorTarget: DisplayColorTarget? = null
    ): IccEmbedResult {
        if (pngBytes.size < 8 || !pngBytes.copyOfRange(0, 8).contentEquals(PNG_SIGNATURE)) {
            return IccEmbedResult(pngBytes, embedded = false, fallbackNote = "Invalid PNG signature")
        }
        if (iccProfile.isEmpty()) {
            return IccEmbedResult(pngBytes, embedded = false, fallbackNote = "Empty ICC profile")
        }

        val compressed = zlibCompress(iccProfile)
        val iccpData = ByteArrayOutputStream(PNG_ICC_NAME.size + 1 + compressed.size).apply {
            write(PNG_ICC_NAME)
            write(0) // compression method 0 = deflate/zlib
            write(compressed)
        }.toByteArray()

        val cicpData = colorTarget?.let { target ->
            // CICP: [colourPrimaries, transferCharacteristics, matrixCoefficients=0 (RGB), videoFullRange=1]
            val primaries = when (target) {
                DisplayColorTarget.SRGB_DISPLAY -> 1     // BT.709 / sRGB
                DisplayColorTarget.DISPLAY_P3_WIDE -> 12 // SMPTE RP 432-2 (Display P3)
            }
            byteArrayOf(primaries.toByte(), 13, 0, 1) // 13 = IEC 61966-2-1 sRGB TRC
        }

        val out = ByteArrayOutputStream(pngBytes.size + iccpData.size + 32)
        out.write(PNG_SIGNATURE)

        var pos = 8
        var inserted = false
        while (pos + 12 <= pngBytes.size) {
            val length = readInt32BE(pngBytes, pos)
            if (length < 0 || pos + 12L + length.toLong() > pngBytes.size.toLong()) {
                return IccEmbedResult(pngBytes, embedded = false, fallbackNote = "Malformed PNG chunk")
            }
            val typeStr = String(pngBytes, pos + 4, 4, Charsets.US_ASCII)
            val chunkTotalLen = 12 + length

            // Replace conflicting color-space chunks so decoders honor our ICC profile
            if (typeStr == "iCCP" || typeStr == "sRGB" || typeStr == "gAMA" || typeStr == "cHRM" || typeStr == "cICP") {
                pos += chunkTotalLen
                continue
            }

            out.write(pngBytes, pos, chunkTotalLen)
            pos += chunkTotalLen

            if (typeStr == "IHDR" && !inserted) {
                writePngChunk(out, "iCCP", iccpData)
                if (cicpData != null) {
                    writePngChunk(out, "cICP", cicpData)
                }
                inserted = true
            }
            if (typeStr == "IEND") {
                break
            }
        }

        if (!inserted) {
            return IccEmbedResult(pngBytes, embedded = false, fallbackNote = "PNG missing IHDR chunk")
        }
        return IccEmbedResult(out.toByteArray(), embedded = true)
    }

    private fun writePngChunk(out: ByteArrayOutputStream, type: String, data: ByteArray) {
        require(type.length == 4)
        val typeBytes = type.toByteArray(Charsets.US_ASCII)
        val crc = CRC32()
        crc.update(typeBytes)
        crc.update(data)
        val crcValue = crc.value.toInt()

        writeInt32BE(out, data.size)
        out.write(typeBytes)
        out.write(data)
        writeInt32BE(out, crcValue)
    }

    private data class RiffChunk(val fourCc: String, val payload: ByteArray)

    fun embedInWebp(webpBytes: ByteArray, iccProfile: ByteArray): IccEmbedResult {
        if (webpBytes.size < 12 ||
            String(webpBytes, 0, 4, Charsets.US_ASCII) != "RIFF" ||
            String(webpBytes, 8, 4, Charsets.US_ASCII) != "WEBP"
        ) {
            return IccEmbedResult(webpBytes, embedded = false, fallbackNote = "Invalid WebP RIFF header")
        }
        if (iccProfile.isEmpty()) {
            return IccEmbedResult(webpBytes, embedded = false, fallbackNote = "Empty ICC profile")
        }

        val chunks = mutableListOf<RiffChunk>()
        var pos = 12
        while (pos + 8 <= webpBytes.size) {
            val fourCc = String(webpBytes, pos, 4, Charsets.US_ASCII)
            val size = readInt32LE(webpBytes, pos + 4)
            if (size < 0 || pos + 8L + size.toLong() > webpBytes.size.toLong()) {
                return IccEmbedResult(webpBytes, embedded = false, fallbackNote = "Malformed WebP chunk")
            }
            if (fourCc != "ICCP") {
                chunks += RiffChunk(fourCc, webpBytes.copyOfRange(pos + 8, pos + 8 + size))
            }
            pos += 8 + size + (size and 1)
        }

        val existingVp8xIdx = chunks.indexOfFirst { it.fourCc == "VP8X" }
        val vp8xChunk: RiffChunk
        val otherChunks: List<RiffChunk>
        if (existingVp8xIdx >= 0) {
            val raw = chunks[existingVp8xIdx].payload.copyOf()
            if (raw.size < 10) {
                return IccEmbedResult(webpBytes, embedded = false, fallbackNote = "Invalid WebP VP8X size")
            }
            raw[0] = (raw[0].toInt() or WEBP_VP8X_FLAG_ICCP).toByte()
            vp8xChunk = RiffChunk("VP8X", raw)
            otherChunks = chunks.filterIndexed { index, _ -> index != existingVp8xIdx }
        } else {
            val dims = parseWebpCanvasDimensions(chunks)
                ?: return IccEmbedResult(
                    webpBytes,
                    embedded = false,
                    fallbackNote = "WebP container could not be upgraded to VP8X for ICC profile"
                )
            val (w, h, hasAlpha) = dims
            var flags = WEBP_VP8X_FLAG_ICCP
            if (hasAlpha || chunks.any { it.fourCc == "ALPH" }) flags = flags or WEBP_VP8X_FLAG_ALPHA
            if (chunks.any { it.fourCc == "EXIF" }) flags = flags or WEBP_VP8X_FLAG_EXIF
            if (chunks.any { it.fourCc == "XMP " }) flags = flags or WEBP_VP8X_FLAG_XMP
            val vp8x = ByteArray(10)
            vp8x[0] = flags.toByte()
            // 24-bit LE canvas width - 1 and height - 1
            val wm1 = (w - 1).coerceIn(0, 0xFFFFFF)
            val hm1 = (h - 1).coerceIn(0, 0xFFFFFF)
            vp8x[4] = (wm1 and 0xFF).toByte()
            vp8x[5] = ((wm1 ushr 8) and 0xFF).toByte()
            vp8x[6] = ((wm1 ushr 16) and 0xFF).toByte()
            vp8x[7] = (hm1 and 0xFF).toByte()
            vp8x[8] = ((hm1 ushr 8) and 0xFF).toByte()
            vp8x[9] = ((hm1 ushr 16) and 0xFF).toByte()
            vp8xChunk = RiffChunk("VP8X", vp8x)
            otherChunks = chunks
        }

        val ordered = buildList {
            add(vp8xChunk)
            add(RiffChunk("ICCP", iccProfile))
            addAll(otherChunks)
        }

        val payloadBuf = ByteArrayOutputStream(webpBytes.size + iccProfile.size + 32)
        payloadBuf.write("WEBP".toByteArray(Charsets.US_ASCII))
        for (chunk in ordered) {
            payloadBuf.write(chunk.fourCc.toByteArray(Charsets.US_ASCII))
            writeInt32LE(payloadBuf, chunk.payload.size)
            payloadBuf.write(chunk.payload)
            if ((chunk.payload.size and 1) == 1) {
                payloadBuf.write(0)
            }
        }
        val body = payloadBuf.toByteArray()
        val out = ByteArrayOutputStream(8 + body.size)
        out.write("RIFF".toByteArray(Charsets.US_ASCII))
        writeInt32LE(out, body.size)
        out.write(body)
        return IccEmbedResult(out.toByteArray(), embedded = true)
    }

    private data class WebpDims(val width: Int, val height: Int, val hasAlpha: Boolean)

    private fun parseWebpCanvasDimensions(chunks: List<RiffChunk>): WebpDims? {
        for (c in chunks) {
            val tag = c.fourCc
            val p = c.payload
            if (tag == "VP8 " && p.size >= 10) {
                val isKeyFrame = (p[0].toInt() and 1) == 0
                val hasSync = (p[3].toInt() and 0xFF) == 0x9D &&
                    (p[4].toInt() and 0xFF) == 0x01 &&
                    (p[5].toInt() and 0xFF) == 0x2A
                if (isKeyFrame && hasSync) {
                    val w = ((p[6].toInt() and 0xFF) or ((p[7].toInt() and 0xFF) shl 8)) and 0x3FFF
                    val h = ((p[8].toInt() and 0xFF) or ((p[9].toInt() and 0xFF) shl 8)) and 0x3FFF
                    if (w > 0 && h > 0) return WebpDims(w, h, hasAlpha = false)
                }
            } else if (tag == "VP8L" && p.size >= 5) {
                if ((p[0].toInt() and 0xFF) == 0x2F) {
                    val bits = readInt32LE(p, 1)
                    val w = (bits and 0x3FFF) + 1
                    val h = ((bits ushr 14) and 0x3FFF) + 1
                    val hasAlpha = ((bits ushr 28) and 1) != 0
                    if (w > 0 && h > 0) return WebpDims(w, h, hasAlpha = hasAlpha)
                }
            }
        }
        return null
    }

    private fun zlibCompress(input: ByteArray): ByteArray {
        val deflater = Deflater(Deflater.DEFAULT_COMPRESSION)
        deflater.setInput(input)
        deflater.finish()
        val out = ByteArrayOutputStream(input.size / 2 + 64)
        val buffer = ByteArray(4096)
        while (!deflater.finished()) {
            val count = deflater.deflate(buffer)
            if (count > 0) out.write(buffer, 0, count)
        }
        deflater.end()
        return out.toByteArray()
    }

    private fun readInt32BE(bytes: ByteArray, offset: Int): Int =
        ByteBuffer.wrap(bytes, offset, 4).order(ByteOrder.BIG_ENDIAN).int

    private fun readInt32LE(bytes: ByteArray, offset: Int): Int =
        ByteBuffer.wrap(bytes, offset, 4).order(ByteOrder.LITTLE_ENDIAN).int

    private fun writeInt32BE(out: ByteArrayOutputStream, value: Int) {
        out.write((value ushr 24) and 0xFF)
        out.write((value ushr 16) and 0xFF)
        out.write((value ushr 8) and 0xFF)
        out.write(value and 0xFF)
    }

    private fun writeInt32LE(out: ByteArrayOutputStream, value: Int) {
        out.write(value and 0xFF)
        out.write((value ushr 8) and 0xFF)
        out.write((value ushr 16) and 0xFF)
        out.write((value ushr 24) and 0xFF)
    }
}
