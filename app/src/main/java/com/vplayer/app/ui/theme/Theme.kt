package com.vplayer.app.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val Dark = darkColorScheme(
    primary = Palette.Amber,
    onPrimary = Palette.AmberInk,
    primaryContainer = Color(0xFF2A2214),
    onPrimaryContainer = Color(0xFFF3CF8A),
    secondary = Palette.TextHi,
    onSecondary = Palette.Ink,
    secondaryContainer = Palette.Ink4,
    onSecondaryContainer = Palette.TextHi,
    tertiary = Palette.TextLo,
    background = Palette.Ink,
    onBackground = Palette.TextHi,
    surface = Palette.Ink,
    onSurface = Palette.TextHi,
    surfaceVariant = Palette.Ink3,
    onSurfaceVariant = Palette.TextLo,
    surfaceContainerLowest = Palette.Ink,
    surfaceContainerLow = Palette.Ink1,
    surfaceContainer = Palette.Ink2,
    surfaceContainerHigh = Palette.Ink3,
    surfaceContainerHighest = Palette.Ink4,
    surfaceTint = Color.Transparent,
    inverseSurface = Palette.TextHi,
    inverseOnSurface = Palette.Ink,
    outline = Palette.InkLine,
    outlineVariant = Palette.InkLineSoft,
    error = Palette.Negative,
    scrim = Color(0xCC000000),
)

private val Light = lightColorScheme(
    primary = Palette.AmberDeep,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFF6E7C8),
    onPrimaryContainer = Color(0xFF5A3D08),
    secondary = Palette.TextDark,
    onSecondary = Color.White,
    secondaryContainer = Palette.Paper4,
    onSecondaryContainer = Palette.TextDark,
    tertiary = Palette.TextMid,
    background = Palette.Paper,
    onBackground = Palette.TextDark,
    surface = Palette.Paper,
    onSurface = Palette.TextDark,
    surfaceVariant = Palette.Paper3,
    onSurfaceVariant = Palette.TextMid,
    surfaceContainerLowest = Palette.Paper1,
    surfaceContainerLow = Palette.Paper1,
    surfaceContainer = Palette.Paper2,
    surfaceContainerHigh = Palette.Paper3,
    surfaceContainerHighest = Palette.Paper4,
    surfaceTint = Color.Transparent,
    inverseSurface = Palette.TextDark,
    inverseOnSurface = Palette.Paper,
    outline = Palette.PaperLine,
    outlineVariant = Palette.PaperLineSoft,
    error = Palette.Negative,
    scrim = Color(0x99000000),
)

/** themeMode：0 跟随系统 / 1 深色 / 2 浅色。v1.5 起新安装默认深色（见 Settings） */
@Composable
fun AppTheme(themeMode: Int, content: @Composable () -> Unit) {
    val dark = isDarkTheme(themeMode)
    MaterialTheme(colorScheme = if (dark) Dark else Light, typography = AppTypography, shapes = AppShapes, content = content)
}

@Composable
fun isDarkTheme(themeMode: Int): Boolean = when (themeMode) {
    1 -> true
    2 -> false
    else -> isSystemInDarkTheme()
}
