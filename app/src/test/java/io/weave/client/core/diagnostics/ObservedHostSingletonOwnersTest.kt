package io.weave.client.core.diagnostics
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Test
class ObservedHostSingletonOwnersTest {
 private fun row(i:Int,host:String,uid:Int)=RecordedRequest(i.toLong(),1,1,1,"tcp",host,443,uid,"","",emptyList(),1,1,RecordedRequest.Outcome.CLOSED,null)
 private fun prior(rows:List<RecordedRequest>):Map<String,List<Int>> {val byHost=LinkedHashMap<String,LinkedHashSet<Int>>();for(r in rows)if(r.uid>0&&r.host.isNotBlank())byHost.getOrPut(r.host.lowercase()){LinkedHashSet()}.add(r.uid);return byHost.mapValues{it.value.toList()}}
 @Test fun preservesFirstHostAndFirstDistinctOwnerOrder() {
  val rows=listOf(row(1,"",1),row(2," ",9),row(3,"Example.COM",31),row(4,"Other.com",8),row(5,"EXAMPLE.COM",32),row(6,"example.com",31),row(7,"example.com",0));val m=NetworkRecord(requests=rows).uidsByHost
  assertEquals(listOf("example.com","other.com"),m.keys.toList());assertEquals(listOf(31,32),m["example.com"]);assertEquals(listOf(8),m["other.com"])
 }
 @Test fun matchesOriginalRowsAndUnicodeCaseOnRandomRealSizedSamples() {
  val rng=Random(206);val hosts=listOf(""," ","EXAMPLE.COM","example.com","İSTANBUL.example","i\u0307stanbul.example","Σ.example","σ.example","节点.example","😀.example")
  repeat(6000){val rows=List(rng.nextInt(0,130)){i->row(i,if(rng.nextInt(3)==0)"unique-$i.example" else hosts.random(rng),rng.nextInt(-1,20))};val a=prior(rows);val b=NetworkRecord(requests=rows).uidsByHost;assertEquals(a,b);assertEquals(a.keys.toList(),b.keys.toList())}
 }
}
