package io.weave.client.core.diagnostics

import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Test

class TrafficSamplingParityTest {
    @Test fun mixedRoutesRulesDuplicatesAndCounterResetsAgreeWithIndependentReference() {
        val random = Random(7419)
        var previous: Map<String, ObservedCounter> = emptyMap()
        val sampler = TrafficCounter()
        val lastUp = LongArray(90)
        val lastDown = LongArray(90)
        repeat(300) { tick ->
            val rows = List(110) {
                val id = random.nextInt(90)
                if (random.nextInt(40) == 0) lastUp[id] = 0
                lastUp[id] += random.nextInt(9)
                lastDown[id] += random.nextInt(8)
                ObservedCounter("$id", "start-${tick / 25}", EvidenceRoute.entries[id % 3],
                    EvidenceRule.entries[id % 9], lastUp[id], lastDown[id])
            }
            val current = rows.associateBy { it.id }
            val expected = mutableMapOf<TrafficKey, TrafficCount>()
            if (tick != 0) for ((id, row) in current) {
                val old = previous[id]
                val change = when {
                    old == null -> TrafficCount(appearances = 1)
                    old.lifetime != row.lifetime || old.up > row.up || old.down > row.down -> continue
                    old.up == row.up && old.down == row.down -> continue
                    else -> TrafficCount(row.up - old.up, row.down - old.down)
                }
                for (key in listOf(TrafficKey(EvidenceAxis.ROUTE, row.route.name), TrafficKey(EvidenceAxis.RULE, row.rule.name)))
                    expected[key] = (expected[key] ?: TrafficCount()) + change
            }
            assertEquals("poll $tick", expected, sampler.sample(rows, tick * 2_000L))
            previous = current
        }
    }

    @Test fun aBusyPollSaturatesEachAxisIndependently() {
        val sampler = TrafficCounter()
        val a = ObservedCounter("a", "start", EvidenceRoute.DIRECT, EvidenceRule.DOMAIN, 0, 0)
        val b = a.copy(id = "b", rule = EvidenceRule.IP)
        sampler.sample(listOf(a, b), 0L)
        val totals = sampler.sample(listOf(a.copy(up = Long.MAX_VALUE, down = 11),
            b.copy(up = 21, down = Long.MAX_VALUE)), 2000L)
        assertEquals(TrafficCount(Long.MAX_VALUE, Long.MAX_VALUE), totals[TrafficKey(EvidenceAxis.ROUTE, "DIRECT")])
        assertEquals(TrafficCount(21, Long.MAX_VALUE), totals[TrafficKey(EvidenceAxis.RULE, "IP")])
        assertEquals(TrafficCount(Long.MAX_VALUE, 11), totals[TrafficKey(EvidenceAxis.RULE, "DOMAIN")])
    }
}
