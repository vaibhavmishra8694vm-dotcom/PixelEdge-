package com.example

import com.example.core.imaging.raw.CfaPattern
import com.example.core.imaging.raw.DngIfdParser
import com.example.core.imaging.raw.DngMetadata
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Pure-Kotlin synthetic DNG & SOF3 lossless-JPEG builder strictly for JVM unit tests
 * (zero bundled RAW fixture files).
 */
object RawTestDngBuilder {

    data class Spec(
        val width: Int = 16,
        val height: Int = 16,
        val bitsPerSample: Int = 14,
        val littleEndian: Boolean = true,
        val compression: Int = 1,
        val photometricInterpretation: Int = DngMetadata.PHOTOMETRIC_CFA,
        val samplesPerPixel: Int = 1,
        val cfaPattern: CfaPattern = CfaPattern.RGGB,
        val blackLevel: IntArray = intArrayOf(64, 64, 64, 64),
        val whiteLevel: Int = 16383,
        val asShotNeutral: FloatArray = floatArrayOf(0.5f, 1.0f, 0.7f),
        val colorMatrix1: FloatArray = floatArrayOf(
            0.7f, -0.2f, -0.05f,
            -0.3f, 1.2f, 0.1f,
            -0.02f, 0.15f, 0.7f
        ),
        val colorMatrix2: FloatArray? = null,
        val forwardMatrix1: FloatArray? = null,
        val forwardMatrix2: FloatArray? = null,
        val calibrationIlluminant1: Int = 17, // Standard A
        val calibrationIlluminant2: Int = 21, // D65
        val baselineExposureEv: Float = 0.0f,
        val activeArea: IntArray? = null,
        val defaultCropOrigin: IntArray? = null,
        val defaultCropSize: IntArray? = null,
        val orientation: Int = 1,
        val includeDngVersion: Boolean = true,
        val wrapInSubIfdWithThumbnail: Boolean = true,
        val pixelGenerator: (x: Int, y: Int) -> Int = { x, y ->
            (512 + ((x * 233 + y * 97) % 12000)).coerceIn(0, whiteLevel)
        },
        val customRawBlockBytes: ByteArray? = null,
        val opcodeList1: ByteArray? = null,
        val opcodeList2: ByteArray? = null,
        val opcodeList3: ByteArray? = null
    )

    private class Entry(
        val tag: Int,
        val type: Int,
        val count: Int,
        val inlineOrData: ByteArray
    )

