package com.tonesplat.studio.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

val Ink = Color(0xFF0B0A0F)
val InkSoft = Color(0xFF121019)
val Panel = Color(0xFF17141F)
val PanelRaised = Color(0xFF211D2C)
val Hairline = Color(0xFF312B3E)
val Cream = Color(0xFFF4EAD8)
val Muted = Color(0xFFA39BAD)
val Faint = Color(0xFF6F687B)
val Coral = Color(0xFFFF6A3D)
val CoralDeep = Color(0xFFD94A22)
val Lime = Color(0xFFD7FF4F)
val Cyan = Color(0xFF6FE7F2)
val Lilac = Color(0xFFB9A2FF)
val Success = Color(0xFF9BE37A)
val Danger = Color(0xFFFF7385)

private val Colors = darkColorScheme(
    primary = Coral,
    onPrimary = Color(0xFF1B0C07),
    primaryContainer = Color(0xFF4B2114),
    onPrimaryContainer = Color(0xFFFFD9CB),
    secondary = Lime,
    onSecondary = Color(0xFF151D00),
    secondaryContainer = Color(0xFF2C360F),
    onSecondaryContainer = Color(0xFFE9FFAB),
    tertiary = Cyan,
    onTertiary = Color(0xFF00201F),
    background = Ink,
    onBackground = Cream,
    surface = Panel,
    onSurface = Cream,
    surfaceVariant = PanelRaised,
    onSurfaceVariant = Muted,
    outline = Hairline,
    outlineVariant = Color(0xFF282232),
    error = Danger,
    onError = Color(0xFF2A0006),
)

private val ToneTypography = Typography(
    displayLarge = TextStyle(fontFamily = FontFamily.Serif, fontWeight = FontWeight.Normal, fontSize = 44.sp, lineHeight = 46.sp, letterSpacing = (-1.2).sp),
    displayMedium = TextStyle(fontFamily = FontFamily.Serif, fontWeight = FontWeight.Normal, fontSize = 36.sp, lineHeight = 38.sp, letterSpacing = (-0.8).sp),
    headlineMedium = TextStyle(fontFamily = FontFamily.Serif, fontWeight = FontWeight.Normal, fontSize = 28.sp, lineHeight = 32.sp),
    headlineSmall = TextStyle(fontFamily = FontFamily.Serif, fontWeight = FontWeight.Normal, fontSize = 23.sp, lineHeight = 27.sp),
    titleLarge = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Bold, fontSize = 19.sp, lineHeight = 24.sp, letterSpacing = (-0.2).sp),
    titleMedium = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.SemiBold, fontSize = 15.sp, lineHeight = 20.sp),
    titleSmall = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.SemiBold, fontSize = 13.sp, lineHeight = 18.sp, letterSpacing = 0.2.sp),
    bodyLarge = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Normal, fontSize = 15.sp, lineHeight = 22.sp),
    bodyMedium = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Normal, fontSize = 13.5.sp, lineHeight = 19.sp),
    bodySmall = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Normal, fontSize = 12.sp, lineHeight = 17.sp),
    labelLarge = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Bold, fontSize = 13.sp, lineHeight = 17.sp, letterSpacing = 0.4.sp),
    labelMedium = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.SemiBold, fontSize = 11.5.sp, lineHeight = 15.sp, letterSpacing = 0.8.sp),
    labelSmall = TextStyle(fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Medium, fontSize = 10.5.sp, lineHeight = 14.sp, letterSpacing = 0.6.sp),
)

@Composable
fun ToneSplatTheme(content: @Composable () -> Unit) {
    @Suppress("UNUSED_VARIABLE") val dark = isSystemInDarkTheme()
    MaterialTheme(colorScheme = Colors, typography = ToneTypography, content = content)
}
