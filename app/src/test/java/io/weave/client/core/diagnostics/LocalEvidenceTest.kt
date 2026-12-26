package io.weave.client.core.diagnostics

import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

class LocalEvidenceTest {
    private val local = AndroidLinkEvidence.Available(false, true, true, null, 2)
    private val direct = TrafficKey(EvidenceAxis.ROUTE, EvidenceRoute.DIRECT.name)
    private val domain = TrafficKey(EvidenceAxis.RULE, EvidenceRule.DOMAIN.name)
    private val token = TrafficConsent(UUID.randomUUID(), 7)
    private fun counter(up: Long=20, down: Long=10, lifetime: String="fixture-start", id: String="sensitive-connection") =
        ObservedCounter(id, lifetime, EvidenceRoute.DIRECT, EvidenceRule.DOMAIN, up, down)

    @Test fun importedAndNativeRuleTypesAgreeWithoutInterpretingPayloads() {
        val pairs = mapOf(
            EvidenceRule.IP to listOf("IP-SUFFIX", "IpSuffix", "SRC-IP-SUFFIX", "SrcIpSuffix", "SRC-GEOIP", "SrcGeoIP", "SRC-IP-ASN", "SrcIPASN"),
            EvidenceRule.NETWORK to listOf("IN-USER", "InUser"),
            EvidenceRule.MATCH to listOf("FINAL", "Final", "Match"),
            EvidenceRule.UNKNOWN to listOf("IN-USER,alice", "DomainSuffix private.invalid", ""),
        )
        for ((expected, names) in pairs) for (name in names) assertEquals(name, expected, evidenceRule(name))
    }

    @Test fun absenceDeniedUnvalidatedAndHandoverAreDifferentObservations() {
        assertEquals(AndroidLinkEvidence.NoDefault, readDefaultLinkSnapshot<String>({ null }) { error("must not read") })
        assertEquals(AndroidLinkEvidence.Unavailable, readDefaultLinkSnapshot<String>({ throw SecurityException() }) { local })
        assertEquals(local, readDefaultLinkSnapshot({ "current" }) { local })
        var generation = 0
        assertEquals(AndroidLinkEvidence.Unavailable, readDefaultLinkSnapshot({ generation++ }) { local })
        assertEquals(AndroidLinkEvidence.Unavailable, readDefaultLinkSnapshot({ "current" }) { null })
    }

    @Test fun foregroundCountsOnlyObservedDeltasOncePerAxis() {
        val sampling = TrafficCounter()
        assertTrue(sampling.sample(listOf(counter()), 10).isEmpty())
        val observed = sampling.sample(listOf(counter(35, 12)), 110)
        assertEquals(TrafficCount(15, 2), observed[direct])
        assertEquals(observed[direct], observed[domain])
        assertTrue(sampling.sample(listOf(counter(35, 12)), 210).isEmpty())
        val merged = TrafficHistory(token, observed.map { (key, bytes) -> TrafficDay(90,key,bytes) })
        assertEquals(TrafficCount(15,2), merged.totals().getValue(90))
    }

    @Test fun idReuseZeroCounterGapAndNewRowsNeverImplyHistoricBytesOrUniqueDenials() {
        val sampling = TrafficCounter()
        sampling.sample(listOf(counter()), 0)
        assertTrue(sampling.sample(listOf(counter(lifetime="next",up=100)), 100).isEmpty())
        assertTrue(sampling.sample(listOf(counter(lifetime="next",up=0)), 200).isEmpty())
        assertTrue(sampling.sample(listOf(counter(lifetime="next",up=999)), 10_000).isEmpty())
        val added = counter(4444,5555,id="fresh").copy(route=EvidenceRoute.REJECT)
        val next = sampling.sample(listOf(added),10_010)
        assertEquals(TrafficCount(0,0,1),next[TrafficKey(EvidenceAxis.ROUTE,"REJECT")])
        assertTrue(sampling.sample(listOf(added),10_020).isEmpty())
        sampling.reset()
        assertTrue(sampling.sample(listOf(added),10_030).isEmpty())
    }

    @Test fun unknownHopsAndRawRuleNamesStayUnknown() {
        assertEquals(EvidenceRoute.UNKNOWN,evidenceRoute("a-node.fixture.test"))
        assertEquals(EvidenceRoute.UNKNOWN,evidenceRoute(null))
        assertEquals(EvidenceRoute.REJECT,evidenceRoute("REJECT-DROP"))
        assertEquals(EvidenceRule.UNKNOWN,evidenceRule("DomainSuffix private.invalid"))
        assertEquals(EvidenceRule.DOMAIN,evidenceRule("DomainSuffix"))
    }

    @Test fun capStoredDatesAndIgnoreUnknownOrBadCounters() {
        val kept = TrafficHistoryCodec.retain(TrafficHistory(token, listOf(
            TrafficDay(93,direct,TrafficCount(1,2)),
            TrafficDay(94,direct,TrafficCount(3,4)),
            TrafficDay(100,direct,TrafficCount(5,6)),
            TrafficDay(101,direct,TrafficCount(9,0)),
            TrafficDay(100,TrafficKey(EvidenceAxis.ROUTE,"a-node.fixture.test"),TrafficCount(99,0)),
            TrafficDay(100,domain,TrafficCount(-1,0)),
        )),100)
        assertEquals(listOf(100L,94L),kept.days.map { it.epochDay })
        val raw = requireNotNull(TrafficHistoryCodec.encode(kept))
        assertEquals(kept,TrafficHistoryCodec.decode(raw))
        assertNull(TrafficHistoryCodec.decode("x".repeat(TrafficHistoryCodec.BYTE_CAP+1)).consent)
        assertFalse(raw.contains("fixture"))
        assertNull(TrafficHistoryCodec.encode(TrafficHistory(null,kept.days)))
    }

