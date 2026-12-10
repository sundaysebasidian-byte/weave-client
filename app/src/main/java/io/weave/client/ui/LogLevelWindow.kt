package io.weave.client.ui

/** A displayed window is a consecutive sequence of line IDs. Cache only their severity indices,
 * never log text. Multiple publishes between compositions are folded into a single read.
 */
internal class LogLevelWindow(levels: List<String>, capacity: Int) {
    private val levelIndex = levels.withIndex().associate { (index, level) -> level to index }
    private val bins = IntArray(capacity)
    private var start = 0L
    private var end = 0L
    private var head = 0
    private var counts = IntArray(levels.size)

    inline fun read(firstId: Long, size: Int, levelAt: (Int) -> String): IntArray = synchronized(this) {
        val nextEnd = firstId + size
        if (start == firstId && end == nextEnd) return counts
        // If there is no reusable prefix of the new window (including restoration of an old
        // snapshot), classify it directly. Only indices of visible severities are retained.
        val reuse = firstId >= start && firstId < end && nextEnd >= end
        val next = if (reuse) counts.copyOf() else IntArray(counts.size)
        var kept = 0
        if (reuse) {
            repeat((firstId - start).toInt()) {
                val bin = bins[head]
                if (bin >= 0) next[bin]--
                if (++head == bins.size) head = 0
            }
            kept = (end - firstId).toInt()
        } else head = 0
        var tail = head + kept
        if (tail >= bins.size) tail -= bins.size
        var i = kept
        while (i < size) {
            val stop = minOf(size, i + bins.size - tail)
            while (i < stop) {
                val bin = levelIndex[levelAt(i++)] ?: -1
                bins[tail++] = bin
                if (bin >= 0) next[bin]++
            }
            tail = 0
        }
        start = firstId
        end = nextEnd
        // Published arrays are immutable, including when Compose reads an older snapshot.
        if (!counts.contentEquals(next)) counts = next
        return counts
    }
}
