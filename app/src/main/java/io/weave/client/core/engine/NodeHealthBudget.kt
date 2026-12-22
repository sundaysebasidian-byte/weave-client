package io.weave.client.core.engine

/**
 * How long one speed test may take. The core probes a group ten nodes at a time and answers only
 * when the whole group is done, so a fixed limit always fails for a large subscription with a few
 * dozen unreachable nodes.
 */
internal object NodeHealthBudget {
    const val MAX_ROUNDS = 3
    const val ROUND_GAP_MS = 250L

    /** The client process outwaits the longest test the engine can run. */
    const val CLIENT_TIMEOUT_MS = 150_000L

    private const val CORE_CONCURRENCY = 10
    private const val MARGIN_MS = 3_000L
    private const val MAX_ROUND_MS = 120_000L

    /** Rounds are repeated only while the user is not kept waiting much longer than before. */
    private const val REPEAT_WINDOW_MS = 24_000L

    /** Every node may use its whole probe timeout. */
    fun roundTimeoutMs(nodeCount: Int, probeTimeoutMs: Int = 5_000): Long {
        val batches = (nodeCount.coerceAtLeast(1) + CORE_CONCURRENCY - 1) / CORE_CONCURRENCY
        return (batches.toLong() * probeTimeoutMs + MARGIN_MS).coerceIn(8_000L, MAX_ROUND_MS)
    }

    fun shouldRepeat(completedRounds: Int, elapsedMs: Long, lastRoundMs: Long): Boolean =
        completedRounds < MAX_ROUNDS && elapsedMs + ROUND_GAP_MS + lastRoundMs <= REPEAT_WINDOW_MS

    /** Upper bound for the whole test, used to keep [CLIENT_TIMEOUT_MS] honest. */
    val longestTestMs: Long get() = REPEAT_WINDOW_MS + MAX_ROUND_MS
}