    fun build(spec: Spec): ByteArray {
        val order = if (spec.littleEndian) ByteOrder.LITTLE_ENDIAN else ByteOrder.BIG_ENDIAN
        val buf = DynamicBuffer(order)

        // Header: II or MM, 42, IFD0 offset (8)
        buf.writeByte(if (spec.littleEndian) 'I'.code else 'M'.code)
        buf.writeByte(if (spec.littleEndian) 'I'.code else 'M'.code)
        buf.writeShort(42)
        buf.writeInt(8)

        val rawBytes = spec.customRawBlockBytes ?: packUncompressed(spec)

        if (!spec.wrapInSubIfdWithThumbnail) {
            val rawIfdOffset = 8
            val placeholder = ByteArray(12 * 32 + 64)
            buf.writeBytes(placeholder)
            val dataStart = buf.size()
            buf.writeBytes(rawBytes)
            val entries = buildRawEntries(spec, dataStart, rawBytes.size, buf)
            buf.patchAt(rawIfdOffset, encodeIfd(entries, order))
            return buf.toByteArray()
        }

        // IFD0 = small RGB thumbnail + DNG tags + SubIFD pointing to full-res CFA raw
        val ifd0Offset = 8
        val ifd0EntriesSpace = 12 * 20 + 16
        buf.writeBytes(ByteArray(ifd0EntriesSpace))

        val subIfdOffset = buf.size()
        buf.writeBytes(ByteArray(12 * 24 + 16))

        // Write raw pixel strip
        val rawStripOffset = buf.size()
        buf.writeBytes(rawBytes)

        // Write thumbnail dummy strip (4x4 RGB)
        val thumbOffset = buf.size()
        val thumbBytes = ByteArray(4 * 4 * 3)
        buf.writeBytes(thumbBytes)

        val subIfdEntries = buildRawEntries(spec, rawStripOffset, rawBytes.size, buf)
        buf.patchAt(subIfdOffset, encodeIfd(subIfdEntries, order))

        val ifd0Entries = mutableListOf<Entry>()
        ifd0Entries += Entry(DngIfdParser.TAG_NEW_SUBFILE_TYPE, 4, 1, intBytes(1, order))
        ifd0Entries += Entry(DngIfdParser.TAG_IMAGE_WIDTH, 4, 1, intBytes(4, order))
        ifd0Entries += Entry(DngIfdParser.TAG_IMAGE_LENGTH, 4, 1, intBytes(4, order))
        ifd0Entries += Entry(DngIfdParser.TAG_BITS_PER_SAMPLE, 3, 3, shortsBytes(shortArrayOf(8, 8, 8), buf, order))
        ifd0Entries += Entry(DngIfdParser.TAG_COMPRESSION, 3, 1, shortBytes(1, order))
        ifd0Entries += Entry(DngIfdParser.TAG_PHOTOMETRIC_INTERPRETATION, 3, 1, shortBytes(2, order))
        ifd0Entries += Entry(DngIfdParser.TAG_STRIP_OFFSETS, 4, 1, intBytes(thumbOffset, order))
        ifd0Entries += Entry(DngIfdParser.TAG_ORIENTATION, 3, 1, shortBytes(spec.orientation, order))
        ifd0Entries += Entry(DngIfdParser.TAG_SAMPLES_PER_PIXEL, 3, 1, shortBytes(3, order))
        ifd0Entries += Entry(DngIfdParser.TAG_ROWS_PER_STRIP, 4, 1, intBytes(4, order))
        ifd0Entries += Entry(DngIfdParser.TAG_STRIP_BYTE_COUNTS, 4, 1, intBytes(thumbBytes.size, order))
        ifd0Entries += Entry(DngIfdParser.TAG_SUB_IFDS, 4, 1, intBytes(subIfdOffset, order))
        if (spec.includeDngVersion) {
            ifd0Entries += Entry(DngIfdParser.TAG_DNG_VERSION, 1, 4, byteArrayOf(1, 4, 0, 0))
        }
        ifd0Entries += Entry(
            DngIfdParser.TAG_COLOR_MATRIX_1,
            10,
            9,
            srationalArrayBytes(spec.colorMatrix1, buf, order)
        )
        spec.colorMatrix2?.let {
            ifd0Entries += Entry(DngIfdParser.TAG_COLOR_MATRIX_2, 10, 9, srationalArrayBytes(it, buf, order))
        }
        spec.forwardMatrix1?.let {
            ifd0Entries += Entry(DngIfdParser.TAG_FORWARD_MATRIX_1, 10, 9, srationalArrayBytes(it, buf, order))
        }
        spec.forwardMatrix2?.let {
            ifd0Entries += Entry(DngIfdParser.TAG_FORWARD_MATRIX_2, 10, 9, srationalArrayBytes(it, buf, order))
        }
        ifd0Entries += Entry(DngIfdParser.TAG_AS_SHOT_NEUTRAL, 5, 3, rationalArrayBytes(spec.asShotNeutral, buf, order))
        ifd0Entries += Entry(
            DngIfdParser.TAG_BASELINE_EXPOSURE,
            10,
            1,
            srationalArrayBytes(floatArrayOf(spec.baselineExposureEv), buf, order)
        )
        ifd0Entries += Entry(DngIfdParser.TAG_CALIBRATION_ILLUMINANT_1, 3, 1, shortBytes(spec.calibrationIlluminant1, order))
        ifd0Entries += Entry(DngIfdParser.TAG_CALIBRATION_ILLUMINANT_2, 3, 1, shortBytes(spec.calibrationIlluminant2, order))

        ifd0Entries.sortBy { it.tag }
        buf.patchAt(ifd0Offset, encodeIfd(ifd0Entries, order))
        return buf.toByteArray()
    }

