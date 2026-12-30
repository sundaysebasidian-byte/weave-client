package io.weave.client.core.diagnostics
import org.junit.Test
import org.junit.Assert.*
import java.util.UUID
class TrafficHistoryDayBucketsTest {
    private val token=UUID(1,2)
    private fun expect(rows:List<TrafficDay>,consent:TrafficConsent,today:Long):List<TrafficDay> {
        var nodes=0
        return rows.asSequence().filter { it.epochDay in (today-consent.keepDays+1)..today && it.key.valid() &&
            it.count.up>=0 && it.count.down>=0 && it.count.appearances>=0 }.distinctBy { it.epochDay to it.key }
            .sortedByDescending{it.epochDay}.filter { it.key.axis!=EvidenceAxis.NODE || (consent.nodes&&++nodes<=3600) }.toList()
    }
    private fun node(n:Int)=TrafficKey(EvidenceAxis.NODE,UUID.nameUUIDFromBytes("node-$n".toByteArray()).toString())
    @Test fun exactFirstDuplicateDayOrderNodeCapAndReferences() {
        val rows=List(4000){i->TrafficDay((i%30).toLong(),node(i),TrafficCount(i.toLong(),1,1))}.reversed()
        val extra=listOf(TrafficDay(29,TrafficKey(EvidenceAxis.ROUTE,"PROXY"),TrafficCount(1,2,3)),rows[2].copy(count=TrafficCount(999)))
        for(period in listOf(1,7,30))for(nodes in listOf(false,true)) {
            val c=TrafficConsent(token,period,nodes);val source=rows+extra;val expected=expect(source,c,29)
            val actual=TrafficHistoryCodec.retain(TrafficHistory(c,source),29)
            assertEquals(expected,actual.days);expected.zip(actual.days).forEach{(a,b)->assertSame(a,b)}
        }
    }
    @Test fun exactInvalidAndExtremeDateBoundaries() {
        val keys=listOf(TrafficKey(EvidenceAxis.ROUTE,"PROXY"),TrafficKey(EvidenceAxis.RULE,"DNS"),node(2),TrafficKey(EvidenceAxis.NODE,"invalid"))
        for(today in listOf(Long.MIN_VALUE,Long.MIN_VALUE+28,Long.MAX_VALUE,0,-1,100)) {
            val rows=List(96){i->TrafficDay(today-(i%40),keys[i%4],TrafficCount(if(i%7==0)-1 else i.toLong()))}
            for(p in listOf(1,7,30)){val c=TrafficConsent(token,p,true);assertEquals(expect(rows,c,today),TrafficHistoryCodec.retain(TrafficHistory(c,rows),today).days)}
        }
    }
}
