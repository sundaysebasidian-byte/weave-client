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
        val counts = HashMap<String, MutableMap<String, Any>>()
        var possibleDuplicates = 0
        for (node in candidate) {
            val names = counts.getOrPut(node.protocol.trim().lowercase()) { HashMap() }
            val name = node.name.trim()
            when (val existing = names.putIfAbsent(name, Single)) {
                null -> Unit
                Single -> { names[name] = Count(2); possibleDuplicates++ }
                else -> { (existing as Count).remaining++; possibleDuplicates++ }
            }
        }
        var unchanged = 0
        for (node in previous.numberedAs(candidate)) {
            val names = counts[node.protocol.trim().lowercase()] ?: continue
            val name = node.name.trim()
            val bucket = names[name] ?: continue
            if (bucket === Single) {
                names.remove(name)
            } else {
                val count = bucket as Count
                if (count.remaining == 0) continue
                count.remaining--
            }
            unchanged++
            if (unchanged == candidate.size) break
        }
        return SubscriptionDiff(
            added = candidate.size - unchanged,
            removed = previous.size - unchanged,
            unchanged = unchanged,
            possibleDuplicates = possibleDuplicates,
        )
    }

    // Most canonical provider node names are unique. Only repeated keys need mutable counts.
    private object Single
    private class Count(var remaining: Int)

}