    private fun buildRawEntries(
        spec: Spec,
        stripOffset: Int,
        stripByteCount: Int,
        buf: DynamicBuffer
    ): List<Entry> {
        val order = buf.order
        val entries = mutableListOf<Entry>()
        entries += Entry(DngIfdParser.TAG_NEW_SUBFILE_TYPE, 4, 1, intBytes(0, order))
        entries += Entry(DngIfdParser.TAG_IMAGE_WIDTH, 4, 1, intBytes(spec.width, order))
        entries += Entry(DngIfdParser.TAG_IMAGE_LENGTH, 4, 1, intBytes(spec.height, order))
        val bpsEntry = if (spec.samplesPerPixel == 1) {
            Entry(DngIfdParser.TAG_BITS_PER_SAMPLE, 3, 1, shortBytes(spec.bitsPerSample, order))
        } else {
            Entry(
                DngIfdParser.TAG_BITS_PER_SAMPLE,
                3,
                spec.samplesPerPixel,
                shortsBytes(ShortArray(spec.samplesPerPixel) { spec.bitsPerSample.toShort() }, buf, order)
            )
        }
        entries += bpsEntry
        entries += Entry(DngIfdParser.TAG_COMPRESSION, 3, 1, shortBytes(spec.compression, order))
        entries += Entry(DngIfdParser.TAG_PHOTOMETRIC_INTERPRETATION, 3, 1, shortBytes(spec.photometricInterpretation, order))
        entries += Entry(DngIfdParser.TAG_STRIP_OFFSETS, 4, 1, intBytes(stripOffset, order))
        entries += Entry(DngIfdParser.TAG_ORIENTATION, 3, 1, shortBytes(spec.orientation, order))
        entries += Entry(DngIfdParser.TAG_SAMPLES_PER_PIXEL, 3, 1, shortBytes(spec.samplesPerPixel, order))
        entries += Entry(DngIfdParser.TAG_ROWS_PER_STRIP, 4, 1, intBytes(spec.height, order))
        entries += Entry(DngIfdParser.TAG_STRIP_BYTE_COUNTS, 4, 1, intBytes(stripByteCount, order))
        if (spec.photometricInterpretation == DngMetadata.PHOTOMETRIC_CFA) {
            entries += Entry(DngIfdParser.TAG_CFA_REPEAT_PATTERN_DIM, 3, 2, shortsBytes(shortArrayOf(2, 2), buf, order))
            val cfaBytes = when (spec.cfaPattern) {
                CfaPattern.RGGB -> byteArrayOf(0, 1, 1, 2)
                CfaPattern.GRBG -> byteArrayOf(1, 0, 2, 1)
                CfaPattern.GBRG -> byteArrayOf(1, 2, 0, 1)
                CfaPattern.BGGR -> byteArrayOf(2, 1, 1, 0)
            }
            entries += Entry(DngIfdParser.TAG_CFA_PATTERN, 1, 4, cfaBytes)
        }
        if (!spec.wrapInSubIfdWithThumbnail && spec.includeDngVersion) {
            entries += Entry(DngIfdParser.TAG_DNG_VERSION, 1, 4, byteArrayOf(1, 4, 0, 0))
        }
        entries += Entry(DngIfdParser.TAG_BLACK_LEVEL_REPEAT_DIM, 3, 2, shortsBytes(shortArrayOf(2, 2), buf, order))
        entries += Entry(
            DngIfdParser.TAG_BLACK_LEVEL,
            4,
            spec.blackLevel.size,
            intsBytes(spec.blackLevel, buf, order)
        )
        entries += Entry(DngIfdParser.TAG_WHITE_LEVEL, 4, 1, intBytes(spec.whiteLevel, order))
        spec.activeArea?.let { aa ->
            entries += Entry(DngIfdParser.TAG_ACTIVE_AREA, 4, 4, intsBytes(aa, buf, order))
        }
        spec.defaultCropOrigin?.let { co ->
            entries += Entry(DngIfdParser.TAG_DEFAULT_CROP_ORIGIN, 4, 2, intsBytes(co, buf, order))
        }
        spec.defaultCropSize?.let { cs ->
            entries += Entry(DngIfdParser.TAG_DEFAULT_CROP_SIZE, 4, 2, intsBytes(cs, buf, order))
        }
        spec.opcodeList1?.let { raw ->
            entries += Entry(DngIfdParser.TAG_OPCODE_LIST_1, 7, raw.size, rawBytesEntry(raw, buf, order))
        }
        spec.opcodeList2?.let { raw ->
            entries += Entry(DngIfdParser.TAG_OPCODE_LIST_2, 7, raw.size, rawBytesEntry(raw, buf, order))
        }
        spec.opcodeList3?.let { raw ->
            entries += Entry(DngIfdParser.TAG_OPCODE_LIST_3, 7, raw.size, rawBytesEntry(raw, buf, order))
        }
        entries.sortBy { it.tag }
        return entries
    }

