package com.example.core.imaging.raw

import java.io.IOException

/**
 * Pure-Kotlin ITU-T T.81 Lossless JPEG (SOF3 / LJ92) decoder used by DNG Compression = 7.
 *
 * Supports:
 * - Huffman tables (`DHT`) with 1..16-bit canonical codes
 * - Predictors 0..7 (standard DNG uses 1, 5, 6, 7)
 * - Point transform (`Pt`) and 8..16-bit sample precision
 * - Single-component and multi-component interleaved scans (e.g., 2-column Bayer pairs)
 * - `0xFF00` byte unstuffing and restart intervals (`DRI` / `RST0..RST7`)
 * - Strict bounds checking so malformed files fail cleanly instead of hanging or crashing.
 */
object LosslessJpegDecoder {

    private const val MARKER_SOI = 0xD8
    private const val MARKER_EOI = 0xD9
    private const val MARKER_SOF3 = 0xC3
    private const val MARKER_DHT = 0xC4
    private const val MARKER_SOS = 0xDA
    private const val MARKER_DRI = 0xDD
    private const val MARKER_RST0 = 0xD0
    private const val MARKER_RST7 = 0xD7

    private class HuffmanTable {
        val counts = IntArray(17)
        val symbols = IntArray(256)
        val maxCode = IntArray(17) { -1 }
        val minCode = IntArray(17)
        val valPtr = IntArray(17)
        var symbolCount = 0

        // Fast 8-bit lookup: low 8 bits = symbol, bits 8..15 = bit length (0 means slow path)
        val fastLut = IntArray(256)

        fun build() {
            var code = 0
            var k = 0
            for (len in 1..16) {
                val count = counts[len]
                if (count < 0 || k + count > symbols.size) {
                    throw IOException("Invalid Huffman table symbol count at bit length $len")
                }
                val maxCodesForLen = 1 shl len
                if (count > maxCodesForLen || code + count > maxCodesForLen) {
                    throw IOException("Invalid Huffman table: oversubscribed at bit length $len")
                }
                if (count > 0) {
                    valPtr[len] = k
                    minCode[len] = code
                    maxCode[len] = code + count - 1
                    k += count
                    code += count
                } else {
                    maxCode[len] = -1
                }
                code = code shl 1
            }
            if (k == 0) {
                throw IOException("Invalid Huffman table: empty symbol list")
            }
            symbolCount = k

            java.util.Arrays.fill(fastLut, 0)
            for (len in 1..8) {
                if (maxCode[len] < 0) continue
                val shift = 8 - len
                for (c in minCode[len]..maxCode[len]) {
                    val symIdx = valPtr[len] + (c - minCode[len])
                    if (symIdx !in 0 until symbolCount) {
                        throw IOException("Invalid Huffman table: symbol index out of range")
                    }
                    val sym = symbols[symIdx]
                    val entry = (len shl 8) or (sym and 0xFF)
                    val base = c shl shift
                    val span = 1 shl shift
                    if (base < 0 || base + span > fastLut.size) {
                        throw IOException("Invalid Huffman table: code exceeds 8-bit LUT bounds")
                    }
                    for (i in 0 until span) {
                        fastLut[base + i] = entry
                    }
                }
            }
        }
    }

    private class ComponentInfo(
        val id: Int,
        val hSample: Int,
        val vSample: Int,
        var dcTableId: Int = 0
    )

