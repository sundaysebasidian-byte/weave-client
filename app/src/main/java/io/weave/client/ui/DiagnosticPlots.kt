package io.weave.client.ui

import io.weave.client.core.diagnostics.RecordedQuery
import io.weave.client.core.diagnostics.RecordedRequest
import kotlin.math.ceil
import kotlin.math.log10
import kotlin.math.pow

internal fun visualX(fraction: Float, rtl: Boolean) = if (rtl) 1f - fraction else fraction

internal fun dayCenter(index: Int, columns: Int, rtl: Boolean): Float =
    visualX((index % columns + 0.5f) / columns, rtl)

internal fun latencyTone(ms: Long) = when {
    ms < 200 -> WeaveStatusTone.POSITIVE
    ms < 500 -> WeaveStatusTone.CAUTION
    else -> WeaveStatusTone.CRITICAL
}

internal val RecordedRequest.failed get() = outcome == RecordedRequest.Outcome.FAILED || unanswered
internal val RecordedQuery.failed get() = outcome == RecordedQuery.Outcome.FAILED ||
    (outcome == RecordedQuery.Outcome.EMPTY && reason != null)

// The DNS filter historically includes empty answers, even an ordinary AAAA miss.
internal val RecordedQuery.inFailureFilter get() = outcome != RecordedQuery.Outcome.ANSWERED
internal val RecordedQuery.timedMs get() = elapsedMs.takeIf { source == RecordedQuery.Source.UPSTREAM && it > 0 }

internal const val MINUTE_MS = 60_000L
internal data class Timeline(val start: Float, val dial: Float, val end: Float, val continues: Boolean, val dot: Boolean)

internal fun timeline(at: Long, duration: Long?, dial: Long, rtl: Boolean, dnsScale: Long? = null): Timeline {
    val offset = Math.floorMod(at, MINUTE_MS)
    val start = if (dnsScale == null) offset / MINUTE_MS.toFloat() else 0f
    val span = (duration ?: 0L).coerceAtLeast(0)
    val scale = (dnsScale ?: MINUTE_MS).coerceAtLeast(1).toFloat()
    fun position(time: Long) = visualX((start + time / scale).coerceAtMost(1f), rtl)
    return Timeline(position(0), position(dial.coerceIn(0, span)), position(span),
        dnsScale == null && span > MINUTE_MS - offset, duration == null)
}

internal data class RecordMinute<T>(val minute: Long, val at: Long, val rows: List<T>)
internal data class TimeBin(val at: Long, val index: Int, val count: Int, val failures: Int)
internal data class RecordPlot<T>(val minutes: List<RecordMinute<T>>, val bins: List<TimeBin?>)

/** Bins are already in screen order, including empty intervals and RTL mirroring. */
internal fun nearestRecordBin(bins: List<TimeBin?>, fraction: Float): TimeBin? {
    if (!fraction.isFinite()) return null
    val x = fraction.coerceIn(0f, 1f) * bins.size
    var nearest: TimeBin? = null
    var distance = Float.POSITIVE_INFINITY
    bins.forEachIndexed { index, bin ->
        val delta = kotlin.math.abs(index + 0.5f - x)
        if (bin != null && (delta < distance || delta == distance && bin.at > (nearest?.at ?: Long.MIN_VALUE))) {
            nearest = bin
            distance = delta
        }
    }
    return nearest
}

/** The list is newest first. Each bin points to its newest matching row, including preceding headers. */
internal fun <T> recordPlot(rows: List<T>, columns: Int, rtl: Boolean, time: (T) -> Long, failed: (T) -> Boolean): RecordPlot<T> {
    if (rows.isEmpty()) return RecordPlot(emptyList(), emptyList())
    return plotSortedRecords(rows.sortedByDescending(time), columns, rtl, time, failed)
}

