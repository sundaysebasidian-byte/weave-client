package io.weave.client.ui
import io.weave.client.core.diagnostics.PriorConnection
internal class PriorSpeeds {
    private var previous = emptyMap<String, PriorConnection>()
    private var timestamp = 0L

    fun sample(rows: List<PriorConnection>, now: Long): List<PriorConnection> {
        val before = previous
        val elapsed = now - timestamp
        previous = rows.associateBy { it.id }
        timestamp = now
        if (elapsed !in 1..6_000 || before.isEmpty()) return rows
        return rows.map { row ->
            val old = before[row.id]
            if (old == null || old.uid != row.uid || row.startedAtInstant == null || row.startedAt != old.startedAt ||
                !old.hasMeasuredCounters || !row.hasMeasuredCounters ||
                row.uploadBytes < old.uploadBytes || row.downloadBytes < old.downloadBytes
            ) row else {
                val delta = saturatedSum(row.uploadBytes - old.uploadBytes, row.downloadBytes - old.downloadBytes)
                row.copy(bytesPerSecond = (delta * 1000.0 / elapsed).toLong())
            }
        }
    }
}
