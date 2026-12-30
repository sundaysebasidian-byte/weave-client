package io.weave.client.core.diagnostics
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
import java.util.UUID
class TrafficDecodeRangeTest {
 private val token=UUID(1,2)
 private fun decode(vararg rows:String)=TrafficHistoryCodec.decode("$token|30|nodes\n"+rows.joinToString("\n"))
 @Test fun exactNumericBoundariesAndUnicode() {
  val good=decode("0|ROUTE|DIRECT|+1|００２|٠٣","-0|RULE|MATCH|-0|9223372036854775807|+000","${LocalDate.MIN.toEpochDay()}|ROUTE|PROXY|0|0|0","${LocalDate.MAX.toEpochDay()}|ROUTE|REJECT|1|2|3")
  assertEquals(4,good.days.size);assertEquals(TrafficCount(1,2,3),good.days[0].count);assertEquals(TrafficCount(0,Long.MAX_VALUE,0),good.days[1].count)
  assertTrue(decode("0|ROUTE|DIRECT|9223372036854775808|1|2","0|ROUTE|DIRECT|-9223372036854775808|1|2","+|ROUTE|DIRECT|1|2|3"," 0|ROUTE|DIRECT|1|2|3","0|ROUTE|DIRECT|¹|1|2","${Long.MIN_VALUE}|ROUTE|DIRECT|1|2|3").days.isEmpty())
 }
 @Test fun exactDelimiterAxisAndKeyRules() {
  val node=UUID.nameUUIDFromBytes("fixture".toByteArray()).toString()
  val h=decode("0|NODE|$node|1|2|3","0|NODE|${node.uppercase()}|1|2|3","0|ROUTE|DIRECT|1|2|3|","0|route|DIRECT|1|2|3","0|ROUTE|DIRECT||2|3","0|ROUTE|DIRECT|1|2|3","0|RULE|UNKNOWN|0|0|0")
  assertEquals(3,h.days.size);assertEquals(node,h.days[0].key.name)
 }
 @Test fun legacyHeaderAndByteCapUnchanged() {
  assertFalse(TrafficHistoryCodec.decode("$token|7\r\n1|ROUTE|DIRECT|1|2|3\r\n").consent!!.nodes)
  assertNull(TrafficHistoryCodec.decode("$token|7|nodes|bad\n").consent)
  assertNull(TrafficHistoryCodec.decode("x".repeat(TrafficHistoryCodec.BYTE_CAP+1)).consent)
 }
}
