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
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.unit.dp
import io.weave.client.domain.AutomaticStrategy
import io.weave.client.domain.NetworkPreferences

/** The directory and the category strip use identical silhouettes at two sizes. */
internal object SettingsCategoryIcons {
    val connection = strokeIcon("setting-connection",
        "M3 7h5m4 0h9M3 17h9m4 0h5", "M12 7a2 2 0 1 1-4 0a2 2 0 1 1 4 0M16 17a2 2 0 1 1-4 0a2 2 0 1 1 4 0")
    val routing = strokeIcon("setting-routing",
        "M6 8v10a3 3 0 0 0 6 0V6a3 3 0 0 1 6 0v10",
        "M8 6a2 2 0 1 1-4 0a2 2 0 1 1 4 0M20 18a2 2 0 1 1-4 0a2 2 0 1 1 4 0")
    val protection = strokeIcon("setting-protection",
        "M12 2.5 20 6v5c0 5-3 8-8 10.5C7 19 4 16 4 11V6Z", "m8.5 11.5 2.5 2.5 4.5-5")
    val diagnostics = strokeIcon("setting-diagnostics",
        "M2 12h5l3-8 4 16 3-8h5")
    val appearance = strokeIcon("setting-appearance",
        "M12 3a9 9 0 1 0 0 18c2 0 2.8-1.4 2-3.2-.9-2.2.2-3.8 2.5-3.8H18c2 0 3-1.3 3-3 0-4.4-4-8-9-8Z",
        "M7 12v.3M9 8v.3M13 7v.3M17 9.5v.3")
    val data = strokeIcon("setting-data",
        "M4 6.5a8 3.5 0 1 0 16 0a8 3.5 0 1 0-16 0M4 6.5v11a8 3.5 0 0 0 16 0v-11M4 12a8 3.5 0 0 0 16 0")
    val help = strokeIcon("setting-help",
        "M21 12a9 9 0 1 1-18 0a9 9 0 1 1 18 0", "M9 9a3 3 0 1 1 5 2.2c-1 .9-2 1.1-2 2.8M12 17v.2")
}

internal enum class SettingsIllustration { DNS, STRATEGY, SHARE, UPDATE, LIVE, DIAGNOSE, MEASURE, PRIVACY, RECORDS }

