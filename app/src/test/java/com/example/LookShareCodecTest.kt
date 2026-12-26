package com.example

import com.example.core.common.AppResult
import com.example.core.graph.BlendMode
import com.example.core.graph.EditGraph
import com.example.core.graph.EditNodeKind
import com.example.core.graph.LookShareCodec
import com.example.core.graph.LookShareDecodeResult
import com.example.core.graph.LookShareError
import com.example.core.graph.NodeParamValue
import com.example.core.graph.StudioLookCodec
import com.example.core.imaging.LookNodeRecipe
import com.example.core.imaging.LookPackCategory
import com.example.core.imaging.LookPreviewSwatch
import com.example.core.imaging.StudioLookPreset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.zip.CRC32
import java.util.zip.Deflater

class LookShareCodecTest {

    private fun samplePreset(name: String = "Warm Dusk"): StudioLookPreset = StudioLookPreset(
        id = "custom_test_01",
        name = name,
        subtitle = "Soft amber highlights",
        category = LookPackCategory.CUSTOM,
        isBuiltIn = false,
        swatch = LookPreviewSwatch(
            shadowArgb = 0xFF1F1A24L,
            midtoneArgb = 0xFF8E6B53L,
            highlightArgb = 0xFFF2D4B7L,
            isMonochrome = false
        ),
        nodeRecipes = mapOf(
            EditNodeKind.EXPOSURE_TONE to LookNodeRecipe(
                kind = EditNodeKind.EXPOSURE_TONE,
                opacity = 0.85f,
                blendMode = BlendMode.NORMAL,
                parameters = mapOf(
                    EditGraph.PARAM_EXPOSURE_EV to NodeParamValue.FloatValue(0.35f),
                    EditGraph.PARAM_CONTRAST to NodeParamValue.FloatValue(0.18f)
                )
            )
        ),
        createdAtMillis = 1_700_000_000_000L,
        updatedAtMillis = 1_700_000_001_000L
    )

    private fun packRawJson(json: String, prefix: String = "PXE1:"): String {
        val rawBytes = json.toByteArray(Charsets.UTF_8)
        val deflater = Deflater(Deflater.BEST_COMPRESSION)
        val compressed = try {
            deflater.setInput(rawBytes)
            deflater.finish()
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(4096)
            while (!deflater.finished()) {
                val n = deflater.deflate(buffer)
                if (n > 0) out.write(buffer, 0, n)
            }
            out.toByteArray()
        } finally {
            deflater.end()
        }
        val crc = CRC32().apply { update(rawBytes) }.value and 0xFFFFFFFFL
        val payload = ByteArray(compressed.size + 4)
        System.arraycopy(compressed, 0, payload, 0, compressed.size)
        payload[compressed.size] = ((crc ushr 24) and 0xFFL).toByte()
        payload[compressed.size + 1] = ((crc ushr 16) and 0xFFL).toByte()
        payload[compressed.size + 2] = ((crc ushr 8) and 0xFFL).toByte()
        payload[compressed.size + 3] = (crc and 0xFFL).toByte()
        return prefix + Base64.getUrlEncoder().withoutPadding().encodeToString(payload)
    }

    @Test
    fun roundTrip_preservesPresetAndProducesValidCodecJson() {
        val original = samplePreset()
        val code = LookShareCodec.encode(original)

        assertTrue("Encoded look code must start with PXE1:", code.startsWith(LookShareCodec.HEADER_PREFIX))
        assertFalse("Encoded look code must be unpadded base64url", code.contains('='))

        val decoded = LookShareCodec.decode(code)
        assertTrue("Expected Success but got $decoded", decoded is LookShareDecodeResult.Success)
        val data = (decoded as LookShareDecodeResult.Success).data

        assertEquals(original.id, data.preset.id)
        assertEquals(original.name, data.preset.name)
        assertEquals(original.swatch, data.preset.swatch)
        assertEquals(original.nodeRecipes.keys, data.preset.nodeRecipes.keys)
        assertTrue(
            "Verified JSON must pass StudioLookCodec.decode",
            StudioLookCodec.decode(data.json) is AppResult.Success
        )
    }

    @Test
    fun decode_findsCodeInsideChatMessageWithLineBreaks() {
        val original = samplePreset("Golden Hour")
        val code = LookShareCodec.encode(original)
        val body = code.removePrefix("PXE1:")
        val splitIndex = body.length / 2
        val wrappedCode = "PXE1:${body.substring(0, splitIndex)}\r\n${body.substring(splitIndex)}"
        val message = "Hey try this look!\n$wrappedCode\nHope you like it!"

        val decoded = LookShareCodec.decode(message)
        assertTrue("Expected Success for wrapped chat message, got $decoded", decoded is LookShareDecodeResult.Success)
        assertEquals("Golden Hour", (decoded as LookShareDecodeResult.Success).data.preset.name)
    }

