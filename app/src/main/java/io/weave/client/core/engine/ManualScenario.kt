package io.weave.client.core.engine

/** Uses an existing batch of health checks; never runs a probe or changes an exit. */
internal enum class ManualScenario(val caption: String) {
    AI("AI"), GAMING("游戏"), VIDEO("视频"), DOWNLOAD("下载"), DEVELOPMENT("远程开发");

    fun candidate(rows: List<NodeHealthSnapshot>, knownNames: Set<String>): NodeHealthSnapshot? {
        // Ordinary health checks do not measure throughput or service accessibility.
        if (this == VIDEO || this == DOWNLOAD) return null
        val measured = rows.asSequence().filter {
            it.name in knownNames && it.samples >= 2 && it.successfulSamples in 2..it.samples &&
                (it.latencyMs ?: 0) > 0 && (it.p95LatencyMs ?: 0) > 0 && it.packetLossPercent in 0..100 &&
                (this != GAMING || (it.jitterMs ?: -1) >= 0)
        }
        return measured.minWithOrNull(compareByDescending<NodeHealthSnapshot> { it.successfulSamples.toDouble() / it.samples }
            .thenBy { when (this) { GAMING -> it.jitterMs; DEVELOPMENT -> it.latencyMs; else -> it.p95LatencyMs } }
            .thenBy { it.p95LatencyMs }.thenBy { it.name })
    }

    companion object { const val FRESH_MS = 15 * 60_000L }
}
