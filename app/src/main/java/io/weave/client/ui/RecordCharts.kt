package io.weave.client.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.weave.client.R
import kotlin.math.abs

@Composable
internal fun RecordHistogram(bins: List<TimeBin?>, scroll: (Int) -> Unit) {
    val occupied = bins.filterNotNull()
    val peak = occupied.maxOfOrNull { it.count } ?: return
    val summary = stringResource(R.string.plot_records, occupied.sumOf { it.count }, occupied.sumOf { it.failures })
    val success = MaterialTheme.colorScheme.primary.copy(alpha = 0.6f)
    val error = weaveToneColor(WeaveStatusTone.CRITICAL)
    WeaveToolSection(Modifier.testTag("record-chart").semantics { contentDescription = summary }, contentPadding = PaddingValues(6.dp)) {
        // Bins are already in physical order. Place them absolutely, including empty time intervals.
        BoxWithConstraints(Modifier.fillMaxWidth().height(64.dp), contentAlignment = AbsoluteAlignment.TopLeft) {
            val width = maxWidth / bins.size
            val rtl = androidx.compose.ui.platform.LocalLayoutDirection.current == androidx.compose.ui.unit.LayoutDirection.Rtl
            bins.forEachIndexed { index, bin ->
                if (bin == null) return@forEachIndexed
                val chronologicalIndex = if (rtl) bins.lastIndex - index else index
                val label = stringResource(R.string.plot_bin, recordClock(bin.at), bin.count, bin.failures)
                Canvas(Modifier.absoluteOffset(x = width * index).width(width).fillMaxHeight()
                    .testTag("record-bin-$chronologicalIndex").clickable { scroll(bin.index) }.semantics { contentDescription = label }) {
                    val h = (size.height * bin.count / peak).coerceAtLeast(7.dp.toPx())
                    val w = minOf(size.width * 0.54f, 24.dp.toPx())
                    val top = size.height - h
                    val bad = when (bin.failures) {
                        0 -> 0f
                        bin.count -> h
                        else -> (h * bin.failures / bin.count).coerceIn(3.dp.toPx(), h - 3.dp.toPx())
                    }
                    val x = center.x - w / 2
                    if (bad < h) drawRect(success, Offset(x, top + bad), Size(w, h - bad))
                    if (bad > 0) {
                        val half = (w - 2.dp.toPx()) / 2
                        drawRect(error, Offset(x, top), Size(half, bad))
                        drawRect(error, Offset(x + w - half, top), Size(half, bad))
                    }
                }
            }
        }
    }
}

@Composable
internal fun RecordTimeline(line: Timeline, ink: Color, failed: Boolean) {
    val track = MaterialTheme.colorScheme.outlineVariant
    val color = if (failed) weaveToneColor(WeaveStatusTone.CRITICAL) else ink
    Canvas(Modifier.fillMaxWidth().height(8.dp)) {
        if (size.width <= 0f) return@Canvas
        val y = center.y
        drawLine(track, Offset(0f, y), Offset(size.width, y), 1.dp.toPx())
        val rtl = layoutDirection == androidx.compose.ui.unit.LayoutDirection.Rtl
        val direction = if (rtl) -1 else 1
        val radius = minOf(size.width / 2, 3.dp.toPx())
        if (line.dot) {
            drawCircle(color, radius, Offset(if (rtl) size.width - radius else radius, y))
            return@Canvas
        }
        val span = abs(line.end - line.start)
        val width = maxOf(size.width * span, (if (failed) 13 else 5).dp.toPx()).coerceAtMost(size.width)
        val start = if (rtl) (size.width * line.start).coerceAtLeast(width)
            else (size.width * line.start).coerceAtMost(size.width - width)
        val dial = if (span == 0f) 0f else abs(line.dial - line.start) / span * width
        fun drawPart(from: Float, to: Float, alpha: Float) {
            if (to <= from) return
            drawLine(color, Offset(start + direction * from, y), Offset(start + direction * to, y),
                strokeWidth = 4.dp.toPx(), alpha = alpha)
        }
        // Stepped opacity keeps the end legible without introducing a gradient on dark surfaces.
        val step = if (failed) 5.dp.toPx() else if (line.continues) 2.dp.toPx() else width
        val fade = minOf(width, 18.dp.toPx())
        var from = 0f
        while (from < width) {
            val to = minOf(width, from + if (failed) step * 0.6f else step)
            val opacity = if (line.continues) ((width - from) / fade).coerceIn(0.18f, 1f) else 1f
            if (failed) drawPart(from, to, opacity) else {
                drawPart(from, minOf(dial, to), 0.4f * opacity)
                drawPart(maxOf(from, dial), to, opacity)
            }
            from += step
        }
    }
}
