package com.meclean.app.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color

/** Colours from the logo (approved theme15): emerald -> teal gradients, blue from the broom handle. */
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
    /** Second accent (the broom's blue): ring ends, links, info. */
    val accent2: Color = Color(0xFF60A5FA),
    /** Ring / score gradient: green -> teal -> blue. */
    val ringColors: List<Color> = listOf(Color(0xFF22C55E), Color(0xFF14B8A6), Color(0xFF3B82F6)),
)

val DarkPalette = Palette(
    dark = true,
    text = Color(0xFFF0FDF4),
    muted = Color(0xFFA7D7C5),
    card = Color(0x1FFFFFFF),
    cardBorder = Color(0x47A7F3D0),
    accent = Color(0xFF4ADE80),
    accentSoft = Color(0x6622C55E),
    danger = Color(0xFFFECDD3),
    track = Color(0x29FFFFFF),
    ctaBrush = Brush.linearGradient(listOf(Color(0xFF16A34A), Color(0xFF0D9488))),
    accent2 = Color(0xFF60A5FA),
)

val LightPalette = Palette(
    dark = false,
    text = Color(0xFF052E2B),
    muted = Color(0xFF4B6B63),
    card = Color(0xD9FFFFFF),
    cardBorder = Color(0x4010B981),
    accent = Color(0xFF047857),
    accentSoft = Color(0x26059669),
    danger = Color(0xFF9F1239),
    track = Color(0x24059669),
    ctaBrush = Brush.linearGradient(listOf(Color(0xFF16A34A), Color(0xFF0D9488))),
    accent2 = Color(0xFF1D4ED8),
)

val LocalPalette = staticCompositionLocalOf { DarkPalette }

@Composable
fun MeCleanTheme(dark: Boolean, content: @Composable () -> Unit) {
    val palette = if (dark) DarkPalette else LightPalette
    val scheme = if (dark) {
        darkColorScheme(
            primary = Color(0xFF4ADE80),
            onPrimary = Color.White,
            surface = Color(0xFF053F36),
            onSurface = palette.text,
        )
    } else {
        lightColorScheme(
            primary = Color(0xFF047857),
            onPrimary = Color.White,
            surface = Color(0xFFF0FDF4),
            onSurface = palette.text,
        )
    }
    CompositionLocalProvider(LocalPalette provides palette) {
        MaterialTheme(colorScheme = scheme, content = content)
    }
}