    private fun rawBytesEntry(bytes: ByteArray, buf: DynamicBuffer, order: ByteOrder): ByteArray {
        if (bytes.size <= 4) {
            return ByteArray(4).also { System.arraycopy(bytes, 0, it, 0, bytes.size) }
        }
        val offset = buf.size()
        buf.writeBytes(bytes)
        return intBytes(offset, order)
    }

    private fun packUncompressed(spec: Spec): ByteArray {
        val total = spec.width * spec.height * spec.samplesPerPixel
        val samples = IntArray(total) { i ->
            val pixelIdx = i / spec.samplesPerPixel
            val x = pixelIdx % spec.width
            val y = pixelIdx / spec.width
            spec.pixelGenerator(x, y)
        }
        if (spec.bitsPerSample == 16) {
            val out = ByteArray(total * 2)
            for (i in 0 until total) {
                val v = samples[i] and 0xFFFF
                if (spec.littleEndian) {
                    out[i * 2] = (v and 0xFF).toByte()
                    out[i * 2 + 1] = ((v ushr 8) and 0xFF).toByte()
                } else {
                    out[i * 2] = ((v ushr 8) and 0xFF).toByte()
                    out[i * 2 + 1] = (v and 0xFF).toByte()
                }
            }
            return out
        }
        if (spec.bitsPerSample == 8) {
            return ByteArray(total) { (samples[it] and 0xFF).toByte() }
        }
        // MSB-first packed bitstream for 10/12/14-bit
        val bps = spec.bitsPerSample
        val mask = (1 shl bps) - 1
        val out = ByteArrayOutputStream()
        var acc = 0L
        var bits = 0
        for (s in samples) {
            acc = (acc shl bps) or (s.toLong() and mask.toLong())
            bits += bps
            while (bits >= 8) {
                bits -= 8
                out.write(((acc ushr bits) and 0xFFL).toInt())
                acc = acc and ((1L shl bits) - 1L)
            }
        }
        if (bits > 0) {
            out.write(((acc shl (8 - bits)) and 0xFFL).toInt())
        }
        return out.toByteArray()
    }

