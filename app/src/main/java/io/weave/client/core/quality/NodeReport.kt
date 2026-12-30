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
        val node: ProxyNode, val runs: Int, val successes: Long, val attempts: Long,
        val median: Int?, /** Middle 80 % of the latencies, from low to high. */ val spread: Int?,
        val days: Int, val poorDays: Int,
        val previousRate: Double?, val previousMedian: Int?,
        val dailyRates: List<Double?> = emptyList(),
    ) {
        val rate: Double get() = if (attempts > 0) successes.toDouble() / attempts else 0.0
        /** One lucky check says nothing about stability. */
        val enough: Boolean get() = runs >= MIN_RUNS
    }

    class Tally {
        private class Day(var successes: Long = 0, var attempts: Long = 0)

        private val days = HashMap<Long, Day>()
        // The archive visits one day at a time. Reuse that day's accumulator
        // rather than looking it up (and boxing the epoch day) for every run.
        private var lastDay = 0L
        private var lastEntry: Day? = null
        private var firstDelay = 0
        private var delayCount = 0
        private var delays: IntArray? = null
        private var runs = 0

        fun add(day: Long, attempts: Int, successes: Int, median: Int?) {
            if (attempts <= 0 || successes !in 0..attempts) return
            runs++
            val entry = lastEntry?.takeIf { lastDay == day } ?: days.getOrPut(day) { Day() }.also {
                lastDay = day
                lastEntry = it
            }
            entry.attempts += attempts
            entry.successes += successes
            if (median != null) addDelay(median)
        }

        private val attempts get() = days.values.sumOf { it.attempts }
        private val successes get() = days.values.sumOf { it.successes }
        private fun addDelay(value: Int) {
            if (delayCount == 0) {
                firstDelay = value
            } else {
                var array = delays ?: IntArray(4).also { it[0] = firstDelay; delays = it }
                if (delayCount == array.size) array = array.copyOf(array.size * 2).also { delays = it }
                array[delayCount] = value
            }
            delayCount++
        }

        // Sort a copy, never the arrival-order storage. Keep the common one-value case scalar.
        private fun orderedDelays(): IntArray? =
            if (delayCount <= 1) null else checkNotNull(delays).copyOf(delayCount).also { it.sort() }

        private fun median(sorted: IntArray? = orderedDelays()): Int? {
            if (delayCount == 0) return null
            if (delayCount == 1) return firstDelay
            val values = checkNotNull(sorted)
            return ((values[(values.size - 1) / 2].toLong() + values[values.size / 2]) / 2).toInt()
        }

        /** Oldest first. Keep unmeasured days distinct from days with only failures. */
        fun dailyRates(today: Long, count: Int): List<Double?> = List(count) { index ->
            val age = count - index - 1
            if (today < Long.MIN_VALUE + age) null else days[today - age]?.let { it.successes.toDouble() / it.attempts }
        }

        fun row(node: ProxyNode, before: Tally?, today: Long, count: Int): Row {
            val earlier = before?.takeIf { it.runs >= MIN_RUNS }
            val sorted = orderedDelays()
            val spread = if (sorted == null || sorted.size < MIN_SPREAD) null else
                sorted[(sorted.size - 1) * 9 / 10] - sorted[(sorted.size - 1) / 10]
            return Row(node, runs, successes, attempts, median(sorted), spread, days.size,
                days.values.count { it.successes < it.attempts * POOR_RATE },
                earlier?.let { it.successes.toDouble() / it.attempts }, earlier?.median(), dailyRates(today, count))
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
