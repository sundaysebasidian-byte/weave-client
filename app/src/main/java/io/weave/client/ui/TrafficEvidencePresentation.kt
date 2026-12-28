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

private class RankTrafficTally(first: TrafficCount) {
    var up = first.up
        private set
    var down = first.down
        private set
    var appearances = first.appearances
        private set

    fun add(count: TrafficCount) {
        up = saturatedSum(up, count.up)
        down = saturatedSum(down, count.down)
        appearances = saturatedSum(appearances, count.appearances)
    }

    fun freeze() = TrafficCount(up, down, appearances)
}

internal fun rankTraffic(rows: List<TrafficDay>): List<Pair<String, TrafficCount>> {
    if (rows.isEmpty()) return emptyList()
    // A singleton can reuse its immutable count; repeated days coalesce into one
    // private aggregate before emitting the same immutable ranked result.
    val totals = LinkedHashMap<String, Any>()
    for (row in rows) {
        val name = row.key.name
        val count = row.count
        when (val previous = totals[name]) {
            null -> totals[name] = count
            is TrafficCount -> totals[name] = RankTrafficTally(previous).also { it.add(count) }
            else -> (previous as RankTrafficTally).add(count)
        }
    }
    return totals.map { (name, value) -> name to if (value is TrafficCount) value else (value as RankTrafficTally).freeze() }
        .sortedWith(compareByDescending<Pair<String, TrafficCount>> { it.second.volume }.thenBy { it.first })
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