    /**
     * Minimal valid ITU-T T.81 SOF3 (Lossless JPEG / LJ92) encoder using predictor 1 and a
     * fixed canonical Huffman table covering SSSS = 0..16 so unit tests can verify
     * `LosslessJpegDecoder` end-to-end including `0xFF00` byte stuffing.
     */
    fun encodeLosslessJpegPredictor1(
        samples: ShortArray,
        width: Int,
        height: Int,
        precision: Int = 14
    ): ByteArray {
        val out = ByteArrayOutputStream()
        fun marker(id: Int) {
            out.write(0xFF)
            out.write(id)
        }
        fun writeU16(v: Int) {
            out.write((v ushr 8) and 0xFF)
            out.write(v and 0xFF)
        }

        // SOI
        marker(0xD8)

        // SOF3 (1 component)
        marker(0xC3)
        writeU16(8 + 3) // length
        out.write(precision)
        writeU16(height)
        writeU16(width)
        out.write(1) // Nf = 1 component
        out.write(1) // component ID
        out.write(0x11) // H=1, V=1
        out.write(0) // Tq = 0

        // DHT: simple canonical code covering categories 0..16
        // 1 symbol of len 1 (0), 15 symbols of len 5 (1..15)? Even simpler: 16 symbols of len 4?
        // Use: len 1 -> 1 sym (0), len 2 -> 1 sym (1), len 3 -> 1 sym (2), len 4 -> 1 sym (3),
        // len 5 -> 1 sym (4), ..., len 16 -> 2 syms (15, 16) = 17 symbols total!
        // Canonical Kraft sum: sum_{k=1..15} 2^-k + 2*2^-16 = 1.0 exact!
        marker(0xC4)
        val counts = IntArray(16)
        for (i in 0 until 15) counts[i] = 1
        counts[15] = 2
        val totalSyms = 17
        writeU16(2 + 1 + 16 + totalSyms)
        out.write(0x00) // class 0 (DC), id 0
        for (c in counts) out.write(c)
        for (s in 0..16) out.write(s)

        // Compute canonical codes for s = 0..16
        val codeVals = IntArray(17)
        val codeLens = IntArray(17)
        var code = 0
        for (len in 1..16) {
            val n = counts[len - 1]
            for (j in 0 until n) {
                val sym = if (len < 16) len - 1 else (15 + j)
                codeVals[sym] = code
                codeLens[sym] = len
                code++
            }
            code = code shl 1
        }

        // SOS
        marker(0xDA)
        writeU16(6 + 2)
        out.write(1) // Ns = 1
        out.write(1) // Cs = 1
        out.write(0x00) // Td=0, Ta=0
        out.write(1) // Ss = predictor 1
        out.write(0) // Se = 0
        out.write(0) // Ah=0, Al=0 (Pt=0)

        // Bit-stuffed entropy stream
        var bitAcc = 0L
        var bitCount = 0
        fun writeBits(value: Int, length: Int) {
            if (length <= 0) return
            val mask = (1L shl length) - 1L
            bitAcc = (bitAcc shl length) or (value.toLong() and mask)
            bitCount += length
            while (bitCount >= 8) {
                bitCount -= 8
                val b = ((bitAcc ushr bitCount) and 0xFFL).toInt()
                out.write(b)
                if (b == 0xFF) out.write(0x00) // byte stuffing
                bitAcc = bitAcc and ((1L shl bitCount) - 1L)
            }
        }

        val initialPred = 1 shl (precision - 1)
        for (y in 0 until height) {
            for (x in 0 until width) {
                val actual = samples[y * width + x].toInt() and 0xFFFF
                val pred = when {
                    x == 0 && y == 0 -> initialPred
                    x == 0 -> samples[(y - 1) * width].toInt() and 0xFFFF
                    else -> samples[y * width + (x - 1)].toInt() and 0xFFFF
                }
                val diff = actual - pred
                val absD = if (diff < 0) -diff else diff
                val ssss = if (absD == 0) 0 else (32 - Integer.numberOfLeadingZeros(absD))
                writeBits(codeVals[ssss], codeLens[ssss])
                if (ssss in 1..15) {
                    val bitsVal = if (diff >= 0) diff else (diff + (1 shl ssss) - 1)
                    writeBits(bitsVal, ssss)
                }
            }
        }
        if (bitCount > 0) {
            val pad = 8 - bitCount
            writeBits((1 shl pad) - 1, pad)
        }

        // EOI
        marker(0xD9)
        return out.toByteArray()
    }

