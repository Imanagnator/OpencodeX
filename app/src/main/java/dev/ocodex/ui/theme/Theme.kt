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
        tokKeyword = Color(0xFF7DD3FC),
        tokFunction = Color(0xFF34D9A6),
        tokString = Color(0xFFFBBF24),
        tokNumber = Color(0xFFF472B6),
        tokComment = Color(0xFF55637A),
        tokType = Color(0xFFC4B5FD),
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
        tokKeyword = Color(0xFF0369A1),
        tokFunction = Color(0xFF0B9E71),
        tokString = Color(0xFFB45309),
        tokNumber = Color(0xFFBE185D),
        tokComment = Color(0xFF94A3B8),
        tokType = Color(0xFF7C3AED),
    )

val LocalOpencodePalette = staticCompositionLocalOf { DarkOpencodePalette }

private val OpencodeDarkScheme =
    darkColorScheme(
        primary = DarkAccent,
        onPrimary = Color(0xFF07110D),
        primaryContainer = DarkAccentSoftStrong,
        onPrimaryContainer = DarkText,
        secondary = DarkGreen,
        onSecondary = DarkBg,
        secondaryContainer = DarkSurface3,
        onSecondaryContainer = DarkText,
        tertiary = DarkAccentSecondary,
        background = DarkBg,
        onBackground = DarkText,
        surface = DarkSurface,
        onSurface = DarkText,
        surfaceVariant = DarkSurface2,
        onSurfaceVariant = DarkTextDim,
        outline = DarkBorderStrong,
        outlineVariant = DarkBorder,
        error = DarkRed,
        onError = Color.White,
    )

private val OpencodeLightScheme =
    lightColorScheme(
        primary = LightAccent,
        onPrimary = Color.White,
        primaryContainer = LightAccentSoftStrong,
        onPrimaryContainer = LightText,
        secondary = LightGreen,
        onSecondary = Color.White,
        secondaryContainer = LightSurface3,
        onSecondaryContainer = LightText,
        tertiary = LightAccentSecondary,
        background = LightBg,
        onBackground = LightText,
        surface = LightSurface,
        onSurface = LightText,
        surfaceVariant = LightSurface2,
        onSurfaceVariant = LightTextDim,
        outline = LightBorderStrong,
        outlineVariant = LightBorder,
        error = LightRed,
        onError = Color.White,
    )

// Deep dark studio shape language: crisp, slightly sharper corners.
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
  val useDark =
      when (themeMode) {
        AppThemeMode.DARK -> true
        AppThemeMode.LIGHT -> false
        AppThemeMode.SYSTEM -> isSystemInDarkTheme()
      }
  val palette = if (useDark) DarkOpencodePalette else LightOpencodePalette
  val scheme = if (useDark) OpencodeDarkScheme else OpencodeLightScheme

  CompositionLocalProvider(LocalOpencodePalette provides palette) {
    MaterialTheme(
        colorScheme = scheme,
        typography = OpencodeTypography,
        shapes = OpencodeShapes,
        content = content,
    )
  }
}
