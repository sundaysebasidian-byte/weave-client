package io.weave.client.ui

import io.weave.client.core.diagnostics.CoreConnection
import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.system.measureNanoTime

class SocketProjectionBenchmarkTest {
    // 0.8.23's per-owner row lists, with the same measured counters and total order.
    private fun priorGroups(rows: List<CoreConnection>): List<SocketGroup> {
        val owners = LinkedHashMap<Int?, MutableList<CoreConnection>>()
        for (row in rows) owners.getOrPut(row.uid.takeIf { it > 0 }) { ArrayList() }.add(row)
        return owners.map { (uid, sockets) ->
            var sent = 0L
            var received = 0L
            var measured = 0
            for (socket in sockets) {
                if (!socket.hasMeasuredCounters) continue
                sent = saturatedSum(sent, socket.uploadBytes)
                received = saturatedSum(received, socket.downloadBytes)
                measured++
            }
            SocketGroup(uid, null, sockets.size, measured, sent, received)
        }.sortedWith(compareByDescending<SocketGroup> { it.measured > 0 }
            .thenByDescending { saturatedSum(it.sent, it.received) }.thenByDescending { it.count })
    }

    @Test fun largeTableProjection() {
        val rows = List(4096) { i ->
            CoreConnection("flow-$i", 10000 + i % 64, "", "tcp", "example.com", "Match", listOf("DIRECT"),
                i.toLong(), i * 239L % 4096, "2026-01-01T00:00:00Z", true)
        }
        val options = SocketOptions(SocketOrder.TOTAL)
        val baseline = priorGroups(options.project(rows, "", emptyMap()) {})
        val measurements = listOf(mutableListOf<Long>(), mutableListOf<Long>())
        repeat(60) { pass ->
            for (version in if (pass % 2 == 0) listOf(0, 1) else listOf(1, 0)) {
                val groups: List<SocketGroup>
                val duration = measureNanoTime {
                    val sorted = options.project(rows, "", emptyMap()) {}
                    groups = if (version == 0) priorGroups(sorted) else groupSockets(sorted, emptyMap(), options.order) {}
                }
                assertEquals(baseline, groups)
                assertEquals(64, groups.size)
                assertEquals(rows.size, groups.sumOf { it.count })
                if (pass >= 20) measurements[version].add(duration)
            }
        }
        val medians = measurements.map { it.sorted()[20] }
        println("4096 connections / 64 UIDs, total sort and group median ns, prior and current = $medians")
    }
}
