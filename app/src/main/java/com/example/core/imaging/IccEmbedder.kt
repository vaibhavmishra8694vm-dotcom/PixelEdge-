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

    private const val STREAM_BUFFER_BYTES = 16 * 1024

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
        val icc = IccProfileBuilder.forColorTarget(colorTarget)
        if (icc.isEmpty()) {
            return IccEmbedResult(ByteArray(0), embedded = false, fallbackNote = "Empty ICC profile")
        }
        val parentDir = file.parentFile ?: file.absoluteFile.parentFile
        val tempFile = File.createTempFile("pixeledge_icc_", ".tmp", parentDir)
        var embedded = false
        var fallbackNote: String? = null
        try {
            val streamResult = when (format) {
                ExportFormat.JPEG, ExportFormat.ULTRA_HDR_JPEG ->
                    embedJpegFileToTemp(file, tempFile, icc)
                ExportFormat.PNG ->
                    embedPngFileToTemp(
                        source = file,
                        dest = tempFile,
                        iccProfile = icc,
                        colorTarget = if (includePngCicp) colorTarget else null
                    )
                ExportFormat.WEBP ->
                    embedWebpFileToTemp(file, tempFile, icc)
                ExportFormat.TIFF_16 -> IccStreamResult(embedded = true)
                ExportFormat.HEIC -> IccStreamResult(embedded = false)
            }
            embedded = streamResult.embedded
            fallbackNote = streamResult.fallbackNote
            if (embedded) {
                replaceFileAtomically(tempFile, file)
            }
            return IccEmbedResult(ByteArray(0), embedded = embedded, fallbackNote = fallbackNote)
        } finally {
            if (tempFile.exists()) {
                runCatching { tempFile.delete() }
            }
        }
    }

    private data class IccStreamResult(val embedded: Boolean, val fallbackNote: String? = null)

    private fun replaceFileAtomically(tempFile: File, targetFile: File) {
        if (tempFile.renameTo(targetFile)) return
        try {
            java.nio.file.Files.move(
                tempFile.toPath(),
                targetFile.toPath(),
                java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                java.nio.file.StandardCopyOption.ATOMIC_MOVE
            )
            return
        } catch (_: java.nio.file.AtomicMoveNotSupportedException) {
            // Fall through to standard REPLACE_EXISTING move
        } catch (_: Throwable) {
            // Fall through to standard REPLACE_EXISTING move
        }
        java.nio.file.Files.move(
            tempFile.toPath(),
            targetFile.toPath(),
            java.nio.file.StandardCopyOption.REPLACE_EXISTING
        )
    }

    private fun embedJpegFileToTemp(source: File, dest: File, iccProfile: ByteArray): IccStreamResult {
        val chunkCount = ((iccProfile.size + JPEG_APP2_ICC_CHUNK_MAX_BYTES - 1) / JPEG_APP2_ICC_CHUNK_MAX_BYTES)
        if (chunkCount > 255) {
            return IccStreamResult(embedded = false, fallbackNote = "ICC profile too large for JPEG APP2")
        }
        java.io.BufferedInputStream(java.io.FileInputStream(source), STREAM_BUFFER_BYTES).use { input ->
            java.io.BufferedOutputStream(java.io.FileOutputStream(dest), STREAM_BUFFER_BYTES).use { out ->
                val soi = ByteArray(2)
                if (!readExact(input, soi, 2) || soi[0] != 0xFF.toByte() || soi[1] != 0xD8.toByte()) {
                    return IccStreamResult(embedded = false, fallbackNote = "Invalid JPEG header")
                }
                out.write(soi)
                val copyBuf = ByteArray(STREAM_BUFFER_BYTES)
                val sigBuf = ByteArray(JPEG_ICC_HEADER.size)
                var iccInserted = false

                fun ensureIccWritten() {
                    if (!iccInserted) {
                        writeJpegIccSegments(out, iccProfile, chunkCount)
                        iccInserted = true
                    }
                }

                while (true) {
                    val b = input.read()
                    if (b < 0) break
                    if (b != 0xFF) {
                        ensureIccWritten()
                        out.write(b)
                        copyRemaining(input, out, copyBuf)
                        break
                    }
                    var fillCount = 1
                    var marker = input.read()
                    while (marker == 0xFF) {
                        fillCount++
                        marker = input.read()
                    }
                    if (marker < 0) {
                        repeat(fillCount) { out.write(0xFF) }
                        break
                    }
                    // Standalone markers (TEM, RST0..7, SOI, EOI)
                    if (marker == 0x01 || marker in 0xD0..0xD9) {
                        ensureIccWritten()
                        repeat(fillCount) { out.write(0xFF) }
                        out.write(marker)
                        if (marker == 0xD9) {
                            copyRemaining(input, out, copyBuf)
                            break
                        }
                        continue
                    }
                    val lenHi = input.read()
                    val lenLo = input.read()
                    if (lenHi < 0 || lenLo < 0) {
                        ensureIccWritten()
                        repeat(fillCount) { out.write(0xFF) }
                        out.write(marker)
                        if (lenHi >= 0) out.write(lenHi)
                        break
                    }
                    val segLen = (lenHi shl 8) or lenLo
                    if (segLen < 2) {
                        ensureIccWritten()
                        repeat(fillCount) { out.write(0xFF) }
                        out.write(marker)
                        out.write(lenHi)
                        out.write(lenLo)
                        copyRemaining(input, out, copyBuf)
                        break
                    }
                    val payloadLen = segLen - 2
                    // SOS starts compressed entropy data; emit ICC before SOS and copy remainder verbatim
                    if (marker == 0xDA) {
                        ensureIccWritten()
                        repeat(fillCount) { out.write(0xFF) }
                        out.write(marker)
                        out.write(lenHi)
                        out.write(lenLo)
                        copyExact(input, out, payloadLen.toLong(), copyBuf)
                        copyRemaining(input, out, copyBuf)
                        break
                    }
                    // Drop existing ICC_PROFILE APP2 segments to avoid duplicates
                    if (marker == 0xE2 && payloadLen >= JPEG_ICC_HEADER.size + 2) {
                        val hasSig = readExact(input, sigBuf, JPEG_ICC_HEADER.size)
                        if (hasSig && sigBuf.contentEquals(JPEG_ICC_HEADER)) {
                            skipFully(input, (payloadLen - JPEG_ICC_HEADER.size).toLong())
                            continue
                        }
                        ensureIccWritten()
                        repeat(fillCount) { out.write(0xFF) }
                        out.write(marker)
                        out.write(lenHi)
                        out.write(lenLo)
                        if (hasSig) {
                            out.write(sigBuf)
                            copyExact(input, out, (payloadLen - JPEG_ICC_HEADER.size).toLong(), copyBuf)
                        }
                        continue
                    }
                    // Keep APP0 (JFIF) and APP1 (EXIF/XMP) before our APP2 ICC segments
                    if (!iccInserted && (marker == 0xE0 || marker == 0xE1)) {
                        repeat(fillCount) { out.write(0xFF) }
                        out.write(marker)
                        out.write(lenHi)
                        out.write(lenLo)
                        copyExact(input, out, payloadLen.toLong(), copyBuf)
                        continue
                    }
                    ensureIccWritten()
                    repeat(fillCount) { out.write(0xFF) }
                    out.write(marker)
                    out.write(lenHi)
                    out.write(lenLo)
                    copyExact(input, out, payloadLen.toLong(), copyBuf)
                }
                ensureIccWritten()
                out.flush()
            }
        }
        return IccStreamResult(embedded = true)
    }

    private fun embedPngFileToTemp(
        source: File,
        dest: File,
        iccProfile: ByteArray,
        colorTarget: DisplayColorTarget?
    ): IccStreamResult {
        val compressed = zlibCompress(iccProfile)
        val iccpData = ByteArrayOutputStream(PNG_ICC_NAME.size + 1 + compressed.size).apply {
            write(PNG_ICC_NAME)
            write(0)
            write(compressed)
        }.toByteArray()
        val cicpData = colorTarget?.let { target ->
            val primaries = when (target) {
                DisplayColorTarget.SRGB_DISPLAY -> 1
                DisplayColorTarget.DISPLAY_P3_WIDE -> 12
            }
            byteArrayOf(primaries.toByte(), 13, 0, 1)
        }
        java.io.BufferedInputStream(java.io.FileInputStream(source), STREAM_BUFFER_BYTES).use { input ->
            java.io.BufferedOutputStream(java.io.FileOutputStream(dest), STREAM_BUFFER_BYTES).use { out ->
                val sig = ByteArray(8)
                if (!readExact(input, sig, 8) || !sig.contentEquals(PNG_SIGNATURE)) {
                    return IccStreamResult(embedded = false, fallbackNote = "Invalid PNG signature")
                }
                out.write(sig)
                val hdr = ByteArray(8)
                val crcBuf = ByteArray(4)
                val copyBuf = ByteArray(STREAM_BUFFER_BYTES)
                var inserted = false

                while (true) {
                    val first = input.read()
                    if (first < 0) break
                    hdr[0] = first.toByte()
                    if (!readExact(input, hdr, 7, offset = 1)) {
                        return IccStreamResult(embedded = false, fallbackNote = "Malformed PNG chunk")
                    }
                    val length = readInt32BE(hdr, 0)
                    if (length < 0) {
                        return IccStreamResult(embedded = false, fallbackNote = "Malformed PNG chunk")
                    }
                    val typeStr = String(hdr, 4, 4, Charsets.US_ASCII)
                    if (typeStr == "iCCP" || typeStr == "sRGB" || typeStr == "gAMA" || typeStr == "cHRM" || typeStr == "cICP") {
                        if (!skipFully(input, length.toLong() + 4L)) {
                            return IccStreamResult(embedded = false, fallbackNote = "Malformed PNG chunk")
                        }
                        continue
                    }
                    out.write(hdr)
                    if (!copyExact(input, out, length.toLong(), copyBuf) || !readExact(input, crcBuf, 4)) {
                        return IccStreamResult(embedded = false, fallbackNote = "Malformed PNG chunk")
                    }
                    out.write(crcBuf)
                    if (typeStr == "IHDR" && !inserted) {
                        writePngChunk(out, "iCCP", iccpData)
                        if (cicpData != null) {
                            writePngChunk(out, "cICP", cicpData)
                        }
                        inserted = true
                    }
                    if (typeStr == "IEND") break
                }
                if (!inserted) {
                    return IccStreamResult(embedded = false, fallbackNote = "PNG missing IHDR chunk")
                }
                out.flush()
            }
        }
        return IccStreamResult(embedded = true)
    }

    private fun embedWebpFileToTemp(source: File, dest: File, iccProfile: ByteArray): IccStreamResult {
        var vp8xPayload: ByteArray? = null
        var hasAlpha = false
        var hasExif = false
        var hasXmp = false
        var parsedDims: WebpDims? = null
        var otherChunksBytes = 0L

        java.io.BufferedInputStream(java.io.FileInputStream(source), STREAM_BUFFER_BYTES).use { input ->
            val header = ByteArray(12)
            if (!readExact(input, header, 12) ||
                String(header, 0, 4, Charsets.US_ASCII) != "RIFF" ||
                String(header, 8, 4, Charsets.US_ASCII) != "WEBP"
            ) {
                return IccStreamResult(embedded = false, fallbackNote = "Invalid WebP RIFF header")
            }
            val chunkHdr = ByteArray(8)
            val peekBuf = ByteArray(10)
            while (true) {
                val first = input.read()
                if (first < 0) break
                chunkHdr[0] = first.toByte()
                if (!readExact(input, chunkHdr, 7, offset = 1)) {
                    return IccStreamResult(embedded = false, fallbackNote = "Malformed WebP chunk")
                }
                val fourCc = String(chunkHdr, 0, 4, Charsets.US_ASCII)
                val size = readInt32LE(chunkHdr, 4)
                if (size < 0) {
                    return IccStreamResult(embedded = false, fallbackNote = "Malformed WebP chunk")
                }
                val paddedSize = size.toLong() + (size and 1)
                if (fourCc == "ICCP") {
                    if (!skipFully(input, paddedSize)) {
                        return IccStreamResult(embedded = false, fallbackNote = "Malformed WebP chunk")
                    }
                    continue
                }
                if (fourCc == "VP8X") {
                    if (size < 10) {
                        return IccStreamResult(embedded = false, fallbackNote = "Invalid WebP VP8X size")
                    }
                    val raw = ByteArray(size)
                    if (!readExact(input, raw, size)) {
                        return IccStreamResult(embedded = false, fallbackNote = "Malformed WebP chunk")
                    }
                    if ((size and 1) == 1 && !skipFully(input, 1L)) {
                        return IccStreamResult(embedded = false, fallbackNote = "Malformed WebP chunk")
                    }
                    raw[0] = (raw[0].toInt() or WEBP_VP8X_FLAG_ICCP).toByte()
                    vp8xPayload = raw
                    continue
                }
                when (fourCc) {
                    "ALPH" -> hasAlpha = true
                    "EXIF" -> hasExif = true
                    "XMP " -> hasXmp = true
                }
                if (vp8xPayload == null && parsedDims == null && (fourCc == "VP8 " || fourCc == "VP8L")) {
                    val toRead = minOf(size, peekBuf.size)
                    if (!readExact(input, peekBuf, toRead)) {
                        return IccStreamResult(embedded = false, fallbackNote = "Malformed WebP chunk")
                    }
                    parsedDims = parseWebpChunkDimensions(fourCc, peekBuf, toRead)
                    if (!skipFully(input, paddedSize - toRead)) {
                        return IccStreamResult(embedded = false, fallbackNote = "Malformed WebP chunk")
                    }
                } else {
                    if (!skipFully(input, paddedSize)) {
                        return IccStreamResult(embedded = false, fallbackNote = "Malformed WebP chunk")
                    }
                }
                otherChunksBytes += 8L + paddedSize
            }
        }

        val finalVp8x = vp8xPayload ?: run {
            val dims = parsedDims ?: return IccStreamResult(
                embedded = false,
                fallbackNote = "WebP container could not be upgraded to VP8X for ICC profile"
            )
            var flags = WEBP_VP8X_FLAG_ICCP
            if (dims.hasAlpha || hasAlpha) flags = flags or WEBP_VP8X_FLAG_ALPHA
            if (hasExif) flags = flags or WEBP_VP8X_FLAG_EXIF
            if (hasXmp) flags = flags or WEBP_VP8X_FLAG_XMP
            ByteArray(10).apply {
                this[0] = flags.toByte()
                val wm1 = (dims.width - 1).coerceIn(0, 0xFFFFFF)
                val hm1 = (dims.height - 1).coerceIn(0, 0xFFFFFF)
                this[4] = (wm1 and 0xFF).toByte()
                this[5] = ((wm1 ushr 8) and 0xFF).toByte()
                this[6] = ((wm1 ushr 16) and 0xFF).toByte()
                this[7] = (hm1 and 0xFF).toByte()
                this[8] = ((hm1 ushr 8) and 0xFF).toByte()
                this[9] = ((hm1 ushr 16) and 0xFF).toByte()
            }
        }

        val vp8xChunkBytes = 8L + finalVp8x.size.toLong() + (finalVp8x.size and 1)
        val iccpChunkBytes = 8L + iccProfile.size.toLong() + (iccProfile.size and 1)
        val riffBodySize = 4L + vp8xChunkBytes + iccpChunkBytes + otherChunksBytes
        if (riffBodySize > 0xFFFF_FFFFL) {
            return IccStreamResult(embedded = false, fallbackNote = "WebP exceeds RIFF size limit")
        }

        java.io.BufferedInputStream(java.io.FileInputStream(source), STREAM_BUFFER_BYTES).use { input ->
            java.io.BufferedOutputStream(java.io.FileOutputStream(dest), STREAM_BUFFER_BYTES).use { out ->
                if (!skipFully(input, 12L)) {
                    return IccStreamResult(embedded = false, fallbackNote = "Invalid WebP RIFF header")
                }
                out.write("RIFF".toByteArray(Charsets.US_ASCII))
                writeInt32LE(out, riffBodySize.toInt())
                out.write("WEBP".toByteArray(Charsets.US_ASCII))
                out.write("VP8X".toByteArray(Charsets.US_ASCII))
                writeInt32LE(out, finalVp8x.size)
                out.write(finalVp8x)
                if ((finalVp8x.size and 1) == 1) out.write(0)
                out.write("ICCP".toByteArray(Charsets.US_ASCII))
                writeInt32LE(out, iccProfile.size)
                out.write(iccProfile)
                if ((iccProfile.size and 1) == 1) out.write(0)

                val chunkHdr = ByteArray(8)
                val copyBuf = ByteArray(STREAM_BUFFER_BYTES)
                while (true) {
                    val first = input.read()
                    if (first < 0) break
                    chunkHdr[0] = first.toByte()
                    if (!readExact(input, chunkHdr, 7, offset = 1)) {
                        return IccStreamResult(embedded = false, fallbackNote = "Malformed WebP chunk")
                    }
                    val fourCc = String(chunkHdr, 0, 4, Charsets.US_ASCII)
                    val size = readInt32LE(chunkHdr, 4)
                    if (size < 0) {
                        return IccStreamResult(embedded = false, fallbackNote = "Malformed WebP chunk")
                    }
                    val paddedSize = size.toLong() + (size and 1)
                    if (fourCc == "ICCP" || fourCc == "VP8X") {
                        if (!skipFully(input, paddedSize)) {
                            return IccStreamResult(embedded = false, fallbackNote = "Malformed WebP chunk")
                        }
                        continue
                    }
                    out.write(chunkHdr)
                    if (!copyExact(input, out, paddedSize, copyBuf)) {
                        return IccStreamResult(embedded = false, fallbackNote = "Malformed WebP chunk")
                    }
                }
                out.flush()
            }
        }
        return IccStreamResult(embedded = true)
    }

    private fun readExact(input: java.io.InputStream, dest: ByteArray, length: Int, offset: Int = 0): Boolean {
        var total = 0
        while (total < length) {
            val read = input.read(dest, offset + total, length - total)
            if (read < 0) return false
            total += read
        }
        return true
    }

    private fun copyExact(
        input: java.io.InputStream,
        out: java.io.OutputStream,
        length: Long,
        buffer: ByteArray
    ): Boolean {
        var remaining = length
        while (remaining > 0L) {
            val toRead = minOf(remaining, buffer.size.toLong()).toInt()
            val read = input.read(buffer, 0, toRead)
            if (read < 0) return false
            out.write(buffer, 0, read)
            remaining -= read
        }
        return true
    }

    private fun copyRemaining(input: java.io.InputStream, out: java.io.OutputStream, buffer: ByteArray) {
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            out.write(buffer, 0, read)
        }
    }

    private fun skipFully(input: java.io.InputStream, length: Long): Boolean {
        var remaining = length
        val scratch = ByteArray(minOf(remaining.coerceAtLeast(1L), 4096L).toInt())
        while (remaining > 0L) {
            val skipped = input.skip(remaining)
            if (skipped > 0L) {
                remaining -= skipped
            } else {
                val toRead = minOf(remaining, scratch.size.toLong()).toInt()
                val read = input.read(scratch, 0, toRead)
                if (read < 0) return false
                remaining -= read
            }
        }
        return true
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

    private fun writeJpegIccSegments(out: java.io.OutputStream, icc: ByteArray, chunkCount: Int) {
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

    private fun writePngChunk(out: java.io.OutputStream, type: String, data: ByteArray) {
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

    private fun parseWebpChunkDimensions(tag: String, p: ByteArray, len: Int = p.size): WebpDims? {
        if (tag == "VP8 " && len >= 10) {
            val isKeyFrame = (p[0].toInt() and 1) == 0
            val hasSync = (p[3].toInt() and 0xFF) == 0x9D &&
                (p[4].toInt() and 0xFF) == 0x01 &&
                (p[5].toInt() and 0xFF) == 0x2A
            if (isKeyFrame && hasSync) {
                val w = ((p[6].toInt() and 0xFF) or ((p[7].toInt() and 0xFF) shl 8)) and 0x3FFF
                val h = ((p[8].toInt() and 0xFF) or ((p[9].toInt() and 0xFF) shl 8)) and 0x3FFF
                if (w > 0 && h > 0) return WebpDims(w, h, hasAlpha = false)
            }
        } else if (tag == "VP8L" && len >= 5) {
            if ((p[0].toInt() and 0xFF) == 0x2F) {
                val bits = readInt32LE(p, 1)
                val w = (bits and 0x3FFF) + 1
                val h = ((bits ushr 14) and 0x3FFF) + 1
                val hasAlpha = ((bits ushr 28) and 1) != 0
                if (w > 0 && h > 0) return WebpDims(w, h, hasAlpha = hasAlpha)
            }
        }
        return null
    }

    private fun parseWebpCanvasDimensions(chunks: List<RiffChunk>): WebpDims? {
        for (c in chunks) {
            parseWebpChunkDimensions(c.fourCc, c.payload, c.payload.size)?.let { return it }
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

    private fun writeInt32BE(out: java.io.OutputStream, value: Int) {
        out.write((value ushr 24) and 0xFF)
        out.write((value ushr 16) and 0xFF)
        out.write((value ushr 8) and 0xFF)
        out.write(value and 0xFF)
    }

    private fun writeInt32LE(out: java.io.OutputStream, value: Int) {
        out.write(value and 0xFF)
        out.write((value ushr 8) and 0xFF)
        out.write((value ushr 16) and 0xFF)
        out.write((value ushr 24) and 0xFF)
    }
}
