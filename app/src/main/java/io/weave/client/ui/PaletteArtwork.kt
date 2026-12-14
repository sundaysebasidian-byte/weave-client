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
import androidx.compose.ui.graphics.lerp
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
                WeavePalette.IMPRESSION_SUNRISE -> sunrise(tones)
                WeavePalette.WATER_LILIES -> lily(tones)
                WeavePalette.POPPY_FIELD -> poppy(tones)
                WeavePalette.TWILIGHT_GARDEN -> dusk(tones)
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


private fun DrawScope.sunrise(tones: PaletteTokens) {
    val sun = Offset(115f, 30f)
    val apricot = Color(0xFFFA8455)
    wash(tones.coral.copy(alpha = 0.45f), sun, 90f)
    for (i in 1..7) {
        drawArc(apricot, 172f, 196f, false,
            sun - Offset(16f + 4 * i, 16f + 4 * i), Size(32f + 8 * i, 32f + 8 * i),
            alpha = 0.64f - i * 0.075f, style = Stroke(0.8f))
    }
    val glow = Brush.verticalGradient(listOf(Color(0xFFFFB267), Color(0xFFF15B42)), 13f, 43f)
    drawCircle(glow, 13f, sun)
    val water = Brush.horizontalGradient(
        0f to tones.lavender, 0.42f to tones.ink, 0.55f to apricot, 0.62f to apricot, 0.73f to tones.good, 1f to tones.accent,
        startX = 0f, endX = 200f,
    )
    threads(16, water, 0.9f) { t ->
        moveTo(-40f, 10f + t * 85f)
        cubicTo(36f, 69f - t * 61f, 62f, 35f + t * 39f, 115f, 42f + t * 28f)
        cubicTo(170f, 47f + t * 14f, 164f, 15f + t * 39f, 240f, 16f + t * 72f)
    }
}

private fun DrawScope.lily(tones: PaletteTokens) {
    val base = Offset(112f, 57f)
    val jade = lerp(tones.good, Color(0xFF157B79), 0.35f)
    wash(tones.accent.copy(alpha = 0.44f), base, 103f)
    val ripple = Brush.horizontalGradient(listOf(tones.accent, jade, tones.accent), 15f, 217f)
    for (i in 1..5) {
        val x = 19f + 17f * i
        val y = 2.8f * i
        drawOval(ripple, base - Offset(x, y), Size(x * 2, y * 2), style = Stroke(0.65f))
    }
    val violet = lerp(tones.lavender, Color(0xFF79558E), 0.46f)
    val petals = Brush.verticalGradient(listOf(violet, tones.coral, jade), 5f, 58f)
    for (i in -2..2) {
        rotate(i * 33f, base) {
            threads(9, petals, 0.78f) { t ->
                val bend = (t - 0.5f) * (35f - i * i * 2f)
                moveTo(base.x, base.y)
                cubicTo(base.x + bend, 43f, base.x + bend, 23f, base.x, 7f + i * i * 2f)
            }
        }
    }
}

private fun DrawScope.poppy(tones: PaletteTokens) {
    val heart = Offset(122f, 36f)
    val bloom = Color(0xFFE55341)
    val stems = Brush.horizontalGradient(listOf(tones.accent, tones.good, tones.accent), 24f, 198f)
    wash(tones.coral.copy(alpha = 0.37f), heart, 74f)
    threads(12, stems) { t ->
        moveTo(-30f, 37f + 46f * t)
        cubicTo(24f + t * 25f, 19f - 19f * t, 69f + t * 12f, 39f + 40f * t, 88f + 42f * t, 85f)
    }
    threads(6, stems) { t ->
        moveTo(heart.x, heart.y)
        cubicTo(122f, 69f, 165f, 71f - 16f * t, 227f, 11f + t * 45f)
    }
    val vermilion = Brush.radialGradient(listOf(Color(0xFF993745), bloom, Color(0xFFF49A73)), heart, 40f)
    for (petal in 0..4) {
        rotate(petal * 72f - 13f, heart) {
            threads(9, vermilion, 0.85f) { t ->
                val reach = 16f + 18f * t + 3f * sin(petal.toFloat())
                val span = 16f + 24f * t
                moveTo(122f, 34f)
                cubicTo(108f, 28f, 122f - span, 37f - reach, 116f, 38f - reach)
                cubicTo(126f, 41f - reach, 122f + span, 26f - reach, 122f, 34f)
            }
        }
    }
    drawCircle(tones.paper, 5.7f, heart)
    drawCircle(tones.ink, 4.2f, heart)
}

private fun DrawScope.dusk(tones: PaletteTokens) {
    val moon = Offset(89f, 25f)
    val dusk = lerp(tones.lavender, Color(0xFF524778), 0.52f)
    val pearl = Color(0xFFFFF6DC)
    wash(dusk, moon, 129f)
    wash(tones.coral.copy(alpha = 0.38f), Offset(144f, 36f), 65f)
    val crescent = Path().apply {
        moveTo(94f, 12f)
        cubicTo(73f, 6f, 66f, 41f, 95f, 38f)
        cubicTo(79f, 33f, 81f, 16f, 94f, 12f)
    }
    drawPath(crescent, pearl)
    drawCircle(pearl, 1.6f, Offset(106f, 18f))
    drawCircle(pearl, 0.9f, Offset(115f, 27f))
    val valley = Brush.horizontalGradient(listOf(tones.ink, pearl, dusk, tones.ink), 7f, 194f)
    threads(18, valley, 0.87f) { t ->
        moveTo(-45f, 3f + 56f * t)
        cubicTo(58f, 1f + 23f * t, 72f, 114f - 81f * t, 217f, 34f + 15f * t)
    }
    val hill = Brush.horizontalGradient(listOf(tones.accent, tones.ink, pearl), 42f, 183f)
    threads(13, hill) { t ->
        moveTo(20f, 85f)
        cubicTo(107f, 19f + 67f * t, 120f, 58f - 55f * t, 245f, -19f + 52f * t)
    }
}
