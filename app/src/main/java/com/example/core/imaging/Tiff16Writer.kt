package com.example.core.imaging

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.Deflater

/**
 * Pure-Kotlin streaming little-endian 16-bit RGB TIFF writer (TIFF 6.0).
 *
 * Writes image data **strip by strip** straight to disk so even 50MP+ exports hold only a single
 * strip buffer in RAM. Supports uncompressed output (`Compression = 1`) and lossless Deflate
 * (`Compression = 8`, zlib stream via `java.util.zip.Deflater`) with optional horizontal
 * differencing (`Predictor = 2`) for substantially smaller 16-bit archival files.
 */
class Tiff16Writer(
    private val outputFile: File,
    val width: Int,
    val height: Int,
    val rowsPerStrip: Int,
    val useDeflate: Boolean = true,
    private val deflateLevel: Int = Deflater.DEFAULT_COMPRESSION,
    private val software: String = "PixelEdge",
    private val iccProfileBytes: ByteArray? = null
) : AutoCloseable {

    private val raf: RandomAccessFile
    private val stripOffsets = ArrayList<Long>()
    private val stripByteCounts = ArrayList<Long>()
    private var rowsWritten = 0
    private var finished = false
    private var closed = false
    private val deflater: Deflater? = if (useDeflate) Deflater(deflateLevel, false) else null

    init {
        require(width > 0 && height > 0) { "TIFF dimensions must be positive ($width x $height)" }
        require(rowsPerStrip > 0) { "rowsPerStrip must be positive ($rowsPerStrip)" }
        raf = RandomAccessFile(outputFile, "rw")
        raf.setLength(0L)
        // Little-endian TIFF 6.0 header: "II", magic 42, placeholder IFD offset (0)
        val header = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
        header.put('I'.code.toByte())
        header.put('I'.code.toByte())
        header.putShort(42.toShort())
        header.putInt(0)
        raf.write(header.array())
    }

    /**
     * Writes one horizontal strip of unsigned 16-bit interleaved RGB samples (`R, G, B, R, G, B...`).
     * [rgbSamples] stores values as raw 16-bit unsigned shorts (`0..65535` via `toInt() and 0xFFFF`).
     */
    fun writeStripU16(rgbSamples: ShortArray, rowCount: Int) {
        check(!closed && !finished) { "Tiff16Writer is already finished or closed." }
        require(rowCount > 0) { "rowCount must be positive" }
        val expectedSamples = rowCount * width * SAMPLES_PER_PIXEL
        require(rgbSamples.size >= expectedSamples) {
            "Expected at least $expectedSamples samples for strip, got ${rgbSamples.size}"
        }
        check(rowsWritten + rowCount <= height) {
            "Strip exceeds TIFF image height ($rowsWritten + $rowCount > $height)"
        }

        val rawBytes = if (useDeflate) {
            encodeStripHorizontalPredictorLE(rgbSamples, width, rowCount)
        } else {
            encodeStripRawLE(rgbSamples, expectedSamples)
        }

        val payloadBytes = if (deflater != null) {
            compressDeflate(deflater, rawBytes)
        } else {
            rawBytes
        }

        val offset = raf.filePointer
        checkOffset32(offset + payloadBytes.size.toLong())
        raf.write(payloadBytes)
        stripOffsets.add(offset)
        stripByteCounts.add(payloadBytes.size.toLong())
        rowsWritten += rowCount
    }

    /**
     * Convenience helper accepting normalized `[0..65535]` integer samples.
     */
    fun writeStripInts(rgbSamples: IntArray, rowCount: Int) {
        val count = rowCount * width * SAMPLES_PER_PIXEL
        val shorts = ShortArray(count)
        for (i in 0 until count) {
            shorts[i] = rgbSamples[i].coerceIn(0, 65535).toShort()
        }
        writeStripU16(shorts, rowCount)
    }

    /**
     * Writes trailing TIFF tag arrays + IFD and patches the IFD offset in the 8-byte header.
     */
    fun finish() {
        check(!closed && !finished) { "Tiff16Writer is already finished or closed." }
        check(rowsWritten == height) {
            "Incomplete TIFF image: wrote $rowsWritten of $height rows"
        }

        // Keep word alignment for IFD & external arrays
        if ((raf.filePointer and 1L) != 0L) {
            raf.writeByte(0)
        }

        val bitsPerSampleOffset = writeExternalShorts(shortArrayOf(16, 16, 16))
        val sampleFormatOffset = writeExternalShorts(shortArrayOf(1, 1, 1))
        val xResOffset = writeExternalRational(72, 1)
        val yResOffset = writeExternalRational(72, 1)
        val softwareBytes = (software + "\u0000").toByteArray(Charsets.US_ASCII)
        val softwareOffset = if (softwareBytes.size > 4) {
            val pos = raf.filePointer
            raf.write(softwareBytes)
            if ((softwareBytes.size and 1) != 0) raf.writeByte(0)
            pos
        } else {
            -1L
        }
        val iccBytes = iccProfileBytes?.takeIf { it.isNotEmpty() }
        val iccOffset = if (iccBytes != null) {
            if ((raf.filePointer and 1L) != 0L) raf.writeByte(0)
            val pos = raf.filePointer
            checkOffset32(pos + iccBytes.size.toLong())
            raf.write(iccBytes)
            if ((iccBytes.size and 1) != 0) raf.writeByte(0)
            pos
        } else {
            -1L
        }

        val stripOffsetsInline = stripOffsets.size == 1
        val stripOffsetsPos = if (!stripOffsetsInline) {
            writeExternalLongs(stripOffsets)
        } else {
            stripOffsets[0]
        }
        val stripByteCountsInline = stripByteCounts.size == 1
        val stripByteCountsPos = if (!stripByteCountsInline) {
            writeExternalLongs(stripByteCounts)
        } else {
            stripByteCounts[0]
        }

        if ((raf.filePointer and 1L) != 0L) {
            raf.writeByte(0)
        }
        val ifdOffset = raf.filePointer
        checkOffset32(ifdOffset)

        val entries = ArrayList<IfdEntry>(18)
        entries.add(IfdEntry.long(TAG_NEW_SUBFILE_TYPE, 0))
        entries.add(IfdEntry.long(TAG_IMAGE_WIDTH, width.toLong()))
        entries.add(IfdEntry.long(TAG_IMAGE_LENGTH, height.toLong()))
        entries.add(IfdEntry(TAG_BITS_PER_SAMPLE, TYPE_SHORT, 3, bitsPerSampleOffset.toInt()))
        entries.add(IfdEntry.short(TAG_COMPRESSION, if (useDeflate) COMPRESSION_DEFLATE else COMPRESSION_NONE))
        entries.add(IfdEntry.short(TAG_PHOTOMETRIC, PHOTOMETRIC_RGB))
        entries.add(
            IfdEntry(
                TAG_STRIP_OFFSETS,
                TYPE_LONG,
                stripOffsets.size,
                stripOffsetsPos.toInt()
            )
        )
        entries.add(IfdEntry.short(TAG_ORIENTATION, 1))
        entries.add(IfdEntry.short(TAG_SAMPLES_PER_PIXEL, SAMPLES_PER_PIXEL))
        entries.add(IfdEntry.long(TAG_ROWS_PER_STRIP, rowsPerStrip.toLong()))
        entries.add(
            IfdEntry(
                TAG_STRIP_BYTE_COUNTS,
                TYPE_LONG,
                stripByteCounts.size,
                stripByteCountsPos.toInt()
            )
        )
        entries.add(IfdEntry(TAG_X_RESOLUTION, TYPE_RATIONAL, 1, xResOffset.toInt()))
        entries.add(IfdEntry(TAG_Y_RESOLUTION, TYPE_RATIONAL, 1, yResOffset.toInt()))
        entries.add(IfdEntry.short(TAG_PLANAR_CONFIG, 1))
        entries.add(IfdEntry.short(TAG_RESOLUTION_UNIT, 2))
        if (softwareOffset >= 0L) {
            entries.add(IfdEntry(TAG_SOFTWARE, TYPE_ASCII, softwareBytes.size, softwareOffset.toInt()))
        } else {
            var packed = 0
            for (i in softwareBytes.indices) {
                packed = packed or ((softwareBytes[i].toInt() and 0xFF) shl (8 * i))
            }
            entries.add(IfdEntry(TAG_SOFTWARE, TYPE_ASCII, softwareBytes.size, packed))
        }
        if (useDeflate) {
            entries.add(IfdEntry.short(TAG_PREDICTOR, PREDICTOR_HORIZONTAL))
        }
        entries.add(IfdEntry(TAG_SAMPLE_FORMAT, TYPE_SHORT, 3, sampleFormatOffset.toInt()))
        if (iccBytes != null && iccOffset >= 0L) {
            entries.add(IfdEntry(TAG_ICC_PROFILE, TYPE_UNDEFINED, iccBytes.size, iccOffset.toInt()))
        }

        // TIFF 6.0 requires entries strictly sorted by ascending tag ID
        entries.sortBy { it.tag }

        val ifdBuf = ByteBuffer.allocate(2 + entries.size * 12 + 4).order(ByteOrder.LITTLE_ENDIAN)
        ifdBuf.putShort(entries.size.toShort())
        for (e in entries) {
            ifdBuf.putShort(e.tag.toShort())
            ifdBuf.putShort(e.type.toShort())
            ifdBuf.putInt(e.count)
            ifdBuf.putInt(e.valueOrOffset)
        }
        ifdBuf.putInt(0) // no next IFD
        raf.write(ifdBuf.array())

        // Patch header IFD pointer at offset 4
        raf.seek(4L)
        val ptrBuf = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN)
        ptrBuf.putInt(ifdOffset.toInt())
        raf.write(ptrBuf.array())
        finished = true
    }

    override fun close() {
        if (closed) return
        closed = true
        runCatching { deflater?.end() }
        runCatching { raf.close() }
    }

    private fun writeExternalShorts(values: ShortArray): Long {
        val pos = raf.filePointer
        checkOffset32(pos + values.size * 2L)
        val buf = ByteBuffer.allocate(values.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (v in values) buf.putShort(v)
        raf.write(buf.array())
        return pos
    }

    private fun writeExternalLongs(values: List<Long>): Long {
        val pos = raf.filePointer
        checkOffset32(pos + values.size * 4L)
        val buf = ByteBuffer.allocate(values.size * 4).order(ByteOrder.LITTLE_ENDIAN)
        for (v in values) {
            checkOffset32(v)
            buf.putInt(v.toInt())
        }
        raf.write(buf.array())
        return pos
    }

    private fun writeExternalRational(num: Int, den: Int): Long {
        val pos = raf.filePointer
        checkOffset32(pos + 8L)
        val buf = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
        buf.putInt(num)
        buf.putInt(den)
        raf.write(buf.array())
        return pos
    }

    private fun checkOffset32(offset: Long) {
        if (offset > 0xFFFFFFFFL || offset < 0L) {
            throw IOException("TIFF file exceeds 4 GB 32-bit offset limit ($offset bytes)")
        }
    }

    private data class IfdEntry(
        val tag: Int,
        val type: Int,
        val count: Int,
        val valueOrOffset: Int
    ) {
        companion object {
            // Little-endian inline SHORT / LONG put value in lowest bytes of 4-byte field
            fun short(tag: Int, value: Int): IfdEntry =
                IfdEntry(tag, TYPE_SHORT, 1, value and 0xFFFF)

            fun long(tag: Int, value: Long): IfdEntry =
                IfdEntry(tag, TYPE_LONG, 1, value.toInt())
        }
    }

    companion object {
        const val SAMPLES_PER_PIXEL = 3
        const val COMPRESSION_NONE = 1
        const val COMPRESSION_DEFLATE = 8
        const val PHOTOMETRIC_RGB = 2
        const val PREDICTOR_HORIZONTAL = 2

        const val TAG_NEW_SUBFILE_TYPE = 254
        const val TAG_IMAGE_WIDTH = 256
        const val TAG_IMAGE_LENGTH = 257
        const val TAG_BITS_PER_SAMPLE = 258
        const val TAG_COMPRESSION = 259
        const val TAG_PHOTOMETRIC = 262
        const val TAG_STRIP_OFFSETS = 273
        const val TAG_ORIENTATION = 274
        const val TAG_SAMPLES_PER_PIXEL = 277
        const val TAG_ROWS_PER_STRIP = 278
        const val TAG_STRIP_BYTE_COUNTS = 279
        const val TAG_X_RESOLUTION = 282
        const val TAG_Y_RESOLUTION = 283
        const val TAG_PLANAR_CONFIG = 284
        const val TAG_RESOLUTION_UNIT = 296
        const val TAG_SOFTWARE = 305
        const val TAG_PREDICTOR = 317
        const val TAG_SAMPLE_FORMAT = 339
        const val TAG_ICC_PROFILE = 34675

        const val TYPE_ASCII = 2
        const val TYPE_SHORT = 3
        const val TYPE_LONG = 4
        const val TYPE_RATIONAL = 5
        const val TYPE_UNDEFINED = 7

        /**
         * Chooses a strip height keeping one strip buffer around ~1.5–3 MB even for 50MP+ images.
         */
        fun recommendedRowsPerStrip(width: Int, height: Int, targetStripBytes: Int = 2 * 1024 * 1024): Int {
            val rowBytes = (width.toLong().coerceAtLeast(1L) * SAMPLES_PER_PIXEL * 2L).coerceAtLeast(6L)
            val rows = (targetStripBytes.toLong() / rowBytes).toInt()
            return rows.coerceIn(8, 64).coerceAtMost(height.coerceAtLeast(1))
        }

        private fun encodeStripRawLE(samples: ShortArray, count: Int): ByteArray {
            val out = ByteArray(count * 2)
            var p = 0
            for (i in 0 until count) {
                val v = samples[i].toInt() and 0xFFFF
                out[p++] = (v and 0xFF).toByte()
                out[p++] = ((v ushr 8) and 0xFF).toByte()
            }
            return out
        }

        /**
         * TIFF 6.0 Predictor=2 horizontal differencing on 16-bit samples per channel modulo 65536,
         * serialized in little-endian byte order matching the `"II"` header.
         */
        private fun encodeStripHorizontalPredictorLE(
            samples: ShortArray,
            width: Int,
            rowCount: Int
        ): ByteArray {
            val stride = width * SAMPLES_PER_PIXEL
            val out = ByteArray(rowCount * stride * 2)
            var p = 0
            for (y in 0 until rowCount) {
                val rowBase = y * stride
                var prevR = 0
                var prevG = 0
                var prevB = 0
                for (x in 0 until width) {
                    val idx = rowBase + x * 3
                    val r = samples[idx].toInt() and 0xFFFF
                    val g = samples[idx + 1].toInt() and 0xFFFF
                    val b = samples[idx + 2].toInt() and 0xFFFF
                    val dr = (r - prevR) and 0xFFFF
                    val dg = (g - prevG) and 0xFFFF
                    val db = (b - prevB) and 0xFFFF
                    prevR = r
                    prevG = g
                    prevB = b
                    out[p++] = (dr and 0xFF).toByte()
                    out[p++] = ((dr ushr 8) and 0xFF).toByte()
                    out[p++] = (dg and 0xFF).toByte()
                    out[p++] = ((dg ushr 8) and 0xFF).toByte()
                    out[p++] = (db and 0xFF).toByte()
                    out[p++] = ((db ushr 8) and 0xFF).toByte()
                }
            }
            return out
        }

        private fun compressDeflate(deflater: Deflater, rawBytes: ByteArray): ByteArray {
            deflater.reset()
            deflater.setInput(rawBytes)
            deflater.finish()
            val out = ByteArrayOutputStream((rawBytes.size / 2).coerceAtLeast(1024))
            val buf = ByteArray(16 * 1024)
            while (!deflater.finished()) {
                val n = deflater.deflate(buf)
                if (n > 0) {
                    out.write(buf, 0, n)
                } else if (deflater.needsInput()) {
                    break
                }
            }
            return out.toByteArray()
        }
    }
}
