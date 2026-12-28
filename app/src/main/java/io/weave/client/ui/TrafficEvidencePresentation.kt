package io.weave.client.ui

import io.weave.client.core.diagnostics.EvidenceAxis
import io.weave.client.core.diagnostics.TrafficCount
import io.weave.client.core.diagnostics.TrafficDay
import io.weave.client.core.diagnostics.TrafficHistory
import java.time.LocalDate
import java.time.YearMonth

internal class TrafficEvidencePresentation(
    val totals: Map<Long, TrafficCount>,
    val routes: List<TrafficDay>,
    val rules: List<TrafficDay>,
    val nodes: List<TrafficDay> = emptyList(),
) {
    val period = totals.values.fold(TrafficCount(), TrafficCount::plus)
    val totalRows = totals.entries.toList()
}

internal fun prepareTrafficEvidence(history: TrafficHistory, today: Long, viewDays: Int): TrafficEvidencePresentation {
    val range = today - minOf(viewDays, history.consent?.keepDays ?: 0) + 1..today
    val totals = mutableMapOf<Long, TrafficCount>()
    val routes = mutableListOf<TrafficDay>()
    val rules = mutableListOf<TrafficDay>()
    val nodes = mutableListOf<TrafficDay>()
    for (row in history.days) {
        if (row.epochDay !in range) continue
        when (row.key.axis) {
            EvidenceAxis.ROUTE -> {
                routes.add(row)
                totals[row.epochDay] = totals[row.epochDay]?.plus(row.count) ?: row.count
            }
            EvidenceAxis.RULE -> rules.add(row)
            EvidenceAxis.NODE -> nodes.add(row)
        }
    }
    return TrafficEvidencePresentation(totals, routes, rules, nodes)
}

internal fun rankTraffic(rows: List<TrafficDay>): List<Pair<String, TrafficCount>> {
    val size = rows.size
    // Exact empty/singleton result: TrafficCount is immutable and zero + count equals count
    // componentwise for every signed Long. There is no ranking comparison for one row.
    if (size == 0) return emptyList()
    if (size == 1) {
        val row = rows[0]
        return listOf(row.key.name to row.count)
    }
    // Preserve the literal original path for two through 419 rows.
    if (size < 420) {
        return rows.groupingBy { it.key.name }.fold(TrafficCount()) { total, row -> total + row.count }
            .toList().sortedWith(compareByDescending<Pair<String, TrafficCount>> { it.second.volume }.thenBy { it.first })
    }
    return rankLargeTraffic(rows)
}

private fun rankLargeTraffic(rows: List<TrafficDay>): List<Pair<String, TrafficCount>> {
    // TrafficCount is immutable, and zero + count is exactly count for all signed Long values.
    // A singleton can retain that original value. Allocate a mutable counter only on a repeated key.
    val counts = LinkedHashMap<String, Any>()
    for (row in rows) {
        val key = row.key.name
        when (val current = counts[key]) {
            null -> counts[key] = row.count
            is TrafficCount -> counts[key] = TrafficRankCount(current).also { it.add(row.count) }
            is TrafficRankCount -> current.add(row.count)
            else -> error("Unexpected traffic ranking count")
        }
    }
    return counts.map { (key, count) ->
        key to when (count) {
            is TrafficCount -> count
            is TrafficRankCount -> TrafficCount(count.up, count.down, count.appearances)
            else -> error("Unexpected traffic ranking count")
        }
    }.sortedWith(compareByDescending<Pair<String, TrafficCount>> { it.second.volume }.thenBy { it.first })
}

private class TrafficRankCount(first: TrafficCount) {
    var up = first.up
    var down = first.down
    var appearances = first.appearances
    fun add(count: TrafficCount) {
        up = add(up, count.up)
        down = add(down, count.down)
        appearances = add(appearances, count.appearances)
    }
    private fun add(a: Long, b: Long) = if (Long.MAX_VALUE - a < b) Long.MAX_VALUE else a + b
}

internal fun peakDay(totals: Map<Long, TrafficCount>): Long? =
    totals.entries.maxWithOrNull(compareBy<Map.Entry<Long, TrafficCount>> { it.value.volume }.thenBy { it.key })
        ?.takeIf { it.value.volume > 0 }?.key


/** Built once per visible period so a month selection does not rescan recorded days. */
internal fun latestTrafficDayByMonth(days: Iterable<Long>): Map<YearMonth, Long> = buildMap {
    for (day in days) {
        val month = YearMonth.from(LocalDate.ofEpochDay(day))
        val newest = get(month)
        if (newest == null || day > newest) put(month, day)
    }
}
