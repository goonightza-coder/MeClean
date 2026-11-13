package com.meclean.app.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color

/** Colours taken from the approved sketches (dark = purple waves, light = pastel blue/purple waves). */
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
    text = Color(0xFFF3EFFF),
    muted = Color(0xFFC4B8F0),
    card = Color(0x991E1046),
    cardBorder = Color(0x4DA78BFA),
    accent = Color(0xFFC4B5FD),
    accentSoft = Color(0x807C3AED),
    danger = Color(0xFFF5D0FE),
    track = Color(0x33A78BFA),
    ctaBrush = Brush.linearGradient(listOf(Color(0xFF7C3AED), Color(0xFFA855F7))),
)

val LightPalette = Palette(
    dark = false,
    text = Color(0xFF1E1B4B),
    muted = Color(0xFF524D8A),
    card = Color(0xCCFFFFFF),
    cardBorder = Color(0x387C5CE6),
    accent = Color(0xFF5B35D5),
    accentSoft = Color(0x265B35D5),
    danger = Color(0xFF9D174D),
    track = Color(0xFFCFC9F3),
    ctaBrush = Brush.linearGradient(listOf(Color(0xFF6D4AE8), Color(0xFF8B5CF6))),
)

val LocalPalette = staticCompositionLocalOf { DarkPalette }

@Composable
fun MeCleanTheme(dark: Boolean, content: @Composable () -> Unit) {
    val palette = if (dark) DarkPalette else LightPalette
    val scheme = if (dark) {
        darkColorScheme(
            primary = Color(0xFFA78BFA),
            onPrimary = Color.White,
            surface = Color(0xFF0A0624),
            onSurface = palette.text,
        )
    } else {
        lightColorScheme(
            primary = Color(0xFF5B35D5),
            onPrimary = Color.White,
            surface = Color(0xFFEEF0FF),
            onSurface = palette.text,
        )
    }
    CompositionLocalProvider(LocalPalette provides palette) {
        MaterialTheme(colorScheme = scheme, content = content)
    }
}