    private class BitReader(
        private val data: ByteArray,
        startOffset: Int
    ) {
        private var pos = startOffset
        private var bitBuf = 0L
        private var bitsAvail = 0
        var hitMarker = false

        fun fillBits(needed: Int) {
            while (bitsAvail < needed && !hitMarker) {
                if (pos >= data.size) {
                    hitMarker = true
                    break
                }
                val b = data[pos++].toInt() and 0xFF
                if (b == 0xFF) {
                    if (pos >= data.size) {
                        hitMarker = true
                        break
                    }
                    val next = data[pos].toInt() and 0xFF
                    if (next == 0x00) {
                        pos++ // stuffed 0xFF literal byte
                    } else if (next == 0xFF) {
                        // fill byte; retry
                        continue
                    } else {
                        // real marker reached; leave pos pointing to 0xFF
                        pos--
                        hitMarker = true
                        break
                    }
                }
                bitBuf = (bitBuf shl 8) or b.toLong()
                bitsAvail += 8
            }
        }

        fun peekBits(n: Int): Int {
            if (bitsAvail < n) fillBits(n)
            if (bitsAvail < n) {
                return ((bitBuf shl (n - bitsAvail)) and ((1L shl n) - 1L)).toInt()
            }
            return ((bitBuf ushr (bitsAvail - n)) and ((1L shl n) - 1L)).toInt()
        }

        fun readBits(n: Int): Int {
            if (n == 0) return 0
            if (bitsAvail < n) fillBits(n)
            if (bitsAvail < n) {
                // Graceful pad at EOF
                val shifted = (bitBuf shl (n - bitsAvail)) and ((1L shl n) - 1L)
                bitsAvail = 0
                bitBuf = 0L
                return shifted.toInt()
            }
            bitsAvail -= n
            val res = (bitBuf ushr bitsAvail) and ((1L shl n) - 1L)
            bitBuf = bitBuf and ((1L shl bitsAvail) - 1L)
            return res.toInt()
        }

        fun decodeHuffman(table: HuffmanTable): Int {
            if (bitsAvail < 8 && !hitMarker) fillBits(8)
            if (bitsAvail >= 8) {
                val idx = ((bitBuf ushr (bitsAvail - 8)) and 0xFFL).toInt()
                val fast = table.fastLut[idx]
                if (fast != 0) {
                    val len = fast ushr 8
                    bitsAvail -= len
                    bitBuf = bitBuf and ((1L shl bitsAvail) - 1L)
                    return fast and 0xFF
                }
            }
            var code = 0
            for (len in 1..16) {
                code = (code shl 1) or readBits(1)
                val maxC = table.maxCode[len]
                if (maxC >= 0 && code <= maxC) {
                    val ptr = table.valPtr[len] + (code - table.minCode[len])
                    if (ptr in 0 until table.symbolCount) {
                        return table.symbols[ptr]
                    }
                    throw IOException("Huffman symbol index out of range")
                }
            }
            throw IOException("Invalid Huffman code in lossless JPEG stream")
        }

        fun receiveDiff(cat: Int): Int {
            if (cat == 0) return 0
            if (cat == 16) return 32768 // ITU-T T.81 special case for 16-bit lossless JPEG
            if (cat > 16) throw IOException("Invalid lossless JPEG difference category: $cat")
            val bits = readBits(cat)
            val half = 1 shl (cat - 1)
            return if (bits < half) {
                bits - ((1 shl cat) - 1)
            } else {
                bits
            }
        }

        fun consumeRestartMarker() {
            bitBuf = 0L
            bitsAvail = 0
            hitMarker = false
            while (pos + 1 < data.size) {
                val b = data[pos].toInt() and 0xFF
                if (b != 0xFF) {
                    pos++
                    continue
                }
                val next = data[pos + 1].toInt() and 0xFF
                if (next == 0xFF) {
                    pos++
                    continue
                }
                if (next in MARKER_RST0..MARKER_RST7) {
                    pos += 2
                    return
                }
                // Stop before EOI or another marker
                return
            }
        }
    }