    @Test
    fun decode_rejectsTruncatedCode() {
        val code = LookShareCodec.encode(samplePreset())
        val truncated = code.substring(0, code.length - 8)

        val result = LookShareCodec.decode(truncated)
        assertTrue(result is LookShareDecodeResult.Failure)
        assertEquals(LookShareError.CORRUPT_OR_TRUNCATED, (result as LookShareDecodeResult.Failure).error)
    }

    @Test
    fun decode_rejectsCorruptedChecksum() {
        val code = LookShareCodec.encode(samplePreset())
        val chars = code.toCharArray()
        val lastIdx = chars.lastIndex
        chars[lastIdx] = if (chars[lastIdx] == 'A') 'B' else 'A'

        val result = LookShareCodec.decode(String(chars))
        assertTrue(result is LookShareDecodeResult.Failure)
        assertEquals(LookShareError.CORRUPT_OR_TRUNCATED, (result as LookShareDecodeResult.Failure).error)
    }

    @Test
    fun decode_rejectsNewerPrefixVersion() {
        val code = LookShareCodec.encode(samplePreset()).replaceFirst("PXE1:", "PXE2:")

        val result = LookShareCodec.decode(code)
        assertTrue(result is LookShareDecodeResult.Failure)
        assertEquals(LookShareError.NEWER_VERSION, (result as LookShareDecodeResult.Failure).error)
    }

    @Test
    fun decode_rejectsNewerJsonSchemaVersion() {
        val json = StudioLookCodec.encode(samplePreset(), pretty = false)
            .replace("\"version\":1", "\"version\":9")
        val code = packRawJson(json)

        val result = LookShareCodec.decode(code)
        assertTrue(result is LookShareDecodeResult.Failure)
        assertEquals(LookShareError.NEWER_VERSION, (result as LookShareDecodeResult.Failure).error)
    }

    @Test
    fun decode_rejectsNonLookMessageAndWrongFormatTag() {
        val plain = LookShareCodec.decode("Just a normal text message with no code")
        assertTrue(plain is LookShareDecodeResult.Failure)
        assertEquals(LookShareError.NOT_A_LOOK, (plain as LookShareDecodeResult.Failure).error)

        val wrongFormat = packRawJson("""{"format":"something.else","version":1}""")
        val wrongResult = LookShareCodec.decode(wrongFormat)
        assertTrue(wrongResult is LookShareDecodeResult.Failure)
        assertEquals(LookShareError.NOT_A_LOOK, (wrongResult as LookShareDecodeResult.Failure).error)
    }

    @Test
    fun decode_rejectsInvalidPresetWithEmptyRecipes() {
        val invalidJson = """
            {"format":"pixeledge.look","version":1,"minAppSchemaVersion":1,"id":"custom_bad","name":"Empty","swatch":{"shadowArgb":0,"midtoneArgb":0,"highlightArgb":0,"isMonochrome":false},"nodeRecipes":{}}
        """.trimIndent()
        val code = packRawJson(invalidJson)

        val result = LookShareCodec.decode(code)
        assertTrue(result is LookShareDecodeResult.Failure)
        assertEquals(LookShareError.INVALID_PRESET, (result as LookShareDecodeResult.Failure).error)
    }

    @Test
    fun decode_rejectsPayloadExceeding256KbCap() {
        val padding = "a".repeat(LookShareCodec.MAX_DECOMPRESSED_BYTES + 1024)
        val oversizedJson = """{"format":"pixeledge.look","version":1,"name":"$padding"}"""
        val code = packRawJson(oversizedJson)

        val result = LookShareCodec.decode(code)
        assertTrue(result is LookShareDecodeResult.Failure)
        assertEquals(LookShareError.CORRUPT_OR_TRUNCATED, (result as LookShareDecodeResult.Failure).error)
    }

    @Test
    fun containsLookCodePrefix_matchesOnlyPxe1() {
        assertTrue(LookShareCodec.containsLookCodePrefix("try PXE1:abc123"))
        assertFalse(LookShareCodec.containsLookCodePrefix("try PXE2:abc123"))
        assertFalse(LookShareCodec.containsLookCodePrefix("random clipboard text"))
        assertFalse(LookShareCodec.containsLookCodePrefix(null))
    }
}