// Actual recording screens have immutable primitive timestamps. The typed comparator avoids
// repeatedly boxing those Long keys, and the stable sort keeps equal-time arrival order.
internal fun recordRequestPlot(rows: List<RecordedRequest>, columns: Int, rtl: Boolean): RecordPlot<RecordedRequest> {
    if (rows.isEmpty()) return RecordPlot(emptyList(), emptyList())
    return plotSortedRecords(rows.sortedWith { a, b -> b.at.compareTo(a.at) }, columns, rtl, { it.at }, { it.failed })
}

internal fun recordQueryPlot(rows: List<RecordedQuery>, columns: Int, rtl: Boolean): RecordPlot<RecordedQuery> {
    if (rows.isEmpty()) return RecordPlot(emptyList(), emptyList())
    return plotSortedRecords(rows.sortedWith { a, b -> b.at.compareTo(a.at) }, columns, rtl, { it.at }, { it.failed })
}

private fun <T> plotSortedRecords(
    sorted: List<T>, columns: Int, rtl: Boolean, time: (T) -> Long, failed: (T) -> Boolean,
): RecordPlot<T> {
    val first = time(sorted.last())
    val last = time(sorted.first())
    val size = if (first == last) 1 else columns.coerceIn(1, 64)
    val bins = MutableList<TimeBin?>(size) { null }
    val minutes = sorted.groupBy { Math.floorDiv(time(it), MINUTE_MS) }
    var index = 0
    for (group in minutes.values) {
        index++
        group.forEachIndexed { i, row ->
            val at = time(row)
            // Use relative differences even for adjacent millisecond values near Long.MAX_VALUE.
            val part = if (size == 1) 0.0 else
                (at.toULong() - first.toULong()).toDouble() / (last.toULong() - first.toULong()).toDouble()
            val slot = (part * size).toInt().coerceAtMost(size - 1)
            val bin = bins[slot] ?: TimeBin(at, if (i == 0) index - 1 else index, 0, 0)
            bins[slot] = bin.copy(count = bin.count + 1, failures = bin.failures + if (failed(row)) 1 else 0)
            index++
        }
    }
    return RecordPlot(minutes.map { RecordMinute(it.key, time(it.value.first()), it.value) }, if (rtl) bins.reversed() else bins)
}

/** Reserve the last interval for a lone outlier. The marked break keeps the other intervals linear. */
internal data class LatencyAxis(val ticks: List<Long>, val broken: Boolean) {
    fun position(ms: Long, rtl: Boolean): Float {
        val i = ticks.indexOfFirst { it >= ms }.let { if (it < 0) ticks.lastIndex else it.coerceAtLeast(1) }
        val low = ticks[i - 1]
        val progress = (ms.coerceIn(low, ticks[i]) - low).toDouble() / (ticks[i] - low)
        return visualX(((i - 1 + progress) / ticks.lastIndex).toFloat(), rtl)
    }
}

internal fun latencyAxis(medians: List<Long>): LatencyAxis {
    val values = medians.sortedDescending()
    val max = (values.firstOrNull() ?: 0).coerceAtLeast(1)
    val next = values.getOrNull(1)?.coerceAtLeast(1)
    val broken = next != null && max.toDouble() > next * 4.0
    val limit = if (broken) checkNotNull(next) else max
    val raw = limit.toDouble() / if (broken) 2 else 3
    val power = 10.0.pow(kotlin.math.floor(log10(raw)))
    val step = ceil(listOf(1.0, 2.0, 2.5, 5.0, 10.0).first { it * power >= raw } * power).toLong().coerceAtLeast(1)
    if (step > Long.MAX_VALUE / 3) {
        return LatencyAxis(listOf(0L, Long.MAX_VALUE / 3, Long.MAX_VALUE / 3 * 2, Long.MAX_VALUE), false)
    }
    val end = if (broken) max else maxOf(max, step * 3)
    return LatencyAxis(listOf(0L, step, step * 2, end), broken)
}
