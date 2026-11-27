package com.meclean.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.meclean.app.ui.theme.LocalPalette
import com.meclean.app.ui.theme.Palette

/** Score colours: 80+ = logo gradient (green -> teal -> blue), 50..79 amber, lower rose. */
fun scoreColors(p: Palette, score: Int): List<Color> = when {
    score >= 80 -> p.ringColors
    score >= 50 -> listOf(Color(0xFFFBBF24), Color(0xFFF59E0B))
    else -> listOf(Color(0xFFFB7185), Color(0xFFF43F5E))
}

/** Badge colour for a score (home row). */
fun scoreBadge(score: Int): Color = when {
    score >= 80 -> Color(0xFF34D399)
    score >= 50 -> Color(0xFFFBBF24)
    else -> Color(0xFFFB7185)
}

/**
 * Arc from 12 o'clock, [fraction] of the circle, painted with a sweep gradient of [colors]
 * (the gradient runs along the arc). Track first.
 */
fun DrawScope.gradientArc(fraction: Float, colors: List<Color>, track: Color, stroke: Float, round: Boolean = true) {
    val inset = Offset(stroke / 2, stroke / 2)
    val sz = Size(size.width - stroke, size.height - stroke)
    drawArc(track, -90f, 360f, false, inset, sz, style = Stroke(stroke))
    val f = fraction.coerceIn(0f, 1f)
    if (f <= 0f) return
    val stops = if (colors.size == 1) listOf(colors[0], colors[0]) else colors
    // sweep gradients start at 3 o'clock: draw rotated so the arc starts at 12 o'clock
    rotate(-90f) {
        val brush = Brush.sweepGradient(
            *stops.mapIndexed { i, c -> (f * i / (stops.size - 1)) to c }.toTypedArray(),
            center = center,
        )
        drawArc(brush, 0f, 360f * f, false, inset, sz, style = Stroke(stroke, cap = if (round && f < 1f) StrokeCap.Round else StrokeCap.Butt))
    }
}

/** Round score gauge ("คะแนนความสะอาด"). */
@Composable
fun ScoreRing(score: Int, label: String, size: Dp, modifier: Modifier = Modifier, dim: Boolean = false) {
    val p = LocalPalette.current
    val colors = scoreColors(p, score).let { cs -> if (dim) cs.map { it.copy(alpha = 0.55f) } else cs }
    Box(modifier.size(size), contentAlignment = Alignment.Center) {
        val stroke = if (size < 110.dp) 10.dp else 14.dp
        Canvas(Modifier.fillMaxSize()) {
            gradientArc(score / 100f, colors, p.track, stroke.toPx())
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                if (score >= 0) "$score" else "—",
                color = if (dim) p.muted else p.text,
                fontSize = (size.value * 0.27f).sp,
                fontWeight = FontWeight.Bold,
            )
            Text(label, color = p.muted, fontSize = 11.sp, maxLines = 1)
        }
    }
}

/** "วันนี้", "เมื่อวาน", "5 วันก่อน", "3 เดือนก่อน", "2 ปีก่อน". */
fun agoText(ms: Long, now: Long = System.currentTimeMillis()): String {
    if (ms <= 0L) return "ไม่ทราบ"
    val days = ((now - ms) / 86_400_000L).coerceAtLeast(0L)
    return when {
        days < 1 -> "วันนี้"
        days < 2 -> "เมื่อวาน"
        days < 30 -> "$days วันก่อน"
        days < 365 -> "${days / 30} เดือนก่อน"
        else -> "${days / 365} ปีก่อน"
    }
}
