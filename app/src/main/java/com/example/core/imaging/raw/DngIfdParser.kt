package com.example.core.imaging.raw

import com.example.core.common.AppResult
import com.example.core.common.ErrorReason
import java.io.IOException

/**
 * Pure-Kotlin TIFF/DNG IFD parser.
 *
 * Reads TIFF header (`II`/`MM` + magic `42`), walks IFD0 and SubIFDs using bounded random-access
 * reads, rejects non-DNG RAW containers (`CR2`/`CR3`/`NEF`/`ARW`/`RAF`) and unsupported
 * compressions (lossy JPEG, JPEG XL, etc.) with typed [AppResult.Error] values so callers can
 * cleanly fall back to OS preview decoding.
 */
object DngIfdParser {

    // Standard TIFF / DNG tag IDs
    const val TAG_NEW_SUBFILE_TYPE = 254
    const val TAG_IMAGE_WIDTH = 256
    const val TAG_IMAGE_LENGTH = 257
    const val TAG_BITS_PER_SAMPLE = 258
    const val TAG_COMPRESSION = 259
    const val TAG_PHOTOMETRIC_INTERPRETATION = 262
    const val TAG_MAKE = 271
    const val TAG_STRIP_OFFSETS = 273
    const val TAG_ORIENTATION = 274
    const val TAG_SAMPLES_PER_PIXEL = 277
    const val TAG_ROWS_PER_STRIP = 278
    const val TAG_STRIP_BYTE_COUNTS = 279
    const val TAG_PLANAR_CONFIGURATION = 284
    const val TAG_PREDICTOR = 317
    const val TAG_TILE_WIDTH = 322
    const val TAG_TILE_LENGTH = 323
    const val TAG_TILE_OFFSETS = 324
    const val TAG_TILE_BYTE_COUNTS = 325
    const val TAG_SUB_IFDS = 330
    const val TAG_SAMPLE_FORMAT = 339
    const val TAG_CFA_REPEAT_PATTERN_DIM = 33421
    const val TAG_CFA_PATTERN = 33422
    const val TAG_DNG_VERSION = 50706
    const val TAG_COLOR_MATRIX_1 = 50721
    const val TAG_COLOR_MATRIX_2 = 50722
    const val TAG_AS_SHOT_NEUTRAL = 50728
    const val TAG_AS_SHOT_WHITE_XY = 50729
    const val TAG_BASELINE_EXPOSURE = 50730
    const val TAG_CALIBRATION_ILLUMINANT_1 = 50778
    const val TAG_CALIBRATION_ILLUMINANT_2 = 50779
    const val TAG_BLACK_LEVEL_REPEAT_DIM = 50713
    const val TAG_BLACK_LEVEL = 50714
    const val TAG_WHITE_LEVEL = 50717
    const val TAG_DEFAULT_CROP_ORIGIN = 50719
    const val TAG_DEFAULT_CROP_SIZE = 50720
    const val TAG_ACTIVE_AREA = 50829
    const val TAG_PROFILE_TONE_CURVE = 50940
    const val TAG_FORWARD_MATRIX_1 = 50964
    const val TAG_FORWARD_MATRIX_2 = 50965
    const val TAG_OPCODE_LIST_1 = 51008
    const val TAG_OPCODE_LIST_2 = 51009
    const val TAG_OPCODE_LIST_3 = 51022

    // TIFF field type sizes
    private const val TYPE_BYTE = 1
    private const val TYPE_ASCII = 2
    private const val TYPE_SHORT = 3
    private const val TYPE_LONG = 4
    private const val TYPE_RATIONAL = 5
    private const val TYPE_SBYTE = 6
    private const val TYPE_UNDEFINED = 7
    private const val TYPE_SSHORT = 8
    private const val TYPE_SLONG = 9
    private const val TYPE_SRATIONAL = 10
    private const val TYPE_FLOAT = 11
    private const val TYPE_DOUBLE = 12

    private const val MAX_IFD_DEPTH = 3
    private const val MAX_IFD_ENTRIES = 512
    private const val MAX_ARRAY_ELEMENTS = 16_384
    private const val MAX_OPCODE_LIST_BYTES = 2_097_152 // 2 MB cap for embedded lens opcodes / GainMaps
    private const val MAX_HEADER_BYTES = 16
    private const val MAX_TILE_DIM = 65_535L
    private const val MAX_TILE_PIXELS = 200_000_000L
    private const val MAX_TILE_GRID_DIM = 65_535L