@Composable
internal fun ShortcutEngraving(kind: SettingsIllustration, preferences: NetworkPreferences, diameter: androidx.compose.ui.unit.Dp) {
    val scheme = MaterialTheme.colorScheme
    val ink = when (kind) {
        SettingsIllustration.DNS -> scheme.primary
        SettingsIllustration.STRATEGY -> scheme.secondary
        SettingsIllustration.SHARE -> if (preferences.lanSharing) scheme.secondary else scheme.onSurfaceVariant
        SettingsIllustration.UPDATE -> if (preferences.subscriptionAutoUpdateHours > 0) scheme.tertiary else scheme.onSurfaceVariant
        SettingsIllustration.LIVE -> scheme.primary
        SettingsIllustration.DIAGNOSE -> scheme.secondary
        SettingsIllustration.MEASURE -> scheme.tertiary
        SettingsIllustration.PRIVACY -> scheme.primary
        SettingsIllustration.RECORDS -> scheme.secondary
    }
    Box(Modifier.size(diameter).drawWithCache {
        val glow = Brush.radialGradient(
            listOf(ink.copy(alpha = 0.12f), ink.copy(alpha = 0.04f), ink.copy(alpha = 0f)),
            center = Offset(size.width * 0.55f, size.height * 0.53f), radius = size.minDimension * 0.49f,
        )
        val radius = size.minDimension * 0.365f
        val hairline = Stroke(0.8.dp.toPx(), cap = StrokeCap.Round)
        onDrawBehind {
            drawCircle(glow)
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
                    val point = center + Offset(radius * 0.57f, -radius / 3)
                    drawCircle(scheme.surface, 3.4.dp.toPx(), point)
                    drawCircle(scheme.tertiary, 2.35.dp.toPx(), point)
                }
                SettingsIllustration.STRATEGY -> strategyPaths(ink, scheme.primary, radius, preferences.automaticStrategy)
                SettingsIllustration.SHARE -> {
                    val enabled = preferences.lanSharing
                    val point = center + Offset(0f, radius * 0.64f)
                    for (i in 1..6) {
                        val r = radius * (0.17f + 0.17f * i)
                        val arc = 52f + i * 9f
                        val opacity = (if (enabled) 1f else 0.77f) - i * 0.055f
                        drawArc(ink.copy(alpha = opacity), -90f - arc / 2, arc, false,
                            topLeft = point - Offset(r, r), size = Size(2 * r, 2 * r), style = hairline)
                    }
                    drawCircle(ink, 2.4.dp.toPx(), point, style = Stroke(1.2.dp.toPx()))
                    if (enabled) drawCircle(ink, 2.dp.toPx(), point)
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
                    drawCircle(ink.copy(alpha = 0.26f), radius * 0.61f, style = hairline)
                    if (hours > 0) {
                        rotate(hours * 15f) {
                            drawLine(ink, center, center - Offset(0f, radius * 0.72f), 1.4.dp.toPx(), StrokeCap.Round)
                        }
                        drawCircle(ink, 1.9.dp.toPx())
                    } else {
                        for (side in listOf(-1f, 1f)) {
                            val x = side * 2.dp.toPx()
                            drawLine(ink, center + Offset(x, -3.dp.toPx()), center + Offset(x, 3.dp.toPx()),
                                1.45.dp.toPx(), StrokeCap.Round)
                        }
                    }
                }
                SettingsIllustration.LIVE -> {
                    // Threads running both ways, each carrying one packet.
                    for (i in -3..3) {
                        val y = i * radius / 3.4f
                        val w = kotlin.math.sqrt(radius * radius - y * y)
                        drawLine(ink.copy(alpha = 0.42f), center + Offset(-w, y), center + Offset(w, y), hairline.width, StrokeCap.Round)
                        val at = w * (((i + 3) * 5 % 7) / 3.5f - 0.86f)
                        val tint = if (i % 2 == 0) ink else scheme.tertiary
                        drawLine(tint, center + Offset(at - radius * 0.2f, y), center + Offset(at, y), 1.5.dp.toPx(), StrokeCap.Round)
                        drawCircle(tint, 1.7.dp.toPx(), center + Offset(at, y))
                    }
                }
                SettingsIllustration.DIAGNOSE -> {
                    val lens = center - Offset(radius * 0.18f, radius * 0.18f)
                    for (i in 1..4) drawCircle(ink.copy(alpha = 0.34f + 0.14f * i), radius * (0.12f + 0.175f * i), lens, style = hairline)
                    drawLine(ink, lens + Offset(radius * 0.6f, radius * 0.6f), center + Offset(radius * 0.92f, radius * 0.92f), 2.dp.toPx(), StrokeCap.Round)
                    drawCircle(scheme.tertiary, 2.2.dp.toPx(), lens)
                }
                SettingsIllustration.MEASURE -> {
                    val pivot = center + Offset(0f, radius * 0.38f)
                    for (i in 0..18) {
                        rotate(-108f + i * 12f, pivot) {
                            val major = i % 6 == 0
                            drawLine(ink.copy(alpha = if (major) 0.95f else 0.5f), pivot - Offset(0f, radius * 1.1f),
                                pivot - Offset(0f, radius * if (major) 0.84f else 0.95f), 1.dp.toPx(), StrokeCap.Round)
                        }
                    }
                    rotate(38f, pivot) { drawLine(ink, pivot, pivot - Offset(0f, radius * 0.74f), 1.4.dp.toPx(), StrokeCap.Round) }
                    drawCircle(ink, 2.2.dp.toPx(), pivot)
                }
                SettingsIllustration.RECORDS -> {
                    // Lines written one under another, the newest still open.
                    for (i in -3..3) {
                        val y = i * radius / 3.4f
                        val w = kotlin.math.sqrt(radius * radius - y * y)
                        val length = 2 * w * (0.55f + 0.45f * ((i + 3) * 3 % 5) / 4f)
                        val tint = if (i == 3) scheme.tertiary else ink.copy(alpha = 0.5f + 0.06f * (i + 3))
                        drawLine(tint, center + Offset(-w, y), center + Offset(-w + length, y), hairline.width * 1.3f, StrokeCap.Round)
                        drawCircle(tint, 1.5.dp.toPx(), center + Offset(-w, y))
                    }
                }
                SettingsIllustration.PRIVACY -> {
                    // An eye drawn from nested lids.
                    val lid = Path()
                    for (i in 1..4) {
                        val h = radius * 0.31f * i
                        lid.rewind()
                        lid.moveTo(center.x - radius, center.y)
                        lid.quadraticTo(center.x, center.y - h, center.x + radius, center.y)
                        lid.quadraticTo(center.x, center.y + h, center.x - radius, center.y)
                        drawPath(lid, ink.copy(alpha = 0.3f + 0.15f * i), style = hairline)
                    }
                    drawCircle(scheme.surface, radius * 0.3f)
                    drawCircle(ink, radius * 0.3f, style = Stroke(1.2.dp.toPx()))
                    drawCircle(scheme.tertiary, 2.2.dp.toPx())
                }
            }
        }
    })
}

private fun DrawScope.strategyPaths(ink: Color, accent: Color, radius: Float, strategy: AutomaticStrategy) {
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
        val tint = lerp(ink, accent, (i + 3) / 6f)
        drawPath(path, tint.copy(alpha = if (active) 1f else 0.48f),
            style = Stroke(if (active) 1.55.dp.toPx() else 0.85.dp.toPx(), cap = StrokeCap.Round))
        drawCircle(tint, if (active) 2.2.dp.toPx() else 1.dp.toPx(), center + Offset(radius, -y))
    }
}
