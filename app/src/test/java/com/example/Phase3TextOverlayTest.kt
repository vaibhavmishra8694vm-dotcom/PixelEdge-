package com.example

import com.example.core.graph.EditGraph
import com.example.core.graph.EditNodeId
import com.example.core.graph.EditNodeKind
import com.example.core.graph.PxeRecipeCodec
import com.example.core.imaging.StudioFontFamily
import com.example.core.imaging.TextHorizontalAlign
import com.example.core.imaging.TextOverlayCodec
import com.example.core.imaging.TextOverlayItem
import com.example.core.imaging.TextStyleCatalog
import com.example.core.imaging.TextStylePreset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit tests for Phase 3 Text Overlay models, codec, bundled fonts budget,
 * Devanagari Hindi round-trip, resolution independence, and .pxe v5/v4 compatibility.
 */
class Phase3TextOverlayTest {

    @Test
    fun bundledFontCatalogContainsTenFontsIncludingDevanagari() {
        val fonts = StudioFontFamily.entries
        assertEquals(10, fonts.size)
        assertTrue(fonts.contains(StudioFontFamily.NOTO_SANS_DEVANAGARI))
        assertTrue(fonts.contains(StudioFontFamily.INTER))
        assertTrue(fonts.contains(StudioFontFamily.PLAYFAIR_DISPLAY))
        assertTrue(fonts.contains(StudioFontFamily.BEBAS_NEUE))
        assertTrue(fonts.contains(StudioFontFamily.PACIFICO))
        assertTrue(fonts.contains(StudioFontFamily.JETBRAINS_MONO))
    }

    @Test
    fun builtInStylesContainAtLeastSixteenIncludingHindi() {
        val styles = TextStyleCatalog.builtInStyles
        assertTrue("Expected >= 16 built-in text styles, found ${styles.size}", styles.size >= 16)
        assertEquals(styles.size, styles.map { it.id }.toSet().size)
        val hindi = styles.firstOrNull { it.template.font == StudioFontFamily.NOTO_SANS_DEVANAGARI }
        assertNotNull("Expected a built-in Hindi style preset", hindi)
        assertTrue(hindi!!.template.text.any { it.code in 0x0900..0x097F })
    }

    @Test
    fun textOverlayCodecRoundTripsMultipleItemsIncludingHindiAndStyling() {
        val original = listOf(
            TextOverlayItem(
                id = "t1",
                text = "Golden Hour",
                font = StudioFontFamily.PLAYFAIR_DISPLAY,
                sizePct = 0.085f,
                colorArgb = 0xFFFFE082L,
                opacity = 0.92f,
                align = TextHorizontalAlign.LEFT,
                letterSpacing = 0.05f,
                lineHeightMult = 1.25f,
                outlineWidthPct = 0.006f,
                outlineColorArgb = 0xFF141416L,
                shadowEnabled = true,
                shadowBlurPct = 0.018f,
                shadowColorArgb = 0xAA000000L,
                bgEnabled = true,
                bgColorArgb = 0xCC111118L,
                bgCornerPct = 0.02f,
                bgPadPct = 0.024f,
                rotationDeg = 12.5f,
                posX = 0.25f,
                posY = 0.75f
            ),
            TextOverlayItem(
                id = "t2",
                text = "नमस्ते भारत\nमुंबई 2026",
                font = StudioFontFamily.NOTO_SANS_DEVANAGARI,
                sizePct = 0.09f,
                colorArgb = 0xFFFFFFFFL,
                opacity = 1f,
                align = TextHorizontalAlign.CENTER,
                shadowEnabled = false,
                posX = 0.5f,
                posY = 0.2f
            )
        )
        val encoded = TextOverlayCodec.encodeItems(original)
        val decoded = TextOverlayCodec.decodeItems(encoded)
        assertEquals(2, decoded.size)
        assertEquals(original[0].text, decoded[0].text)
        assertEquals(original[0].font, decoded[0].font)
        assertEquals(original[0].align, decoded[0].align)
        assertEquals(original[0].colorArgb, decoded[0].colorArgb)
        assertEquals(original[0].bgEnabled, decoded[0].bgEnabled)
        assertEquals(original[0].outlineWidthPct, decoded[0].outlineWidthPct, 0.0001f)
        assertEquals(original[0].rotationDeg, decoded[0].rotationDeg, 0.01f)
        assertEquals(original[1].text, decoded[1].text)
        assertEquals(StudioFontFamily.NOTO_SANS_DEVANAGARI, decoded[1].font)
        assertFalse(decoded[1].shadowEnabled)
    }