    /**
     * Quick magic check for non-DNG proprietary RAW containers so we can route straight to
     * embedded-preview fallback without attempting TIFF/DNG decode.
     */
    fun isNonDngProprietaryRaw(reader: RandomAccessByteReader): String? {
        if (reader.size < 12L) return null
        val head = runCatching { reader.readExact(0L, 12) }.getOrNull() ?: return null
        // CR3: ISO BMFF 'ftypcrx '
        if (head[4] == 'f'.code.toByte() && head[5] == 't'.code.toByte() &&
            head[6] == 'y'.code.toByte() && head[7] == 'p'.code.toByte()
        ) {
            val brand = String(head, 8, 4, Charsets.US_ASCII)
            if (brand.equals("crx ", ignoreCase = true)) return "Canon CR3"
        }
        // RAF: "FUJIFILM"
        if (String(head, 0, 8, Charsets.US_ASCII) == "FUJIFILM") {
            return "Fujifilm RAF"
        }
        // CR2: TIFF header + "CR\u0002\u0000" at offset 8
        if ((head[0] == 'I'.code.toByte() || head[0] == 'M'.code.toByte()) &&
            head[8] == 'C'.code.toByte() && head[9] == 'R'.code.toByte()
        ) {
            return "Canon CR2"
        }
        return null
    }

    fun parse(reader: RandomAccessByteReader): AppResult<DngMetadata> {
        if (reader.size < 8L) {
            return AppResult.Error(
                message = "File is too small to be a valid DNG/TIFF image.",
                reason = ErrorReason.CORRUPTED_IMAGE
            )
        }
        isNonDngProprietaryRaw(reader)?.let { rawLabel ->
            return AppResult.Error(
                message = "$rawLabel is not supported by the pure-Kotlin DNG decoder; using preview fallback.",
                reason = ErrorReason.UNSUPPORTED_MIME
            )
        }

        val header = try {
            reader.readExact(0L, 8, MAX_HEADER_BYTES)
        } catch (io: IOException) {
            return AppResult.Error(
                message = "Failed to read TIFF/DNG header: ${io.message}",
                cause = io,
                reason = ErrorReason.CORRUPTED_IMAGE
            )
        }

        val littleEndian = when {
            header[0] == 'I'.code.toByte() && header[1] == 'I'.code.toByte() -> true
            header[0] == 'M'.code.toByte() && header[1] == 'M'.code.toByte() -> false
            else -> return AppResult.Error(
                message = "Invalid TIFF byte-order marker (not a DNG file).",
                reason = ErrorReason.UNSUPPORTED_MIME
            )
        }

        val magic = readU16(header, 2, littleEndian)
        if (magic != 42) {
            return AppResult.Error(
                message = "Unsupported TIFF magic ($magic); only standard 32-bit TIFF/DNG is supported.",
                reason = ErrorReason.UNSUPPORTED_MIME
            )
        }
        val ifd0Offset = readU32(header, 4, littleEndian)
        if (ifd0Offset <= 0L || ifd0Offset >= reader.size) {
            return AppResult.Error(
                message = "DNG IFD0 offset ($ifd0Offset) is out of bounds.",
                reason = ErrorReason.CORRUPTED_IMAGE
            )
        }

        val ifd0 = try {
            readIfd(reader, ifd0Offset, littleEndian)
        } catch (io: IOException) {
            return AppResult.Error(
                message = "Malformed DNG IFD0 directory: ${io.message}",
                cause = io,
                reason = ErrorReason.CORRUPTED_IMAGE
            )
        }

        val dngVersionBytes = ifd0.readBytes(reader, TAG_DNG_VERSION, littleEndian)
        if (dngVersionBytes == null || dngVersionBytes.size < 4) {
            // Distinguish proprietary TIFF-based RAW (NEF/ARW/CR2) from genuine DNG.
            return AppResult.Error(
                message = "Missing DNGVersion tag (proprietary RAW/TIFF not supported in pure-Kotlin DNG decoder).",
                reason = ErrorReason.UNSUPPORTED_MIME
            )
        }
        val dngVersion = "${dngVersionBytes[0].toInt() and 0xFF}.${dngVersionBytes[1].toInt() and 0xFF}." +
            "${dngVersionBytes[2].toInt() and 0xFF}.${dngVersionBytes[3].toInt() and 0xFF}"

        val visited = HashSet<Long>()
        val candidates = ArrayList<ParsedIfd>()
        collectIfdTree(reader, ifd0Offset, littleEndian, depth = 0, visited = visited, out = candidates)

        // Pick full-resolution raw image IFD (ignore thumbnails/previews where NewSubfileType != 0)
        val rawIfd = selectFullResolutionRawIfd(candidates, reader, littleEndian)
            ?: return AppResult.Error(
                message = "No full-resolution RAW image IFD found inside DNG file.",
                reason = ErrorReason.CORRUPTED_IMAGE
            )

        return buildMetadata(reader, littleEndian, ifd0, rawIfd, dngVersion)
    }

    private fun collectIfdTree(
        reader: RandomAccessByteReader,
        offset: Long,
        littleEndian: Boolean,
        depth: Int,
        visited: MutableSet<Long>,
        out: MutableList<ParsedIfd>
    ) {
        if (depth > MAX_IFD_DEPTH || offset <= 0L || offset >= reader.size || !visited.add(offset)) return
        val ifd = runCatching { readIfd(reader, offset, littleEndian) }.getOrNull() ?: return
        out.add(ifd)

        val subOffsets = runCatching { ifd.readLongs(reader, TAG_SUB_IFDS, littleEndian) }.getOrNull()
        if (subOffsets != null) {
            for (subOff in subOffsets) {
                collectIfdTree(reader, subOff, littleEndian, depth + 1, visited, out)
            }
        }
        if (ifd.nextIfdOffset > 0L) {
            collectIfdTree(reader, ifd.nextIfdOffset, littleEndian, depth + 1, visited, out)
        }
    }

