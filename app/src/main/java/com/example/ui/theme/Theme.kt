package com.example.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val OpencodeXDarkScheme =
    darkColorScheme(
        primary = EmeraldPrimary,
        onPrimary = EmeraldOnPrimary,
        primaryContainer = EmeraldContainer,
        onPrimaryContainer = EmeraldOnContainer,
        secondary = CyanSecondary,
        onSecondary = CyanOnSecondary,
        secondaryContainer = CyanContainer,
        onSecondaryContainer = CyanOnContainer,
        tertiary = AmberTertiary,
        onTertiary = AmberOnTertiary,
        tertiaryContainer = AmberContainer,
        onTertiaryContainer = AmberOnContainer,
        error = CoralError,
        onError = CoralOnError,
        errorContainer = CoralContainer,
        onErrorContainer = CoralOnContainer,
        background = ObsidianBg,
        onBackground = InkPrimary,
        surface = CarbonSurface,
        onSurface = InkPrimary,
        surfaceVariant = CarbonSurfaceElevated,
        onSurfaceVariant = InkSecondary,
        surfaceContainerLowest = ObsidianBg,
        surfaceContainerLow = CarbonSurface,
        surfaceContainer = CarbonSurfaceElevated,
        surfaceContainerHigh = CarbonSurfaceHigh,
        outline = SlateOutline,
        outlineVariant = SlateOutlineSubtle,
    )

private val OpencodeXLightScheme =
    lightColorScheme(
        primary = LightEmeraldPrimary,
        onPrimary = Color.White,
        primaryContainer = Color(0xFFD1FAE5),
        onPrimaryContainer = Color(0xFF064E3B),
        secondary = LightCyanSecondary,
        onSecondary = Color.White,
        secondaryContainer = Color(0xFFE0F2FE),
        onSecondaryContainer = Color(0xFF0C4A6E),
        tertiary = AmberTertiary,
        onTertiary = Color.White,
        error = CoralError,
        onError = Color.White,
        background = LightBg,
        onBackground = LightInkPrimary,
        surface = LightSurface,
        onSurface = LightInkPrimary,
        surfaceVariant = LightSurfaceElevated,
        onSurfaceVariant = LightInkSecondary,
        outline = LightOutline,
    )

@Composable
fun MyApplicationTheme(
    darkTheme: Boolean = true,
    content: @Composable () -> Unit,
) {
  val colorScheme = if (darkTheme) OpencodeXDarkScheme else OpencodeXLightScheme
  MaterialTheme(
      colorScheme = colorScheme,
      typography = Typography,
      content = content,
  )
}
