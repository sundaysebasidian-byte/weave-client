package io.weave.client.ui

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.withTransform
import io.weave.client.domain.WeavePalette
import io.weave.client.ui.theme.PaletteTokens
import kotlin.math.sin

@Composable
internal fun PaletteArtwork(palette: WeavePalette, tones: PaletteTokens, modifier: Modifier) {
    Canvas(modifier.clipToBounds()) {
        // The motifs share a 200 × 80 artboard. Preserve circles on narrow and wide cards.
        val scale = minOf(size.width / 160f, size.height / 80f)
        withTransform({
            translate(center.x - 100f * scale, center.y - 40f * scale)
            scale(scale, scale, Offset.Zero)
        }) {
            when (palette) {
                WeavePalette.MINIMAL_LIGHT, WeavePalette.MINIMAL_SYSTEM -> silk()
                WeavePalette.MINIMAL_WHITE_GREEN -> fan()
                WeavePalette.MINIMAL_DARK -> eclipse()
                WeavePalette.MINIMAL_PAPER -> ink()
                else -> Unit // Art palettes are rendered by MonetPreview.
            }
        }
        val clear = tones.paper.copy(alpha = 0f)
        if (size.width > 210f * scale) {
            drawRect(Brush.horizontalGradient(
                0f to tones.paper, 0.18f to clear, 0.82f to clear, 1f to tones.paper,
                startX = center.x - 108f * scale, endX = center.x + 108f * scale,
            ))
        }
        drawRect(Brush.verticalGradient(0.66f to clear, 1f to tones.paper))
    }
}

// Each family of curves is a single stroke, including the translucent crossings.
private inline fun DrawScope.threads(
    count: Int,
    brush: Brush,
    width: Float = 0.75f,
    trace: Path.(Float) -> Unit,
) {
    val path = Path()
    for (i in 0..count) path.trace(i.toFloat() / count)
    drawPath(path, brush, style = Stroke(width))
}

private fun DrawScope.wash(color: Color, center: Offset, radius: Float) {
    val fade = Brush.radialGradient(listOf(color, color.copy(alpha = 0f)), center, radius)
    drawCircle(fade, radius, center)
}

private fun DrawScope.silk() {
    val steel = Color(0xFF507391)
    val frost = Color(0xFFBBCFDC)
    wash(frost.copy(alpha = 0.74f), Offset(138f, 6f), 94f)
    val glint = Brush.horizontalGradient(listOf(frost, steel, Color.White, steel, frost), 0f, 200f)
    threads(21, glint, 0.84f) { t ->
        moveTo(-50f, 64f - t * 56f)
        cubicTo(52f, -60f + 118f * t, 86f + 62f * t, 138f - 48f * t, 158f + 61f * t, -24f)
    }
    threads(11, Brush.horizontalGradient(listOf(steel, Color.White, steel), 4f, 215f)) { t ->
        moveTo(-36f, 58f + t * 42f)
        cubicTo(77f, 52f, 74f + t * 70f, -55f + t * 28f, 228f, 79f - t * 70f)
    }
}

private fun DrawScope.fan() {
    val green = Color(0xFF367955)
    val lime = Color(0xFFB3CA7B)
    wash(lime.copy(alpha = 0.42f), Offset(114f, 12f), 85f)
    val light = Brush.linearGradient(listOf(green, lime, green), Offset(53f, 12f), Offset(178f, 45f))
    threads(20, light, 0.87f) { t ->
        moveTo(41f, 62f)
        cubicTo(84f, 65f - t * 62f, 166f, 71f - t * 53f, 181f, 3f)
    }
    threads(12, Brush.horizontalGradient(listOf(lime, green), 36f, 104f)) { t ->
        moveTo(26f, 11f)
        cubicTo(34f, 40f - 36f * t, 69f, 54f - 46f * t, 104f, 53f)
    }
    threads(7, Brush.horizontalGradient(listOf(lime, green, lime), 14f, 198f)) { t ->
        moveTo(-35f, 47f + 28f * t)
        cubicTo(72f, 91f - 6f * t, 183f, 4f + 44f * t, 235f, 9f + 12f * t)
    }
}

private fun DrawScope.eclipse() {
    val orb = Offset(119f, 37f)
    val pearl = Color(0xFFE2E8F2)
    val night = Color(0xFF14161B)
    wash(Color(0xFF717D94), orb, 83f)
    val rim = Brush.linearGradient(listOf(pearl, night), Offset(111f, 17f), Offset(125f, 58f))
    val silver = Brush.horizontalGradient(listOf(night, pearl, Color(0xFF7A879B), pearl, night), -12f, 236f)
    fun orbit(start: Float) {
        rotate(-14f, orb) {
            for (i in 0..8) {
                val x = 49f + i * 6.5f
                val y = 6f + i * 1.85f
                drawArc(silver, start, 180f, false, orb - Offset(x, y), Size(x * 2, y * 2), style = Stroke(0.75f))
            }
        }
    }
    orbit(180f)
    drawCircle(rim, 28.4f, orb)
    drawCircle(night, 27.4f, orb + Offset(0.6f, 0.9f))
    orbit(0f)
    drawCircle(pearl, 2.1f, Offset(46f, 48f))
}

private fun DrawScope.ink() {
    val stone = Color(0xFF212122)
    val ash = Color(0xFFB1B1AE)
    val ink = Brush.horizontalGradient(listOf(ash, stone, ash, stone), 33f, 174f)
    rotate(-24f, Offset(106f, 34f)) {
        for (i in 0..19) {
            val x = 17f + i * 4.5f
            val y = 10f + i * 2.7f
            val center = Offset(124f - 1.1f * i, 38f + 4f * sin(i * 0.29f))
            drawOval(ink, center - Offset(x, y), Size(x * 2f, y * 2f), style = Stroke(0.7f))
        }
        drawCircle(stone, 6.8f, Offset(126f, 37f))
    }
}