    private fun selectFullResolutionRawIfd(
        candidates: List<ParsedIfd>,
        reader: RandomAccessByteReader,
        littleEndian: Boolean
    ): ParsedIfd? {
        fun score(ifd: ParsedIfd): Long {
            val w = ifd.readSingleLong(reader, TAG_IMAGE_WIDTH, littleEndian) ?: 0L
            val h = ifd.readSingleLong(reader, TAG_IMAGE_LENGTH, littleEndian) ?: 0L
            if (w <= 0L || h <= 0L) return -1L
            val photometric = ifd.readSingleLong(reader, TAG_PHOTOMETRIC_INTERPRETATION, littleEndian)?.toInt() ?: -1
            val samplesPerPixel = ifd.readSingleLong(reader, TAG_SAMPLES_PER_PIXEL, littleEndian)?.toInt() ?: 1
            val isRawPhoto = photometric == DngMetadata.PHOTOMETRIC_CFA && samplesPerPixel == 1
            val isLinearRaw = photometric == DngMetadata.PHOTOMETRIC_LINEAR_RAW
            val subfile = ifd.readSingleLong(reader, TAG_NEW_SUBFILE_TYPE, littleEndian)?.toInt() ?: 0
            val isFullRes = (subfile and 1) == 0 // bit 0 == reduced-resolution thumbnail
            val hasData = ifd.hasTag(TAG_STRIP_OFFSETS) || ifd.hasTag(TAG_TILE_OFFSETS)
            if (!hasData) return -1L
            val bonus = (if (isRawPhoto) 1_000_000_000_000L else if (isLinearRaw) 500_000_000_000L else 0L) +
                (if (isFullRes) 100_000_000_000L else 0L)
            return bonus + (w * h)
        }
        return candidates
            .mapNotNull { ifd -> score(ifd).takeIf { it > 0L }?.let { it to ifd } }
            .maxByOrNull { it.first }
            ?.second
    }