    @Test fun decodeRejectsUnknownKeysAndNegativeCountersBeforePresentation() {
        val raw = buildString {
            append(token.token).append("|7\n")
            append("100|ROUTE|DIRECT|1|2|3\n")
            append("100|ROUTE|NOT_A_ROUTE|9|9|9\n")
            append("100|RULE|DOMAIN|-1|0|1\n")
            append("100|RULE|DOMAIN|0|0|-1\n")
        }
        val decoded = TrafficHistoryCodec.decode(raw)
        assertEquals(1, decoded.days.size)
        assertEquals(direct, decoded.days.single().key)
        assertEquals(TrafficCount(1, 2, 3), decoded.days.single().count)
    }

    @Test fun decodeRejectsEpochsOutsideLocalDateRangeBeforeShare() {
        val raw = buildString {
            append(token.token).append("|7\n")
            append("${Long.MAX_VALUE}|ROUTE|DIRECT|1|2|1\n")
            append("${Long.MIN_VALUE}|ROUTE|DIRECT|3|4|1\n")
        }
        val decoded = TrafficHistoryCodec.decode(raw)
        assertTrue(decoded.days.isEmpty())
        // Invalid epochs must not make the share/export path throw.
        assertEquals("Weave foreground sample totals\n", TrafficHistoryCodec.share(decoded))
    }

    @Test fun copiedSummaryIsNumbersAndDatesOnly() {
        val raw = TrafficHistoryCodec.share(TrafficHistory(token, listOf(
            TrafficDay(0,direct,TrafficCount(1,2,3)),
            TrafficDay(0,TrafficKey(EvidenceAxis.RULE,"private.fixture.test"),TrafficCount(99,0)),
        )))
        assertEquals("Weave foreground sample totals\n1970-01-01 up=1 down=2 observed_rows=3\n", raw)
    }

    @Test fun samplingConsumesEachSnapshotOnceWithoutLosingLastDuplicateOrIdleRows() {
        val sampling = TrafficCounter()
        val base = List(500) { counter(4, 5, id = "row-$it") }
        fun stream(rows: List<ObservedCounter>) = rows.asSequence().constrainOnce().asIterable()
        sampling.sample(stream(base), 1)
        val changed = base + counter(8, 6, id = "row-3") + counter(90, 50, id = "")
        assertEquals(mapOf(direct to TrafficCount(4, 1), domain to TrafficCount(4, 1)),
            sampling.sample(stream(changed), 100))
        assertTrue(sampling.sample(stream(changed), 101).isEmpty())
    }

    @Test fun totalsPreserveDayOrderAndSaturateWithoutCountingRuleRowsTwice() {
        val rows = listOf(TrafficDay(100, domain, TrafficCount(300)), TrafficDay(99, direct, TrafficCount(4)),
            TrafficDay(100, direct, TrafficCount(Long.MAX_VALUE, 1)), TrafficDay(100,
                TrafficKey(EvidenceAxis.ROUTE, "REJECT"), TrafficCount(7, 8)))
        val totals = TrafficHistory(token, rows).totals()
        assertEquals(listOf(99L, 100L), totals.keys.toList())
        assertEquals(TrafficCount(Long.MAX_VALUE, 9), totals[100L])
    }
    @Test fun boundedEvidenceReadHandlesGrowthExactLimitAndShortReads() {
        fun read(value: String, cap: Int, length: Long) =
            readEvidenceText(value.byteInputStream(), cap, length)
        assertEquals("猫a", read("猫a", 4, 4))
        assertEquals("猫a", read("猫a", 4, 0))
        assertEquals("", read("猫ab", 4, 1))
        assertEquals("", read("", 0, 0))
        val bytes = "hello".byteInputStream()
        val stream = object : java.io.FilterInputStream(bytes) {
            override fun read(b: ByteArray, off: Int, len: Int): Int = 0
        }
        assertEquals("hello", readEvidenceText(stream, 5, 3))
    }


    @Test fun manyCounterDeltasSaturatePerAxisAndKeepNewAppearanceSeparate() {
        val sampler = TrafficCounter()
        val first = counter(up = 0, down = 0, id = "a").copy(node = "node-a")
        val second = counter(up = 0, down = 0, id = "b").copy(node = "node-b")
        assertTrue(sampler.sample(listOf(first, second), 1).isEmpty())
        val latest = sampler.sample(listOf(first.copy(up = Long.MAX_VALUE, down = 4),
            second.copy(up = 1, down = Long.MAX_VALUE, node = "new-node"),
            counter(up = Long.MAX_VALUE, down = Long.MAX_VALUE, id = "new")), 100)
        assertEquals(TrafficCount(Long.MAX_VALUE, Long.MAX_VALUE, 1), latest[direct])
        assertEquals(latest[direct], latest[domain])
        assertEquals(TrafficCount(Long.MAX_VALUE, 4), latest[TrafficKey(EvidenceAxis.NODE, "node-a")])
        assertNull(latest[TrafficKey(EvidenceAxis.NODE, "new-node")])
        assertEquals(listOf(direct, domain, TrafficKey(EvidenceAxis.NODE, "node-a")), latest.keys.toList())
    }
}
