package io.weave.client.core.engine

/** Uses an existing batch of health checks; never runs a probe or changes an exit. */
internal enum class ManualScenario(val caption: String) {
    AI("AI"), GAMING("游戏"), VIDEO("视频"), DOWNLOAD("下载"), DEVELOPMENT("远程开发");

    fun candidate(rows: List<NodeHealthSnapshot>, knownNames: Set<String>): NodeHealthSnapshot? =
        shortlist(rows, knownNames).firstOrNull()

    fun shortlist(rows: List<NodeHealthSnapshot>, knownNames: Set<String>): List<NodeHealthSnapshot> {
        // Ordinary health checks do not measure throughput or service accessibility.
        if (this == VIDEO || this == DOWNLOAD) return emptyList()
        val measured = rows.asSequence().filter {
            it.name in knownNames && it.samples >= 2 && it.successfulSamples in 2..it.samples &&
                (it.latencyMs ?: 0) > 0 && (it.p95LatencyMs ?: 0) > 0 && it.packetLossPercent in 0..100 &&
                (this != GAMING || (it.jitterMs ?: -1) >= 0)
        }
        val order = compareByDescending<NodeHealthSnapshot> { it.successfulSamples.toDouble() / it.samples }
            .thenBy { when (this) { GAMING -> it.jitterMs; DEVELOPMENT -> it.latencyMs; else -> it.p95LatencyMs } }
            .thenBy { it.p95LatencyMs }.thenBy { it.name }
        val limit = if (this == AI) 3 else 1
        val best = ArrayList<NodeHealthSnapshot>(limit)
        for (sample in measured) {
            if (best.size == limit && order.compare(sample, best.last()) >= 0) continue
            if (best.any { it.name == sample.name }) continue
            val index = best.indexOfFirst { order.compare(sample, it) < 0 }
            best.add(if (index < 0) best.size else index, sample)
            if (best.size > limit) best.removeAt(limit)
        }
        return best
    }

    companion object { const val FRESH_MS = 15 * 60_000L }
}