    private fun buildMetadata(
        reader: RandomAccessByteReader,
        littleEndian: Boolean,
        ifd0: ParsedIfd,
        rawIfd: ParsedIfd,
        dngVersion: String
    ): AppResult<DngMetadata> {
        val widthL = rawIfd.readSingleLong(reader, TAG_IMAGE_WIDTH, littleEndian) ?: 0L
        val heightL = rawIfd.readSingleLong(reader, TAG_IMAGE_LENGTH, littleEndian) ?: 0L
        if (widthL !in 1L..65535L || heightL !in 1L..65535L) {
            return AppResult.Error(
                message = "Invalid DNG dimensions (${widthL}x${heightL}).",
                reason = ErrorReason.CORRUPTED_IMAGE
            )
        }
        val width = widthL.toInt()
        val height = heightL.toInt()

        val compressionTag = rawIfd.readSingleLong(reader, TAG_COMPRESSION, littleEndian)?.toInt() ?: 1
        val compression = DngCompression.fromTag(compressionTag)
        if (!compression.isSupported) {
            return AppResult.Error(
                message = "Unsupported DNG compression: ${compression.displayName} (tag $compressionTag).",
                reason = ErrorReason.UNSUPPORTED_MIME
            )
        }

        val photometric = rawIfd.readSingleLong(reader, TAG_PHOTOMETRIC_INTERPRETATION, littleEndian)?.toInt()
            ?: DngMetadata.PHOTOMETRIC_CFA
        val samplesPerPixel = rawIfd.readSingleLong(reader, TAG_SAMPLES_PER_PIXEL, littleEndian)?.toInt() ?: 1
        val isLinearRaw = photometric == DngMetadata.PHOTOMETRIC_LINEAR_RAW
        if (photometric != DngMetadata.PHOTOMETRIC_CFA && !isLinearRaw) {
            return AppResult.Error(
                message = "Unsupported DNG photometric interpretation ($photometric).",
                reason = ErrorReason.UNSUPPORTED_MIME
            )
        }
        if (isLinearRaw) {
            if (samplesPerPixel != 3 && samplesPerPixel != 4) {
                return AppResult.Error(
                    message = "LinearRaw DNG with SamplesPerPixel=$samplesPerPixel is not supported; using preview fallback.",
                    reason = ErrorReason.UNSUPPORTED_MIME
                )
            }
        } else {
            // CFA Bayer must remain strictly 1-sample and non-lossy
            if (samplesPerPixel != 1) {
                return AppResult.Error(
                    message = "Non-Bayer DNG with SamplesPerPixel=$samplesPerPixel is not supported; using preview fallback.",
                    reason = ErrorReason.UNSUPPORTED_MIME
                )
            }
            if (compression == DngCompression.LOSSY_JPEG) {
                return AppResult.Error(
                    message = "Lossy JPEG compression (tag $compressionTag) is only supported for LinearRaw DNGs.",
                    reason = ErrorReason.UNSUPPORTED_MIME
                )
            }
        }
        val ignoredExtraChannel = isLinearRaw && samplesPerPixel == 4

        val sampleFormatArr = rawIfd.readLongs(reader, TAG_SAMPLE_FORMAT, littleEndian)
        val sampleFormat = sampleFormatArr?.firstOrNull()?.toInt() ?: DngMetadata.SAMPLE_FORMAT_UINT
        if (isLinearRaw && sampleFormat != DngMetadata.SAMPLE_FORMAT_UINT && sampleFormat != DngMetadata.SAMPLE_FORMAT_FLOAT) {
            return AppResult.Error(
                message = "Unsupported LinearRaw SampleFormat ($sampleFormat).",
                reason = ErrorReason.UNSUPPORTED_MIME
            )
        }

        val bpsArray = rawIfd.readLongs(reader, TAG_BITS_PER_SAMPLE, littleEndian)
        val bitsPerSample = bpsArray?.firstOrNull()?.toInt() ?: 16
        if (isLinearRaw) {
            val validBps = bitsPerSample in setOf(8, 10, 12, 14, 16, 32)
            if (!validBps) {
                return AppResult.Error(
                    message = "Unsupported LinearRaw BitsPerSample ($bitsPerSample).",
                    reason = ErrorReason.UNSUPPORTED_MIME
                )
            }
            if (bitsPerSample == 32 && sampleFormat != DngMetadata.SAMPLE_FORMAT_FLOAT) {
                return AppResult.Error(
                    message = "32-bit LinearRaw requires IEEE float SampleFormat=3 (got $sampleFormat).",
                    reason = ErrorReason.UNSUPPORTED_MIME
                )
            }
            if (sampleFormat == DngMetadata.SAMPLE_FORMAT_FLOAT && bitsPerSample != 16 && bitsPerSample != 32) {
                return AppResult.Error(
                    message = "Floating-point LinearRaw only supports 16-bit half or 32-bit float (got $bitsPerSample-bit).",
                    reason = ErrorReason.UNSUPPORTED_MIME
                )
            }
        } else {
            if (bitsPerSample !in 8..16) {
                return AppResult.Error(
                    message = "Unsupported DNG BitsPerSample ($bitsPerSample).",
                    reason = ErrorReason.UNSUPPORTED_MIME
                )
            }
        }

        val planarConfig = (rawIfd.readSingleLong(reader, TAG_PLANAR_CONFIGURATION, littleEndian)?.toInt()
            ?: DngMetadata.PLANAR_CHUNKY).let { if (it == DngMetadata.PLANAR_SEPARATE) DngMetadata.PLANAR_SEPARATE else DngMetadata.PLANAR_CHUNKY }
        val predictor = rawIfd.readSingleLong(reader, TAG_PREDICTOR, littleEndian)?.toInt()
            ?: DngMetadata.PREDICTOR_NONE
        if (compression == DngCompression.DEFLATE && predictor !in SUPPORTED_PREDICTORS) {
            return AppResult.Error(
                message = "Unsupported DNG Deflate predictor ($predictor).",
                reason = ErrorReason.UNSUPPORTED_MIME
            )
        }

        val cfaBytes = rawIfd.readBytes(reader, TAG_CFA_PATTERN, littleEndian)
            ?: ifd0.readBytes(reader, TAG_CFA_PATTERN, littleEndian)
        val cfaPattern = if (photometric == DngMetadata.PHOTOMETRIC_CFA) {
            CfaPattern.fromBytes(cfaBytes)
                ?: return AppResult.Error(
                    message = "Missing or non-2x2 Bayer CFAPattern in DNG.",
                    reason = ErrorReason.UNSUPPORTED_MIME
                )
        } else {
            CfaPattern.RGGB
        }

        val blackRepeat = rawIfd.readLongs(reader, TAG_BLACK_LEVEL_REPEAT_DIM, littleEndian)
            ?: ifd0.readLongs(reader, TAG_BLACK_LEVEL_REPEAT_DIM, littleEndian)
        val blackRows = (blackRepeat?.getOrNull(0)?.toInt() ?: 1).coerceIn(1, 8)
        val blackCols = (blackRepeat?.getOrNull(1)?.toInt() ?: 1).coerceIn(1, 8)
        val blackLevelRaw = rawIfd.readFloats(reader, TAG_BLACK_LEVEL, littleEndian)
            ?: ifd0.readFloats(reader, TAG_BLACK_LEVEL, littleEndian)
            ?: floatArrayOf(0f)

        val defaultWhite = if (sampleFormat == DngMetadata.SAMPLE_FORMAT_FLOAT) {
            1f
        } else {
            ((1 shl bitsPerSample.coerceIn(8, 16)) - 1).toFloat()
        }
        val whiteLevelRaw = rawIfd.readFloats(reader, TAG_WHITE_LEVEL, littleEndian)
            ?: ifd0.readFloats(reader, TAG_WHITE_LEVEL, littleEndian)
            ?: floatArrayOf(defaultWhite)

        val cm1 = ifd0.readFloats(reader, TAG_COLOR_MATRIX_1, littleEndian)?.takeIf { it.size >= 9 }
        val cm2 = ifd0.readFloats(reader, TAG_COLOR_MATRIX_2, littleEndian)?.takeIf { it.size >= 9 }
        val fm1 = ifd0.readFloats(reader, TAG_FORWARD_MATRIX_1, littleEndian)?.takeIf { it.size >= 9 }
        val fm2 = ifd0.readFloats(reader, TAG_FORWARD_MATRIX_2, littleEndian)?.takeIf { it.size >= 9 }
        val illum1 = ifd0.readSingleLong(reader, TAG_CALIBRATION_ILLUMINANT_1, littleEndian)?.toInt() ?: 17
        val illum2 = ifd0.readSingleLong(reader, TAG_CALIBRATION_ILLUMINANT_2, littleEndian)?.toInt() ?: 21

        val asShotWhiteXy = (ifd0.readFloats(reader, TAG_AS_SHOT_WHITE_XY, littleEndian)
            ?: rawIfd.readFloats(reader, TAG_AS_SHOT_WHITE_XY, littleEndian))
            ?.takeIf { it.size >= 2 && it[0].isFinite() && it[1].isFinite() && it[1] > 1e-4f }
        val rawAsShotNeutral = ifd0.readFloats(reader, TAG_AS_SHOT_NEUTRAL, littleEndian)
            ?: rawIfd.readFloats(reader, TAG_AS_SHOT_NEUTRAL, littleEndian)
        val asShotNeutral = when {
            rawAsShotNeutral != null && rawAsShotNeutral.size >= 3 -> rawAsShotNeutral
            asShotWhiteXy != null -> RawColorMath.asShotWhiteXyToNeutral(asShotWhiteXy, cm1, cm2)
            else -> floatArrayOf(1f, 1f, 1f)
        }

        val profileToneCurve = (ifd0.readFloats(reader, TAG_PROFILE_TONE_CURVE, littleEndian)
            ?: rawIfd.readFloats(reader, TAG_PROFILE_TONE_CURVE, littleEndian))
            ?.takeIf { it.size >= 4 && it.size % 2 == 0 && it.all { v -> v.isFinite() } }

        val baselineExposure = ifd0.readFloats(reader, TAG_BASELINE_EXPOSURE, littleEndian)?.firstOrNull()
            ?.takeIf { it.isFinite() }?.coerceIn(-6f, 6f) ?: 0f

        val activeAreaArr = rawIfd.readLongs(reader, TAG_ACTIVE_AREA, littleEndian)
            ?: ifd0.readLongs(reader, TAG_ACTIVE_AREA, littleEndian)
        val activeArea = if (activeAreaArr != null && activeAreaArr.size >= 4) {
            val top = activeAreaArr[0].toInt().coerceIn(0, height - 1)
            val left = activeAreaArr[1].toInt().coerceIn(0, width - 1)
            val bottom = activeAreaArr[2].toInt().coerceIn(top + 1, height)
            val right = activeAreaArr[3].toInt().coerceIn(left + 1, width)
            DngRect(left, top, right, bottom)
        } else {
            DngRect(0, 0, width, height)
        }

        val cropOrigin = rawIfd.readFloats(reader, TAG_DEFAULT_CROP_ORIGIN, littleEndian)
            ?: ifd0.readFloats(reader, TAG_DEFAULT_CROP_ORIGIN, littleEndian)
        val cropOriginX = (cropOrigin?.getOrNull(0) ?: 0f).coerceIn(0f, (activeArea.width - 1).toFloat())
        val cropOriginY = (cropOrigin?.getOrNull(1) ?: 0f).coerceIn(0f, (activeArea.height - 1).toFloat())

        val cropSize = rawIfd.readFloats(reader, TAG_DEFAULT_CROP_SIZE, littleEndian)
            ?: ifd0.readFloats(reader, TAG_DEFAULT_CROP_SIZE, littleEndian)
        val cropW = (cropSize?.getOrNull(0) ?: (activeArea.width - cropOriginX))
            .coerceIn(1f, activeArea.width - cropOriginX)
        val cropH = (cropSize?.getOrNull(1) ?: (activeArea.height - cropOriginY))
            .coerceIn(1f, activeArea.height - cropOriginY)

        val orientation = ifd0.readSingleLong(reader, TAG_ORIENTATION, littleEndian)?.toInt()
            ?: rawIfd.readSingleLong(reader, TAG_ORIENTATION, littleEndian)?.toInt()
            ?: 1

        val planeCount = if (planarConfig == DngMetadata.PLANAR_SEPARATE) samplesPerPixel else 1
        val storage = parseStorageLayout(reader, littleEndian, rawIfd, width, height, planeCount)
            ?: return AppResult.Error(
                message = "DNG strip/tile offsets or byte counts are missing or corrupted.",
                reason = ErrorReason.CORRUPTED_IMAGE
            )

        val opcodeLists = buildList {
            for (tag in intArrayOf(TAG_OPCODE_LIST_1, TAG_OPCODE_LIST_2, TAG_OPCODE_LIST_3)) {
                val rawBytes = rawIfd.readOpcodeBytes(reader, tag)
                    ?: ifd0.readOpcodeBytes(reader, tag)
                if (rawBytes != null) {
                    add(tag to rawBytes)
                }
            }
        }
        val lensProfile = DngOpcodeParser.parseLists(opcodeLists)

        return AppResult.Success(
            DngMetadata(
                width = width,
                height = height,
                bitsPerSample = bitsPerSample,
                samplesPerPixel = samplesPerPixel,
                compression = compression,
                compressionTagValue = compressionTag,
                photometricInterpretation = photometric,
                cfaPattern = cfaPattern,
                blackLevelRepeatRows = blackRows,
                blackLevelRepeatCols = blackCols,
                blackLevel = blackLevelRaw,
                whiteLevel = whiteLevelRaw,
                asShotNeutral = asShotNeutral,
                colorMatrix1 = cm1,
                colorMatrix2 = cm2,
                forwardMatrix1 = fm1,
                forwardMatrix2 = fm2,
                calibrationIlluminant1 = illum1,
                calibrationIlluminant2 = illum2,
                baselineExposureEv = baselineExposure,
                activeArea = activeArea,
                defaultCropOriginX = cropOriginX,
                defaultCropOriginY = cropOriginY,
                defaultCropWidth = cropW,
                defaultCropHeight = cropH,
                orientation = orientation,
                dngVersion = dngVersion,
                storage = storage,
                littleEndian = littleEndian,
                lensProfile = lensProfile,
                planarConfiguration = planarConfig,
                predictor = predictor,
                sampleFormat = sampleFormat,
                asShotWhiteXy = asShotWhiteXy,
                profileToneCurve = profileToneCurve,
                ignoredExtraChannel = ignoredExtraChannel
            )
        )
    }

