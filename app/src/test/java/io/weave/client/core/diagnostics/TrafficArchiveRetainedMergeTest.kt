package io.weave.client.core.diagnostics

import java.util.UUID
import org.junit.Assert.*
import org.junit.Test

class TrafficArchiveRetainedMergeTest {
    private val consent=TrafficConsent(UUID.fromString("12345678-1234-1234-1234-123456789abc"),30,true)
    private fun node(i:Int)=TrafficKey(EvidenceAxis.NODE,"00000000-0000-3000-8000-"+i.toString().padStart(12,'0'))
    private val route=TrafficKey(EvidenceAxis.ROUTE,"PROXY")
    @Test fun retainedHistoryKeepsExactOrderFreshRowsAndUnchangedKeyCountReferences() {
        val existing=listOf(TrafficDay(2,node(1),TrafficCount(2,3,4)),TrafficDay(2,route,TrafficCount(Long.MAX_VALUE,1,1)),
            TrafficDay(1,node(2),TrafficCount(4,5,6)),TrafficDay(1,node(1),TrafficCount(10,0,1)))
        val counts=linkedMapOf(node(1) to TrafficCount(3,1,1),route to TrafficCount(4,1,1),
            node(3) to TrafficCount(2,2,2),node(4) to TrafficCount(-1),TrafficKey(EvidenceAxis.NODE,"invalid") to TrafficCount(7))
        val actual=mergeTrafficDays(existing,2,counts,retainedUnique=true)
        val expected=mergeTrafficDays(existing,2,counts)
        assertEquals(expected,actual)
        for(i in existing.indices) {assertNotSame(existing[i],actual[i]);assertSame(existing[i].key,actual[i].key)}
        assertSame(existing[2].count,actual[2].count)
        assertSame(existing[3].count,actual[3].count)
        assertEquals(Long.MAX_VALUE,actual[1].count.up)
        assertEquals(5,actual.size)
    }

    @Test fun genericDuplicateInputContractRemainsFirstPositionLastCount() {
        val a=TrafficDay(2,node(1),TrafficCount(1))
        val b=TrafficDay(1,node(2),TrafficCount(2))
        val c=TrafficDay(2,node(1),TrafficCount(3))
        val merged=mergeTrafficDays(listOf(a,b,c),2,mapOf(node(1) to TrafficCount(10)))
        assertEquals(listOf(TrafficDay(2,a.key,TrafficCount(13)),b),merged)
        assertNotSame(b,merged[1])
        assertSame(a.key,merged[0].key)
    }

    @Test fun actualRetainDropsDuplicateCorruptAndExpiredRowsBeforeFastMerge() {
        val history=TrafficHistory(consent,listOf(TrafficDay(30,node(1),TrafficCount(7)),
            TrafficDay(30,node(1),TrafficCount(99)),TrafficDay(28,node(2),TrafficCount(3)),
            TrafficDay(0,node(3),TrafficCount(4)),TrafficDay(29,TrafficKey(EvidenceAxis.NODE,"bad"),TrafficCount(5))))
        val retained=TrafficHistoryCodec.retain(history,30)
        assertEquals(2,retained.days.size)
        val counts=linkedMapOf(node(1) to TrafficCount(4),node(5) to TrafficCount(2))
        val old=TrafficHistoryCodec.retain(retained.copy(days=mergeTrafficDays(retained.days,30,counts)),30)
        val new=TrafficHistoryCodec.retain(retained.copy(days=mergeTrafficDays(retained.days,30,counts,retainedUnique=true)),30)
        assertEquals(TrafficHistoryCodec.encode(old),TrafficHistoryCodec.encode(new))
    }
}
