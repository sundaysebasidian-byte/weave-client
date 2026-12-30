package io.weave.client.core.quality
import io.weave.client.domain.ProxyNode
import org.junit.Assert.*
import org.junit.Test
class NodeReportPrimitiveTallyTest {
 private val node=ProxyNode("id","name","","sub","http",null)
 @Test fun scalarRepeatedSnapshotThenGrowth() {
  val tally=NodeReport.Tally()
  assertNull(tally.row(node,null,100,7).median)
  tally.add(100,2,1,201)
  assertEquals(201,tally.row(node,null,100,7).median)
  tally.add(100,2,2,99)
  assertEquals(150,tally.row(node,null,100,7).median)
  tally.add(99,2,0,null)
  for(i in 1..65)tally.add(100,2,2,i)
  val row=tally.row(node,null,100,7)
  assertEquals(34,row.median)
  assertEquals(row,tally.row(node,null,100,7))
  assertEquals(listOf(null,null,null,null,null,0.0,133.0/134),row.dailyRates)
 }
 @Test fun returningToAnEarlierDayKeepsAllWeightedCounters() {
  val tally=NodeReport.Tally()
  tally.add(Long.MAX_VALUE,4,1,Int.MAX_VALUE)
  tally.add(Long.MIN_VALUE,2,2,Int.MIN_VALUE)
  tally.add(Long.MAX_VALUE,4,3,Int.MAX_VALUE)
  tally.add(0,3,0,null)
  assertEquals(listOf(0.5),tally.dailyRates(Long.MAX_VALUE,1))
  assertEquals(listOf(1.0),tally.dailyRates(Long.MIN_VALUE,1))
  val row=tally.row(node,null,0,1)
  assertEquals(6L,row.successes)
  assertEquals(13L,row.attempts)
  assertEquals(Int.MAX_VALUE,row.median)
  assertNull(row.spread)
 }
 @Test fun priorWindowMedianAndPoorRateRemainExact() {
  val now=NodeReport.Tally();val before=NodeReport.Tally()
  for(x in listOf(90,10,50,60,30,110)){now.add(3,2,1,x);before.add(2,2,2,x+100)}
  val result=now.row(node,before,3,3)
  assertEquals(55,result.median)
  assertEquals(80,result.spread)
  assertEquals(155,result.previousMedian)
  assertEquals(1.0,result.previousRate!!,0.0)
  assertEquals(1,result.poorDays)
 }
}
