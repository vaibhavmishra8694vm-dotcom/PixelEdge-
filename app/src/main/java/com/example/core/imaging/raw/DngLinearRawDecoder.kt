package com.example.core.imaging.raw

import android.graphics.BitmapFactory
import com.example.core.common.AppConstants
import com.example.core.common.AppResult
import com.example.core.common.ErrorReason
import com.example.core.imaging.DisplayColorTarget
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteOrder
import java.nio.MappedByteBuffer
import java.nio.channels.FileChannel
import java.util.UUID
import java.util.zip.DataFormatException
import java.util.zip.Inflater
import kotlin.coroutines.coroutineContext
import kotlin.math.max
import kotlin.math.min

/**
 * Pure-Kotlin decoder for demosaiced **LinearRaw DNG** (`PhotometricInterpretation = 34892`,
 * e.g. Apple ProRAW, Samsung Expert RAW, Adobe linear DNG).
 *
 * Supports:
 * - Strip and tile storage layouts, chunky (`PlanarConfiguration = 1`) and planar (`2`)
 * - 3-sample RGB and 4-sample RGBX (ignoring the 4th channel honestly)
 * - 8/10/12/14/16-bit unsigned integer, 16-bit IEEE half-float, and 32-bit IEEE float
 * - Compressions:
 *   - Uncompressed (`1`)
 *   - Lossless JPEG SOF3 (`7`, 3/4-component chunky or 1-component planar)
 *   - Deflate (`8` / `32946`) with predictors `1` (none), `2` (horizontal diff),
 *     `3` (TIFF floating-point), `34894` (DNG float 2x), and `34895` (DNG float 4x)
 *   - Lossy DNG (`34892`) decoding each JPEG tile with Android's decoder (honestly 8-bit)
 * - Memory safety:
 *   - Never allocates a full 50 MP float image in RAM.
 *   - For non-random-access single-strip / Deflate files, optionally materializes a temporary
 *     16-bit half-float RGB cache file in `cacheDir/pixeledge_decode_cache/` mapped via
 *     `MappedByteBuffer` after checking free storage headroom. Deleted on `close()` and on app start.
 */
