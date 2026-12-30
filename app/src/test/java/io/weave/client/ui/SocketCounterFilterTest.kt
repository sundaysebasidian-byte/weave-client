package io.weave.client.ui
import io.weave.client.core.diagnostics.CoreConnection
import org.junit.Assert.*
import org.junit.Test
class SocketCounterFilterTest {
 private val base=CoreConnection("zero",31,"","tcp","zero.example","",emptyList(),0,0,"",true)
 private val rows=listOf(base,base.copy(id="missing",destination="missing.example",hasMeasuredCounters=false),base.copy(id="active",uploadBytes=5),base.copy(id="udp",network="udp",hasMeasuredCounters=false))
 @Test fun measuredZeroRemainsMeasuredAndMissingDoesNotPretendZero() {
  fun ids(f:SocketCounterFilter)=SocketOptions(counters=f).project(rows,"",emptyMap()){}.map{it.id}
  assertEquals(listOf("zero","active"),ids(SocketCounterFilter.MEASURED))
  assertEquals(listOf("missing","udp"),ids(SocketCounterFilter.MISSING))
  assertEquals(rows.map{it.id},ids(SocketCounterFilter.ALL))
  assertEquals(listOf("missing"),SocketOptions(transport=Transport.TCP,counters=SocketCounterFilter.MISSING).project(rows,"missing",emptyMap()){}.map{it.id})
 }
 @Test fun oldSavedChoicesAreCompatibleAndPrivateFieldsNeverPersist() {
  assertEquals(SocketOptions(SocketOrder.UP,transport=Transport.TCP,route=ConnectionRouteKind.DIRECT),restoredSocketChoices(listOf("UP","TCP","DIRECT")))
  val opts=SocketOptions(SocketOrder.DOWN,uid=31,transport=Transport.UDP,route=ConnectionRouteKind.UNKNOWN,matchUnknown=true,counters=SocketCounterFilter.MISSING)
  assertEquals(listOf("DOWN","UDP","UNKNOWN","MISSING"),opts.savedChoices())
  assertEquals(opts.copy(uid=null,matchUnknown=false),restoredSocketChoices(opts.savedChoices()))
  assertEquals(SocketOptions(),restoredSocketChoices(listOf("bad","bad","bad","bad")))
 }
}
