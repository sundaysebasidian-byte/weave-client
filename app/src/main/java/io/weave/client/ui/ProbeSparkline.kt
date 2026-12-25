package io.weave.client.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import io.weave.client.core.quality.ProbeHistory

@Composable
internal fun ProbeSparkline(rows: List<ProbeHistory.Daily>, today: Long, success: Boolean = false) {
    if (rows.isEmpty()) return
    val ink = MaterialTheme.colorScheme.primary
    val error = MaterialTheme.colorScheme.error
    Canvas(Modifier.fillMaxWidth().height(76.dp)) {
        val high = if (success) 100 else rows.maxOf { it.median ?: 0 }.coerceAtLeast(1)
        // A month only where there is more than a week to show.
        val span = if (rows.any { it.day <= today - 7 }) ProbeHistory.MONTH else 7
        val gap = size.width / span
        var previous: Offset? = null
        for (index in 0 until span) {
            val x = (index + 0.5f) * gap
            drawLine(ink.copy(alpha = 0.10f), Offset(x, size.height * .08f), Offset(x, size.height * .92f), 1.dp.toPx())
            val row = rows.firstOrNull { it.day == today - span + 1 + index }
            val value = if (success) row?.let { it.successes * 100 / it.attempts.coerceAtLeast(1) } else row?.median
            if (value == null) {
                if (row != null) drawCircle(error, 3.dp.toPx(), Offset(x, size.height * .92f))
                previous = null
                continue
            }
            val point = Offset(x, size.height * (.88f - .76f * value / high))
            previous?.let { last ->
                val mid = (point.x + last.x) / 2
                val segment = Path().apply {
                    moveTo(last.x, last.y)
                    cubicTo(mid, last.y, mid, point.y, point.x, point.y)
                }
                drawPath(segment, ink, style = Stroke(1.5.dp.toPx()))
            }
            drawCircle(ink.copy(alpha = 0.13f), minOf(7.dp.toPx(), gap / 2), point)
            drawCircle(ink, 3.dp.toPx(), point)
            previous = point
        }
    }
}
