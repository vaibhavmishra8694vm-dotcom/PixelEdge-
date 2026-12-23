package com.example

import com.example.core.common.AppLocaleManager
import com.example.ui.theme.NotoSansDevanagariFamily
import com.example.ui.theme.pixelEdgeTypography
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

class Phase4HindiLocalizationTest {

    private fun resolveProjectFile(relativePath: String): File {
        val candidates = listOf(
            File(relativePath),
            File("..", relativePath),
            File("app", relativePath.removePrefix("app/"))
        )
        return candidates.firstOrNull { it.exists() }
            ?: error("Could not locate $relativePath from cwd=${File(".").absolutePath}")
    }

    private fun parseStringsXml(file: File): LinkedHashMap<String, String> {
        val factory = DocumentBuilderFactory.newInstance()
        val doc = factory.newDocumentBuilder().parse(file)
        val nodes = doc.getElementsByTagName("string")
        val map = LinkedHashMap<String, String>()
        for (i in 0 until nodes.length) {
            val el = nodes.item(i) as Element
            val name = el.getAttribute("name")
            map[name] = el.textContent
        }
        return map
    }

    private fun extractPlaceholders(text: String): List<String> {
        val regex = Regex("%(\\d+\\$)?[sdif]")
        return regex.findAll(text).map { it.value }.sorted().toList()
    }

    @Test
    fun hindiStringsHaveExactKeyParityNoEmptiesAndWesternDigits() {
        val enMap = parseStringsXml(resolveProjectFile("app/src/main/res/values/strings.xml"))
        val hiMap = parseStringsXml(resolveProjectFile("app/src/main/res/values-hi/strings.xml"))

        val missingInHi = enMap.keys - hiMap.keys
        val extraInHi = hiMap.keys - enMap.keys
        assertTrue("Missing keys in values-hi/strings.xml: $missingInHi", missingInHi.isEmpty())
        assertTrue("Extra keys in values-hi/strings.xml: $extraInHi", extraInHi.isEmpty())

        var devanagariCount = 0
        hiMap.forEach { (key, hiValue) ->
            assertTrue("Empty Hindi string for key=$key", hiValue.isNotBlank())

            val hasDevanagariDigits = hiValue.any { it in '\u0966'..'\u096F' }
            assertFalse("Devanagari digits found in key=$key: $hiValue (must use Western 0-9)", hasDevanagariDigits)

            val enPlaceholders = extractPlaceholders(enMap.getValue(key))
            val hiPlaceholders = extractPlaceholders(hiValue)
            assertEquals(
                "Placeholder mismatch for key=$key (en=$enPlaceholders hi=$hiPlaceholders)",
                enPlaceholders,
                hiPlaceholders
            )

            if (hiValue.any { it in '\u0900'..'\u097F' }) {
                devanagariCount++
            }
        }

        val ratio = devanagariCount.toDouble() / hiMap.size.toDouble()
        assertTrue(
            "Expected >= 90% Devanagari-localized strings in values-hi/strings.xml, got ${(ratio * 100).toInt()}%",
            ratio >= 0.90
        )
    }

    @Test
    fun newPhaseUiFilesAvoidHardcodedEnglishTextLiterals() {
        val allowedLiterals = setOf(
            "Watermark",
            "500 KB",
            "1 MB",
            "2 MB",
            "5 MB",
            "RAW",
            "DNG",
            "JPEG",
            "PNG",
            "WebP",
            "TIFF",
            "EXIF",
            "HSL",
            "OFF",
            "ON"
        )
        val textLiteralRegex = Regex("""Text\(\s*(?:text\s*=\s*)?"([A-Za-z][A-Za-z0-9 ,.&'\-+/()]{3,})"""")
        val targetFiles = listOf(
            "app/src/main/java/com/example/ui/editor/ExportExtrasComponents.kt",
            "app/src/main/java/com/example/ui/editor/EditorClipboardComponents.kt",
            "app/src/main/java/com/example/ui/gallery/GalleryOrganizationComponents.kt"
        )

        val violations = mutableListOf<String>()
        targetFiles.forEach { path ->
            val file = resolveProjectFile(path)
            val lines = file.readLines()
            lines.forEachIndexed { idx, line ->
                textLiteralRegex.findAll(line).forEach { match ->
                    val literal = match.groupValues[1].trim()
                    if (literal !in allowedLiterals && !literal.startsWith("©")) {
                        violations += "${file.name}:${idx + 1}: \"$literal\""
                    }
                }
            }
        }
        assertTrue("Hardcoded English Text() literals found:\n${violations.joinToString("\n")}", violations.isEmpty())
    }

    @Test
    fun localeManagerAndDevanagariTypographyConfiguredProperly() {
        assertEquals("", AppLocaleManager.normalizeTag(null))
        assertEquals("", AppLocaleManager.normalizeTag("fr"))
        assertEquals("en", AppLocaleManager.normalizeTag("EN"))
        assertEquals("hi", AppLocaleManager.normalizeTag("hi "))

        val enType = pixelEdgeTypography(useDevanagari = false)
        val hiType = pixelEdgeTypography(useDevanagari = true)
        assertEquals(NotoSansDevanagariFamily, hiType.bodyMedium.fontFamily)
        assertEquals(NotoSansDevanagariFamily, hiType.headlineSmall.fontFamily)
        assertTrue(
            "Hindi lineHeight must be taller than English to prevent Devanagari matra clipping",
            hiType.bodyMedium.lineHeight.value > enType.bodyMedium.lineHeight.value
        )
        assertTrue(
            "Hindi labelMedium lineHeight must be taller than English",
            hiType.labelMedium.lineHeight.value > enType.labelMedium.lineHeight.value
        )
    }
}
