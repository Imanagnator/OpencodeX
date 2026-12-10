package dev.ocodex.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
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
import dev.ocodex.engine.AppThemeMode

data class OpencodePalette(
    val isDark: Boolean,
    val bg: Color,
    val bgGlow: Color,
    val surface: Color,
    val surface2: Color,
    val surface3: Color,
    val surfaceHover: Color,
    val border: Color,
    val borderStrong: Color,
    val text: Color,
    val textDim: Color,
    val muted: Color,
    val faint: Color,
    val accent: Color,
    val onAccent: Color,
    val accentSecondary: Color,
    val accentSoft: Color,
    val accentSoftStrong: Color,
    val green: Color,
    val amber: Color,
    val red: Color,
    val codeBg: Color,
    val userBubbleStart: Color,
    val userBubbleEnd: Color,
    val userBorder: Color,
    val userText: Color,
    val logoBgStart: Color,
    val logoBgEnd: Color,
    val logoBorder: Color,
    // Diff + tool tokens
    val diffAddedBg: Color,
    val diffAddedText: Color,
    val diffRemovedBg: Color,
    val diffRemovedText: Color,
    val toolSurface: Color,
    val gutterText: Color,
    // Syntax highlight palette
    val tokKeyword: Color,
    val tokFunction: Color,
    val tokString: Color,
    val tokNumber: Color,
    val tokComment: Color,
    val tokType: Color,
)

// Default: Max AI Dark Gray & White
val DarkOpencodePalette =
    OpencodePalette(
        isDark = true,
        bg = DarkBg,
        bgGlow = DarkGlowTop,
        surface = DarkSurface,
        surface2 = DarkSurface2,
        surface3 = DarkSurface3,
        surfaceHover = DarkSurfaceHover,
        border = DarkBorder,
        borderStrong = DarkBorderStrong,
        text = DarkText,
        textDim = DarkTextDim,
        muted = DarkMuted,
        faint = DarkFaint,
        accent = DarkAccent,
        onAccent = DarkOnAccent,
        accentSecondary = DarkAccentSecondary,
        accentSoft = DarkAccentSoft,
        accentSoftStrong = DarkAccentSoftStrong,
        green = DarkGreen,
        amber = DarkAmber,
        red = DarkRed,
        codeBg = DarkCodeBg,
        userBubbleStart = DarkUserBubbleStart,
        userBubbleEnd = DarkUserBubbleEnd,
        userBorder = DarkUserBorder,
        userText = DarkUserText,
        logoBgStart = DarkLogoBgStart,
        logoBgEnd = DarkLogoBgEnd,
        logoBorder = DarkLogoBorder,
        diffAddedBg = DarkDiffAddedBg,
        diffAddedText = DarkDiffAddedText,
        diffRemovedBg = DarkDiffRemovedBg,
        diffRemovedText = DarkDiffRemovedText,
        toolSurface = DarkToolSurface,
        gutterText = DarkGutterText,
        tokKeyword = Color(0xFF93C5FD),
        tokFunction = Color(0xFFF5F5F5),
        tokString = Color(0xFFFDE047),
        tokNumber = Color(0xFFF9A8D4),
        tokComment = Color(0xFF737373),
        tokType = Color(0xFFD4D4D8),
    )

val LightOpencodePalette =
    OpencodePalette(
        isDark = false,
        bg = LightBg,
        bgGlow = LightGlowTop,
        surface = LightSurface,
        surface2 = LightSurface2,
        surface3 = LightSurface3,
        surfaceHover = LightSurfaceHover,
        border = LightBorder,
        borderStrong = LightBorderStrong,
        text = LightText,
        textDim = LightTextDim,
        muted = LightMuted,
        faint = LightFaint,
        accent = LightAccent,
        onAccent = LightOnAccent,
        accentSecondary = LightAccentSecondary,
        accentSoft = LightAccentSoft,
        accentSoftStrong = LightAccentSoftStrong,
        green = LightGreen,
        amber = LightAmber,
        red = LightRed,
        codeBg = LightCodeBg,
        userBubbleStart = LightUserBubbleStart,
        userBubbleEnd = LightUserBubbleEnd,
        userBorder = LightUserBorder,
        userText = LightUserText,
        logoBgStart = LightLogoBgStart,
        logoBgEnd = LightLogoBgEnd,
        logoBorder = LightLogoBorder,
        diffAddedBg = LightDiffAddedBg,
        diffAddedText = LightDiffAddedText,
        diffRemovedBg = LightDiffRemovedBg,
        diffRemovedText = LightDiffRemovedText,
        toolSurface = LightToolSurface,
        gutterText = LightGutterText,
        tokKeyword = Color(0xFF1D4ED8),
        tokFunction = Color(0xFF18181B),
        tokString = Color(0xFFB45309),
        tokNumber = Color(0xFFBE185D),
        tokComment = Color(0xFF71717A),
        tokType = Color(0xFF52525B),
    )

