package io.weave.client.ui

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import io.weave.client.domain.SubscriptionQuota
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

private const val RING_DAYS = 30
private const val DAY_MS = 86_400_000L

/** Whole or part days left, one tick each; null when the provider declares no end. */
internal fun ringDaysLeft(expireAtMillis: Long?, nowMillis: Long): Int? {
    if (expireAtMillis == null || expireAtMillis <= 0L) return null
    val left = expireAtMillis - nowMillis
    return if (left <= 0L) 0 else ((left + DAY_MS - 1) / DAY_MS).coerceAtMost(RING_DAYS.toLong()).toInt()
}

/** The arc is the traffic used, the ticks around it are the days left. */
@Composable
internal fun SubscriptionRing(
    quota: SubscriptionQuota?,
    nowMillis: Long,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    busy: Boolean = false,
    content: @Composable () -> Unit = {},
) {
    val scheme = MaterialTheme.colorScheme
    val days = ringDaysLeft(quota?.expireAtMillis, nowMillis)
    val hasTotal = quota != null && quota.totalBytes > 0
    val used by animateFloatAsState(
        if (hasTotal) quota.usedFraction.coerceIn(0f, 1f) else 0f, WeaveMotion.standard(), label = "quota",
    )
    val ink = when {
        !enabled -> scheme.outline
        days == 0 || used >= 0.8f -> scheme.tertiary
        else -> scheme.primary
    }
    val left = when {
        !enabled -> scheme.outline
        days != null && days <= 7 -> scheme.tertiary
        else -> weaveToneColor(WeaveStatusTone.POSITIVE)
    }
    val track = scheme.outline.copy(alpha = 0.22f)
    // Only a running update keeps a frame clock.
    val turn = if (busy) {
        val spin = rememberInfiniteTransition(label = "ring")
        spin.animateFloat(0f, 360f, infiniteRepeatable(tween(1_100, easing = LinearEasing), RepeatMode.Restart), label = "ring-turn")
    } else null
    val mirror = if (LocalLayoutDirection.current == LayoutDirection.Rtl) -1f else 1f
    Box(modifier, contentAlignment = Alignment.Center) {
        Canvas(Modifier.matchParentSize()) {
            val outer = size.minDimension / 2f - 1.dp.toPx()
            val tick = outer * 0.13f
            val radius = outer * 0.72f
            if (days != null) for (i in 0 until RING_DAYS) {
                val angle = -PI / 2 + mirror * 2 * PI * i / RING_DAYS
                val way = Offset(cos(angle).toFloat(), sin(angle).toFloat())
                drawLine(
                    if (i < days) left else track, center + way * (outer - tick), center + way * outer,
                    1.4.dp.toPx(), StrokeCap.Round,
                )
            }
            val width = outer * 0.085f
            drawCircle(track, radius, style = Stroke(width))
            val box = Offset(center.x - radius, center.y - radius)
            val extent = Size(radius * 2, radius * 2)
            val line = Stroke(width, cap = StrokeCap.Round)
            if (turn != null) drawArc(ink, turn.value - 90f, 96f, false, box, extent, style = line)
            else if (used > 0f) drawArc(ink, -90f, mirror * 360f * used, false, box, extent, style = line)
        }
        content()
    }
}

/** Beads over tilted orbits, one for each node until the picture is full. */
@Composable
internal fun NodeOrbit(count: Int, modifier: Modifier, most: Int = 9) {
    val scheme = MaterialTheme.colorScheme
    Box(modifier.drawWithCache {
        val radius = size.minDimension * 0.41f
        val outline = Stroke(0.65.dp.toPx())
        val beads = count.coerceIn(0, most)
        val positions = List(beads) { i ->
            val orbit = i % 3
            val orbitSize = (beads + 2 - orbit) / 3
            val angle = PI * (2.0 * (i / 3) / orbitSize + orbit * 0.31)
            Offset(size.width / 2, size.height / 2) + Offset(cos(angle).toFloat() * radius, sin(angle).toFloat() * radius * 0.48f)
        }
        val colors = listOf(scheme.primary, scheme.secondary, scheme.tertiary)
        onDrawBehind {
            for (i in 0..2) {
                rotate(-32f + 60f * i) {
                    drawOval(
                        colors[i].copy(alpha = 0.5f), center - Offset(radius, radius * 0.48f),
                        Size(radius * 2, radius * 0.96f), style = outline,
                    )
                    for (index in i until beads step 3) {
                        val bead = positions[index]
                        drawCircle(scheme.surface, 2.3.dp.toPx(), bead)
                        drawCircle(colors[i], 1.65.dp.toPx(), bead)
                    }
                }
            }
        }
    })
}
