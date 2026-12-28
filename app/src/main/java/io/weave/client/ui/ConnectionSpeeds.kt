package io.weave.client.ui

import io.weave.client.core.diagnostics.CoreConnection

/** A gap, a recycled socket or a counter reset is not a zero-speed sample. */
internal class ConnectionSpeeds {
    private var previous = emptyMap<String, CoreConnection>()
    private var timestamp = 0L

    fun sample(rows: List<CoreConnection>, now: Long): List<CoreConnection> {
        val before = previous
        val elapsed = now - timestamp
        // The previous snapshot is private; it is used only for keyed lookup and
        // isEmpty(), never for iteration. Match associateBy's capacity and last-ID wins.
        val size = rows.size
        val capacity = if (size < (1 shl 30)) ((size / 0.75F) + 1.0F).toInt().coerceAtLeast(16)
            else Int.MAX_VALUE
        previous = rows.associateByTo(HashMap<String, CoreConnection>(capacity)) { it.id }
        timestamp = now
        if (elapsed !in 1..6_000 || before.isEmpty()) return rows
        return rows.map { row ->
            val old = before[row.id]
            if (old == null || old.uid != row.uid || row.startedAtInstant == null || row.startedAt != old.startedAt ||
                !old.hasMeasuredCounters || !row.hasMeasuredCounters ||
                row.uploadBytes < old.uploadBytes || row.downloadBytes < old.downloadBytes
            ) row else {
                val delta = saturatedSum(row.uploadBytes - old.uploadBytes, row.downloadBytes - old.downloadBytes)
                row.withBytesPerSecond((delta * 1000.0 / elapsed).toLong())
            }
        }
    }
}
