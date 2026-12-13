package io.weave.client.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.unit.dp
import io.weave.client.domain.AutomaticStrategy
import io.weave.client.domain.NetworkPreferences

internal enum class SettingsIllustration { DNS, STRATEGY, SHARE, UPDATE }

@Composable
internal fun ShortcutEngraving(kind: SettingsIllustration, preferences: NetworkPreferences) {
    val scheme = MaterialTheme.colorScheme
    val ink = when (kind) {
        SettingsIllustration.DNS -> scheme.primary
        SettingsIllustration.STRATEGY -> scheme.secondary
        SettingsIllustration.SHARE -> if (preferences.lanSharing) scheme.secondary else scheme.onSurfaceVariant
        SettingsIllustration.UPDATE -> if (preferences.subscriptionAutoUpdateHours > 0) scheme.tertiary else scheme.onSurfaceVariant
    }
    Box(Modifier.size(48.dp).drawWithCache {
        val halo = Brush.radialGradient(listOf(ink.copy(alpha = 0.15f), ink.copy(alpha = 0f)))
        val radius = size.minDimension * 0.37f
        val hairline = Stroke(0.8.dp.toPx(), cap = StrokeCap.Round)
        onDrawBehind {
            drawCircle(halo)
            when (kind) {
                SettingsIllustration.DNS -> rotate(-24f) {
                    drawCircle(ink, radius, style = hairline)
                    for (i in 1..4) {
                        val w = radius * i / 5
                        drawOval(ink.copy(alpha = 0.64f), center - Offset(w, radius), Size(2 * w, 2 * radius), style = hairline)
                    }
                    for (i in -2..2) {
                        val y = radius * i / 3f
                        val w = kotlin.math.sqrt(radius * radius - y * y)
                        drawLine(ink.copy(alpha = 0.63f), center + Offset(-w, y), center + Offset(w, y), hairline.width)
                    }
                    drawCircle(ink, 2.6.dp.toPx(), center + Offset(radius * 0.58f, -radius / 3))
                }
                SettingsIllustration.STRATEGY -> strategyPaths(ink, radius, preferences.automaticStrategy)
                SettingsIllustration.SHARE -> {
                    val enabled = preferences.lanSharing
                    for (i in 1..6) {
                        val r = radius * i / 6
                        drawArc(ink.copy(alpha = if (enabled) 0.9f else 0.47f), -154f, 128f, false,
                            topLeft = center + Offset(-r, radius * 0.5f - r), size = Size(2 * r, 2 * r), style = hairline)
                    }
                    drawCircle(ink, 2.4.dp.toPx(), center + Offset(0f, radius * 0.61f))
                }
                SettingsIllustration.UPDATE -> {
                    val hours = preferences.subscriptionAutoUpdateHours
                    for (i in 0 until 24) {
                        rotate(i * 15f) {
                            val major = i % 6 == 0
                            drawLine(ink.copy(alpha = if (major) 0.85f else 0.5f),
                                center - Offset(0f, radius), center - Offset(0f, radius * if (major) 0.7f else 0.82f),
                                strokeWidth = 1.dp.toPx(), cap = StrokeCap.Round)
                        }
                    }
                    if (hours > 0) {
                        drawArc(ink, -90f, 360f * hours.coerceAtMost(24) / 24, false,
                            center - Offset(radius, radius), Size(2 * radius, 2 * radius), style = Stroke(2.dp.toPx()))
                    }
                    drawCircle(ink, 1.7.dp.toPx())
                }
            }
        }
    })
}

private fun DrawScope.strategyPaths(ink: Color, radius: Float, strategy: AutomaticStrategy) {
    val path = Path()
    for (i in -3..3) {
        val y = i * radius / 4
        val active = when (strategy) {
            AutomaticStrategy.LOWEST_LATENCY -> i == 0
            AutomaticStrategy.FAILOVER -> i == -2 || i == 2
            AutomaticStrategy.LOAD_BALANCE -> i % 2 == 0
        }
        path.rewind()
        path.moveTo(center.x - radius, center.y + y * 0.45f)
        path.cubicTo(center.x - radius * 0.35f, center.y + y * 2, center.x + radius * 0.15f, center.y - y * 2,
            center.x + radius, center.y - y)
        drawPath(path, ink.copy(alpha = if (active) 1f else 0.45f),
            style = Stroke(if (active) 1.55.dp.toPx() else 0.85.dp.toPx(), cap = StrokeCap.Round))
        drawCircle(ink, if (active) 2.2.dp.toPx() else 1.dp.toPx(), center + Offset(radius, -y))
    }
}
