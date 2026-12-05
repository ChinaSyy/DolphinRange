package com.dolphin.range.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

object DolphinPalette {
    val Bg = Color(0xFF05090F)
    val Bg2 = Color(0xFF071019)
    val Surface1 = Color(0xFF0C141F)
    val Surface2 = Color(0xFF111C29)
    val Outline = Color(0xFF1E2C3D)
    val Teal = Color(0xFF00E5C0)
    val Blue = Color(0xFF3D8BFF)
    val Purple = Color(0xFF8B7BFF)
    val Amber = Color(0xFFFFB020)
    val Red = Color(0xFFFF5D6C)
    val Green = Color(0xFF35E08A)
    val Text = Color(0xFFE9F1F8)
    val TextSecondary = Color(0xFFB7C6D6)
    val Muted = Color(0xFF7E91A6)
}

private val DolphinColors = darkColorScheme(
    primary = DolphinPalette.Teal,
    onPrimary = Color(0xFF00251F),
    primaryContainer = Color(0xFF063A34),
    onPrimaryContainer = DolphinPalette.Teal,
    secondary = DolphinPalette.Blue,
    onSecondary = Color(0xFF001A38),
    background = DolphinPalette.Bg,
    onBackground = DolphinPalette.Text,
    surface = DolphinPalette.Surface1,
    onSurface = DolphinPalette.Text,
    surfaceVariant = DolphinPalette.Surface2,
    onSurfaceVariant = DolphinPalette.Muted,
    outline = DolphinPalette.Outline,
    inverseSurface = Color(0xFF16222F),
    inverseOnSurface = DolphinPalette.Text,
    inversePrimary = DolphinPalette.Teal,
    error = DolphinPalette.Red,
    onError = Color.White
)

private val DolphinTypography = Typography(
    displayLarge = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.Bold,
        fontSize = 56.sp,
        letterSpacing = (-2).sp
    ),
    headlineMedium = TextStyle(fontWeight = FontWeight.Bold, fontSize = 24.sp),
    titleLarge = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 18.sp),
    bodyLarge = TextStyle(fontSize = 15.sp, lineHeight = 22.sp),
    bodyMedium = TextStyle(fontSize = 13.sp, lineHeight = 19.sp),
    labelLarge = TextStyle(fontWeight = FontWeight.Medium, fontSize = 13.sp)
)

@Composable
fun DolphinTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = DolphinColors,
        typography = DolphinTypography,
        content = content
    )
}
