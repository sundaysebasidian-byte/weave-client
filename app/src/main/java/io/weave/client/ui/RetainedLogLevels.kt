package io.weave.client.ui

/** Updated alongside the main-owned rolling log rows, not by rescanning the full window. */
internal class RetainedLogLevels(private val order: List<String>) {
    private val counts = IntArray(order.size)

    fun add(level: String) = adjust(level, 1)

    fun remove(level: String) = adjust(level, -1)

    fun reset() = counts.fill(0)

    fun snapshot(): List<Pair<String, Int>> =
        order.mapIndexedNotNull { index, level -> counts[index].takeIf { it > 0 }?.let { level to it } }

    private fun adjust(level: String, delta: Int) {
        val index = order.indexOf(level)
        if (index >= 0) counts[index] += delta
    }
}
