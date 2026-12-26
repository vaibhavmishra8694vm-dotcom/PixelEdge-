package com.example

import com.example.ui.settings.LicenseCategory
import com.example.ui.settings.OpenSourceLicenseCatalog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class OpenSourceLicenseCatalogTest {

    private fun assetsRoot(): File {
        val fromModule = File("src/main/assets")
        if (fromModule.isDirectory) return fromModule
        val fromRepoRoot = File("app/src/main/assets")
        if (fromRepoRoot.isDirectory) return fromRepoRoot
        error("Could not locate app/src/main/assets directory from ${File(".").absolutePath}")
    }

    @Test
    fun catalogHasExpectedCountsAndUniqueIds() {
        val entries = OpenSourceLicenseCatalog.entries
        assertEquals(20, entries.size)
        assertEquals(20, entries.map { it.id }.toSet().size)
        assertEquals(20, entries.map { it.assetPath }.toSet().size)

        assertEquals(10, entries.count { it.category == LicenseCategory.FONTS })
        assertEquals(5, entries.count { it.category == LicenseCategory.ML_MODEL })
        assertEquals(5, entries.count { it.category == LicenseCategory.LIBRARIES })
    }

    @Test
    fun everyLicenseAssetExistsAndMatchesExpectedLicenseHeader() {
        val root = assetsRoot()
        for (entry in OpenSourceLicenseCatalog.entries) {
            val file = File(root, entry.assetPath)
            assertTrue("Missing license asset: ${file.path}", file.isFile)
            val content = file.readText(Charsets.UTF_8)
            assertTrue("Empty license asset: ${entry.assetPath}", content.isNotBlank())

            when (entry.category) {
                LicenseCategory.FONTS -> {
                    assertTrue(
                        "Expected Copyright notice in ${entry.assetPath}",
                        content.contains("Copyright", ignoreCase = true)
                    )
                    assertTrue(
                        "Expected SIL Open Font License in ${entry.assetPath}",
                        content.contains("SIL OPEN FONT LICENSE", ignoreCase = true)
                    )
                }
                LicenseCategory.ML_MODEL, LicenseCategory.LIBRARIES -> {
                    val validNotice = content.contains("Apache License", ignoreCase = true) ||
                        content.contains("Terms of Service", ignoreCase = true) ||
                        content.contains("MIT License", ignoreCase = true) ||
                        content.contains("BSD 3-Clause License", ignoreCase = true) ||
                        content.contains("CC BY 4.0", ignoreCase = true) ||
                        content.contains("CC BY-SA 3.0", ignoreCase = true) ||
                        content.contains("COMMON DEVELOPMENT AND DISTRIBUTION LICENSE", ignoreCase = true) ||
                        content.contains("CDDL-1.0", ignoreCase = true)
                    assertTrue(
                        "Expected recognized license header in ${entry.assetPath}",
                        validNotice
                    )
                }
            }
        }
    }

    @Test
    fun combinedFontLicenseFileRemovedAndNoOrphanFilesRemain() {
        val licensesDir = File(assetsRoot(), "licenses")
        assertFalse(
            "Combined OFL_fonts_LICENSE.txt should be replaced by per-font files",
            File(licensesDir, "OFL_fonts_LICENSE.txt").exists()
        )

        val actualFiles = licensesDir.listFiles()
            ?.filter { it.isFile }
            ?.map { "licenses/${it.name}" }
            ?.toSet()
            .orEmpty()
        val catalogFiles = OpenSourceLicenseCatalog.entries.map { it.assetPath }.toSet()
        assertEquals(catalogFiles, actualFiles)
    }
}
