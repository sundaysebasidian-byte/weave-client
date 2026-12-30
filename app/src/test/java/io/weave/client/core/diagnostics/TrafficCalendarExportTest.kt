package io.weave.client.core.diagnostics
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
class TrafficCalendarExportTest {
 private val day=LocalDate.parse("2026-01-14").toEpochDay()
 private fun row(d:Long,axis:EvidenceAxis,key:String,down:Long)=TrafficDay(d,TrafficKey(axis,key),TrafficCount(down=down))
 @Test fun exactDayAndFixedRouteClassesOnly() {
  val input=listOf(row(day+1,EvidenceAxis.ROUTE,"PROXY",321),
     row(day,EvidenceAxis.ROUTE,"DIRECT",123),row(day,EvidenceAxis.NODE,"private-id",456),
     row(day,EvidenceAxis.RULE,"PRIVATE",654),row(day,EvidenceAxis.ROUTE,"private-route",111),row(day,EvidenceAxis.ROUTE,"REJECT",0))
  val rows=calendarTrafficRoutes(input,day)
  assertEquals(listOf(input[1],input[5]),rows)
  val receipt=trafficCsv(rows){error("node label not available in calendar")}
  assertTrue(receipt.startsWith("\uFEFFdate,dimension,category,upload_bytes,download_bytes,new_connections\r\n"))
  assertEquals(3,receipt.trimEnd().lines().size)
  assertTrue(receipt.contains("2026-01-14,ROUTE,\"DIRECT\",0,123,0"))
  assertTrue(receipt.contains("2026-01-14,ROUTE,\"REJECT\",0,0,0"))
  assertFalse(receipt.contains("2026-01-15"));assertFalse(receipt.contains("private",ignoreCase=true))
 }
 @Test fun emptyOrDifferentDayDoesNotInventRows() {
   assertTrue(calendarTrafficRoutes(emptyList(),day).isEmpty())
   assertTrue(calendarTrafficRoutes(listOf(row(day+1,EvidenceAxis.ROUTE,"UNKNOWN",1)),day).isEmpty())
 }
}