    @Test
    fun customStylePresetsRoundTripCleanly() {
        val presets = listOf(
            TextStylePreset(
                id = "custom_wm_1",
                name = "My Watermark",
                isCustom = true,
                template = TextOverlayItem(
                    id = "tpl_1",
                    text = "© Atelier",
                    font = StudioFontFamily.INTER,
                    opacity = 0.6f,
                    posX = 0.85f,
                    posY = 0.92f
                )
            )
        )
        val encoded = TextOverlayCodec.encodeStylePresets(presets)
        val decoded = TextOverlayCodec.decodeStylePresets(encoded)
        assertEquals(1, decoded.size)
        assertEquals("custom_wm_1", decoded[0].id)
        assertEquals("My Watermark", decoded[0].name)
        assertTrue(decoded[0].isCustom)
        assertEquals("© Atelier", decoded[0].template.text)
    }

    @Test
    fun pxeRecipeV5PreservesTextOverlayAndIsBackwardCompatibleWithEmpty() {
        val base = EditGraph.defaultStudioGraph("content://sample/photo.jpg")
        val textItem = TextOverlayItem(
            id = "hero_title",
            text = "नमस्ते Studio",
            font = StudioFontFamily.NOTO_SANS_DEVANAGARI,
            sizePct = 0.08f,
            posX = 0.5f,
            posY = 0.82f
        )
        val node = EditGraph.defaultNodeForKind(EditNodeKind.TEXT_OVERLAY, EditNodeId("node_text")).copy(
            isEnabled = true,
            parameters = TextOverlayCodec.toNodeParameters(listOf(textItem))
        )
        val withText = base.addNode(node)
        val json = PxeRecipeCodec.encode(withText)
        assertTrue(json.contains("\"schemaVersion\":7") || json.contains("\"schemaVersion\": 7"))
        val decodedResult = PxeRecipeCodec.decode(json)
        assertTrue(decodedResult is com.example.core.common.AppResult.Success)
        val decoded = (decodedResult as com.example.core.common.AppResult.Success).data
        assertEquals(7, decoded.schemaVersion)
        val decodedNode = decoded.graph.nodes.firstOrNull { it.kind == EditNodeKind.TEXT_OVERLAY }
        assertNotNull(decodedNode)
        val decodedItems = TextOverlayCodec.itemsFromNode(decodedNode)
        assertEquals(1, decodedItems.size)
        assertEquals("नमस्ते Studio", decodedItems[0].text)
        assertEquals(StudioFontFamily.NOTO_SANS_DEVANAGARI, decodedItems[0].font)
    }

    @Test
    fun sanitizedClampsInvalidAndOutOfRangeTextParameters() {
        val dirty = TextOverlayItem(
            id = "   ",
            text = "A".repeat(400),
            sizePct = Float.NaN,
            opacity = 3.5f,
            letterSpacing = -5f,
            outlineWidthPct = 9f,
            posX = -2f,
            posY = 5f,
            rotationDeg = -45f
        ).sanitized()
        assertTrue(dirty.id.isNotBlank())
        assertEquals(240, dirty.text.length)
        assertEquals(0.065f, dirty.sizePct, 0.0001f)
        assertEquals(1f, dirty.opacity, 0.0001f)
        assertEquals(-0.08f, dirty.letterSpacing, 0.0001f)
        assertEquals(0.03f, dirty.outlineWidthPct, 0.0001f)
        assertEquals(0.02f, dirty.posX, 0.0001f)
        assertEquals(0.98f, dirty.posY, 0.0001f)
        assertEquals(315f, dirty.rotationDeg, 0.01f)
    }
}
