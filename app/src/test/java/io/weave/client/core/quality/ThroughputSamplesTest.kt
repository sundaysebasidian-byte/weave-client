package io.weave.client.core.quality

import io.weave.client.core.diagnostics.CoreConnection
import io.weave.client.core.diagnostics.DownloadMeasurement
import io.weave.client.core.engine.ManualScenario
import io.weave.client.domain.ProxyNode
import io.weave.client.domain.Subscription
import org.junit.Assert.*
import org.junit.Test

class ThroughputSamplesTest {
    @Test fun requiresObservedFixedMemberAndFreshSamplesOnTheSameTransport() {
        val sub = Subscription("sample", "fixture", 1)
        val node = ProxyNode("a", "node", "", sub.id, "ss", null)
        val nodes = listOf(node)
        val row = CoreConnection("id", 9, "", "tcp", "speed.cloudflare.com:443", "Match",
            listOf("node.sample.a", "DEFAULT"), 0, 1, "")
        assertEquals(node, ThroughputSamples.identify(listOf(row), 9, nodes))
        assertNull(ThroughputSamples.identify(listOf(row, row), 9, nodes))
        assertNull(ThroughputSamples.identify(listOf(row), 8, nodes))
        assertNull(ThroughputSamples.identify(listOf(row.copy(chain = listOf("DEFAULT"))), 9, nodes))
        val real = node.copy(subscriptionId = "abcde123-4567")
        val auto = row.copy(chain = listOf("auto"), observedTerminal = "weave:abcde123:node")
        assertEquals(real, ThroughputSamples.identify(listOf(auto), 9, listOf(real)))
        assertNull(ThroughputSamples.identify(listOf(auto), 9, listOf(real, real.copy(id = "other"))))
        assertNull(ThroughputSamples.identify(listOf(row.copy(observedTerminal = "DIRECT")), 9, nodes))
        val first = DownloadMeasurement(1_000_000, 1_000_000_000, 0, 21)
        ThroughputSamples.record(node, ProbeTransport.WIFI, first)
        fun select(link: ProbeTransport, time: Long, scenario: ManualScenario = ManualScenario.VIDEO) =
            ThroughputSamples.choose(sub, nodes, link, scenario, time)
        assertNull(select(ProbeTransport.WIFI, 21))
        assertEquals(8.0, select(ProbeTransport.WIFI, 21, ManualScenario.DOWNLOAD)!!.mbps, 0.01)
        ThroughputSamples.record(node, ProbeTransport.WIFI, first.copy(bytes = 500_000, measuredAt = 22))
        assertEquals(4.0, select(ProbeTransport.WIFI, 22)!!.mbps, 0.01)
        assertNull(select(ProbeTransport.MOBILE, 22))
        assertNull(select(ProbeTransport.WIFI, 22 + ManualScenario.FRESH_MS))
    }
    @Test fun sparseRecommendationKeepsFirstEqualRateAndFreshUpdatedNetwork() {
        val sub=Subscription("b198-sparse","fixture",8192,updatedAtMillis=10)
        val rows=List(8192){i->ProxyNode("id$i","Node $i","",sub.id,"ss",null)}
        val a=rows[4000];val b=rows[300]
        for(node in listOf(a,b)) {
            ThroughputSamples.record(node,ProbeTransport.WIFI,DownloadMeasurement(2_000,4_000,2_000,20))
            ThroughputSamples.record(node,ProbeTransport.WIFI,DownloadMeasurement(2_000,4_000,2_000,21))
        }
        for(scenario in listOf(ManualScenario.VIDEO,ManualScenario.DOWNLOAD)) {
            val choice=ThroughputSamples.choose(sub,rows,ProbeTransport.WIFI,scenario,21)!!
            assertEquals(b,choice.node)
            assertEquals(2,choice.count)
            assertNull(ThroughputSamples.choose(sub.copy(updatedAtMillis=22),rows,ProbeTransport.WIFI,scenario,21))
            assertNull(ThroughputSamples.choose(sub,rows,ProbeTransport.MOBILE,scenario,21))
        }
    }
}
