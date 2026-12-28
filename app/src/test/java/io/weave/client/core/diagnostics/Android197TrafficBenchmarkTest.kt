package io.weave.client.core.diagnostics
import java.lang.management.ManagementFactory
import org.junit.Test
import kotlin.random.Random
@Volatile private var sink:Any?=null
private val bean=ManagementFactory.getThreadMXBean() as com.sun.management.ThreadMXBean
private data class Sample(val ns:Long,val bytes:Long)
private fun one(f:()->Any?):Sample {val id=Thread.currentThread().id;val a=bean.getThreadAllocatedBytes(id);val t=System.nanoTime();sink=f();return Sample(System.nanoTime()-t,bean.getThreadAllocatedBytes(id)-a)}
private fun bench(label:String,old:()->Any?,new:()->Any?) {
 repeat(20){if(it%2==0){sink=old();sink=new()}else{sink=new();sink=old()}}
 val a=ArrayList<Sample>();val b=ArrayList<Sample>()
 repeat(40){if(it%2==0){a+=one(old);b+=one(new)}else{b+=one(new);a+=one(old)}}
 fun med(xs:List<Long>)=xs.sorted()[xs.size/2]
 println("$label old_ns=${med(a.map{it.ns})} new_ns=${med(b.map{it.ns})} old_alloc=${med(a.map{it.bytes})} new_alloc=${med(b.map{it.bytes})} timewins=${a.indices.count{b[it].ns<a[it].ns}} allocwins=${a.indices.count{b[it].bytes<a[it].bytes}}")
 println("BUILD197-RAW $label old=${a.joinToString(";"){it.ns.toString()+","+it.bytes}} new=${b.joinToString(";"){it.ns.toString()+","+it.bytes}}")
}
class Android197TrafficBenchmarkTest {
 @Test fun pairedTrafficAggregation(){
 bean.isThreadAllocatedMemoryEnabled=true
 val a=PriorTrafficCounter();val b=TrafficCounter();val rng=Random(197);var now=1L
 repeat(240){k->
  now+=if(k%17==0)7000L else 1000L
  val rows=List(400){i->ObservedCounter("id${i/2}","l${if(i%17==0)k else i}",EvidenceRoute.entries[rng.nextInt(4)],EvidenceRule.entries[rng.nextInt(EvidenceRule.entries.size)],if(i%9==0)Long.MAX_VALUE else rng.nextLong(0,1000),rng.nextLong(0,1000),if(i%3==0)"node${i%12}" else null)}
  val old=a.sample(rows,now);val new=b.sample(rows,now);check(old==new&&old.keys.toList()==new.keys.toList())
 }
 a.reset();b.reset()
 fun row(id:String,u:Long,d:Long,node:String?)=ObservedCounter(id,"l",EvidenceRoute.DIRECT,EvidenceRule.DOMAIN,u,d,node)
 val base=listOf(row("a",0,0,"a"),row("b",0,0,"b"));val next=listOf(row("a",Long.MAX_VALUE,4,"a"),row("b",1,Long.MAX_VALUE,"changed"),row("new",Long.MAX_VALUE,Long.MAX_VALUE,null))
 check(a.sample(base,1)==b.sample(base,1))
 val x=a.sample(next,100);val y=b.sample(next,100);check(x==y&&x.keys.toList()==y.keys.toList()&&y[TrafficKey(EvidenceAxis.ROUTE,"DIRECT")]==TrafficCount(Long.MAX_VALUE,Long.MAX_VALUE,1))
 println("EQUIV 240 frames + saturated route/rule/node appearance")
 // Exercise both collectors and the exact transition threshold with actual full ordered maps.
 for (n in listOf(511,512,513,1024)) {
  val old=PriorTrafficCounter();val current=TrafficCounter();var stamp=1L
  repeat(12) { k ->
   val frame=List(n){i->ObservedCounter("boundary$i","life${if(i%31==0)k else i}",EvidenceRoute.entries[i%4],
    EvidenceRule.entries[i%EvidenceRule.entries.size],if(i%29==0) Long.MAX_VALUE else k*100L+i,
    if(i%23==0) Long.MAX_VALUE else k*200L+i,if(i%3==0)"node${(i+k)%12}" else null)}
   val shuffled=frame.shuffled(Random(n+k))
   val rows=shuffled+shuffled.take(3)+row("",1,1,"invalid")
   val lhs=old.sample(rows,stamp);val rhs=current.sample(rows,stamp)
   check(lhs==rhs && lhs.keys.toList()==rhs.keys.toList())
   stamp+=if(k==6)7000L else 1000L
  }
 }
 println("EQUIV boundary 511/512/513/1024 x12 shuffled, saturated, duplicate and invalid rows")

 for(n in listOf(4096,128)){
  val frames=List(61){k->List(n){i->ObservedCounter("id$i","l$i",EvidenceRoute.entries[i%4],EvidenceRule.entries[i%evidenceRuleCount()],k*100L+i,k*200L+i,if(i%2==0)"node${i%64}" else null)}}
  val old=PriorTrafficCounter();val new=TrafficCounter();var j=0;var k=0
  old.sample(frames[0],1);new.sample(frames[0],1)
  bench("traffic-counter-E-$n",{j++;old.sample(frames[j],1+j*1000L)},{k++;new.sample(frames[k],1+k*1000L)})
 }
}
}
private fun evidenceRuleCount()=EvidenceRule.entries.size
