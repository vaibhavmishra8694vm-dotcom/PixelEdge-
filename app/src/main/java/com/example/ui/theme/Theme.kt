package com.example.ui.theme

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import java.util.Locale
import kotlin.math.pow

@Immutable
data class StudioSemanticColors(
    val isDark: Boolean,
    val canvasBg: Color,
    val overlayScrim: Color,
    val overlaySurface: Color,
    val overlaySurfaceElevated: Color,
    val overlayBorder: Color,
    val maskRuby: Color,
    val maskCyan: Color,
    val maskSky: Color,
    val maskViolet: Color,
    val maskHeal: Color,
    val badgeBg: Color,
    /** High-contrast dark pill surface for text rendered directly over photo content. */
    val photoScrim: Color,
    /** Crisp white text/icon rendered over [photoScrim] regardless of UI theme. */
    val photoOnScrim: Color,
    val photoBorder: Color,
    val histogramGrid: Color,
    val histogramR: Color,
    val histogramG: Color,
    val histogramB: Color,
    val histogramL: Color,
    val warning: Color,
    val warningContainer: Color,
    val success: Color,
    val successContainer: Color,
    val swatchBlack: Color,
    val swatchWhite: Color
)

val DarkStudioSemanticColors = StudioSemanticColors(
    isDark = true,
    canvasBg = ObsidianCanvasBg,
    overlayScrim = DarkOverlayScrim,
    overlaySurface = DarkOverlaySurface,
    overlaySurfaceElevated = DarkOverlaySurfaceElevated,
    overlayBorder = DarkOverlayBorder,
    maskRuby = DarkMaskRuby,
    maskCyan = DarkMaskCyan,
    maskSky = DarkMaskSky,
    maskViolet = DarkMaskViolet,
    maskHeal = DarkMaskHeal,
    badgeBg = DarkBadgeBg,
    photoScrim = DarkPhotoScrim,
    photoOnScrim = DarkPhotoOnScrim,
    photoBorder = DarkPhotoBorder,
    histogramGrid = DarkHistogramGrid,
    histogramR = DarkHistogramR,
    histogramG = DarkHistogramG,
    histogramB = DarkHistogramB,
    histogramL = DarkHistogramL,
    warning = DarkWarning,
    warningContainer = DarkWarningContainer,
    success = DarkSuccess,
    successContainer = DarkSuccessContainer,
    swatchBlack = StudioBlack,
    swatchWhite = StudioWhite
)

val LightStudioSemanticColors = StudioSemanticColors(
    isDark = false,
    canvasBg = DaylightCanvasBg,
    overlayScrim = LightOverlayScrim,
    overlaySurface = LightOverlaySurface,
    overlaySurfaceElevated = LightOverlaySurfaceElevated,
    overlayBorder = LightOverlayBorder,
    maskRuby = LightMaskRuby,
    maskCyan = LightMaskCyan,
    maskSky = LightMaskSky,
    maskViolet = LightMaskViolet,
    maskHeal = LightMaskHeal,
    badgeBg = LightBadgeBg,
    photoScrim = LightPhotoScrim,
    photoOnScrim = LightPhotoOnScrim,
    photoBorder = LightPhotoBorder,
    histogramGrid = LightHistogramGrid,
    histogramR = LightHistogramR,
    histogramG = LightHistogramG,
    histogramB = LightHistogramB,
    histogramL = LightHistogramL,
    warning = LightWarning,
    warningContainer = LightWarningContainer,
    success = LightSuccess,
    successContainer = LightSuccessContainer,
    swatchBlack = StudioBlack,
    swatchWhite = StudioWhite
)

val LocalStudioColors = staticCompositionLocalOf { DarkStudioSemanticColors }

