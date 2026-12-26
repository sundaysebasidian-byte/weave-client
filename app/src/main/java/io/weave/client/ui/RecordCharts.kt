package io.weave.client.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.weave.client.R
import java.text.SimpleDateFormat
import java.util.Date
import kotlin.math.abs

internal val RecordChartInset = 10.dp

@Composable
internal fun RecordHistogram(bins: List<TimeBin?>, scroll: (Int) -> Unit) {
    val occupied = remember(bins) { bins.filterNotNull().sortedBy { it.at } }
    val peak = occupied.maxOfOrNull { it.count } ?: return
    val summary = stringResource(R.string.plot_records, occupied.sumOf { it.count }, occupied.sumOf { it.failures })
    val surface = MaterialTheme.colorScheme.surface
    val success = MaterialTheme.colorScheme.primary.copy(alpha = 0.6f)
    val error = weaveToneColor(WeaveStatusTone.CRITICAL)
    val locale = LocalConfiguration.current.locales[0]
    // Accessibility actions are identified by their labels. Bursts can fill several bins in one second.
    val times = remember(occupied, locale) {
        val clock = SimpleDateFormat("HH:mm:ss", locale)
        val labels = occupied.map { clock.format(Date(it.at)) }
        if (labels.distinct().size == labels.size) labels else {
            clock.applyPattern("HH:mm:ss.SSS")
            occupied.map { clock.format(Date(it.at)) }
        }
    }
    val actions = occupied.mapIndexed { index, bin ->
        val label = stringResource(R.string.plot_bin, times[index], bin.count, bin.failures)
        CustomAccessibilityAction(label) {
            scroll(bin.index)
            true
        }
    }
    val jump by rememberUpdatedState<(Float) -> Unit> { fraction ->
        nearestRecordBin(bins, fraction)?.let { scroll(it.index) }
    }
    WeaveToolSection(contentPadding = PaddingValues(0.dp)) {
        Canvas(Modifier.fillMaxWidth().height(76.dp).testTag("record-chart")
            .semantics {
                contentDescription = summary
                customActions = actions
            }
            .pointerInput(Unit) {
                val inset = RecordChartInset.toPx()
                detectTapGestures { tap -> jump((tap.x - inset) / (size.width - 2 * inset).coerceAtLeast(1f)) }
            }) {
            val inset = RecordChartInset.toPx()
            val available = size.width - 2 * inset
            if (available <= 0f || size.height <= 2 * inset || peak <= 0) return@Canvas
            val slot = available / bins.size
            val width = minOf(slot * 0.66f, 8.dp.toPx())
            val bottom = size.height - inset
            val radius = CornerRadius(width / 2)
            bins.forEachIndexed { index, bin ->
                if (bin == null) return@forEachIndexed
                val h = ((bottom - inset) * bin.count / peak).coerceAtLeast(8.dp.toPx())
                val bad = when (bin.failures) {
                    0 -> 0f
                    bin.count -> h
                    else -> (h * bin.failures / bin.count).coerceIn(4.dp.toPx(), h - 4.dp.toPx())
                }
                val x = inset + slot * (index + 0.5f)
                val top = bottom - h
                val origin = Offset(x - width / 2, top)
                val bar = Size(width, h)
                drawRoundRect(success, origin, bar, radius)
                if (bad > 0f) {
                    clipRect(top = top, bottom = top + bad) {
                        drawRoundRect(error, origin, bar, radius)
                    }
                    // A central notch distinguishes the failure segment without relying on hue.
                    drawLine(surface, Offset(x, top), Offset(x, top + bad), 1.dp.toPx())
                }
            }
        }
    }
}

@Composable
internal fun RecordTimeline(line: Timeline, ink: Color, failed: Boolean, rejected: Boolean = false) {
    val track = MaterialTheme.colorScheme.outlineVariant
    val color = if (failed) weaveToneColor(WeaveStatusTone.CRITICAL) else ink
    Canvas(Modifier.fillMaxWidth().height(8.dp)) {
        if (size.width <= 0f) return@Canvas
        val y = center.y
        val rtl = layoutDirection == androidx.compose.ui.unit.LayoutDirection.Rtl
        val direction = if (rtl) -1 else 1
        val radius = minOf(size.width / 2, 3.dp.toPx())
        if (line.dot) {
            drawCircle(color, radius, center)
            return@Canvas
        }
        if (rejected) {
            val margin = minOf(size.width / 2, 4.dp.toPx())
            val x = (size.width * line.start).coerceIn(margin, size.width - margin)
            drawCircle(color, radius, Offset(x, y), style = Stroke(1.5.dp.toPx()))
            return@Canvas
        }
        drawLine(track, Offset(0f, y), Offset(size.width, y), 1.dp.toPx())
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