    private fun parseStorageLayout(
        reader: RandomAccessByteReader,
        littleEndian: Boolean,
        rawIfd: ParsedIfd,
        width: Int,
        height: Int,
        planeCount: Int = 1
    ): DngStorageLayout? {
        val tileOffsets = rawIfd.readLongs(reader, TAG_TILE_OFFSETS, littleEndian)
        val tileCounts = rawIfd.readLongs(reader, TAG_TILE_BYTE_COUNTS, littleEndian)
        if (tileOffsets != null && tileCounts != null && tileOffsets.isNotEmpty() &&
            tileOffsets.size == tileCounts.size
        ) {
            val tileWL = rawIfd.readSingleLong(reader, TAG_TILE_WIDTH, littleEndian) ?: return null
            val tileHL = rawIfd.readSingleLong(reader, TAG_TILE_LENGTH, littleEndian) ?: return null
            val grid = computeTileGrid(width, height, tileWL, tileHL, planeCount) ?: return null
            if (tileOffsets.size.toLong() < grid.requiredBlocks) return null
            if (tileOffsets.any { it < 0L || it >= reader.size }) return null
            return DngStorageLayout(
                isTiled = true,
                blockWidth = grid.tileWidth,
                blockHeight = grid.tileHeight,
                blocksPerRow = grid.cols,
                blocksPerCol = grid.rows,
                offsets = tileOffsets,
                byteCounts = tileCounts
            )
        }

        val stripOffsets = rawIfd.readLongs(reader, TAG_STRIP_OFFSETS, littleEndian)
        val stripCounts = rawIfd.readLongs(reader, TAG_STRIP_BYTE_COUNTS, littleEndian)
        if (stripOffsets != null && stripCounts != null && stripOffsets.isNotEmpty() &&
            stripOffsets.size == stripCounts.size
        ) {
            val rowsPerStripL = rawIfd.readSingleLong(reader, TAG_ROWS_PER_STRIP, littleEndian)
                ?.takeIf { it > 0L } ?: height.toLong()
            val stripRows = rowsPerStripL.coerceIn(1L, height.toLong()).toInt()
            val rows = ((height.toLong() + stripRows.toLong() - 1L) / stripRows.toLong()).toInt()
            val required = rows.toLong() * planeCount.coerceAtLeast(1).toLong()
            if (stripOffsets.size.toLong() < required) return null
            if (stripOffsets.any { it < 0L || it >= reader.size }) return null
            return DngStorageLayout(
                isTiled = false,
                blockWidth = width,
                blockHeight = stripRows,
                blocksPerRow = 1,
                blocksPerCol = rows,
                offsets = stripOffsets,
                byteCounts = stripCounts
            )
        }
        return null
    }

