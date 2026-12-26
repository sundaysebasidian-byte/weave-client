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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import io.weave.client.domain.SubscriptionQuota

private const val RING_DAYS = 30
private const val DAY_MS = 86_400_000L

/** Whole or part days left, one tick each; null when the provider declares no end. */
internal fun ringDaysLeft(expireAtMillis: Long?, nowMillis: Long): Int? {
    if (expireAtMillis == null || expireAtMillis <= 0L) return null
    val left = expireAtMillis - nowMillis
    return if (left <= 0L) 0 else ((left + DAY_MS - 1) / DAY_MS).coerceAtMost(RING_DAYS.toLong()).toInt()
}

/** The arc is the traffic left, like the total above the list. A plan that ends within days says so in words. */
@Composable
internal fun SubscriptionRing(
    quota: SubscriptionQuota?,
    nowMillis: Long,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    busy: Boolean = false,
    stroke: Dp = 4.dp,
    content: @Composable () -> Unit = {},
) {
    val scheme = MaterialTheme.colorScheme
    val ended = ringDaysLeft(quota?.expireAtMillis, nowMillis) == 0
    val hasTotal = quota != null && quota.totalBytes > 0
    val left by animateFloatAsState(
        if (hasTotal) 1f - quota.usedFraction.coerceIn(0f, 1f) else 0f, WeaveMotion.standard(), label = "quota",
    )
    val ink = when {
        !enabled || ended -> scheme.outline
        hasTotal && left <= 0.2f -> weaveAmberMark()
        else -> scheme.primary
    }
    val track = scheme.surfaceVariant
    // Only a running update keeps a frame clock.
    val turn = if (busy) {
        val spin = rememberInfiniteTransition(label = "ring")
        spin.animateFloat(0f, 360f, infiniteRepeatable(tween(1_100, easing = LinearEasing), RepeatMode.Restart), label = "ring-turn")
    } else null
    val mirror = if (LocalLayoutDirection.current == LayoutDirection.Rtl) -1f else 1f
    Box(modifier, contentAlignment = Alignment.Center) {
        Canvas(Modifier.matchParentSize()) {
            val width = stroke.toPx()
            val radius = (size.minDimension - width) / 2f
            drawCircle(track, radius, style = Stroke(width))
            val box = Offset(center.x - radius, center.y - radius)
            val extent = Size(radius * 2, radius * 2)
            val line = Stroke(width, cap = StrokeCap.Round)
            if (turn != null) drawArc(ink, turn.value - 90f, 96f, false, box, extent, style = line)
            else if (left > 0f) drawArc(ink, -90f, mirror * 360f * left, false, box, extent, style = line)
        }
        content()
    }
}
