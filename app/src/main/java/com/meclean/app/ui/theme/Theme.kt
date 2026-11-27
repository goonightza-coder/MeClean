package com.meclean.app.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color

/** Colours taken from the approved sketches (dark = green waves, light = pastel green waves; matches the logo). */
data class Palette(
    val dark: Boolean,
    val text: Color,
    val muted: Color,
    val card: Color,
    val cardBorder: Color,
    val accent: Color,
    val accentSoft: Color,
    val danger: Color,
    val track: Color,
    val ctaBrush: Brush,
)

val DarkPalette = Palette(
    dark = true,
    text = Color(0xFFF0FFF7),
    muted = Color(0xFFB6E3CC),
    card = Color(0x99061F15),
    cardBorder = Color(0x4D4ADE9A),
    accent = Color(0xFF86EFAC),
    accentSoft = Color(0x80169A5C),
    danger = Color(0xFFFECDD3),
    track = Color(0x3349DE9A),
    ctaBrush = Brush.linearGradient(listOf(Color(0xFF059669), Color(0xFF22C55E))),
)

val LightPalette = Palette(
    dark = false,
    text = Color(0xFF052E1C),
    muted = Color(0xFF3F6B57),
    card = Color(0xCCFFFFFF),
    cardBorder = Color(0x38139A63),
    accent = Color(0xFF0A7A4C),
    accentSoft = Color(0x260A7A4C),
    danger = Color(0xFF9F1239),
    track = Color(0xFFC6E9D6),
    ctaBrush = Brush.linearGradient(listOf(Color(0xFF059669), Color(0xFF16A34A))),
)

val LocalPalette = staticCompositionLocalOf { DarkPalette }

@Composable
fun MeCleanTheme(dark: Boolean, content: @Composable () -> Unit) {
    val palette = if (dark) DarkPalette else LightPalette
    val scheme = if (dark) {
        darkColorScheme(
            primary = Color(0xFF4ADE80),
            onPrimary = Color.White,
            surface = Color(0xFF03130C),
            onSurface = palette.text,
        )
    } else {
        lightColorScheme(
            primary = Color(0xFF0A7A4C),
            onPrimary = Color.White,
            surface = Color(0xFFEAF8F0),
            onSurface = palette.text,
        )
    }
    CompositionLocalProvider(LocalPalette provides palette) {
        MaterialTheme(colorScheme = scheme, content = content)
    }
}