    internal data class TileGridInfo(
        val tileWidth: Int,
        val tileHeight: Int,
        val cols: Int,
        val rows: Int,
        val requiredBlocks: Long
    )

    internal fun computeTileGrid(
        imageWidth: Int,
        imageHeight: Int,
        tileWidth: Long,
        tileHeight: Long,
        planeCount: Int = 1
    ): TileGridInfo? {
        if (imageWidth <= 0 || imageHeight <= 0) return null
        if (tileWidth !in 1L..MAX_TILE_DIM || tileHeight !in 1L..MAX_TILE_DIM) return null
        if (tileWidth > MAX_TILE_PIXELS / tileHeight) return null
        val colsL = (imageWidth.toLong() + tileWidth - 1L) / tileWidth
        val rowsL = (imageHeight.toLong() + tileHeight - 1L) / tileHeight
        if (colsL !in 1L..MAX_TILE_GRID_DIM || rowsL !in 1L..MAX_TILE_GRID_DIM) return null
        val planesL = planeCount.coerceAtLeast(1).toLong()
        if (colsL > Long.MAX_VALUE / rowsL) return null
        val gridCount = colsL * rowsL
        if (gridCount > Long.MAX_VALUE / planesL) return null
        return TileGridInfo(
            tileWidth = tileWidth.toInt(),
            tileHeight = tileHeight.toInt(),
            cols = colsL.toInt(),
            rows = rowsL.toInt(),
            requiredBlocks = gridCount * planesL
        )
    }

