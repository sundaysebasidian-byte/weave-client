package io.weave.client.ui

/**
 * Consecutive log IDs let the legend count only rows that arrived since its last composition.
 * The ring holds severity indices, never messages. A skipped frame or older snapshot can replace
 * the whole window; published counts must not change under an earlier composition.
 */
internal class LogLevelWindow(levels: List<String>, capacity: Int) {
    private val knownLevels = levels.toTypedArray()
    private val bins = IntArray(capacity)
    private var counts = IntArray(levels.size)
    private var start = 0L
    private var end = 0L

    inline fun read(firstId: Long, size: Int, levelAt: (Int) -> String): IntArray = synchronized(this) {
        require(size in 0..bins.size && firstId in 0..Long.MAX_VALUE - size)
        val nextEnd = firstId + size
        if (firstId == start && nextEnd == end) return counts
        val overlaps = firstId >= start && firstId < end && nextEnd >= end
        val next = if (overlaps) counts.copyOf() else IntArray(counts.size)
        if (overlaps) {
            var head = (start % bins.size).toInt()
            repeat((firstId - start).toInt()) {
                val old = bins[head]
                if (old >= 0) next[old]--
                if (++head == bins.size) head = 0
            }
        }
        val from = if (overlaps) end else firstId
        var i = (from - firstId).toInt()
        var tail = if (i < size) (from % bins.size).toInt() else 0
        while (i < size) {
            val stop = minOf(size, i + bins.size - tail)
            while (i < stop) {
                val level = knownLevels.indexOf(levelAt(i++))
                bins[tail++] = level
                if (level >= 0) next[level]++
            }
            tail = 0
        }
        start = firstId
        end = nextEnd
        if (!next.contentEquals(counts)) counts = next
        return counts
    }
}
