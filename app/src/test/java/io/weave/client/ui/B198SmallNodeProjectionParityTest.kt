package io.weave.client.ui

import io.weave.client.core.engine.NodeHealthSnapshot
import io.weave.client.domain.ProxyNode
import java.util.concurrent.CancellationException
import org.junit.Test

class B198SmallNodeProjectionParityTest {
    @Test fun preservesV9OutputIdentityAndEveryCancellationPoll() {
        var comparisons = 0
        var cancellations = 0
        for (n in listOf(0, 1, 2, 12, 48, 257)) {
            val nodes = List(n) { i ->
                ProxyNode("id$i", if (i > 0 && i % 9 == 0) "node0" else "node$i",
                    "", "provider", if (i == 0) "ss" else "tuic", null)
            }
            val snapshots = nodes.mapIndexed { i, row ->
                NodeHealthSnapshot(row.name, row.protocol,
                    listOf(null, Int.MIN_VALUE, 0, Int.MAX_VALUE, 5)[i % 5],
                    jitterMs = listOf(0, null, Int.MAX_VALUE, Int.MIN_VALUE, 5)[i % 5],
                    p95LatencyMs = listOf(Int.MAX_VALUE, Int.MIN_VALUE, null, 5, 0)[i % 5])
            }
            val health = NodeHealthIndex(snapshots)
            for (order in NodeOrder.entries) for (probe in ProbeFilter.entries)
                for (checked in listOf(false, true)) for (protocol in listOf(null, "ss", "tuic", "absent")) {
                    val old = PriorB198NodeFilter(order, probe, protocol = protocol)
                    val current = NodeFilter(order, probe, protocol = protocol)
                    var oldCalls = 0
                    var newCalls = 0
                    val a = old.project(nodes, health, checked) { oldCalls++ }
                    val b = current.project(nodes, health, checked) { newCalls++ }
                    check(a == b && a.indices.all { a[it] === b[it] })
                    check(oldCalls == newCalls)
                    comparisons++
                    for (stop in 1..oldCalls) {
                        val sentinel = CancellationException("poll-$stop")
                        fun verify(run: (() -> Unit) -> List<ProxyNode>) {
                            var calls = 0
                            try {
                                run { if (++calls == stop) throw sentinel }
                                error("cancellation lost")
                            } catch (caught: CancellationException) {
                                check(caught === sentinel && calls == stop)
                            }
                        }
                        verify { old.project(nodes, health, checked, it) }
                        verify { current.project(nodes, health, checked, it) }
                        cancellations++
                    }
                }
        }
        check(comparisons == 6 * 5 * 5 * 2 * 4)
        check(cancellations > comparisons)
        println("B198-NODE-PARITY comparisons=$comparisons cancellationPolls=$cancellations")
    }
}