    private val SUPPORTED_PREDICTORS = setOf(
        DngMetadata.PREDICTOR_NONE,
        DngMetadata.PREDICTOR_HORIZONTAL,
        DngMetadata.PREDICTOR_FLOATING_POINT,
        DngMetadata.PREDICTOR_FLOAT_2X,
        DngMetadata.PREDICTOR_FLOAT_4X
    )

    private data class IfdEntry(
        val tag: Int,
        val type: Int,
        val count: Int,
        val rawValueBytes: ByteArray,
        val valueOffsetOrInline: Long
    )

    private class ParsedIfd(
        val entries: Map<Int, IfdEntry>,
        val nextIfdOffset: Long
    ) {
        fun hasTag(tag: Int): Boolean = entries.containsKey(tag)

        fun readSingleLong(reader: RandomAccessByteReader, tag: Int, le: Boolean): Long? =
            readLongs(reader, tag, le)?.firstOrNull()

        fun readBytes(reader: RandomAccessByteReader, tag: Int, le: Boolean): ByteArray? {
            val e = entries[tag] ?: return null
            val byteLen = e.count * typeSize(e.type)
            if (byteLen <= 0 || e.count > MAX_ARRAY_ELEMENTS) return null
            return if (byteLen <= 4) {
                e.rawValueBytes.copyOfRange(0, byteLen)
            } else {
                runCatching { reader.readExact(e.valueOffsetOrInline, byteLen, MAX_ARRAY_ELEMENTS * 16) }.getOrNull()
            }
        }

        fun readOpcodeBytes(reader: RandomAccessByteReader, tag: Int): ByteArray? {
            val e = entries[tag] ?: return null
            if (e.type != TYPE_UNDEFINED && e.type != TYPE_BYTE) return null
            val byteLen = e.count.toLong()
            if (byteLen <= 0L || byteLen > MAX_OPCODE_LIST_BYTES.toLong()) return null
            val len = byteLen.toInt()
            return if (len <= 4) {
                e.rawValueBytes.copyOfRange(0, len)
            } else {
                runCatching { reader.readExact(e.valueOffsetOrInline, len, MAX_OPCODE_LIST_BYTES) }.getOrNull()
            }
        }

        fun readLongs(reader: RandomAccessByteReader, tag: Int, le: Boolean): LongArray? {
            val e = entries[tag] ?: return null
            if (e.count <= 0 || e.count > MAX_ARRAY_ELEMENTS) return null
            val bytes = readBytes(reader, tag, le) ?: return null
            val out = LongArray(e.count)
            when (e.type) {
                TYPE_BYTE, TYPE_UNDEFINED -> for (i in 0 until e.count) out[i] = (bytes[i].toInt() and 0xFF).toLong()
                TYPE_SHORT -> for (i in 0 until e.count) out[i] = readU16(bytes, i * 2, le).toLong()
                TYPE_SSHORT -> for (i in 0 until e.count) out[i] = readS16(bytes, i * 2, le).toLong()
                TYPE_LONG -> for (i in 0 until e.count) out[i] = readU32(bytes, i * 4, le)
                TYPE_SLONG -> for (i in 0 until e.count) out[i] = readS32(bytes, i * 4, le).toLong()
                else -> return null
            }
            return out
        }

        fun readFloats(reader: RandomAccessByteReader, tag: Int, le: Boolean): FloatArray? {
            val e = entries[tag] ?: return null
            if (e.count <= 0 || e.count > MAX_ARRAY_ELEMENTS) return null
            val bytes = readBytes(reader, tag, le) ?: return null
            val out = FloatArray(e.count)
            when (e.type) {
                TYPE_BYTE -> for (i in 0 until e.count) out[i] = (bytes[i].toInt() and 0xFF).toFloat()
                TYPE_SHORT -> for (i in 0 until e.count) out[i] = readU16(bytes, i * 2, le).toFloat()
                TYPE_SSHORT -> for (i in 0 until e.count) out[i] = readS16(bytes, i * 2, le).toFloat()
                TYPE_LONG -> for (i in 0 until e.count) out[i] = readU32(bytes, i * 4, le).toFloat()
                TYPE_SLONG -> for (i in 0 until e.count) out[i] = readS32(bytes, i * 4, le).toFloat()
                TYPE_RATIONAL -> for (i in 0 until e.count) {
                    val num = readU32(bytes, i * 8, le).toDouble()
                    val den = readU32(bytes, i * 8 + 4, le).toDouble()
                    out[i] = if (den != 0.0) (num / den).toFloat() else 0f
                }
                TYPE_SRATIONAL -> for (i in 0 until e.count) {
                    val num = readS32(bytes, i * 8, le).toDouble()
                    val den = readS32(bytes, i * 8 + 4, le).toDouble()
                    out[i] = if (den != 0.0) (num / den).toFloat() else 0f
                }
                TYPE_FLOAT -> for (i in 0 until e.count) {
                    out[i] = java.lang.Float.intBitsToFloat(readS32(bytes, i * 4, le))
                }
                TYPE_DOUBLE -> for (i in 0 until e.count) {
                    val hi = readU32(bytes, if (le) i * 8 + 4 else i * 8, le)
                    val lo = readU32(bytes, if (le) i * 8 else i * 8 + 4, le)
                    out[i] = java.lang.Double.longBitsToDouble((hi shl 32) or lo).toFloat()
                }
                else -> return null
            }
            return out
        }
    }