val AmoledOpencodePalette =
    DarkOpencodePalette.copy(
        bg = AmoledBg,
        bgGlow = AmoledGlowTop,
        surface = AmoledSurface,
        surface2 = AmoledSurface2,
        surface3 = AmoledSurface3,
        surfaceHover = AmoledSurfaceHover,
        codeBg = AmoledCodeBg,
        toolSurface = AmoledToolSurface,
        userBubbleStart = Color(0xFF1F1F1F),
        userBubbleEnd = Color(0xFF141414),
    )

val StudioEmeraldPalette =
    OpencodePalette(
        isDark = true,
        bg = StudioBg,
        bgGlow = StudioGlowTop,
        surface = StudioSurface,
        surface2 = StudioSurface2,
        surface3 = StudioSurface3,
        surfaceHover = StudioSurfaceHover,
        border = StudioBorder,
        borderStrong = StudioBorderStrong,
        text = StudioText,
        textDim = StudioTextDim,
        muted = StudioMuted,
        faint = StudioFaint,
        accent = StudioAccent,
        onAccent = StudioOnAccent,
        accentSecondary = StudioAccentSecondary,
        accentSoft = StudioAccentSoft,
        accentSoftStrong = StudioAccentSoftStrong,
        green = DarkGreen,
        amber = DarkAmber,
        red = DarkRed,
        codeBg = StudioCodeBg,
        userBubbleStart = StudioUserBubbleStart,
        userBubbleEnd = StudioUserBubbleEnd,
        userBorder = StudioUserBorder,
        userText = StudioUserText,
        logoBgStart = StudioLogoBgStart,
        logoBgEnd = StudioLogoBgEnd,
        logoBorder = StudioLogoBorder,
        diffAddedBg = DarkDiffAddedBg,
        diffAddedText = DarkDiffAddedText,
        diffRemovedBg = DarkDiffRemovedBg,
        diffRemovedText = DarkDiffRemovedText,
        toolSurface = StudioToolSurface,
        gutterText = StudioGutterText,
        tokKeyword = Color(0xFF7DD3FC),
        tokFunction = Color(0xFF34D9A6),
        tokString = Color(0xFFFBBF24),
        tokNumber = Color(0xFFF472B6),
        tokComment = Color(0xFF55637A),
        tokType = Color(0xFFC4B5FD),
    )

val LocalOpencodePalette = staticCompositionLocalOf { DarkOpencodePalette }

fun resolveOpencodePalette(themeMode: AppThemeMode, systemDark: Boolean): OpencodePalette =
    when (themeMode) {
      AppThemeMode.DARK -> DarkOpencodePalette
      AppThemeMode.LIGHT -> LightOpencodePalette
      AppThemeMode.AMOLED -> AmoledOpencodePalette
      AppThemeMode.STUDIO -> StudioEmeraldPalette
      AppThemeMode.SYSTEM -> if (systemDark) DarkOpencodePalette else LightOpencodePalette
    }

private fun OpencodePalette.toMaterialColorScheme() =
    if (isDark) {
      darkColorScheme(
          primary = accent,
          onPrimary = onAccent,
          primaryContainer = accentSoftStrong,
          onPrimaryContainer = text,
          secondary = green,
          onSecondary = bg,
          secondaryContainer = surface3,
          onSecondaryContainer = text,
          tertiary = accentSecondary,
          background = bg,
          onBackground = text,
          surface = surface,
          onSurface = text,
          surfaceVariant = surface2,
          onSurfaceVariant = textDim,
          outline = borderStrong,
          outlineVariant = border,
          error = red,
          onError = Color.White,
      )
    } else {
      lightColorScheme(
          primary = accent,
          onPrimary = onAccent,
          primaryContainer = accentSoftStrong,
          onPrimaryContainer = text,
          secondary = green,
          onSecondary = Color.White,
          secondaryContainer = surface3,
          onSecondaryContainer = text,
          tertiary = accentSecondary,
          background = bg,
          onBackground = text,
          surface = surface,
          onSurface = text,
          surfaceVariant = surface2,
          onSurfaceVariant = textDim,
          outline = borderStrong,
          outlineVariant = border,
          error = red,
          onError = Color.White,
      )
    }

val OpencodeShapes =
    Shapes(
        extraSmall = RoundedCornerShape(6.dp),
        small = RoundedCornerShape(9.dp),
        medium = RoundedCornerShape(12.dp),
        large = RoundedCornerShape(16.dp),
        extraLarge = RoundedCornerShape(22.dp),
    )

@Composable
fun OpencodeXTheme(
    themeMode: AppThemeMode = AppThemeMode.DARK,
    content: @Composable () -> Unit,
) {
  val palette = resolveOpencodePalette(themeMode, isSystemInDarkTheme())
  val scheme = palette.toMaterialColorScheme()

  CompositionLocalProvider(LocalOpencodePalette provides palette) {
    MaterialTheme(
        colorScheme = scheme,
        typography = OpencodeTypography,
        shapes = OpencodeShapes,
        content = content,
    )
  }
}
