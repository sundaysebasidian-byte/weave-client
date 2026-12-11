package io.weave.client.ui

import java.util.Locale
import kotlin.system.measureNanoTime

/** Host-only workload; neither Android frame timing nor a throughput claim for the whole screen.
 * A synthetic periodic feed gives the same rows to the old full-window count and the new delta.
 * Simulated several-publishes-per-frame cases separate publication from legend sampling.
 */
private val levels = listOf("debug", "info", "warning", "error")
private val feed = Array(4096) { (levels + "trace")[(it * 7 xor (it / 11)) % 5] }
private fun level(index: Int): String = feed[index and (feed.size - 1)]
@Volatile private var sink = 0L

private fun trial(delta: Boolean, batch: Int, perDisplay: Int): Long {
    val window = LogLevelWindow(levels, 500)
    var counts: IntArray
    var start = 0
    var result = 0L
    repeat(4096) { step ->
        start += batch
        if ((step + 1) % perDisplay == 0) {
            if (delta) counts = window.read(start.toLong(), 500) { level(start + it) }
            else {
                counts = IntArray(4)
                for (i in start until start + 500) {
                    val idx = levels.indexOf(level(i))
                    if (idx >= 0) counts[idx]++
                }
            }
            // Identical observable values, excluding share-label formatting/layout in both paths.
            result += counts.fold(0L) { a, v -> a * 513 + v }
        }
    }
    return result
}

fun main() {
    for ((batch, group) in listOf(1 to 1, 1 to 8, 32 to 1, 32 to 4, 32 to 16)) {
        check(trial(false, batch, group) == trial(true, batch, group))
        val times = Array(2) { LongArray(9) }
        for (i in -4..8) for (j in 0..1) {
            val mode = (i + 4 + j) % 2
            val elapsed = measureNanoTime { sink = trial(mode == 1, batch, group) }
            if (i >= 0) times[mode][i] = elapsed
        }
        println("rows/batch=$batch batches/display=$group | 4096 publications median ms old/new: " +
            times.joinToString(" / ") { "%.3f".format(Locale.ROOT, it.sorted()[4] / 1e6) })
    }
}
