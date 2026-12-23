package io.weave.client.core.quality

import androidx.compose.runtime.Immutable
import io.weave.client.domain.ProxyNode

/** How steady nodes were in the user's own manual checks. Nothing here was probed for the report. */
@Immutable
internal data class NodeReport(
    val days: Int,
    /** Less than [days] when the user keeps a shorter history. */
    val keptDays: Int,
    val measuredDays: Int,
    val rows: List<Row>,
) {
    @Immutable
    data class Row(
        val node: ProxyNode, val runs: Int, val successes: Int, val attempts: Int,
        val median: Int?, /** Middle 80 % of the latencies, from low to high. */ val spread: Int?,
        val days: Int, val poorDays: Int,
        val previousRate: Double?, val previousMedian: Int?,
    ) {
        val rate: Double get() = successes.toDouble() / attempts
        /** One lucky check says nothing about stability. */
        val enough: Boolean get() = runs >= MIN_RUNS
    }

    class Tally {
        private class Day(var successes: Int = 0, var attempts: Int = 0)

        private val days = HashMap<Long, Day>()
        private val delays = ArrayList<Int>()
        private var runs = 0

        fun add(day: Long, attempts: Int, successes: Int, median: Int?) {
            runs++
            days.getOrPut(day) { Day() }.let { it.attempts += attempts; it.successes += successes }
            median?.let(delays::add)
        }

        private val attempts get() = days.values.sumOf { it.attempts }
        private val successes get() = days.values.sumOf { it.successes }
        private fun median(): Int? {
            if (delays.isEmpty()) return null
            val sorted = delays.sorted()
            return (sorted[(sorted.size - 1) / 2] + sorted[sorted.size / 2]) / 2
        }

        fun row(node: ProxyNode, before: Tally?): Row {
            val earlier = before?.takeIf { it.runs >= MIN_RUNS }
            val sorted = delays.sorted()
            val spread = if (sorted.size < MIN_SPREAD) null else
                sorted[(sorted.size - 1) * 9 / 10] - sorted[(sorted.size - 1) / 10]
            return Row(node, runs, successes, attempts, median(), spread, days.size,
                days.values.count { it.successes < it.attempts * POOR_RATE },
                earlier?.let { it.successes.toDouble() / it.attempts }, earlier?.median())
        }
    }

    companion object {
        const val WEEK_DAYS = 7
        const val MONTH_DAYS = 30
        const val MIN_RUNS = 3
        private const val MIN_SPREAD = 5
        private const val POOR_RATE = 0.8

        fun rank(rows: List<Row>): List<Row> = rows.sortedWith(
            compareByDescending<Row> { it.enough }.thenByDescending { it.rate }
                .thenBy { it.spread ?: Int.MAX_VALUE }.thenBy { it.median ?: Int.MAX_VALUE }.thenBy { it.node.name },
        )
    }
}