    /**
     * Decodes a single lossless-JPEG compressed strip/tile payload into row-major unsigned 16-bit
     * sample values (`ShortArray` of size `outWidth * outHeight`).
     *
     * Note: Many DNG writers store a Bayer row of width `W` as 2 components of width `W/2`
     * (interleaved `[comp0, comp1]`), or 4 components for `2x2` tiles. The decoder outputs all
     * scan components interleaved directly into row-major pixel order.
     */
    @Throws(IOException::class)
    fun decodeToU16(
        data: ByteArray,
        expectedWidth: Int,
        expectedHeight: Int,
        dest: ShortArray? = null
    ): ShortArray {
        if (data.size < 4 || (data[0].toInt() and 0xFF) != 0xFF || (data[1].toInt() and 0xFF) != MARKER_SOI) {
            throw IOException("Missing JPEG SOI marker in lossless JPEG chunk")
        }

        var pos = 2
        var precision = 0
        var sofWidth = 0
        var sofHeight = 0
        var components = emptyArray<ComponentInfo>()
        val huffTables = arrayOfNulls<HuffmanTable>(4)
        var restartInterval = 0
        var predictor = 1
        var pointTransform = 0
        var scanOrder = IntArray(0)
        var sosDataStart = -1

        while (pos + 1 < data.size) {
            if ((data[pos].toInt() and 0xFF) != 0xFF) {
                throw IOException("Unexpected byte while scanning lossless JPEG markers at $pos")
            }
            while (pos < data.size && (data[pos].toInt() and 0xFF) == 0xFF) pos++
            if (pos >= data.size) break
            val marker = data[pos++].toInt() and 0xFF
            if (marker == MARKER_EOI) break
            if (marker == 0x00 || marker in MARKER_RST0..MARKER_RST7) continue

            if (pos + 2 > data.size) throw IOException("Truncated JPEG marker length")
            val segLen = readU16BE(data, pos)
            if (segLen < 2 || pos + segLen > data.size) {
                throw IOException("Invalid JPEG segment length ($segLen) for marker 0x${marker.toString(16)}")
            }
            val segStart = pos + 2

            when (marker) {
                MARKER_SOF3 -> {
                    if (segLen < 8) throw IOException("Truncated SOF3 header")
                    precision = data[segStart].toInt() and 0xFF
                    sofHeight = readU16BE(data, segStart + 1)
                    sofWidth = readU16BE(data, segStart + 3)
                    val nf = data[segStart + 5].toInt() and 0xFF
                    if (precision !in 2..16 || sofWidth <= 0 || sofHeight <= 0 || nf <= 0 || nf > 4) {
                        throw IOException("Unsupported SOF3 params: p=$precision ${sofWidth}x${sofHeight} nf=$nf")
                    }
                    if (segLen < 8 + nf * 3) throw IOException("Truncated SOF3 component specs")
                    components = Array(nf) { i ->
                        val base = segStart + 6 + i * 3
                        val id = data[base].toInt() and 0xFF
                        val hv = data[base + 1].toInt() and 0xFF
                        ComponentInfo(id, (hv ushr 4).coerceAtLeast(1), (hv and 0x0F).coerceAtLeast(1))
                    }
                }
                MARKER_DHT -> {
                    var p = segStart
                    val segEnd = pos + segLen
                    while (p < segEnd) {
                        val tcTh = data[p++].toInt() and 0xFF
                        val th = tcTh and 0x0F
                        if (th >= 4 || p + 16 > segEnd) throw IOException("Malformed DHT segment")
                        val table = HuffmanTable()
                        var totalSyms = 0
                        for (len in 1..16) {
                            val c = data[p++].toInt() and 0xFF
                            table.counts[len] = c
                            totalSyms += c
                        }
                        if (totalSyms > 256 || p + totalSyms > segEnd) {
                            throw IOException("Invalid Huffman symbol count ($totalSyms)")
                        }
                        for (i in 0 until totalSyms) {
                            table.symbols[i] = data[p++].toInt() and 0xFF
                        }
                        table.build()
                        huffTables[th] = table
                    }
                }
                MARKER_DRI -> {
                    if (segLen < 4) throw IOException("Truncated DRI segment")
                    restartInterval = readU16BE(data, segStart)
                }
                MARKER_SOS -> {
                    if (components.isEmpty()) throw IOException("SOS before SOF3")
                    val ns = data[segStart].toInt() and 0xFF
                    if (ns <= 0 || ns != components.size || segLen < 6 + ns * 2) {
                        throw IOException("Unsupported SOS component count ($ns)")
                    }
                    scanOrder = IntArray(ns)
                    for (i in 0 until ns) {
                        val cs = data[segStart + 1 + i * 2].toInt() and 0xFF
                        val tdTa = data[segStart + 2 + i * 2].toInt() and 0xFF
                        val td = (tdTa ushr 4) and 0x0F
                        val compIdx = components.indexOfFirst { it.id == cs }.takeIf { it >= 0 } ?: i
                        components[compIdx].dcTableId = td
                        scanOrder[i] = compIdx
                    }
                    predictor = (data[segStart + 1 + ns * 2].toInt() and 0xFF).coerceIn(0, 7)
                    pointTransform = data[segStart + 3 + ns * 2].toInt() and 0x0F
                    sosDataStart = pos + segLen
                    break
                }
            }
            pos += segLen
        }

        if (sosDataStart < 0 || components.isEmpty()) {
            throw IOException("Lossless JPEG stream missing SOF3 or SOS segment")
        }

        val nc = components.size
        val totalPixels = sofWidth.toLong() * nc.toLong() * sofHeight.toLong()
        val expectedPixels = expectedWidth.toLong() * expectedHeight.toLong()
        if (totalPixels <= 0L || totalPixels > 200_000_000L) {
            throw IOException("Lossless JPEG decoded size out of bounds ($totalPixels)")
        }

        val outW = expectedWidth.coerceAtLeast(1)
        val outH = expectedHeight.coerceAtLeast(1)
        val output = if (dest != null && dest.size >= (expectedPixels.toInt())) {
            dest
        } else {
            ShortArray(expectedPixels.toInt())
        }

        val defaultPred = 1 shl (precision - pointTransform - 1).coerceAtLeast(0)
        val sampleMask = (1 shl precision) - 1
        val prevRow = IntArray(sofWidth * nc)
        val currRow = IntArray(sofWidth * nc)
        val reader = BitReader(data, sosDataStart)

        val tables = Array(nc) { i ->
            val th = components[scanOrder[i]].dcTableId
            huffTables.getOrNull(th) ?: throw IOException("Missing Huffman table $th")
        }

        var mcuCounter = 0
        var usePredictor1ForRow = true
        for (y in 0 until sofHeight) {
            if (y > 0) {
                usePredictor1ForRow = false
            }
            for (x in 0 until sofWidth) {
                var isRestartStart = (x == 0 && y == 0)
                if (restartInterval > 0 && mcuCounter > 0 && mcuCounter % restartInterval == 0) {
                    reader.consumeRestartMarker()
                    isRestartStart = true
                    usePredictor1ForRow = true
                }
                val rowIdxBase = x * nc
                for (c in 0 until nc) {
                    val colIdx = rowIdxBase + c
                    val pred = when {
                        isRestartStart -> defaultPred
                        x == 0 -> prevRow[c]
                        usePredictor1ForRow -> currRow[(x - 1) * nc + c]
                        else -> predict(
                            predictor = predictor,
                            ra = currRow[(x - 1) * nc + c],
                            rb = prevRow[colIdx],
                            rc = prevRow[(x - 1) * nc + c]
                        )
                    }
                    val cat = reader.decodeHuffman(tables[c])
                    val diff = reader.receiveDiff(cat)
                    // 16-bit arithmetic wrap per ITU-T T.81 lossless mode
                    val value = ((pred + diff) and 0xFFFF)
                    currRow[colIdx] = value
                }
                mcuCounter++
            }

            // Write row into output buffer respecting expected stride/height
            if (y < outH) {
                val outRowBase = y * outW
                val maxCopy = minOf(sofWidth * nc, outW)
                if (pointTransform == 0) {
                    for (i in 0 until maxCopy) {
                        output[outRowBase + i] = (currRow[i] and sampleMask).toShort()
                    }
                } else {
                    for (i in 0 until maxCopy) {
                        output[outRowBase + i] = ((currRow[i] shl pointTransform) and sampleMask).toShort()
                    }
                }
            }
            System.arraycopy(currRow, 0, prevRow, 0, sofWidth * nc)
        }
        return output
    }

    private fun predict(predictor: Int, ra: Int, rb: Int, rc: Int): Int = when (predictor) {
        0 -> 0
        1 -> ra
        2 -> rb
        3 -> rc
        4 -> ra + rb - rc
        5 -> ra + ((rb - rc) shr 1)
        6 -> rb + ((ra - rc) shr 1)
        7 -> (ra + rb) shr 1
        else -> ra
    }

    private fun readU16BE(b: ByteArray, off: Int): Int =
        ((b[off].toInt() and 0xFF) shl 8) or (b[off + 1].toInt() and 0xFF)
}
