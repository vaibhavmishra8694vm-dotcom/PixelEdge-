package com.example.core.imaging

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Pure-Kotlin builder for minimal, spec-compliant ICC v2.4 matrix/TRC RGB profiles
 * (`sRGB IEC61966-2.1` and `Display P3`) matching PixelEdge's [DisplayColorTarget] spaces.
 *
 * All multi-byte fields are big-endian per the ICC specification (`ICC.1:2001-04`), and
 * chromaticities are D50-adapted with the standard D50 PCS illuminant `(0.9642, 1.0, 0.8249)`.
 */
object IccProfileBuilder {

    const val ICC_SIGNATURE_ACSP = "acsp"
    private const val ICC_VERSION_2_4 = 0x02400000
    private const val DEVICE_CLASS_MONITOR = "mntr"
    private const val COLOR_SPACE_RGB = "RGB "
    private const val PCS_XYZ = "XYZ "
    private const val CREATOR_SIGNATURE = "PXLE"
    private const val CURVE_LUT_ENTRIES = 1024

    // Standard D50 illuminant (s15Fixed16Number exact constants per ICC spec)
    private const val D50_X = 0.96420288f
    private const val D50_Y = 1.0f
    private const val D50_Z = 0.82490540f

    // D50-adapted sRGB primaries (ICC standard IEC 61966-2.1)
    private val SRGB_R_XYZ = floatArrayOf(0.4360747f, 0.2225045f, 0.0139322f)
    private val SRGB_G_XYZ = floatArrayOf(0.3850649f, 0.7168786f, 0.0971045f)
    private val SRGB_B_XYZ = floatArrayOf(0.1430804f, 0.0606169f, 0.7141733f)

    // D50-adapted Display P3 primaries (Bradford-adapted from D65)
    private val P3_R_XYZ = floatArrayOf(0.5151020f, 0.2411820f, -0.0010500f)
    private val P3_G_XYZ = floatArrayOf(0.2919780f, 0.6922440f, 0.0418810f)
    private val P3_B_XYZ = floatArrayOf(0.1571200f, 0.0665740f, 0.7840790f)

    private val cachedSrgb: ByteArray by lazy {
        buildRgbMatrixTrcProfile(
            description = "sRGB IEC61966-2.1",
            copyright = "PixelEdge sRGB IEC61966-2.1 Profile",
            rXyz = SRGB_R_XYZ,
            gXyz = SRGB_G_XYZ,
            bXyz = SRGB_B_XYZ
        )
    }

    private val cachedDisplayP3: ByteArray by lazy {
        buildRgbMatrixTrcProfile(
            description = "Display P3",
            copyright = "PixelEdge Display P3 Profile",
            rXyz = P3_R_XYZ,
            gXyz = P3_G_XYZ,
            bXyz = P3_B_XYZ
        )
    }

    fun forColorTarget(target: DisplayColorTarget): ByteArray = when (target) {
        DisplayColorTarget.SRGB_DISPLAY -> cachedSrgb.copyOf()
        DisplayColorTarget.DISPLAY_P3_WIDE -> cachedDisplayP3.copyOf()
    }

    private fun buildRgbMatrixTrcProfile(
        description: String,
        copyright: String,
        rXyz: FloatArray,
        gXyz: FloatArray,
        bXyz: FloatArray
    ): ByteArray {
        val cprtTag = buildTextTag(copyright)
        val descTag = buildDescriptionTag(description)
        val wtptTag = buildXyzTag(D50_X, D50_Y, D50_Z)
        val rXyzTag = buildXyzTag(rXyz[0], rXyz[1], rXyz[2])
        val gXyzTag = buildXyzTag(gXyz[0], gXyz[1], gXyz[2])
        val bXyzTag = buildXyzTag(bXyz[0], bXyz[1], bXyz[2])
        val srgbTrcTag = buildSrgbCurveTag()

        // 9 required ICC v2 RGB matrix/TRC tags; rTRC/gTRC/bTRC share the identical curve payload.
        val tagCount = 9
        val headerSize = 128
        val tagTableSize = 4 + tagCount * 12
        var cursor = headerSize + tagTableSize

        val payloadStream = ByteArrayOutputStream(2560)
        fun appendPadded(data: ByteArray): Pair<Int, Int> {
            val offset = cursor
            payloadStream.write(data)
            val pad = (4 - (data.size and 3)) and 3
            repeat(pad) { payloadStream.write(0) }
            cursor += data.size + pad
            return offset to data.size
        }

        val cprtPos = appendPadded(cprtTag)
        val descPos = appendPadded(descTag)
        val wtptPos = appendPadded(wtptTag)
        val rXyzPos = appendPadded(rXyzTag)
        val gXyzPos = appendPadded(gXyzTag)
        val bXyzPos = appendPadded(bXyzTag)
        val trcPos = appendPadded(srgbTrcTag)

        val totalSize = cursor
        val out = ByteBuffer.allocate(totalSize).order(ByteOrder.BIG_ENDIAN)

        // Header (128 bytes)
        out.putInt(0, totalSize)
        out.putInt(8, ICC_VERSION_2_4)
        putAsciiAt(out, 12, DEVICE_CLASS_MONITOR)
        putAsciiAt(out, 16, COLOR_SPACE_RGB)
        putAsciiAt(out, 20, PCS_XYZ)
        // Date/time: 2024-01-01 00:00:00 UTC
        out.putShort(24, 2024.toShort())
        out.putShort(26, 1.toShort())
        out.putShort(28, 1.toShort())
        out.putShort(30, 0.toShort())
        out.putShort(32, 0.toShort())
        out.putShort(34, 0.toShort())
        putAsciiAt(out, 36, ICC_SIGNATURE_ACSP)
        out.putInt(64, 0) // Perceptual rendering intent
        out.putInt(68, toS15Fixed16(D50_X))
        out.putInt(72, toS15Fixed16(D50_Y))
        out.putInt(76, toS15Fixed16(D50_Z))
        putAsciiAt(out, 80, CREATOR_SIGNATURE)

        // Tag table
        out.position(headerSize)
        out.putInt(tagCount)
        writeTagEntry(out, "cprt", cprtPos)
        writeTagEntry(out, "desc", descPos)
        writeTagEntry(out, "wtpt", wtptPos)
        writeTagEntry(out, "rXYZ", rXyzPos)
        writeTagEntry(out, "gXYZ", gXyzPos)
        writeTagEntry(out, "bXYZ", bXyzPos)
        writeTagEntry(out, "rTRC", trcPos)
        writeTagEntry(out, "gTRC", trcPos)
        writeTagEntry(out, "bTRC", trcPos)

        // Tag payloads
        out.put(payloadStream.toByteArray())
        return out.array()
    }