    private fun encodeIfd(entries: List<Entry>, order: ByteOrder): ByteArray {
        val bb = ByteBuffer.allocate(2 + entries.size * 12 + 4).order(order)
        bb.putShort(entries.size.toShort())
        for (e in entries) {
            bb.putShort(e.tag.toShort())
            bb.putShort(e.type.toShort())
            bb.putInt(e.count)
            val data = ByteArray(4)
            System.arraycopy(e.inlineOrData, 0, data, 0, minOf(4, e.inlineOrData.size))
            bb.put(data)
        }
        bb.putInt(0)
        return bb.array()
    }

    private fun shortBytes(v: Int, order: ByteOrder): ByteArray {
        val b = ByteBuffer.allocate(4).order(order)
        b.putShort(v.toShort())
        return b.array()
    }

    private fun intBytes(v: Int, order: ByteOrder): ByteArray {
        val b = ByteBuffer.allocate(4).order(order)
        b.putInt(v)
        return b.array()
    }

    private fun shortsBytes(values: ShortArray, buf: DynamicBuffer, order: ByteOrder): ByteArray {
        val b = ByteBuffer.allocate(values.size * 2).order(order)
        for (s in values) b.putShort(s)
        val arr = b.array()
        if (arr.size <= 4) {
            return ByteArray(4).also { System.arraycopy(arr, 0, it, 0, arr.size) }
        }
        val offset = buf.size()
        buf.writeBytes(arr)
        return intBytes(offset, order)
    }

    private fun intsBytes(values: IntArray, buf: DynamicBuffer, order: ByteOrder): ByteArray {
        val b = ByteBuffer.allocate(values.size * 4).order(order)
        for (v in values) b.putInt(v)
        val arr = b.array()
        if (arr.size <= 4) return arr
        val offset = buf.size()
        buf.writeBytes(arr)
        return intBytes(offset, order)
    }

    private fun rationalArrayBytes(values: FloatArray, buf: DynamicBuffer, order: ByteOrder): ByteArray {
        val scale = 10_000
        val offset = buf.size()
        val b = ByteBuffer.allocate(values.size * 8).order(order)
        for (v in values) {
            val num = Math.round(v.coerceAtLeast(0f) * scale)
            b.putInt(num)
            b.putInt(scale)
        }
        buf.writeBytes(b.array())
        return intBytes(offset, order)
    }

    private fun srationalArrayBytes(values: FloatArray, buf: DynamicBuffer, order: ByteOrder): ByteArray {
        val scale = 10_000
        val b = ByteBuffer.allocate(values.size * 8).order(order)
        for (v in values) {
            val num = Math.round(v * scale)
            b.putInt(num)
            b.putInt(scale)
        }
        val offset = buf.size()
        buf.writeBytes(b.array())
        return intBytes(offset, order)
    }

    private class DynamicBuffer(val order: ByteOrder) {
        private var data = ByteArray(1024)
        private var length = 0

        fun size(): Int = length

        private fun ensure(extra: Int) {
            val needed = length + extra
            if (needed <= data.size) return
            var newCap = data.size * 2
            while (newCap < needed) newCap *= 2
            data = data.copyOf(newCap)
        }

        fun writeByte(v: Int) {
            ensure(1)
            data[length++] = (v and 0xFF).toByte()
        }

        fun writeShort(v: Int) {
            val b = ByteBuffer.allocate(2).order(order).putShort(v.toShort()).array()
            writeBytes(b)
        }

        fun writeInt(v: Int) {
            val b = ByteBuffer.allocate(4).order(order).putInt(v).array()
            writeBytes(b)
        }

        fun writeBytes(bytes: ByteArray) {
            ensure(bytes.size)
            System.arraycopy(bytes, 0, data, length, bytes.size)
            length += bytes.size
        }

        fun patchAt(offset: Int, bytes: ByteArray) {
            System.arraycopy(bytes, 0, data, offset, bytes.size)
        }

        fun toByteArray(): ByteArray = data.copyOf(length)
    }
}
