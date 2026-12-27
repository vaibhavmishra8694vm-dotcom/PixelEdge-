package com.example.core.imaging.raw

import com.example.core.common.AppResult
import com.example.core.common.ErrorReason
import kotlinx.coroutines.ensureActive
import java.io.IOException
import kotlin.coroutines.coroutineContext
import kotlin.math.max
import kotlin.math.min

/**
 * Pure-Kotlin DNG pixel decoder supporting:
 * - Uncompressed (compression = 1) packed 8/10/12/14/16-bit Bayer rows in strips or tiles
 * - Lossless JPEG (compression = 7) single- or multi-strip/tile layouts
 *
 * Uses bounded chunk reads via [RandomAccessByteReader] and caches decoded blocks gently so
 * multi-tile 50MP DNGs never allocate multiple full-size buffers simultaneously.
 */
class DngRawDecoder(
    private val reader: RandomAccessByteReader,
    val metadata: DngMetadata
) {

    /**
     * Decodes a rectangular region in **active-area coordinates** (aligned to even CFA parity
     * when [alignEvenParity] is true) directly into a single-channel 16-bit [RawBayerRegion].
     */
    suspend fun decodeBayerRegion(
        activeLeft: Int,
        activeTop: Int,
        activeRight: Int,
        activeBottom: Int,
        alignEvenParity: Boolean = true,
        onProgress: ((RawDecodeProgress) -> Unit)? = null
    ): AppResult<RawBayerRegion> {
        val aa = metadata.activeArea
        val rawL = (aa.left + activeLeft).coerceIn(aa.left, aa.right - 1)
        val rawT = (aa.top + activeTop).coerceIn(aa.top, aa.bottom - 1)
        val rawR = (aa.left + activeRight).coerceIn(rawL + 1, aa.right)
        val rawB = (aa.top + activeBottom).coerceIn(rawT + 1, aa.bottom)

        val l = if (alignEvenParity) rawL and 1.inv() else rawL
        val t = if (alignEvenParity) rawT and 1.inv() else rawT
        val outW = (rawR - l).coerceAtLeast(1)
        val outH = (rawB - t).coerceAtLeast(1)

        val layout = metadata.storage
        val outSamples = ShortArray(outW * outH)

        val minCol = (l / layout.blockWidth).coerceIn(0, layout.blocksPerRow - 1)
        val maxCol = ((l + outW - 1) / layout.blockWidth).coerceIn(minCol, layout.blocksPerRow - 1)
        val minRow = (t / layout.blockHeight).coerceIn(0, layout.blocksPerCol - 1)
        val maxRow = ((t + outH - 1) / layout.blockHeight).coerceIn(minRow, layout.blocksPerCol - 1)
        val totalBlocks = ((maxRow - minRow + 1) * (maxCol - minCol + 1)).coerceAtLeast(1)
        var doneBlocks = 0

        try {
            for (br in minRow..maxRow) {
                for (bc in minCol..maxCol) {
                    coroutineContext.ensureActive()
                    val blockIdx = br * layout.blocksPerRow + bc
                    val blockSamples = decodeBlock(blockIdx)
                    val blockOriginX = bc * layout.blockWidth
                    val blockOriginY = br * layout.blockHeight
                    val blockValidW = min(layout.blockWidth, metadata.width - blockOriginX)
                    val blockValidH = min(layout.blockHeight, metadata.height - blockOriginY)

                    val copyL = max(l, blockOriginX)
                    val copyT = max(t, blockOriginY)
                    val copyR = min(l + outW, blockOriginX + blockValidW)
                    val copyB = min(t + outH, blockOriginY + blockValidH)

                    for (y in copyT until copyB) {
                        val srcRow = (y - blockOriginY) * layout.blockWidth + (copyL - blockOriginX)
                        val dstRow = (y - t) * outW + (copyL - l)
                        val len = copyR - copyL
                        System.arraycopy(blockSamples, srcRow, outSamples, dstRow, len)
                    }
                    doneBlocks++
                    onProgress?.invoke(
                        RawDecodeProgress(
                            fraction = (doneBlocks.toFloat() / totalBlocks.toFloat()).coerceIn(0f, 1f),
                            stageLabel = if (layout.isTiled) {
                                "Decoding RAW tile $doneBlocks/$totalBlocks…"
                            } else {
                                "Decoding RAW strip $doneBlocks/$totalBlocks…"
                            }
                        )
                    )
                }
            }
            return AppResult.Success(
                RawBayerRegion(
                    width = outW,
                    height = outH,
                    originX = l - aa.left,
                    originY = t - aa.top,
                    samples = outSamples
                )
            )
        } catch (ce: kotlinx.coroutines.CancellationException) {
            throw ce
        } catch (oom: OutOfMemoryError) {
            return AppResult.Error(
                message = "DNG region exceeds available memory.",
                cause = oom,
                reason = ErrorReason.IO_FAILURE
            )
        } catch (tEx: Throwable) {
            return AppResult.Error(
                message = "Failed to decode DNG pixels: ${tEx.message ?: "corrupted data"}",
                cause = tEx,
                reason = ErrorReason.CORRUPTED_IMAGE
            )
        }
    }

    /**
     * Decodes a fast downscaled Bayer region by sampling **only** the required pixels into a
     * small target grid (avoiding allocating a full 50MP Bayer plane during interactive preview
     * for tiled DNGs). For single-strip DNGs, streams strip chunks and discards non-sampled rows.
     */
    suspend fun decodeSubsampledBayerProxy(
        targetMaxDim: Int,
        onProgress: ((RawDecodeProgress) -> Unit)? = null
    ): AppResult<RawBayerRegion> {
        val aa = metadata.activeArea
        val cropL = aa.left + metadata.defaultCropOriginX.toInt()
        val cropT = aa.top + metadata.defaultCropOriginY.toInt()
        val cropW = metadata.effectiveWidth
        val cropH = metadata.effectiveHeight
        val maxSide = max(cropW, cropH)
        // Step must be an even integer so Bayer 2x2 parity stays preserved for clean demosaic!
        val rawRatio = (maxSide.toFloat() / targetMaxDim.coerceAtLeast(256).toFloat())
        val step = if (rawRatio <= 1.25f) 1 else (rawRatio.toInt().coerceAtLeast(2) and 1.inv()).coerceAtLeast(2)
        if (step == 1) {
            return decodeBayerRegion(
                activeLeft = metadata.defaultCropOriginX.toInt(),
                activeTop = metadata.defaultCropOriginY.toInt(),
                activeRight = metadata.defaultCropOriginX.toInt() + cropW,
                activeBottom = metadata.defaultCropOriginY.toInt() + cropH,
                alignEvenParity = true,
                onProgress = onProgress
            )
        }

        // Preserve 2x2 CFA phase by ensuring proxy samples even/odd pairs at `(y0, x0), (y0, x0+1), ...`
        val pairsW = (cropW / step).coerceAtLeast(1)
        val pairsH = (cropH / step).coerceAtLeast(1)
        val outW = pairsW * 2
        val outH = pairsH * 2
        val out = ShortArray(outW * outH)

        val layout = metadata.storage
        val totalBlocks = layout.blockCount.coerceAtLeast(1)
        val alignedCropL = cropL and 1.inv()
        val alignedCropT = cropT and 1.inv()

        return try {
            for (br in 0 until layout.blocksPerCol) {
                val blockY0 = br * layout.blockHeight
                val blockY1 = min(blockY0 + layout.blockHeight, metadata.height)
                if (blockY1 <= alignedCropT || blockY0 >= alignedCropT + cropH) continue

                for (bc in 0 until layout.blocksPerRow) {
                    coroutineContext.ensureActive()
                    val blockX0 = bc * layout.blockWidth
                    val blockX1 = min(blockX0 + layout.blockWidth, metadata.width)
                    if (blockX1 <= alignedCropL || blockX0 >= alignedCropL + cropW) continue

                    val blockIdx = br * layout.blocksPerRow + bc
                    val blockSamples = decodeBlock(blockIdx)
                    val blockH = min(layout.blockHeight, metadata.height - blockY0)

                    // Sample every `step` super-pixel keeping exact 2x2 Bayer cell intact
                    val pyStart = max(0, (blockY0 - alignedCropT + step - 1) / step)
                    val pyEnd = min(pairsH, (blockY1 - alignedCropT - 1) / step + 1)
                    val pxStart = max(0, (blockX0 - alignedCropL + step - 1) / step)
                    val pxEnd = min(pairsW, (blockX1 - alignedCropL - 1) / step + 1)

                    for (py in pyStart until pyEnd) {
                        val srcY = (alignedCropT + py * step).coerceIn(blockY0, blockY0 + blockH - 1)
                        val srcY1 = (srcY + 1).coerceIn(blockY0, blockY0 + blockH - 1)
                        val localY0 = srcY - blockY0
                        val localY1 = srcY1 - blockY0
                        val dstRow0 = (py * 2) * outW
                        val dstRow1 = dstRow0 + outW

                        for (px in pxStart until pxEnd) {
                            val srcX = (alignedCropL + px * step).coerceIn(blockX0, blockX1 - 1)
                            val srcX1 = (srcX + 1).coerceIn(blockX0, blockX1 - 1)
                            val lx0 = srcX - blockX0
                            val lx1 = srcX1 - blockX0
                            val dx = px * 2
                            out[dstRow0 + dx] = blockSamples[localY0 * layout.blockWidth + lx0]
                            out[dstRow0 + dx + 1] = blockSamples[localY0 * layout.blockWidth + lx1]
                            out[dstRow1 + dx] = blockSamples[localY1 * layout.blockWidth + lx0]
                            out[dstRow1 + dx + 1] = blockSamples[localY1 * layout.blockWidth + lx1]
                        }
                    }

                    onProgress?.invoke(
                        RawDecodeProgress(
                            fraction = ((blockIdx + 1).toFloat() / totalBlocks.toFloat()).coerceIn(0f, 1f),
                            stageLabel = "Developing RAW proxy… ${((blockIdx + 1) * 100 / totalBlocks)}%"
                        )
                    )
                }
            }
            AppResult.Success(
                RawBayerRegion(
                    width = outW,
                    height = outH,
                    originX = alignedCropL - aa.left,
                    originY = alignedCropT - aa.top,
                    samples = out
                )
            )
        } catch (ce: kotlinx.coroutines.CancellationException) {
            throw ce
        } catch (oom: OutOfMemoryError) {
            AppResult.Error("DNG proxy exceeds available memory.", cause = oom, reason = ErrorReason.IO_FAILURE)
        } catch (tEx: Throwable) {
            AppResult.Error(
                message = "Failed to decode RAW proxy: ${tEx.message ?: "corrupted data"}",
                cause = tEx,
                reason = ErrorReason.CORRUPTED_IMAGE
            )
        }
    }

    @Throws(IOException::class)
    private fun decodeBlock(blockIndex: Int): ShortArray {
        val layout = metadata.storage
        if (blockIndex !in 0 until layout.blockCount) {
            throw IOException("DNG block index $blockIndex out of range")
        }
        val offset = layout.offsets[blockIndex]
        val byteCount = layout.byteCounts[blockIndex]
        if (byteCount <= 0L || byteCount > RandomAccessByteReader.DEFAULT_MAX_CHUNK_BYTES) {
            throw IOException("Invalid DNG block size ($byteCount bytes)")
        }
        val rawBytes = reader.readExact(offset, byteCount.toInt())
        val blockRow = blockIndex / layout.blocksPerRow
        val actualRows = if (layout.isTiled) {
            layout.blockHeight
        } else {
            min(layout.blockHeight, metadata.height - blockRow * layout.blockHeight)
        }

        return when (metadata.compression) {
            DngCompression.UNCOMPRESSED -> unpackUncompressed(
                data = rawBytes,
                width = layout.blockWidth,
                height = actualRows,
                fullBlockHeight = layout.blockHeight,
                bitsPerSample = metadata.bitsPerSample,
                littleEndian = metadata.littleEndian
            )
            DngCompression.LOSSLESS_JPEG -> LosslessJpegDecoder.decodeToU16(
                data = rawBytes,
                expectedWidth = layout.blockWidth,
                expectedHeight = layout.blockHeight
            )
            else -> throw IOException("Unsupported compression ${metadata.compression.displayName}")
        }
    }

    internal fun unpackUncompressed(
        data: ByteArray,
        width: Int,
        height: Int,
        fullBlockHeight: Int,
        bitsPerSample: Int,
        littleEndian: Boolean
    ): ShortArray {
        val out = ShortArray(width * fullBlockHeight)
        val totalPixels = width * height
        when (bitsPerSample) {
            16 -> {
                val maxRead = min(totalPixels, data.size / 2)
                for (i in 0 until maxRead) {
                    val off = i * 2
                    val v = if (littleEndian) {
                        (data[off].toInt() and 0xFF) or ((data[off + 1].toInt() and 0xFF) shl 8)
                    } else {
                        ((data[off].toInt() and 0xFF) shl 8) or (data[off + 1].toInt() and 0xFF)
                    }
                    out[i] = v.toShort()
                }
            }
            8 -> {
                val maxRead = min(totalPixels, data.size)
                for (i in 0 until maxRead) {
                    out[i] = (data[i].toInt() and 0xFF).toShort()
                }
            }
            else -> {
                // Packed MSB-first bitstream with TIFF/DNG byte-alignment at the end of each row
                if (bitsPerSample !in 1..15 || width <= 0 || height <= 0) return out
                val mask = (1 shl bitsPerSample) - 1
                val rowBits = width.toLong() * bitsPerSample.toLong()
                val rowBytes = ((rowBits + 7L) / 8L).toInt()
                for (y in 0 until height) {
                    val rowStart = y.toLong() * rowBytes.toLong()
                    if (rowStart >= data.size.toLong()) break
                    var bytePos = rowStart.toInt()
                    val rowEnd = min(data.size.toLong(), rowStart + rowBytes.toLong()).toInt()
                    val outRow = y * width
                    var acc = 0L
                    var bitsInAcc = 0
                    for (x in 0 until width) {
                        while (bitsInAcc < bitsPerSample && bytePos < rowEnd) {
                            acc = (acc shl 8) or (data[bytePos++].toLong() and 0xFFL)
                            bitsInAcc += 8
                        }
                        if (bitsInAcc >= bitsPerSample) {
                            bitsInAcc -= bitsPerSample
                            out[outRow + x] = ((acc ushr bitsInAcc).toInt() and mask).toShort()
                            acc = acc and ((1L shl bitsInAcc) - 1L)
                        } else {
                            break
                        }
                    }
                }
            }
        }
        return out
    }

    companion object {
        fun open(reader: RandomAccessByteReader): AppResult<DngRawDecoder> {
            return when (val parsed = DngIfdParser.parse(reader)) {
                is AppResult.Success -> {
                    val meta = parsed.data
                    if (meta.isLinearDng || meta.samplesPerPixel != 1 || !meta.isCfaBayer) {
                        AppResult.Error(
                            message = "Non-Bayer LinearRaw DNG (${meta.samplesPerPixel}ch, photometric ${meta.photometricInterpretation}) uses preview fallback.",
                            reason = ErrorReason.UNSUPPORTED_MIME
                        )
                    } else {
                        AppResult.Success(DngRawDecoder(reader, meta))
                    }
                }
                is AppResult.Error -> parsed
                AppResult.Loading -> AppResult.Loading
            }
        }
    }
}
