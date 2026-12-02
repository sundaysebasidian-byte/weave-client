package io.weave.client.ui

import io.weave.client.core.diagnostics.*
import java.util.UUID
import kotlin.random.Random
import kotlin.system.measureNanoTime

private val axes = EvidenceAxis.entries
private val keys = EvidenceRoute.entries.map { TrafficKey(EvidenceAxis.ROUTE, it.name) } +
    EvidenceRule.entries.map { TrafficKey(EvidenceAxis.RULE, it.name) }
private val consent = TrafficConsent(UUID(0L, 1L), 30)
private const val today = 20641L
private fun fixture(size: Int, keep: Int?) = TrafficHistory(keep?.let { consent.copy(keepDays = it) },
    List(size) { n -> TrafficDay(today - n / keys.size, keys[n % keys.size],
        TrafficCount(if (n % 7 == 0) Long.MAX_VALUE else n.toLong(), n * 1024L, 1)) })

private fun range(history: TrafficHistory, days: Int) =
    history.copy(days = history.days.filter {
        it.epochDay in today - minOf(days, history.consent?.keepDays ?: 0) + 1..today
    })

@Volatile private var sink = 0L
private fun run(history: TrafficHistory, prepared: Boolean): Long {
    var rows = 0L
    repeat(30_000) { n ->
        val days = TrafficHistoryCodec.periods[n % 3]
        if (prepared) {
            val view = prepareTrafficEvidence(history, today, days)
            rows += view.totalRows.size + view.routes.size + view.rules.size
        } else {
            val view = range(history, days)
            rows += view.totals().entries.toList().size + axes.sumOf { axis -> view.days.filter { it.key.axis == axis }.size }
        }
    }
    return rows
}

fun main() {
    for (size in listOf(0, 1, 12, 84, 360)) for (keep in listOf(null, 1, 7, 30)) for (days in listOf(1, 7, 30)) {
        val fixture = fixture(size, keep)
        for (history in listOf(fixture, fixture.copy(days = fixture.days.shuffled(Random(size))))) {
            val reference = range(history, days)
            val prepared = prepareTrafficEvidence(history, today, days)
            check(prepared.totalRows == reference.totals().entries.toList())
            check(prepared.routes == reference.days.filter { it.key.axis == EvidenceAxis.ROUTE })
            check(prepared.rules == reference.days.filter { it.key.axis == EvidenceAxis.RULE })
            check(TrafficHistoryCodec.shareTotals(prepared.totals) == TrafficHistoryCodec.share(reference))
        }
    }
    val history = fixture(360, 30)
    check(run(history, false) == run(history, true))
    val elapsed = Array(2) { LongArray(9) }
    for (i in -3..8) for (order in 0..1) {
        val mode = (i + 3 + order) % 2
        val ns = measureNanoTime { sink = run(history, mode == 1) }
        if (i >= 0) elapsed[mode][i] = ns
    }
    println("120 parity cases; elapsed medians for 30000 date+tab cycles, baseline/prepared: " +
        elapsed.joinToString("/") { "%.2f ms".format(it.sorted()[4] / 1e6) })
}
