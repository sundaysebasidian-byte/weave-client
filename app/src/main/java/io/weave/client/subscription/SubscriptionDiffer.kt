package io.weave.client.subscription

data class SubscriptionDiff(
    val added: Int,
    val removed: Int,
    val unchanged: Int,
    val possibleDuplicates: Int,
) {
    fun summary(): String = buildString {
        append("新增 $added · 移除 $removed · 保留 $unchanged")
        if (possibleDuplicates > 0) {
            append(" · $possibleDuplicates 个同名同协议节点未自动删除")
        }
    }
}

object SubscriptionDiffer {
    fun compare(
        previous: List<StoredNode>,
        candidate: List<ParsedNode>,
    ): SubscriptionDiff {
        if (candidate.isEmpty()) return SubscriptionDiff(0, previous.size, 0, 0)
        // Unchanged in order, append-only and tail removal need no per-node occurrence counters.
        // Test the raw prefix first; normalized or reordered data still uses the general path.
        val overlap = minOf(previous.size, candidate.size)
        var index = 0
        val indexed = previous is RandomAccess && candidate is RandomAccess
        while (indexed && index < overlap) {
            val a = previous[index]
            val b = candidate[index]
            if (a.name != b.name || a.protocol != b.protocol) break
            index++
        }
        if (index == overlap) {
            val seen = HashMap<String, MutableSet<String>>()
            var duplicates = 0
            for (node in candidate) {
                val names = seen.getOrPut(node.protocol.trim().lowercase()) { HashSet() }
                if (!names.add(node.name.trim())) duplicates++
            }
            return SubscriptionDiff(candidate.size - overlap, previous.size - overlap, overlap, duplicates)
        }
        val counts = HashMap<String, MutableMap<String, Count>>()
        var possibleDuplicates = 0
        for (node in candidate) {
            val names = counts.getOrPut(node.protocol.trim().lowercase()) { HashMap() }
            val count = names.getOrPut(node.name.trim()) { Count() }
            if (count.remaining++ > 0) possibleDuplicates++
        }
        var unchanged = 0
        for (node in previous) {
            val names = counts[node.protocol.trim().lowercase()] ?: continue
            val count = names[node.name.trim()] ?: continue
            if (count.remaining > 0) {
                count.remaining--
                unchanged++
                if (unchanged == candidate.size) break
            }
        }
        return SubscriptionDiff(
            added = candidate.size - unchanged,
            removed = previous.size - unchanged,
            unchanged = unchanged,
            possibleDuplicates = possibleDuplicates,
        )
    }

    private class Count(var remaining: Int = 0)

}
