package io.weave.client.ui
import io.weave.client.core.diagnostics.CoreConnection
import org.junit.Assert.*
import org.junit.Test
class SocketNumericSortTest {
 private val row=CoreConnection("x",1,"","tcp","example.org","",emptyList(),0,0,"",true)
 @Test fun tiesMissingAndSaturationMatchFormerStableComparator() {
  val rows=listOf(row.copy(id="missing",hasMeasuredCounters=false,uploadBytes=Long.MAX_VALUE),
   row.copy(id="a",uploadBytes=Long.MAX_VALUE,downloadBytes=4),row.copy(id="b",uploadBytes=1,downloadBytes=2),
   row.copy(id="tie",uploadBytes=Long.MAX_VALUE,downloadBytes=5),row.copy(id="zero"))
  for (order in listOf(SocketOrder.UP,SocketOrder.DOWN,SocketOrder.TOTAL)) {
   val expected=rows.sortedByDescending { if(!it.hasMeasuredCounters)null else when(order){SocketOrder.UP->it.uploadBytes;SocketOrder.DOWN->it.downloadBytes;else->saturatedSum(it.uploadBytes,it.downloadBytes)} }
   val got=SocketOptions(order).project(rows,"",emptyMap()){}
   assertEquals(expected,got);expected.zip(got).forEach{(a,b)->assertSame(a,b)}
  }
 }
 @Test fun filteringAndCancellationBoundariesRemainExact() {
  val rows=List(300){row.copy(id=it.toString(),uid=it%3,uploadBytes=it.toLong())}
  val projection=SocketOptions(SocketOrder.UP,uid=1,transport=Transport.TCP)
  assertEquals(rows.filter{it.uid==1}.sortedByDescending{it.uploadBytes},projection.project(rows,"",emptyMap()){})
  var checks=0;val e=IllegalStateException("fixture")
  assertSame(e,assertThrows(IllegalStateException::class.java){projection.project(rows,"",emptyMap()){if(++checks==2)throw e}})
 }
}