    private fun buildTextTag(text: String): ByteArray {
        val ascii = (text + "\u0000").toByteArray(Charsets.US_ASCII)
        val buf = ByteBuffer.allocate(8 + ascii.size).order(ByteOrder.BIG_ENDIAN)
        putAscii(buf, "text")
        buf.putInt(0) // reserved
        buf.put(ascii)
        return buf.array()
    }

    /**
     * ICC v2 `textDescriptionType` (`desc`).
     */
    private fun buildDescriptionTag(text: String): ByteArray {
        val ascii = (text + "\u0000").toByteArray(Charsets.US_ASCII)
        // type(4) + reserved(4) + asciiLen(4) + ascii + ucLangCode(4) + ucLen(4) + scCode(2) + scLen(1) + scData(67)
        val size = 4 + 4 + 4 + ascii.size + 4 + 4 + 2 + 1 + 67
        val buf = ByteBuffer.allocate(size).order(ByteOrder.BIG_ENDIAN)
        putAscii(buf, "desc")
        buf.putInt(0) // reserved
        buf.putInt(ascii.size)
        buf.put(ascii)
        buf.putInt(0) // Unicode language code
        buf.putInt(0) // Unicode count
        buf.putShort(0) // ScriptCode code
        buf.put(0) // ScriptCode count
        // Remaining 67 bytes are already zeroed
        return buf.array()
    }

    private fun buildXyzTag(x: Float, y: Float, z: Float): ByteArray {
        val buf = ByteBuffer.allocate(20).order(ByteOrder.BIG_ENDIAN)
        putAscii(buf, "XYZ ")
        buf.putInt(0) // reserved
        buf.putInt(toS15Fixed16(x))
        buf.putInt(toS15Fixed16(y))
        buf.putInt(toS15Fixed16(z))
        return buf.array()
    }

    /**
     * Exact IEC 61966-2.1 sRGB transfer curve encoded as an ICC v2 `curv` 1024-entry uint16 table
     * (shared by both sRGB and Display P3).
     */
    private fun buildSrgbCurveTag(): ByteArray {
        val buf = ByteBuffer.allocate(12 + CURVE_LUT_ENTRIES * 2).order(ByteOrder.BIG_ENDIAN)
        putAscii(buf, "curv")
        buf.putInt(0) // reserved
        buf.putInt(CURVE_LUT_ENTRIES)
        for (i in 0 until CURVE_LUT_ENTRIES) {
            val encoded = i.toDouble() / (CURVE_LUT_ENTRIES - 1).toDouble()
            val linear = if (encoded <= 0.04045) {
                encoded / 12.92
            } else {
                ((encoded + 0.055) / 1.055).pow(2.4)
            }
            val u16 = (linear * 65535.0).roundToInt().coerceIn(0, 65535)
            buf.putShort(u16.toShort())
        }
        return buf.array()
    }

    private fun writeTagEntry(buf: ByteBuffer, signature: String, pos: Pair<Int, Int>) {
        putAscii(buf, signature)
        buf.putInt(pos.first)
        buf.putInt(pos.second)
    }

    private fun putAscii(buf: ByteBuffer, s: String) {
        require(s.length == 4)
        for (i in 0 until 4) buf.put(s[i].code.toByte())
    }

    private fun putAsciiAt(buf: ByteBuffer, offset: Int, s: String) {
        require(s.length == 4)
        for (i in 0 until 4) buf.put(offset + i, s[i].code.toByte())
    }

    private fun toS15Fixed16(value: Float): Int =
        (value.toDouble() * 65536.0).roundToInt()
}
