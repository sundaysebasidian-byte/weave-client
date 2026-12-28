package io.weave.client.ui

import io.weave.client.core.diagnostics.EvidenceAxis
import io.weave.client.core.diagnostics.TrafficCount
import io.weave.client.core.diagnostics.TrafficDay
import io.weave.client.core.diagnostics.TrafficKey
import io.weave.client.core.engine.NodeHealthSnapshot
import io.weave.client.domain.ProxyNode
import io.weave.client.domain.Subscription
import io.weave.client.domain.SubscriptionQuota
import io.weave.client.subscription.QuotaCycle
import io.weave.client.subscription.nodeMultiplier
import java.time.ZonedDateTime
import org.junit.Assert.*
import org.junit.Test

class B198PresentationContinuationTest {
    @Test fun incompleteCountersHaveNoExactRemainingBalanceOrForecast() {
        val now = 1_000_000_000_000L
        val quota = SubscriptionQuota(95, 100, now + 3600_000L, incompleteCounters = true)
        val row = Subscription("p", "Demo", 1, quota = quota)
        assertNull(row.remainingBytes)
        assertFalse(PlanState.LOW.matches(row, now))
        assertEquals(SubscriptionExpiryStatus.EXPIRING_SOON, subscriptionExpiryStatus(quota.expireAtMillis, now))
        val clock = ZonedDateTime.parse("2026-12-20T12:00:00Z")
        assertNull(QuotaCycle.forecast(1, quota, clock)!!.daysRemaining)
        val full = row.copy(quota = quota.copy(incompleteCounters = false))
        assertEquals(5L, full.remainingBytes)
        assertTrue(PlanState.LOW.matches(full, now))
        assertNotNull(QuotaCycle.forecast(1, full.quota, clock)!!.daysRemaining)
    }

    @Test fun largeRemainingBalanceSortIsStableAndUnknownLast() {
        val rows = listOf(
            Subscription("unknown", "Unknown", 1, quota = SubscriptionQuota(95,100,null,true)),
            Subscription("max", "Max",1,quota=SubscriptionQuota(0,Long.MAX_VALUE,null)),
            Subscription("zero", "Zero",1,quota=SubscriptionQuota(101,100,null)),
            Subscription("tie", "Tie",1,quota=SubscriptionQuota(100,100,null)),
            Subscription("none", "None",1),
        )
        val actual = projectSubscriptions(rows,"",SubscriptionSourceFilter.ALL,PlanOptions(order=PlanOrder.REMAINING)){}.rows
        assertEquals(listOf("zero","tie","max","unknown","none"),actual.map { it.id })
    }

    @Test fun trafficRankPreservesSaturationAndTies() {
        val a=TrafficDay(1,TrafficKey(EvidenceAxis.NODE,"a"),TrafficCount(Long.MAX_VALUE,1,Long.MAX_VALUE))
        val b=TrafficDay(2,TrafficKey(EvidenceAxis.NODE,"b"),TrafficCount(Long.MAX_VALUE,1,Long.MAX_VALUE))
        assertEquals(listOf("a" to TrafficCount(Long.MAX_VALUE,2,Long.MAX_VALUE),
            "b" to b.count),rankTraffic(listOf(b,a,a)))
    }

    @Test fun multiplierMatcherPreservesBoundariesAndConflictSemantics() {
        assertEquals(1.5,nodeMultiplier("🇯🇵 Tokyo 1.5×")!!,0.0)
        assertEquals(1.0,nodeMultiplier("x1 and 1倍")!!,0.0)
        assertNull(nodeMultiplier("x1 and x2"))
        assertNull(nodeMultiplier("AB1.5x"))
        assertNull(nodeMultiplier("1.23456x"))
    }

    @Test fun metricOrderKeepsStableEqualAndMissingLastAcrossSignedBoundary() {
        val names=listOf("max","none","first","minimum","second")
        val rows=names.map { ProxyNode(it,it,"","p","ss",null) }
        val h=NodeHealthIndex(listOf(
            NodeHealthSnapshot("max","ss",Int.MAX_VALUE),NodeHealthSnapshot("first","ss",5),
            NodeHealthSnapshot("minimum","ss",Int.MIN_VALUE),NodeHealthSnapshot("second","ss",5),
        ))
        val ranked=NodeFilter(order=NodeOrder.LATENCY).project(rows,h,true){}
        assertEquals(listOf("minimum","first","second","max","none"),ranked.map{it.id})
    }

    @Test fun comparisonResolvesCurrentProviderMetadataAndDropsUnavailableIds() {
        val a=ProxyNode("a","Node A","","p","ss",null)
        val b=ProxyNode("b","Node B","","p","ss",null)
        val fresh=a.copy(alias="Renamed")
        assertEquals(listOf(fresh,b),currentComparisonNodes("p",listOf(b,fresh),listOf("a","b")))
        assertEquals(listOf(b),currentComparisonNodes("p",listOf(a.copy(hidden=true),b),listOf("a","b")))
        assertEquals(listOf(b),currentComparisonNodes("p",listOf(a.copy(subscriptionId="other"),b),listOf("a","b")))
        assertTrue(currentComparisonNodes("p",emptyList(),listOf("a")).isEmpty())
    }
}
