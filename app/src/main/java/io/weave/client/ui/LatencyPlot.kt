package io.weave.client.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import io.weave.client.R
import io.weave.client.core.diagnostics.LatencyReport
import java.util.Locale

private fun axisNumber(n: Long): String = if (n < 100_000) n.toString() else String.format(Locale.ROOT, "%.1e", n.toDouble()).replace(".0e", "e")

@Composable
internal fun LatencyMark(axis: LatencyAxis, report: LatencyReport?, modifier: Modifier) {
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val motion = homeMotionAllowed()
    val ms = report?.medianMs
    val jitter = report?.jitterMs ?: 0L
    val target = axis.position(ms ?: 0, rtl)
    val low = axis.position(((ms ?: 0) - jitter).coerceAtLeast(0), rtl)
    val high = axis.position(saturatedSum(ms ?: 0, jitter), rtl)
    val point = animateFloatAsState(target, WeaveMotion.standard(), label = "latency")
    val start = animateFloatAsState(low, WeaveMotion.standard(), label = "jitter-low")
    val end = animateFloatAsState(high, WeaveMotion.standard(), label = "jitter-high")
    val grid = MaterialTheme.colorScheme.outlineVariant
    val ink = weaveToneColor(ms?.let(::latencyTone) ?: WeaveStatusTone.NEUTRAL)
    val measurer = rememberTextMeasurer()
    val style = MaterialTheme.typography.labelMedium.merge(TabularNumbers)
        .copy(color = MaterialTheme.colorScheme.onSurface, textDirection = TextDirection.Ltr)
    val text = measurer.measure(ms?.let(::axisNumber) ?: "…", style, softWrap = false)
    Canvas(modifier.height(64.dp)) {
        val pad = 8.dp.toPx()
        fun x(part: Float) = pad + (size.width - 2 * pad) * part
        for (tick in axis.ticks) {
            val at = x(axis.position(tick, rtl))
            drawLine(grid, Offset(at, 0f), Offset(at, size.height), 1.dp.toPx())
        }
        val cx = if (ms == null) center.x else x(if (motion) point.value else target)
        val y = size.height * 0.67f
        if (ms != null) {
            val a = x(if (motion) start.value else low)
            val b = x(if (motion) end.value else high)
            if (jitter > 0) drawLine(ink.copy(alpha = 0.22f), Offset(a, y), Offset(b, y),
                16.dp.toPx(), cap = StrokeCap.Round)
            drawCircle(ink, 5.dp.toPx(), Offset(cx, y))
        }
        val left = (cx - text.size.width / 2f).coerceIn(0f, (size.width - text.size.width).coerceAtLeast(0f))
        drawText(text, topLeft = Offset(left, (y - 8.dp.toPx() - text.size.height).coerceAtLeast(0f)))
    }
}

@Composable
internal fun LatencyTicks(axis: LatencyAxis, modifier: Modifier) {
    val description = stringResource(R.string.plot_axis) + if (axis.broken) " " + stringResource(R.string.plot_break) else ""
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val measurer = rememberTextMeasurer()
    val style = MaterialTheme.typography.labelSmall.merge(TabularNumbers)
        .copy(color = MaterialTheme.colorScheme.onSurfaceVariant, textDirection = TextDirection.Ltr)
    val labels = axis.ticks.map { measurer.measure(axisNumber(it) + if (it == axis.ticks.last()) " ms" else "", style, softWrap = false) }
    val mark = measurer.measure("//", style)
    Canvas(modifier.height(32.dp).semantics { contentDescription = description }) {
        val pad = 8.dp.toPx()
        val span = size.width - 2 * pad
        val areas = mutableListOf<ClosedFloatingPointRange<Float>>()
        for (i in listOf(0, 3, 1, 2)) {
            val text = labels[i]
            val x = pad + span * axis.position(axis.ticks[i], rtl)
            val left = (x - text.size.width / 2).coerceIn(0f, (size.width - text.size.width).coerceAtLeast(0f))
            val right = left + text.size.width
            if (areas.none { left < it.endInclusive && right > it.start }) {
                drawText(text, topLeft = Offset(left, 4.dp.toPx()))
                areas += (left - 3.dp.toPx())..(right + 3.dp.toPx())
            }
        }
        if (axis.broken) {
            val x = pad + span * visualX(5f / 6, rtl)
            drawText(mark, topLeft = Offset(x - mark.size.width / 2, -mark.size.height.toFloat()))
        }
    }
}

@Composable
internal fun FailureMarks(count: Int, modifier: Modifier) {
    val ink = weaveToneColor(WeaveStatusTone.CRITICAL)
    if (count > 5) {
        Text("×$count", modifier.padding(start = 4.dp), translate = false, color = ink,
            style = MaterialTheme.typography.labelMedium)
        return
    }
    Canvas(modifier.height(20.dp)) {
        val step = size.width / 5
        val radius = step * 0.29f
        repeat(count) { index ->
            val x = visualX((index + 0.5f) / 5, layoutDirection == LayoutDirection.Rtl) * size.width
            for (sign in listOf(-1, 1)) drawLine(ink, Offset(x - radius, center.y - sign * radius),
                Offset(x + radius, center.y + sign * radius), strokeWidth = 1.6.dp.toPx(), cap = StrokeCap.Round)
        }
    }
}
