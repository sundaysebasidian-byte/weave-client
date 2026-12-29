package io.weave.client.ui
import io.weave.client.core.diagnostics.CoreConnection
import java.time.Instant
import org.junit.Assert.*
import org.junit.Test
class SocketAppSortParityTest {
    private fun row(id:String,uid:Int,start:String="2027-01-01T00:00:00Z")=
        CoreConnection(id,uid,"","TCP","example.com","Match",listOf("DIRECT"),Long.MAX_VALUE,99,start,true,"DIRECT")
    private fun expected(rows:List<CoreConnection>,labels:Map<Int,ConnectionLabel>)=
        rows.map{it to (labels[it.uid]?.takeIf{l->l.appliesTo(it)}?.text?:"\uffff")}
            .sortedWith(compareBy<Pair<CoreConnection,String>>{it.second}.thenBy{it.first.uid}).map{it.first}
    @Test fun stableTiesAndUnverifiedInstallationNamesKeepExactObjects() {
        val input=listOf(row("a",7),row("b",2),row("c",7),row("d",7,""),row("e",-1),row("f",2,"2025-01-01T00:00:00Z"))
        val snapshot=input.toList()
        val names=mapOf(7 to ConnectionLabel("same",Instant.EPOCH),2 to ConnectionLabel("same",Instant.parse("2026-01-01T00:00:00Z")))
        val actual=SocketOptions(SocketOrder.APP).project(input,"",names){}
        assertEquals(listOf("b","a","c","e","f","d"),actual.map{it.id})
        expected(input,names).zip(actual).forEach{(a,b)->assertSame(a,b)}
        assertEquals(snapshot,input)
    }
    @Test fun appOrderRetainsSearchTransportUidAndMeasuredState() {
        val input=listOf(row("a",8).copy(destination="needle",network="udp"),row("b",4).copy(destination="needle"),
            row("c",4).copy(destination="NEEDLE",hasMeasuredCounters=false),row("d",4).copy(destination="other"))
        val names=mapOf(4 to ConnectionLabel("Reader",Instant.EPOCH))
        val actual=SocketOptions(SocketOrder.APP,uid=4,transport=Transport.TCP).project(input,"needle",names){}
        assertEquals(listOf("b","c"),actual.map{it.id});assertSame(input[1],actual[0]);assertSame(input[2],actual[1])
    }
    @Test fun allExistingCancellationBoundariesMatchAndAbortWithoutMutatingInput() {
        val input=List(4096){row("id-$it",it%40)}
        val snapshot=input.toList();var newChecks=0
        val actual=SocketOptions(SocketOrder.APP).project(input,"",emptyMap()){newChecks++}
        // Existing actual projection: 32 row checks, one after filtering, 32 key checks,
        // one after sorting. Independent stable comparator oracle needs no host-only alias.
        assertEquals(66,newChecks)
        val old=expected(input,emptyMap())
        assertEquals(old,actual);old.zip(actual).forEach{(a,b)->assertSame(a,b)}
        var calls=0
        val cancel=IllegalStateException("fixture cancellation")
        assertSame(cancel,assertThrows(IllegalStateException::class.java) {
            SocketOptions(SocketOrder.APP).project(input,"",emptyMap()){if(++calls==36)throw cancel}
        })
        assertEquals(snapshot,input)
    }
}
