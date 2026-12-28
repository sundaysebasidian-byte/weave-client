package io.weave.client.core.quality

import io.weave.client.core.diagnostics.DownloadMeasurement
import io.weave.client.core.engine.ManualScenario
import io.weave.client.domain.ProxyNode
import io.weave.client.domain.Subscription
import kotlin.random.Random
import org.junit.Test

class B198ThroughputFoldParityTest {
    private fun bothRecord(node: ProxyNode, transport: ProbeTransport, m: DownloadMeasurement) {
        PriorB198ThroughputSamples.record(node, transport, m)
        ThroughputSamples.record(node, transport, m)
    }

    private fun parity(sub: Subscription, nodes: List<ProxyNode>, transport: ProbeTransport,
                       scenario: ManualScenario, now: Long): ThroughputSamples.Choice? {
        val a = PriorB198ThroughputSamples.choose(sub, nodes, transport, scenario, now)
        val b = ThroughputSamples.choose(sub, nodes, transport, scenario, now)
        if (a == null) check(b == null) else {
            check(b != null && a.node === b.node && a.mbps.toRawBits() == b.mbps.toRawBits() &&
                a.count == b.count && a.expires == b.expires)
        }
        return b
    }

    @Test fun originalOrderExpiryAverageMinimumAndIsolation() {
        var count = 0
        var actualWinners = 0
        val rng = Random(198)
        for (seed in 0 until 96) {
            val provider = Subscription("b198-fold-$seed", "fixture", 70, updatedAtMillis = 10L)
            // Use exactly the public selection path to age out ordinary previous fixtures.
            parity(provider, emptyList(), ProbeTransport.WIFI, ManualScenario.VIDEO, 1_000_000_000_000L)
            val nodes = List(70) { i -> ProxyNode("id$i", "Node $i", "", provider.id, "ss", null) }
            for (i in nodes.indices) {
                // Some providers exceed the real 64-key retention cap; preserve eviction and ties.
                if (seed % 4 != 0 && i % (1 + seed % 4) != 0) continue
                val row = nodes[i]
                repeat(1 + (i + seed) % 6) { j ->
                    val bytes = when ((i + j + seed) % 5) {
                        0 -> Long.MAX_VALUE
                        1 -> 1L
                        else -> rng.nextLong(1L, 40_000_000L)
                    }
                    val elapsed = rng.nextLong(1L, 40_000_001L)
                    val headers = if ((i + j) % 7 == 0) elapsed else rng.nextLong(0L, elapsed)
                    bothRecord(row, if ((i + j) % 9 == 0) ProbeTransport.MOBILE else ProbeTransport.WIFI,
                        DownloadMeasurement(bytes, elapsed, headers, 10L + (j * 3L)))
                }
                // The ALL record transport must not enter either store.
                bothRecord(row, ProbeTransport.ALL, DownloadMeasurement(1L, 1L, 0L, 25L))
            }
            val sameId = nodes[0].copy(name = "Duplicate alias")
            val other = nodes[0].copy(subscriptionId = "unrelated-provider")
            val ordered = listOf(other, sameId) + nodes.shuffled(rng)
            // Increasing now values exercise expiry without resurrecting pruned entries.
            for (now in listOf(10L, 25L, ManualScenario.FRESH_MS + 10L, ManualScenario.FRESH_MS + 100L))
                for (updated in listOf(null, 10L, 15L, 30L))
                    for (transport in listOf(ProbeTransport.WIFI, ProbeTransport.MOBILE, ProbeTransport.ALL))
                        for (scenario in listOf(ManualScenario.VIDEO, ManualScenario.DOWNLOAD, ManualScenario.AI)) {
                            val result = parity(provider.copy(updatedAtMillis = updated), ordered, transport, scenario, now)
                            if (result != null) actualWinners++
                            count++
                        }
        }
        // Independent direct known tie. Equal rate both routes; preserve first in actual input.
        val sub = Subscription("b198-fold-tie", "fixture", 2, updatedAtMillis = 10L)
        parity(sub, emptyList(), ProbeTransport.WIFI, ManualScenario.VIDEO, 1_000_000_000_000L)
        val a = ProxyNode("a", "A", "", sub.id, "ss", null)
        val b = ProxyNode("b", "B", "", sub.id, "ss", null)
        val first = DownloadMeasurement(2000L, 4000L, 2000L, 20L)
        val second = DownloadMeasurement(1000L, 4000L, 2000L, 21L)
        for (row in listOf(a, b)) { bothRecord(row, ProbeTransport.WIFI, first); bothRecord(row, ProbeTransport.WIFI, second) }
        for (scenario in listOf(ManualScenario.VIDEO, ManualScenario.DOWNLOAD)) {
            val result = parity(sub, listOf(b, a), ProbeTransport.WIFI, scenario, 21L)!!
            val expected = if (scenario == ManualScenario.VIDEO) second.bodyMegabitsPerSecond!!
                else (first.bodyMegabitsPerSecond!! + second.bodyMegabitsPerSecond!!) / 2.0
            check(result.node === b && result.mbps.toRawBits() == expected.toRawBits() &&
                result.count == 2 && result.expires == 20L + ManualScenario.FRESH_MS)
        }
        check(count == 96 * 4 * 4 * 3 * 3 && actualWinners > 0)
        println("B198-THROUGHPUT-PARITY comparisons=$count actualWinners=$actualWinners knownTies=2")
    }
}