    private fun readIfd(
        reader: RandomAccessByteReader,
        offset: Long,
        le: Boolean
    ): ParsedIfd {
        val countBytes = reader.readExact(offset, 2, 16)
        val entryCount = readU16(countBytes, 0, le)
        if (entryCount > MAX_IFD_ENTRIES) {
            throw IOException("IFD entry count ($entryCount) exceeds safety cap.")
        }
        val entriesBytes = reader.readExact(offset + 2L, entryCount * 12, MAX_IFD_ENTRIES * 12)
        val map = LinkedHashMap<Int, IfdEntry>(entryCount)
        for (i in 0 until entryCount) {
            val base = i * 12
            val tag = readU16(entriesBytes, base, le)
            val type = readU16(entriesBytes, base + 2, le)
            val count = readU32(entriesBytes, base + 4, le).toInt()
            if (count < 0 || typeSize(type) == 0) continue
            val valBytes = entriesBytes.copyOfRange(base + 8, base + 12)
            val valOff = readU32(entriesBytes, base + 8, le)
            map[tag] = IfdEntry(tag, type, count, valBytes, valOff)
        }
        val nextBytes = runCatching { reader.readExact(offset + 2L + entryCount * 12L, 4, 16) }.getOrNull()
        val nextIfd = if (nextBytes != null) readU32(nextBytes, 0, le) else 0L
        return ParsedIfd(map, nextIfd)
    }

    private fun typeSize(type: Int): Int = when (type) {
        TYPE_BYTE, TYPE_ASCII, TYPE_SBYTE, TYPE_UNDEFINED -> 1
        TYPE_SHORT, TYPE_SSHORT -> 2
        TYPE_LONG, TYPE_SLONG, TYPE_FLOAT -> 4
        TYPE_RATIONAL, TYPE_SRATIONAL, TYPE_DOUBLE -> 8
        else -> 0
    }

    internal fun readU16(b: ByteArray, off: Int, le: Boolean): Int =
        if (le) {
            (b[off].toInt() and 0xFF) or ((b[off + 1].toInt() and 0xFF) shl 8)
        } else {
            ((b[off].toInt() and 0xFF) shl 8) or (b[off + 1].toInt() and 0xFF)
        }

    internal fun readS16(b: ByteArray, off: Int, le: Boolean): Int = readU16(b, off, le).toShort().toInt()

    internal fun readU32(b: ByteArray, off: Int, le: Boolean): Long =
        if (le) {
            ((b[off].toLong() and 0xFFL)) or
                ((b[off + 1].toLong() and 0xFFL) shl 8) or
                ((b[off + 2].toLong() and 0xFFL) shl 16) or
                ((b[off + 3].toLong() and 0xFFL) shl 24)
        } else {
            ((b[off].toLong() and 0xFFL) shl 24) or
                ((b[off + 1].toLong() and 0xFFL) shl 16) or
                ((b[off + 2].toLong() and 0xFFL) shl 8) or
                ((b[off + 3].toLong() and 0xFFL))
        }

    internal fun readS32(b: ByteArray, off: Int, le: Boolean): Int = readU32(b, off, le).toInt()
}
