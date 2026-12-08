package com.example.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

/**
 * Extended archival ink & paper tokens so every logbook rule, brass trim,
 * pine free-model stamp, and vermilion margin line adapts consistently.
 */
data class LogbookPalette(
    val paper: Color,
    val paperBright: Color,
    val vellum: Color,
    val vellumDeep: Color,
    val ink: Color,
    val inkMuted: Color,
    val inkFaded: Color,
    val rule: Color,
    val ruleSubtle: Color,
    val brass: Color,
    val brassWash: Color,
    val pine: Color,
    val pineWash: Color,
    val vermilion: Color,
    val vermilionWash: Color,
)

val LightLogbookPalette =
    LogbookPalette(
        paper = Parchment,
        paperBright = ParchmentBright,
        vellum = PressedVellum,
        vellumDeep = VellumDeep,
        ink = IronGallInk,
        inkMuted = SlateInk,
        inkFaded = FadedInk,
        rule = LedgerRule,
        ruleSubtle = LedgerRuleSubtle,
        brass = BrassOchre,
        brassWash = BrassOchreWash,
        pine = MaritimePine,
        pineWash = MaritimePineWash,
        vermilion = SignalVermilion,
        vermilionWash = SignalVermilionWash,
    )

val DarkLogbookPalette =
    LogbookPalette(
        paper = NightSlate,
        paperBright = NightVellum,
        vellum = NightVellum,
        vellumDeep = NightCard,
        ink = NightParchmentInk,
        inkMuted = NightMutedInk,
        inkFaded = Color(0xFF7C8790),
        rule = NightRule,
        ruleSubtle = Color(0xFF2D3740),
        brass = NightBrass,
        brassWash = Color(0xFF332A1C),
        pine = NightPine,
        pineWash = Color(0xFF1D3330),
        vermilion = NightVermilion,
        vermilionWash = Color(0xFF3A2220),
    )

val LocalLogbookPalette = staticCompositionLocalOf { LightLogbookPalette }

private val LogbookLightScheme =
    lightColorScheme(
        primary = BrassOchre,
        onPrimary = ParchmentBright,
        primaryContainer = BrassOchreWash,
        onPrimaryContainer = IronGallInk,
        secondary = MaritimePine,
        onSecondary = ParchmentBright,
        secondaryContainer = MaritimePineWash,
        onSecondaryContainer = IronGallInk,
        tertiary = IronGallInk,
        onTertiary = ParchmentBright,
        background = Parchment,
        onBackground = IronGallInk,
        surface = Parchment,
        onSurface = IronGallInk,
        surfaceVariant = PressedVellum,
        onSurfaceVariant = SlateInk,
        outline = LedgerRule,
        outlineVariant = LedgerRuleSubtle,
        error = SignalVermilion,
        onError = ParchmentBright,
        errorContainer = SignalVermilionWash,
        onErrorContainer = IronGallInk,
    )

private val LogbookDarkScheme =
    darkColorScheme(
        primary = NightBrass,
        onPrimary = NightSlate,
        primaryContainer = Color(0xFF332A1C),
        onPrimaryContainer = NightParchmentInk,
        secondary = NightPine,
        onSecondary = NightSlate,
        secondaryContainer = Color(0xFF1D3330),
        onSecondaryContainer = NightParchmentInk,
        tertiary = NightParchmentInk,
        onTertiary = NightSlate,
        background = NightSlate,
        onBackground = NightParchmentInk,
        surface = NightSlate,
        onSurface = NightParchmentInk,
        surfaceVariant = NightVellum,
        onSurfaceVariant = NightMutedInk,
        outline = NightRule,
        outlineVariant = Color(0xFF2D3740),
        error = NightVermilion,
        onError = NightSlate,
        errorContainer = Color(0xFF3A2220),
        onErrorContainer = NightParchmentInk,
    )

// Sharp-cut ruled folio corners (consistent 2dp-4dp archival shape language)
val LogbookShapes =
    Shapes(
        extraSmall = RoundedCornerShape(2.dp),
        small = RoundedCornerShape(3.dp),
        medium = RoundedCornerShape(4.dp),
        large = RoundedCornerShape(4.dp),
        extraLarge = RoundedCornerShape(6.dp),
    )

@Composable
fun OpencodeXTheme(
    darkTheme: Boolean = false,
    content: @Composable () -> Unit,
) {
  val palette = if (darkTheme) DarkLogbookPalette else LightLogbookPalette
  val scheme = if (darkTheme) LogbookDarkScheme else LogbookLightScheme

  CompositionLocalProvider(LocalLogbookPalette provides palette) {
    MaterialTheme(
        colorScheme = scheme,
        typography = LogbookTypography,
        shapes = LogbookShapes,
        content = content,
    )
  }
}