val PixelEdgeDarkColorScheme = darkColorScheme(
    primary = StudioAmber,
    onPrimary = StudioAmberOn,
    primaryContainer = StudioAmberContainer,
    onPrimaryContainer = StudioAmberOnContainer,
    secondary = TelemetryCyan,
    onSecondary = TelemetryCyanOn,
    secondaryContainer = TelemetryCyanContainer,
    onSecondaryContainer = TelemetryCyanOnContainer,
    tertiary = SignalEmerald,
    onTertiary = ObsidianBg,
    tertiaryContainer = SignalEmeraldContainer,
    onTertiaryContainer = SignalEmerald,
    background = ObsidianBg,
    onBackground = AlabasterText,
    surface = ObsidianSurface,
    onSurface = AlabasterText,
    surfaceVariant = ObsidianSurfaceContainer,
    onSurfaceVariant = SlateMutedText,
    surfaceContainerLowest = ObsidianBg,
    surfaceContainerLow = ObsidianSurfaceLow,
    surfaceContainer = ObsidianSurfaceContainer,
    surfaceContainerHigh = ObsidianSurfaceHigh,
    surfaceContainerHighest = ObsidianSurfaceHighest,
    outline = ObsidianOutline,
    outlineVariant = ObsidianOutlineVariant,
    error = SignalCoralError,
    onError = ObsidianBg,
    errorContainer = SignalCoralContainer,
    onErrorContainer = SignalCoralError
)

val PixelEdgeLightColorScheme = lightColorScheme(
    primary = DaylightAmber,
    onPrimary = DaylightAmberOn,
    primaryContainer = DaylightAmberContainer,
    onPrimaryContainer = DaylightAmberOnContainer,
    secondary = DaylightCyan,
    onSecondary = DaylightCyanOn,
    secondaryContainer = DaylightCyanContainer,
    onSecondaryContainer = DaylightCyanOnContainer,
    tertiary = DaylightEmerald,
    onTertiary = DaylightSurface,
    tertiaryContainer = DaylightEmeraldContainer,
    onTertiaryContainer = DaylightEmeraldOnContainer,
    background = DaylightBg,
    onBackground = InkPrimary,
    surface = DaylightSurface,
    onSurface = InkPrimary,
    surfaceVariant = DaylightSurfaceContainer,
    onSurfaceVariant = InkSecondary,
    surfaceContainerLowest = DaylightSurface,
    surfaceContainerLow = DaylightSurfaceLow,
    surfaceContainer = DaylightSurfaceContainer,
    surfaceContainerHigh = DaylightSurfaceHigh,
    surfaceContainerHighest = DaylightSurfaceHighest,
    outline = DaylightOutline,
    outlineVariant = DaylightOutlineVariant,
    error = DaylightError,
    onError = DaylightErrorOn,
    errorContainer = DaylightErrorContainer,
    onErrorContainer = DaylightErrorOnContainer
)

/**
 * Computes WCAG 2.1 relative luminance contrast ratio between [foreground] and [background].
 */
fun computeContrastRatio(foreground: Color, background: Color): Double {
    fun linearize(channel: Float): Double {
        val c = channel.toDouble().coerceIn(0.0, 1.0)
        return if (c <= 0.03928) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
    }

    fun luminance(color: Color): Double =
        0.2126 * linearize(color.red) + 0.7152 * linearize(color.green) + 0.0722 * linearize(color.blue)

    val l1 = luminance(foreground)
    val l2 = luminance(background)
    val lighter = maxOf(l1, l2)
    val darker = minOf(l1, l2)
    return (lighter + 0.05) / (darker + 0.05)
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

@Composable
fun PixelEdgeTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit
) {
    val colorScheme = if (darkTheme) PixelEdgeDarkColorScheme else PixelEdgeLightColorScheme
    val studioColors = if (darkTheme) DarkStudioSemanticColors else LightStudioSemanticColors

    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = view.context.findActivity()?.window ?: return@SideEffect
            val controller = WindowCompat.getInsetsController(window, view)
            controller.isAppearanceLightStatusBars = !darkTheme
            controller.isAppearanceLightNavigationBars = !darkTheme
        }
    }

    val configuration = LocalConfiguration.current
    val isHindi = configuration.locales.get(0)?.language?.lowercase(Locale.ROOT) == "hi"
    val typography = remember(isHindi) { pixelEdgeTypography(useDevanagari = isHindi) }

    CompositionLocalProvider(
        LocalStudioSpacing provides StudioSpacing(),
        LocalStudioColors provides studioColors
    ) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = typography,
            shapes = PixelEdgeShapes,
            content = content
        )
    }
}