class DngLinearRawDecoder(
    private val reader: RandomAccessByteReader,
    val metadata: DngMetadata,
    private val cacheRootDir: File? = null
) : Closeable {

    private var mmapFile: File? = null
    private var mmapRaf: RandomAccessFile? = null
    private var mmapBuffer: MappedByteBuffer? = null

    /**
     * Decodes a fast downscaled preview proxy directly into a compact [LinearRgba16FBuffer]
     * without allocating a full-resolution image in memory.
     */
    suspend fun decodeSubsampledLinearProxy(
        targetMaxDim: Int,
        target: DisplayColorTarget = DisplayColorTarget.SRGB_DISPLAY,
        applyCameraToneCurve: Boolean = false,
        onProgress: ((RawDecodeProgress) -> Unit)? = null
    ): AppResult<LinearRgba16FBuffer> {
        val aa = metadata.activeArea
        val cropL = aa.left + metadata.defaultCropOriginX.toInt()
        val cropT = aa.top + metadata.defaultCropOriginY.toInt()
        val cropW = metadata.effectiveWidth
        val cropH = metadata.effectiveHeight
        val maxSide = max(cropW, cropH)
        val safeTarget = targetMaxDim.coerceIn(256, 2048)
        val step = if (maxSide <= safeTarget) 1 else (maxSide.toFloat() / safeTarget.toFloat()).toInt().coerceAtLeast(1)

        val sampledW = ((cropW + step - 1) / step).coerceAtLeast(1)
        val sampledH = ((cropH + step - 1) / step).coerceAtLeast(1)
        val swaps = DngMetadata.swapsAxes(metadata.orientation)
        val outW = if (swaps) sampledH else sampledW
        val outH = if (swaps) sampledW else sampledH
        val devParams = RawColorMath.buildLinearDevelopParams(
            meta = metadata,
            target = target,
            applyCameraToneCurve = applyCameraToneCurve
        )

        return try {
            val out = LinearRgba16FBuffer.allocateDirect(outW, outH)
            val dst = out.halfFloatRgba
            val oneHalf = HalfFloatCodec.floatToHalf(1f)
            val tmpRgb = FloatArray(3)
            val layout = metadata.storage
            val totalBlocks = (layout.blocksPerRow * layout.blocksPerCol).coerceAtLeast(1)
            var doneBlocks = 0

            val existingMmap = mmapBuffer
            if (existingMmap != null) {
                for (py in 0 until sampledH) {
                    coroutineContext.ensureActive()
                    val absY = (cropT + py * step).coerceIn(0, metadata.height - 1)
                    for (px in 0 until sampledW) {
                        val absX = (cropL + px * step).coerceIn(0, metadata.width - 1)
                        val offset = checkedMmapRgbOffset(absX, absY, metadata.width, existingMmap.limit())
                        val r = HalfFloatCodec.halfToFloat(existingMmap.getShort(offset))
                        val g = HalfFloatCodec.halfToFloat(existingMmap.getShort(offset + 2))
                        val b = HalfFloatCodec.halfToFloat(existingMmap.getShort(offset + 4))
                        RawColorMath.developLinearRgbPixel(r, g, b, absX, absY, devParams, tmpRgb)
                        val (dx, dy) = RawColorMath.mapOrientedPixel(px, py, sampledW, sampledH, metadata.orientation)
                        val dIdx = (dy * outW + dx) * 4
                        dst.put(dIdx, HalfFloatCodec.floatToHalf(tmpRgb[0]))
                        dst.put(dIdx + 1, HalfFloatCodec.floatToHalf(tmpRgb[1]))
                        dst.put(dIdx + 2, HalfFloatCodec.floatToHalf(tmpRgb[2]))
                        dst.put(dIdx + 3, oneHalf)
                    }
                    if (py % 32 == 0) {
                        onProgress?.invoke(
                            RawDecodeProgress(
                                fraction = (py.toFloat() / sampledH.toFloat()).coerceIn(0f, 1f),
                                stageLabel = "Developing LinearRaw proxy… ${((py * 100) / sampledH)}%"
                            )
                        )
                    }
                }
                dst.position(0)
                return AppResult.Success(out)
            }

            // Stream block-by-block so we never hold more than one decoded tile/strip at a time.
            for (br in 0 until layout.blocksPerCol) {
                val blockY0 = br * layout.blockHeight
                val blockY1 = min(blockY0 + layout.blockHeight, metadata.height)
                if (blockY1 <= cropT || blockY0 >= cropT + cropH) continue

                for (bc in 0 until layout.blocksPerRow) {
                    coroutineContext.ensureActive()
                    val blockX0 = bc * layout.blockWidth
                    val blockX1 = min(blockX0 + layout.blockWidth, metadata.width)
                    if (blockX1 <= cropL || blockX0 >= cropL + cropW) continue

                    val block = decodeRgbBlock(br, bc)
                    val pyStart = max(0, (blockY0 - cropT + step - 1) / step)
                    val pyEnd = min(sampledH, (blockY1 - cropT - 1) / step + 1)
                    val pxStart = max(0, (blockX0 - cropL + step - 1) / step)
                    val pxEnd = min(sampledW, (blockX1 - cropL - 1) / step + 1)

                    for (py in pyStart until pyEnd) {
                        val absY = (cropT + py * step).coerceIn(blockY0, blockY1 - 1)
                        val ly = absY - blockY0
                        val rowBase = ly * block.width * 3
                        for (px in pxStart until pxEnd) {
                            val absX = (cropL + px * step).coerceIn(blockX0, blockX1 - 1)
                            val lx = absX - blockX0
                            val sIdx = rowBase + lx * 3
                            RawColorMath.developLinearRgbPixel(
                                rawR = block.rgb[sIdx],
                                rawG = block.rgb[sIdx + 1],
                                rawB = block.rgb[sIdx + 2],
                                absX = absX,
                                absY = absY,
                                params = devParams,
                                outRgb = tmpRgb
                            )
                            val (dx, dy) = RawColorMath.mapOrientedPixel(px, py, sampledW, sampledH, metadata.orientation)
                            val dIdx = (dy * outW + dx) * 4
                            dst.put(dIdx, HalfFloatCodec.floatToHalf(tmpRgb[0]))
                            dst.put(dIdx + 1, HalfFloatCodec.floatToHalf(tmpRgb[1]))
                            dst.put(dIdx + 2, HalfFloatCodec.floatToHalf(tmpRgb[2]))
                            dst.put(dIdx + 3, oneHalf)
                        }
                    }

                    doneBlocks++
                    onProgress?.invoke(
                        RawDecodeProgress(
                            fraction = (doneBlocks.toFloat() / totalBlocks.toFloat()).coerceIn(0f, 1f),
                            stageLabel = if (layout.isTiled) {
                                "Decoding LinearRaw tile $doneBlocks/$totalBlocks…"
                            } else {
                                "Decoding LinearRaw strip $doneBlocks/$totalBlocks…"
                            }
                        )
                    )
                }
            }
            dst.position(0)
            AppResult.Success(out)
        } catch (ce: CancellationException) {
            throw ce
        } catch (oom: OutOfMemoryError) {
            AppResult.Error(
                message = "LinearRaw DNG exceeds available memory; using preview fallback.",
                cause = oom,
                reason = ErrorReason.IO_FAILURE
            )
        } catch (t: Throwable) {
            AppResult.Error(
                message = "Failed to decode LinearRaw DNG: ${t.message ?: "corrupted data"}",
                cause = t,
                reason = ErrorReason.CORRUPTED_IMAGE
            )
        }
    }

    /**
     * Decodes a rectangular region in **active-area coordinates** directly into a developed
     * [LinearRgba16FBuffer] (used by `DngRawExportAccessor` during tiled full-res export).
     */
    suspend fun decodeLinearRegionToRgba16F(
        activeLeft: Int,
        activeTop: Int,
        activeRight: Int,
        activeBottom: Int,
        target: DisplayColorTarget = DisplayColorTarget.SRGB_DISPLAY,
        applyCameraToneCurve: Boolean = false,
        orientation: Int = 1,
        onProgress: ((RawDecodeProgress) -> Unit)? = null
    ): AppResult<LinearRgba16FBuffer> {
        val aa = metadata.activeArea
        val rawL = (aa.left + activeLeft).coerceIn(aa.left, aa.right - 1)
        val rawT = (aa.top + activeTop).coerceIn(aa.top, aa.bottom - 1)
        val rawR = (aa.left + activeRight).coerceIn(rawL + 1, aa.right)
        val rawB = (aa.top + activeBottom).coerceIn(rawT + 1, aa.bottom)
        val regionW = (rawR - rawL).coerceAtLeast(1)
        val regionH = (rawB - rawT).coerceAtLeast(1)
        val swaps = DngMetadata.swapsAxes(orientation)
        val outW = if (swaps) regionH else regionW
        val outH = if (swaps) regionW else regionH
        val devParams = RawColorMath.buildLinearDevelopParams(
            meta = metadata,
            target = target,
            applyCameraToneCurve = applyCameraToneCurve
        )

        return try {
            val out = LinearRgba16FBuffer.allocateDirect(outW, outH)
            val dst = out.halfFloatRgba
            val oneHalf = HalfFloatCodec.floatToHalf(1f)
            val tmpRgb = FloatArray(3)

            val existingMmap = mmapBuffer
            if (existingMmap != null) {
                for (sy in 0 until regionH) {
                    coroutineContext.ensureActive()
                    val absY = (rawT + sy).coerceIn(0, metadata.height - 1)
                    for (sx in 0 until regionW) {
                        val absX = (rawL + sx).coerceIn(0, metadata.width - 1)
                        val offset = checkedMmapRgbOffset(absX, absY, metadata.width, existingMmap.limit())
                        val r = HalfFloatCodec.halfToFloat(existingMmap.getShort(offset))
                        val g = HalfFloatCodec.halfToFloat(existingMmap.getShort(offset + 2))
                        val b = HalfFloatCodec.halfToFloat(existingMmap.getShort(offset + 4))
                        RawColorMath.developLinearRgbPixel(r, g, b, absX, absY, devParams, tmpRgb)
                        val (dx, dy) = RawColorMath.mapOrientedPixel(sx, sy, regionW, regionH, orientation)
                        val dIdx = (dy * outW + dx) * 4
                        dst.put(dIdx, HalfFloatCodec.floatToHalf(tmpRgb[0]))
                        dst.put(dIdx + 1, HalfFloatCodec.floatToHalf(tmpRgb[1]))
                        dst.put(dIdx + 2, HalfFloatCodec.floatToHalf(tmpRgb[2]))
                        dst.put(dIdx + 3, oneHalf)
                    }
                }
                dst.position(0)
                return AppResult.Success(out)
            }

            val layout = metadata.storage
            val minCol = (rawL / layout.blockWidth).coerceIn(0, layout.blocksPerRow - 1)
            val maxCol = ((rawR - 1) / layout.blockWidth).coerceIn(minCol, layout.blocksPerRow - 1)
            val minRow = (rawT / layout.blockHeight).coerceIn(0, layout.blocksPerCol - 1)
            val maxRow = ((rawB - 1) / layout.blockHeight).coerceIn(minRow, layout.blocksPerCol - 1)
            val totalBlocks = ((maxRow - minRow + 1) * (maxCol - minCol + 1)).coerceAtLeast(1)
            var doneBlocks = 0

            for (br in minRow..maxRow) {
                for (bc in minCol..maxCol) {
                    coroutineContext.ensureActive()
                    val block = decodeRgbBlock(br, bc)
                    val bx0 = bc * layout.blockWidth
                    val by0 = br * layout.blockHeight
                    val copyL = max(rawL, bx0)
                    val copyT = max(rawT, by0)
                    val copyR = min(rawR, bx0 + min(block.width, metadata.width - bx0))
                    val copyB = min(rawB, by0 + min(block.height, metadata.height - by0))

                    for (absY in copyT until copyB) {
                        val ly = absY - by0
                        val sy = absY - rawT
                        val srcRow = ly * block.width * 3
                        for (absX in copyL until copyR) {
                            val lx = absX - bx0
                            val sx = absX - rawL
                            val sIdx = srcRow + lx * 3
                            RawColorMath.developLinearRgbPixel(
                                rawR = block.rgb[sIdx],
                                rawG = block.rgb[sIdx + 1],
                                rawB = block.rgb[sIdx + 2],
                                absX = absX,
                                absY = absY,
                                params = devParams,
                                outRgb = tmpRgb
                            )
                            val (dx, dy) = RawColorMath.mapOrientedPixel(sx, sy, regionW, regionH, orientation)
                            val dIdx = (dy * outW + dx) * 4
                            dst.put(dIdx, HalfFloatCodec.floatToHalf(tmpRgb[0]))
                            dst.put(dIdx + 1, HalfFloatCodec.floatToHalf(tmpRgb[1]))
                            dst.put(dIdx + 2, HalfFloatCodec.floatToHalf(tmpRgb[2]))
                            dst.put(dIdx + 3, oneHalf)
                        }
                    }

                    doneBlocks++
                    onProgress?.invoke(
                        RawDecodeProgress(
                            fraction = (doneBlocks.toFloat() / totalBlocks.toFloat()).coerceIn(0f, 1f),
                            stageLabel = "Reading LinearRaw block $doneBlocks/$totalBlocks…"
                        )
                    )
                }
            }
            dst.position(0)
            AppResult.Success(out)
        } catch (ce: CancellationException) {
            throw ce
        } catch (oom: OutOfMemoryError) {
            AppResult.Error(
                message = "LinearRaw region exceeds available memory.",
                cause = oom,
                reason = ErrorReason.IO_FAILURE
            )
        } catch (t: Throwable) {
            AppResult.Error(
                message = "Failed to decode LinearRaw region: ${t.message ?: "corrupted data"}",
                cause = t,
                reason = ErrorReason.CORRUPTED_IMAGE
            )
        }
    }

    /**
     * For non-random-access single-strip / Deflate LinearRaw files, decodes the image once into
     * a temporary half-float RGB cache file in `cacheDir/pixeledge_decode_cache/` and memory-maps
     * it for fast O(1) tile reads without holding the image in heap RAM.
     */
    suspend fun ensureMmapCacheIfNeeded(
        onProgress: ((RawDecodeProgress) -> Unit)? = null
    ): AppResult<Unit> {
        if (mmapBuffer != null) return AppResult.Success(Unit)
        val root = cacheRootDir ?: return AppResult.Success(Unit)
        if (metadata.isRandomAccessFriendly) return AppResult.Success(Unit)

        val totalBytes = metadata.width.toLong() * metadata.height.toLong() * 6L
        if (totalBytes <= 0L || totalBytes > Int.MAX_VALUE.toLong()) {
            return AppResult.Error(
                message = "LinearRaw image exceeds addressable cache size; using preview fallback.",
                reason = ErrorReason.IO_FAILURE
            )
        }
        // Avoid overhead for tiny test files (< 4 MB)
        if (totalBytes < 4L * 1024L * 1024L) return AppResult.Success(Unit)

        val scratchDir = File(root, AppConstants.DECODE_SCRATCH_CACHE_DIR).apply { mkdirs() }
        val requiredFree = totalBytes + MIN_FREE_SPACE_HEADROOM_BYTES
        val usable = runCatching { scratchDir.usableSpace }.getOrDefault(0L)
        if (usable < requiredFree) {
            return AppResult.Error(
                message = "Not enough free storage (${usable / (1024 * 1024)} MB free) to cache this LinearRaw file; using preview fallback.",
                reason = ErrorReason.IO_FAILURE
            )
        }

        val tmpFile = File(scratchDir, "$MMAP_FILE_PREFIX${UUID.randomUUID()}.fp16")
        return try {
            val layout = metadata.storage
            val raf = RandomAccessFile(tmpFile, "rw")
            try {
                raf.setLength(totalBytes)
                val rowBytes = ByteArray(metadata.width * 6)
                val totalBlocks = (layout.blocksPerRow * layout.blocksPerCol).coerceAtLeast(1)
                var done = 0
                for (br in 0 until layout.blocksPerCol) {
                    val by0 = br * layout.blockHeight
                    for (bc in 0 until layout.blocksPerRow) {
                        coroutineContext.ensureActive()
                        val block = decodeRgbBlock(br, bc)
                        val bx0 = bc * layout.blockWidth
                        val validW = min(block.width, metadata.width - bx0)
                        val validH = min(block.height, metadata.height - by0)
                        for (ly in 0 until validH) {
                            val srcRow = ly * block.width * 3
                            var p = 0
                            for (lx in 0 until validW) {
                                val sIdx = srcRow + lx * 3
                                val hR = HalfFloatCodec.floatToHalf(block.rgb[sIdx]).toInt()
                                val hG = HalfFloatCodec.floatToHalf(block.rgb[sIdx + 1]).toInt()
                                val hB = HalfFloatCodec.floatToHalf(block.rgb[sIdx + 2]).toInt()
                                rowBytes[p++] = (hR and 0xFF).toByte()
                                rowBytes[p++] = ((hR ushr 8) and 0xFF).toByte()
                                rowBytes[p++] = (hG and 0xFF).toByte()
                                rowBytes[p++] = ((hG ushr 8) and 0xFF).toByte()
                                rowBytes[p++] = (hB and 0xFF).toByte()
                                rowBytes[p++] = ((hB ushr 8) and 0xFF).toByte()
                            }
                            val filePos = ((by0 + ly).toLong() * metadata.width + bx0) * 6L
                            raf.seek(filePos)
                            raf.write(rowBytes, 0, validW * 6)
                        }
                        done++
                        onProgress?.invoke(
                            RawDecodeProgress(
                                fraction = (done.toFloat() / totalBlocks.toFloat()).coerceIn(0f, 1f),
                                stageLabel = "Caching LinearRaw strip $done/$totalBlocks…"
                            )
                        )
                    }
                }
                val mapped = raf.channel.map(FileChannel.MapMode.READ_ONLY, 0L, totalBytes)
                mapped.order(ByteOrder.LITTLE_ENDIAN)
                mmapFile = tmpFile
                mmapRaf = raf
                mmapBuffer = mapped
                AppResult.Success(Unit)
            } catch (t: Throwable) {
                runCatching { raf.close() }
                runCatching { tmpFile.delete() }
                throw t
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            runCatching { tmpFile.delete() }
            AppResult.Error(
                message = "Could not build LinearRaw cache file: ${t.message ?: "storage error"}",
                cause = t,
                reason = ErrorReason.IO_FAILURE
            )
        }
    }

    /**
     * Decodes a single tile/strip directly into raw float RGB samples `[r, g, b, ...]`
     * (in native DNG units prior to black/white level subtraction, or linear `[0..1]` for
     * 8-bit lossy DNG JPEG tiles). Exposed internally for thorough JVM unit tests.
     */
    @Throws(IOException::class)
    internal fun decodeRgbBlock(br: Int, bc: Int): DecodedRgbBlock {
        val layout = metadata.storage
        val blockW = layout.blockWidth
        val blockH = if (layout.isTiled) {
            layout.blockHeight
        } else {
            min(layout.blockHeight, metadata.height - br * layout.blockHeight).coerceAtLeast(1)
        }
        val planar = metadata.planarConfiguration == DngMetadata.PLANAR_SEPARATE
        val blocksPerPlane = layout.blocksPerRow * layout.blocksPerCol
        val baseBlockIdx = br * layout.blocksPerRow + bc
        val outRgb = FloatArray(blockW * blockH * 3)

        if (!planar) {
            val payload = readBlockBytes(baseBlockIdx)
            decodeChunkyBlockInto(payload, blockW, blockH, metadata.samplesPerPixel, outRgb)
        } else {
            val channelsToRead = min(3, metadata.samplesPerPixel)
            for (ch in 0 until channelsToRead) {
                val payload = readBlockBytes(ch * blocksPerPlane + baseBlockIdx)
                decodePlanarChannelInto(payload, blockW, blockH, ch, outRgb)
            }
        }
        return DecodedRgbBlock(blockW, blockH, outRgb)
    }

    @Throws(IOException::class)
    private fun readBlockBytes(index: Int): ByteArray {
        val layout = metadata.storage
        if (index !in 0 until layout.blockCount) {
            throw IOException("LinearRaw block index $index out of range")
        }
        val offset = layout.offsets[index]
        val byteCount = layout.byteCounts[index]
        if (byteCount <= 0L || byteCount > RandomAccessByteReader.DEFAULT_MAX_CHUNK_BYTES) {
            throw IOException("Invalid LinearRaw block size ($byteCount bytes)")
        }
        return reader.readExact(offset, byteCount.toInt())
    }

    @Throws(IOException::class)
    private fun decodeChunkyBlockInto(
        rawBytes: ByteArray,
        blockW: Int,
        blockH: Int,
        spp: Int,
        outRgb: FloatArray
    ) {
        when (metadata.compression) {
            DngCompression.UNCOMPRESSED -> {
                unpackChunkySamples(rawBytes, blockW, blockH, spp, metadata.bitsPerSample, metadata.sampleFormat, metadata.littleEndian, outRgb)
            }
            DngCompression.DEFLATE -> {
                val bytesPerRow = computeRowByteCount(blockW, spp, metadata.bitsPerSample)
                val expectedLenLong = bytesPerRow.toLong() * blockH.toLong()
                if (expectedLenLong <= 0L || expectedLenLong > MAX_INFLATE_BYTES.toLong()) {
                    throw IOException("Invalid Deflate output size ($expectedLenLong bytes)")
                }
                val inflated = inflateBounded(rawBytes, expectedLenLong.toInt())
                applyInversePredictor(
                    data = inflated,
                    width = blockW,
                    height = blockH,
                    samplesPerPixel = spp,
                    bitsPerSample = metadata.bitsPerSample,
                    predictor = metadata.predictor,
                    littleEndian = metadata.littleEndian
                )
                // TIFF floating-point predictors (3, 34894, 34895) output big-endian IEEE bytes
                val effectiveLe = if (isFloatPredictor(metadata.predictor)) false else metadata.littleEndian
                unpackChunkySamples(inflated, blockW, blockH, spp, metadata.bitsPerSample, metadata.sampleFormat, effectiveLe, outRgb)
            }
            DngCompression.LOSSLESS_JPEG -> {
                val u16 = LosslessJpegDecoder.decodeToU16(
                    data = rawBytes,
                    expectedWidth = blockW * spp,
                    expectedHeight = blockH
                )
                val totalPixels = blockW * blockH
                for (i in 0 until totalPixels) {
                    val src = i * spp
                    val dst = i * 3
                    outRgb[dst] = (u16[src].toInt() and 0xFFFF).toFloat()
                    outRgb[dst + 1] = if (spp >= 2) (u16[src + 1].toInt() and 0xFFFF).toFloat() else outRgb[dst]
                    outRgb[dst + 2] = if (spp >= 3) (u16[src + 2].toInt() and 0xFFFF).toFloat() else outRgb[dst]
                }
            }
            DngCompression.LOSSY_JPEG -> {
                val bmp = BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size)
                    ?: throw IOException("Failed to decode 8-bit lossy DNG JPEG tile")
                try {
                    val copyW = min(blockW, bmp.width)
                    val copyH = min(blockH, bmp.height)
                    val pixels = IntArray(copyW * copyH)
                    bmp.getPixels(pixels, 0, copyW, 0, 0, copyW, copyH)
                    for (y in 0 until copyH) {
                        for (x in 0 until copyW) {
                            val argb = pixels[y * copyW + x]
                            val dst = (y * blockW + x) * 3
                            outRgb[dst] = RawColorMath.srgbByteToLinear((argb ushr 16) and 0xFF)
                            outRgb[dst + 1] = RawColorMath.srgbByteToLinear((argb ushr 8) and 0xFF)
                            outRgb[dst + 2] = RawColorMath.srgbByteToLinear(argb and 0xFF)
                        }
                    }
                } finally {
                    runCatching { bmp.recycle() }
                }
            }
            else -> throw IOException("Unsupported LinearRaw compression: ${metadata.compression.displayName}")
        }
    }

    @Throws(IOException::class)
    private fun decodePlanarChannelInto(
        rawBytes: ByteArray,
        blockW: Int,
        blockH: Int,
        channel: Int,
        outRgb: FloatArray
    ) {
        when (metadata.compression) {
            DngCompression.UNCOMPRESSED -> {
                unpackPlanarChannel(rawBytes, blockW, blockH, channel, metadata.bitsPerSample, metadata.sampleFormat, metadata.littleEndian, outRgb)
            }
            DngCompression.DEFLATE -> {
                val bytesPerRow = computeRowByteCount(blockW, 1, metadata.bitsPerSample)
                val expectedLenLong = bytesPerRow.toLong() * blockH.toLong()
                if (expectedLenLong <= 0L || expectedLenLong > MAX_INFLATE_BYTES.toLong()) {
                    throw IOException("Invalid Deflate output size ($expectedLenLong bytes)")
                }
                val inflated = inflateBounded(rawBytes, expectedLenLong.toInt())
                applyInversePredictor(
                    data = inflated,
                    width = blockW,
                    height = blockH,
                    samplesPerPixel = 1,
                    bitsPerSample = metadata.bitsPerSample,
                    predictor = metadata.predictor,
                    littleEndian = metadata.littleEndian
                )
                val effectiveLe = if (isFloatPredictor(metadata.predictor)) false else metadata.littleEndian
                unpackPlanarChannel(inflated, blockW, blockH, channel, metadata.bitsPerSample, metadata.sampleFormat, effectiveLe, outRgb)
            }
            DngCompression.LOSSLESS_JPEG -> {
                val u16 = LosslessJpegDecoder.decodeToU16(rawBytes, blockW, blockH)
                val totalPixels = blockW * blockH
                for (i in 0 until totalPixels) {
                    outRgb[i * 3 + channel] = (u16[i].toInt() and 0xFFFF).toFloat()
                }
            }
            else -> throw IOException("Unsupported planar LinearRaw compression: ${metadata.compression.displayName}")
        }
    }

    override fun close() {
        mmapBuffer = null
        runCatching { mmapRaf?.close() }
        mmapRaf = null
        val f = mmapFile
        mmapFile = null
        if (f != null && f.exists()) {
            runCatching { f.delete() }
        }
    }

    internal data class DecodedRgbBlock(
        val width: Int,
        val height: Int,
        val rgb: FloatArray
    )

    companion object {
        const val MMAP_FILE_PREFIX = "pixeledge_tmp_raw_"
        private const val MIN_FREE_SPACE_HEADROOM_BYTES = 64L * 1024L * 1024L // 64 MB safety buffer
        private const val MAX_INFLATE_BYTES = 256 * 1024 * 1024

        fun open(
            reader: RandomAccessByteReader,
            cacheRootDir: File? = null
        ): AppResult<DngLinearRawDecoder> {
            return when (val parsed = DngIfdParser.parse(reader)) {
                is AppResult.Success -> {
                    val meta = parsed.data
                    if (!meta.isLinearDng) {
                        AppResult.Error(
                            message = "Not a LinearRaw DNG (photometric=${meta.photometricInterpretation}).",
                            reason = ErrorReason.UNSUPPORTED_MIME
                        )
                    } else {
                        AppResult.Success(DngLinearRawDecoder(reader, meta, cacheRootDir))
                    }
                }
                is AppResult.Error -> parsed
                AppResult.Loading -> AppResult.Loading
            }
        }

        internal fun isFloatPredictor(predictor: Int): Boolean =
            predictor == DngMetadata.PREDICTOR_FLOATING_POINT ||
                predictor == DngMetadata.PREDICTOR_FLOAT_2X ||
                predictor == DngMetadata.PREDICTOR_FLOAT_4X

        private fun computeRowByteCount(width: Int, samplesPerPixel: Int, bitsPerSample: Int): Int {
            val totalBits = width.toLong() * samplesPerPixel.toLong() * bitsPerSample.toLong()
            return ((totalBits + 7L) / 8L).toInt().coerceAtLeast(1)
        }

        @Throws(IOException::class)
        internal fun checkedMmapRgbOffset(
            absX: Int,
            absY: Int,
            width: Int,
            bufferLimit: Int
        ): Int {
            if (absX < 0 || absY < 0 || width <= 0) {
                throw IOException("Invalid LinearRaw cache coordinates ($absX, $absY, width=$width)")
            }
            val offsetLong = (absY.toLong() * width.toLong() + absX.toLong()) * 6L
            if (offsetLong < 0L || offsetLong + 6L > bufferLimit.toLong() || offsetLong + 6L > Int.MAX_VALUE.toLong()) {
                throw IOException("LinearRaw cache offset out of bounds ($offsetLong, limit=$bufferLimit)")
            }
            return offsetLong.toInt()
        }

        @Throws(IOException::class)
        internal fun inflateBounded(compressed: ByteArray, expectedBytes: Int): ByteArray {
            if (expectedBytes <= 0 || expectedBytes > MAX_INFLATE_BYTES) {
                throw IOException("Invalid Deflate output size ($expectedBytes bytes)")
            }
            val inflater = Inflater(false)
            return try {
                inflater.setInput(compressed)
                val out = ByteArray(expectedBytes)
                var total = 0
                while (total < expectedBytes && !inflater.finished()) {
                    val n = inflater.inflate(out, total, expectedBytes - total)
                    if (n == 0) {
                        if (inflater.needsInput() || inflater.needsDictionary()) break
                    }
                    total += n
                }
                if (total < expectedBytes) {
                    throw IOException("Truncated Deflate stream: decoded $total of $expectedBytes bytes")
                }
                out
            } catch (dfe: DataFormatException) {
                throw IOException("Corrupt Deflate stream: ${dfe.message}", dfe)
            } finally {
                inflater.end()
            }
        }

        /**
         * Undoes TIFF/DNG horizontal differencing (`predictor = 2`) and floating-point byte-plane
         * predictors (`3`, `34894`, `34895`) in place on a single decoded strip/tile buffer.
         */
        internal fun applyInversePredictor(
            data: ByteArray,
            width: Int,
            height: Int,
            samplesPerPixel: Int,
            bitsPerSample: Int,
            predictor: Int,
            littleEndian: Boolean
        ) {
            if (predictor == DngMetadata.PREDICTOR_NONE) return
            val rowBytes = computeRowByteCount(width, samplesPerPixel, bitsPerSample)
            when (predictor) {
                DngMetadata.PREDICTOR_HORIZONTAL -> {
                    when (bitsPerSample) {
                        8 -> {
                            for (y in 0 until height) {
                                val base = y * rowBytes
                                for (i in samplesPerPixel until rowBytes) {
                                    if (base + i >= data.size) break
                                    val sum = (data[base + i].toInt() and 0xFF) +
                                        (data[base + i - samplesPerPixel].toInt() and 0xFF)
                                    data[base + i] = (sum and 0xFF).toByte()
                                }
                            }
                        }
                        16 -> {
                            val rowSamples = width * samplesPerPixel
                            for (y in 0 until height) {
                                val base = y * rowBytes
                                for (s in samplesPerPixel until rowSamples) {
                                    val off = base + s * 2
                                    val prevOff = base + (s - samplesPerPixel) * 2
                                    if (off + 1 >= data.size) break
                                    val cur = readU16(data, off, littleEndian)
                                    val prev = readU16(data, prevOff, littleEndian)
                                    val sum = (cur + prev) and 0xFFFF
                                    writeU16(data, off, sum, littleEndian)
                                }
                            }
                        }
                        32 -> {
                            val rowSamples = width * samplesPerPixel
                            for (y in 0 until height) {
                                val base = y * rowBytes
                                for (s in samplesPerPixel until rowSamples) {
                                    val off = base + s * 4
                                    val prevOff = base + (s - samplesPerPixel) * 4
                                    if (off + 3 >= data.size) break
                                    val cur = DngIfdParser.readS32(data, off, littleEndian)
                                    val prev = DngIfdParser.readS32(data, prevOff, littleEndian)
                                    writeS32(data, off, cur + prev, littleEndian)
                                }
                            }
                        }
                        else -> Unit
                    }
                }
                DngMetadata.PREDICTOR_FLOATING_POINT,
                DngMetadata.PREDICTOR_FLOAT_2X,
                DngMetadata.PREDICTOR_FLOAT_4X -> {
                    val bytesPerSample = (bitsPerSample / 8).coerceAtLeast(1)
                    val factor = when (predictor) {
                        DngMetadata.PREDICTOR_FLOAT_2X -> 2
                        DngMetadata.PREDICTOR_FLOAT_4X -> 4
                        else -> 1
                    }
                    val stride = samplesPerPixel * factor
                    val tmpRow = ByteArray(rowBytes)
                    val rowSampleCount = width * samplesPerPixel
                    for (y in 0 until height) {
                        val base = y * rowBytes
                        if (base + rowBytes > data.size) break
                        // Step 1: accumulate byte differences across the row
                        for (i in stride until rowBytes) {
                            val sum = (data[base + i].toInt() and 0xFF) +
                                (data[base + i - stride].toInt() and 0xFF)
                            data[base + i] = (sum and 0xFF).toByte()
                        }
                        // Step 2: un-shuffle MSB..LSB byte planes back into big-endian sample order
                        for (s in 0 until rowSampleCount) {
                            for (b in 0 until bytesPerSample) {
                                val planeIdx = (bytesPerSample - 1 - b) * rowSampleCount + s
                                // Plane layout per TIFF Tech Note 3: [b0_s0..b0_sn, b1_s0..b1_sn, ...]
                                val srcIdx = base + (b * rowSampleCount) + s
                                val dstIdx = s * bytesPerSample + b
                                if (planeIdx >= 0 && srcIdx < data.size && dstIdx < tmpRow.size) {
                                    tmpRow[dstIdx] = data[srcIdx]
                                }
                            }
                        }
                        System.arraycopy(tmpRow, 0, data, base, rowBytes)
                    }
                }
            }
        }

        private fun unpackChunkySamples(
            data: ByteArray,
            blockW: Int,
            blockH: Int,
            spp: Int,
            bps: Int,
            sampleFormat: Int,
            le: Boolean,
            outRgb: FloatArray
        ) {
            val totalPixels = blockW * blockH
            val isFloat = sampleFormat == DngMetadata.SAMPLE_FORMAT_FLOAT
            when {
                isFloat && bps == 32 -> {
                    for (i in 0 until totalPixels) {
                        val base = i * spp * 4
                        if (base + 3 >= data.size) break
                        val dst = i * 3
                        outRgb[dst] = sanitizeFloat(java.lang.Float.intBitsToFloat(DngIfdParser.readS32(data, base, le)))
                        outRgb[dst + 1] = if (spp >= 2 && base + 7 < data.size) {
                            sanitizeFloat(java.lang.Float.intBitsToFloat(DngIfdParser.readS32(data, base + 4, le)))
                        } else outRgb[dst]
                        outRgb[dst + 2] = if (spp >= 3 && base + 11 < data.size) {
                            sanitizeFloat(java.lang.Float.intBitsToFloat(DngIfdParser.readS32(data, base + 8, le)))
                        } else outRgb[dst]
                    }
                }
                isFloat && bps == 16 -> {
                    for (i in 0 until totalPixels) {
                        val base = i * spp * 2
                        if (base + 1 >= data.size) break
                        val dst = i * 3
                        outRgb[dst] = sanitizeFloat(HalfFloatCodec.halfToFloat(readU16(data, base, le).toShort()))
                        outRgb[dst + 1] = if (spp >= 2 && base + 3 < data.size) {
                            sanitizeFloat(HalfFloatCodec.halfToFloat(readU16(data, base + 2, le).toShort()))
                        } else outRgb[dst]
                        outRgb[dst + 2] = if (spp >= 3 && base + 5 < data.size) {
                            sanitizeFloat(HalfFloatCodec.halfToFloat(readU16(data, base + 4, le).toShort()))
                        } else outRgb[dst]
                    }
                }
                bps == 16 -> {
                    for (i in 0 until totalPixels) {
                        val base = i * spp * 2
                        if (base + 1 >= data.size) break
                        val dst = i * 3
                        outRgb[dst] = readU16(data, base, le).toFloat()
                        outRgb[dst + 1] = if (spp >= 2 && base + 3 < data.size) {
                            readU16(data, base + 2, le).toFloat()
                        } else outRgb[dst]
                        outRgb[dst + 2] = if (spp >= 3 && base + 5 < data.size) {
                            readU16(data, base + 4, le).toFloat()
                        } else outRgb[dst]
                    }
                }
                bps == 8 -> {
                    for (i in 0 until totalPixels) {
                        val base = i * spp
                        if (base >= data.size) break
                        val dst = i * 3
                        outRgb[dst] = (data[base].toInt() and 0xFF).toFloat()
                        outRgb[dst + 1] = if (spp >= 2 && base + 1 < data.size) (data[base + 1].toInt() and 0xFF).toFloat() else outRgb[dst]
                        outRgb[dst + 2] = if (spp >= 3 && base + 2 < data.size) (data[base + 2].toInt() and 0xFF).toFloat() else outRgb[dst]
                    }
                }
                else -> {
                    // Packed MSB-first bitstream (10/12/14-bit LinearRaw)
                    val mask = (1 shl bps) - 1
                    val rowBits = blockW.toLong() * spp.toLong() * bps.toLong()
                    val rowBytes = ((rowBits + 7L) / 8L).toInt()
                    for (y in 0 until blockH) {
                        val rowStart = y * rowBytes
                        var bytePos = rowStart
                        val rowEnd = min(data.size, rowStart + rowBytes)
                        var acc = 0L
                        var bitsInAcc = 0
                        for (x in 0 until blockW) {
                            val dst = (y * blockW + x) * 3
                            for (c in 0 until spp) {
                                while (bitsInAcc < bps && bytePos < rowEnd) {
                                    acc = (acc shl 8) or (data[bytePos++].toLong() and 0xFFL)
                                    bitsInAcc += 8
                                }
                                val v = if (bitsInAcc >= bps) {
                                    bitsInAcc -= bps
                                    val s = ((acc ushr bitsInAcc).toInt() and mask).toFloat()
                                    acc = acc and ((1L shl bitsInAcc) - 1L)
                                    s
                                } else {
                                    0f
                                }
                                if (c < 3) outRgb[dst + c] = v
                            }
                        }
                    }
                }
            }
        }

        private fun unpackPlanarChannel(
            data: ByteArray,
            blockW: Int,
            blockH: Int,
            channel: Int,
            bps: Int,
            sampleFormat: Int,
            le: Boolean,
            outRgb: FloatArray
        ) {
            val totalPixels = blockW * blockH
            val isFloat = sampleFormat == DngMetadata.SAMPLE_FORMAT_FLOAT
            when {
                isFloat && bps == 32 -> {
                    for (i in 0 until totalPixels) {
                        val off = i * 4
                        if (off + 3 >= data.size) break
                        outRgb[i * 3 + channel] = sanitizeFloat(java.lang.Float.intBitsToFloat(DngIfdParser.readS32(data, off, le)))
                    }
                }
                isFloat && bps == 16 -> {
                    for (i in 0 until totalPixels) {
                        val off = i * 2
                        if (off + 1 >= data.size) break
                        outRgb[i * 3 + channel] = sanitizeFloat(HalfFloatCodec.halfToFloat(readU16(data, off, le).toShort()))
                    }
                }
                bps == 16 -> {
                    for (i in 0 until totalPixels) {
                        val off = i * 2
                        if (off + 1 >= data.size) break
                        outRgb[i * 3 + channel] = readU16(data, off, le).toFloat()
                    }
                }
                bps == 8 -> {
                    val count = min(totalPixels, data.size)
                    for (i in 0 until count) {
                        outRgb[i * 3 + channel] = (data[i].toInt() and 0xFF).toFloat()
                    }
                }
                else -> {
                    val mask = (1 shl bps) - 1
                    val rowBytes = computeRowByteCount(blockW, 1, bps)
                    for (y in 0 until blockH) {
                        var bytePos = y * rowBytes
                        val rowEnd = min(data.size, bytePos + rowBytes)
                        var acc = 0L
                        var bitsInAcc = 0
                        for (x in 0 until blockW) {
                            while (bitsInAcc < bps && bytePos < rowEnd) {
                                acc = (acc shl 8) or (data[bytePos++].toLong() and 0xFFL)
                                bitsInAcc += 8
                            }
                            val v = if (bitsInAcc >= bps) {
                                bitsInAcc -= bps
                                val s = ((acc ushr bitsInAcc).toInt() and mask).toFloat()
                                acc = acc and ((1L shl bitsInAcc) - 1L)
                                s
                            } else {
                                0f
                            }
                            outRgb[(y * blockW + x) * 3 + channel] = v
                        }
                    }
                }
            }
        }

        private fun sanitizeFloat(v: Float): Float = if (v.isFinite()) v else 0f

        private fun readU16(b: ByteArray, off: Int, le: Boolean): Int = DngIfdParser.readU16(b, off, le)

        private fun writeU16(b: ByteArray, off: Int, v: Int, le: Boolean) {
            if (le) {
                b[off] = (v and 0xFF).toByte()
                b[off + 1] = ((v ushr 8) and 0xFF).toByte()
            } else {
                b[off] = ((v ushr 8) and 0xFF).toByte()
                b[off + 1] = (v and 0xFF).toByte()
            }
        }

        private fun writeS32(b: ByteArray, off: Int, v: Int, le: Boolean) {
            if (le) {
                b[off] = (v and 0xFF).toByte()
                b[off + 1] = ((v ushr 8) and 0xFF).toByte()
                b[off + 2] = ((v ushr 16) and 0xFF).toByte()
                b[off + 3] = ((v ushr 24) and 0xFF).toByte()
            } else {
                b[off] = ((v ushr 24) and 0xFF).toByte()
                b[off + 1] = ((v ushr 16) and 0xFF).toByte()
                b[off + 2] = ((v ushr 8) and 0xFF).toByte()
                b[off + 3] = (v and 0xFF).toByte()
            }
        }
    }
}
