package com.example.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider

private val PixelEdgeDarkColorScheme = darkColorScheme(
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

private val PixelEdgeLightColorScheme = lightColorScheme(
    primary = DaylightAmber,
    onPrimary = DaylightSurface,
    primaryContainer = DaylightAmberContainer,
    onPrimaryContainer = DaylightAmberOnContainer,
    secondary = DaylightCyan,
    onSecondary = DaylightSurface,
    secondaryContainer = DaylightCyanContainer,
    onSecondaryContainer = DaylightCyanOnContainer,
    tertiary = SignalEmerald,
    onTertiary = InkPrimary,
    background = DaylightBg,
    onBackground = InkPrimary,
    surface = DaylightSurface,
    onSurface = InkPrimary,
    surfaceVariant = DaylightSurfaceContainer,
    onSurfaceVariant = InkSecondary,
    surfaceContainerLowest = DaylightSurface,
    surfaceContainerLow = DaylightBg,
    surfaceContainer = DaylightSurfaceContainer,
    surfaceContainerHigh = DaylightSurfaceHigh,
    surfaceContainerHighest = DaylightOutlineVariant,
    outline = DaylightOutline,
    outlineVariant = DaylightOutlineVariant,
    error = DaylightError,
    onError = DaylightSurface,
    errorContainer = DaylightErrorContainer,
    onErrorContainer = DaylightError
)

@Composable
fun PixelEdgeTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit
) {
    val colorScheme = if (darkTheme) PixelEdgeDarkColorScheme else PixelEdgeLightColorScheme

    CompositionLocalProvider(LocalStudioSpacing provides StudioSpacing()) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = PixelEdgeTypography,
            shapes = PixelEdgeShapes,
            content = content
        )
    }
}
