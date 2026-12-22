package com.example

import androidx.compose.ui.graphics.Color
import com.example.core.graph.EditNodeKind
import com.example.domain.model.AppSettings
import com.example.domain.model.AppThemeMode
import com.example.ui.editor.EditorBottomStripTab
import com.example.ui.editor.EditorUiState
import com.example.ui.editor.StudioToolCatalog
import com.example.ui.editor.StudioToolId
import com.example.ui.theme.DarkStudioSemanticColors
import com.example.ui.theme.LightStudioSemanticColors
import com.example.ui.theme.PixelEdgeDarkColorScheme
import com.example.ui.theme.PixelEdgeLightColorScheme
import com.example.ui.theme.computeContrastRatio
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ThemeAndStripCatalogTest {

    @Test
    fun appThemeMode_roundTripsKeysAndFallsBackToSystem() {
        assertEquals(AppThemeMode.SYSTEM, AppThemeMode.fromKey("system"))
        assertEquals(AppThemeMode.LIGHT, AppThemeMode.fromKey("light"))
        assertEquals(AppThemeMode.DARK, AppThemeMode.fromKey("dark"))
        assertEquals(AppThemeMode.SYSTEM, AppThemeMode.fromKey(null))
        assertEquals(AppThemeMode.SYSTEM, AppThemeMode.fromKey("unknown"))

        AppThemeMode.entries.forEach { mode ->
            assertEquals(mode, AppThemeMode.fromKey(mode.key))
        }
    }

    @Test
    fun darkAndLightColorSchemes_meetWcagAaContrast() {
        listOf(
            "dark" to PixelEdgeDarkColorScheme,
            "light" to PixelEdgeLightColorScheme
        ).forEach { (label, scheme) ->
            assertTrue("$label onBackground/background", computeContrastRatio(scheme.onBackground, scheme.background) >= 4.5)
            assertTrue("$label onSurface/surface", computeContrastRatio(scheme.onSurface, scheme.surface) >= 4.5)
            assertTrue("$label onSurfaceVariant/surface", computeContrastRatio(scheme.onSurfaceVariant, scheme.surface) >= 4.5)
            assertTrue("$label onPrimary/primary", computeContrastRatio(scheme.onPrimary, scheme.primary) >= 4.5)
            assertTrue("$label onPrimaryContainer/primaryContainer", computeContrastRatio(scheme.onPrimaryContainer, scheme.primaryContainer) >= 4.5)
            assertTrue("$label onSecondary/secondary", computeContrastRatio(scheme.onSecondary, scheme.secondary) >= 4.5)
            assertTrue("$label onError/error", computeContrastRatio(scheme.onError, scheme.error) >= 4.5)
        }
    }

    @Test
    fun semanticColors_matchThemePolarityAndHaveLegiblePhotoScrim() {
        assertTrue(DarkStudioSemanticColors.isDark)
        assertFalse(LightStudioSemanticColors.isDark)

        // Photo scrim overlays white text on top of a darkened photo backdrop
        val darkScrimComposite = compositeOver(DarkStudioSemanticColors.photoScrim, Color.White)
        val lightScrimComposite = compositeOver(LightStudioSemanticColors.photoScrim, Color.White)
        assertTrue(computeContrastRatio(DarkStudioSemanticColors.photoOnScrim, darkScrimComposite) >= 4.5)
        assertTrue(computeContrastRatio(LightStudioSemanticColors.photoOnScrim, lightScrimComposite) >= 4.5)
    }

    @Test
    fun studioToolCatalog_preserves33VisibleToolsAndOrdersDefaultStripCorrectly() {
        assertEquals(37, StudioToolCatalog.tools.size)
        assertEquals(37, StudioToolCatalog.allCatalogEntries.size)
        val strip = StudioToolCatalog.stripTools
        assertEquals(StudioToolCatalog.defaultPinnedToolIds.size, strip.size)
        assertEquals(strip.size, strip.map { it.id }.toSet().size)

        val expectedLeadingIds = listOf(
            StudioToolId.TUNE_IMAGE,
            StudioToolId.DETAILS,
            StudioToolId.CURVES,
            StudioToolId.WHITE_BALANCE,
            StudioToolId.COLOUR,
            StudioToolId.COLOUR_GRADE,
            StudioToolId.HSL_COLOR,
            StudioToolId.SELECTIVE,
            StudioToolId.BRUSH,
            StudioToolId.HEALING,
            StudioToolId.CROP,
            StudioToolId.PERSPECTIVE
        )
        assertEquals(expectedLeadingIds, strip.take(expectedLeadingIds.size).map { it.id })

        assertEquals("Colour Grade", StudioToolCatalog.stripLabelForKind(EditNodeKind.COLOR_GRADE_LUT))
        assertEquals("HSL Color", StudioToolCatalog.stripLabelForKind(EditNodeKind.HSL_MIXER))
        assertEquals("Healing", StudioToolCatalog.stripLabelForKind(EditNodeKind.HEAL_RETOUCH))
        assertEquals("Grainy Film", StudioToolCatalog.stripLabelForKind(EditNodeKind.FILM_GRAIN))
        assertEquals("AI Restore", StudioToolCatalog.stripLabelForKind(EditNodeKind.AI_RESTORE, hasAiModel = true))
        val aiTool = StudioToolCatalog.tools.first { it.kind == EditNodeKind.AI_RESTORE }
        assertEquals("Restore", StudioToolCatalog.titleForTool(aiTool, hasAiModel = false))
        assertEquals("AI Restore", StudioToolCatalog.titleForTool(aiTool, hasAiModel = true))

        strip.forEach { tool ->
            assertTrue(StudioToolCatalog.stripLabelForTool(tool).isNotBlank())
        }
    }

    @Test
    fun bottomStripTabsAndGestureHintDefaults_areValid() {
        assertEquals(
            setOf(
                EditorBottomStripTab.NONE,
                EditorBottomStripTab.STYLES,
                EditorBottomStripTab.LAYERS,
                EditorBottomStripTab.TOOLS,
                EditorBottomStripTab.EXPORT
            ),
            EditorBottomStripTab.entries.toSet()
        )
        assertEquals(0, AppSettings().gestureHintUseCount)
        assertEquals(0, EditorUiState().gestureHintUseCount)
    }

    private fun compositeOver(foreground: Color, background: Color): Color {
        val alpha = foreground.alpha
        val inv = 1f - alpha
        return Color(
            red = foreground.red * alpha + background.red * inv,
            green = foreground.green * alpha + background.green * inv,
            blue = foreground.blue * alpha + background.blue * inv,
            alpha = 1f
        )
    }
}
