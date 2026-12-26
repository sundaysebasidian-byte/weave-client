package io.weave.client.benchmark
import io.weave.client.core.control.*
import io.weave.client.core.vpn.*
import io.weave.client.core.diagnostics.*
import io.weave.client.ui.*
import java.time.LocalDate
import org.junit.Test
import java.lang.management.ManagementFactory
import kotlin.random.Random
@Volatile private var sink:Any?=null
private val bean=ManagementFactory.getThreadMXBean() as com.sun.management.ThreadMXBean
private data class Sample(val ns:Long,val bytes:Long)
private fun one(f:()->Any?):Sample {
 val id=Thread.currentThread().id
 val a=bean.getThreadAllocatedBytes(id);val t=System.nanoTime()
 sink=f()
 val ns=System.nanoTime()-t;val b=bean.getThreadAllocatedBytes(id)-a
 return Sample(ns,b)
}
private fun bench(label:String,old:()->Any?,new:()->Any?) {
 repeat(20){if(it%2==0){sink=old();sink=new()}else{sink=new();sink=old()}}
 val a=ArrayList<Sample>();val b=ArrayList<Sample>()
 repeat(40){if(it%2==0){a+=one(old);b+=one(new)}else{b+=one(new);a+=one(old)}}
 fun med(xs:List<Long>)=xs.sorted()[xs.size/2]
 println("$label old_ns=${med(a.map{it.ns})} new_ns=${med(b.map{it.ns})} old_alloc=${med(a.map{it.bytes})} new_alloc=${med(b.map{it.bytes})} timewins=${a.indices.count{b[it].ns<a[it].ns}} allocwins=${a.indices.count{b[it].bytes<a[it].bytes}}")
 println("BUILD197-RAW $label old=${a.joinToString(";"){it.ns.toString()+","+it.bytes}} new=${b.joinToString(";"){it.ns.toString()+","+it.bytes}}")
}
class Android197HostBenchmarkTest {
 @Test fun pairedHostBenchmarks(){
 require(bean.isThreadAllocatedMemorySupported);bean.isThreadAllocatedMemoryEnabled=true
 val day=LocalDate.of(2027,3,4);val rng=Random(196)
 repeat(100){
  val apps=(0 until 80).associate{j-> AppControl("a$j",offScreen=rng.nextBoolean(),metered=rng.nextBoolean(),background=rng.nextBoolean(),limitBytes=if(rng.nextBoolean()) rng.nextLong(1,200)*5 else 0L,stopAtLimit=rng.nextBoolean()) to rng.nextInt(1,12)}
  val a=PriorLedger();val b=AppControlLedger();repeat(4){k->val map=(1..11).associateWith{rng.nextLong(0,1000)+k*1000};check(a.observe(apps,map,day)==b.observe(apps,map,day));check(a.saved()==b.saved());val state=DeviceState(rng.nextBoolean(),rng.nextBoolean(),setOf(1,3,5));check(a.policy(apps,state)==b.policy(apps,state))}
 }
 println("EQUIV ledger 400 observed/policy/saved trajectories")
 val apps=(0 until 2000).associate{j->AppControl("app$j",offScreen=j%5==0,metered=j%7==0,background=j%11==0,limitBytes=if(j%4==0)0L else 2_000_000L+j,stopAtLimit=j%3!=0) to (j%128+1000)}
 val counters=(1000 until 1128).associateWith{5000L+it}
 val a=PriorLedger();val b=AppControlLedger();a.observe(apps,counters,day);b.observe(apps,counters,day)
 val state=DeviceState(true,true,setOf(1001,1004,1010))
 check(a.policy(apps,state)==b.policy(apps,state))
 bench("policy-A",{repeat(10){sink=a.policy(apps,state)};sink},{repeat(10){sink=b.policy(apps,state)};sink})
 val listed=apps.keys+List(100){AppControl("missing$it",limitBytes=1000)}
 bench("observe-B",{repeat(10){sink=a.observe(apps,counters,day,listed)};sink},{repeat(10){sink=b.observe(apps,counters,day,listed)};sink})
 check(a.saved()==b.saved())
 val rowTime="2026-12-26T00:00:00.123456789Z"
 fun oldRows(k:Long)=List(4096){i->PriorConnection("c$i",1000,"","tcp","x","Match",emptyList(),k,k,rowTime,true)}
 fun newRows(k:Long)=List(4096){i->CoreConnection("c$i",1000,"","tcp","x","Match",emptyList(),k,k,rowTime,true)}
 val os=PriorSpeeds();val ns=ConnectionSpeeds();var ko=1000L;var kn=1000L
 os.sample(oldRows(0),1);ns.sample(newRows(0),1)
 val oo=os.sample(oldRows(100),1001);val nn=ns.sample(newRows(100),1001)
 check(oo.map{it.bytesPerSecond}==nn.map{it.bytesPerSecond})
 check(nn.all{it.startedAtInstant!=null})
 val one=newRows(0).first();val p=one.startedAtInstant
 check(one.withBytesPerSecond(4).startedAtInstant===p)
 check(one.copy(startedAt="invalid").startedAtInstant==null)
 bench("connection-copy-D",{ko+=1000;os.sample(oldRows(ko),ko+1000)},{kn+=1000;ns.sample(newRows(kn),kn+1000)})
 val oldCache=PriorOwnerCache();val newCache=ConnectionOwnerCache()
 var oldQueries=0;var newQueries=0
 for(i in 0 until 8192){oldCache.resolve("id$i",rowTime){10};newCache.resolve("id$i",rowTime){10}}
 val replacement="2026-12-26T00:00:01Z"
 oldCache.resolve("id8191",replacement){20};newCache.resolve("id8191",replacement){20}
 check(oldCache.resolve("id0",rowTime){oldQueries++;10}==10)
 check(newCache.resolve("id0",rowTime){newQueries++;10}==10)
 check(oldQueries==1&&newQueries==0)
 println("EQUIV cache-F replacement exact uid20, unaffected uid10, discarded-old lookup=$oldQueries new=$newQueries")
 // Separate real cache lookup/eviction benchmark; same cache identities and no native socket.
 var jOld=0;var jNew=0
 bench("owner-capacity-F",{
  repeat(200){val idx=jOld++%8191;val uniqueStart="2026-12-26T00:00:"+((jOld%50)+10).toString()+"Z";oldCache.resolve("id8191",uniqueStart){20};oldCache.resolve("id$idx",rowTime){10}}
  jOld
 },{
  repeat(200){val idx=jNew++%8191;val uniqueStart="2026-12-26T00:00:"+((jNew%50)+10).toString()+"Z";newCache.resolve("id8191",uniqueStart){20};newCache.resolve("id$idx",rowTime){10}}
  jNew
 })
 val ot=PriorTracker<Int>();val nt=NetworkAvailabilityTracker<Int>()
 repeat(3){check(ot.update(it,true)==nt.update(it,true))}
 val frozen=nt.snapshot();check(ot.snapshot()==frozen)
 nt.update(3,true);check(frozen==listOf(0,1,2));ot.update(3,true)
 check(ot.snapshot()==nt.snapshot())
 val tryChange=runCatching{(nt.snapshot() as MutableList<Int>).add(9)};check(tryChange.isFailure)
 bench("stable-snapshot-G",{repeat(1000){sink=ot.snapshot()};sink},{repeat(1000){sink=nt.snapshot()};sink})
 val ordinary=List(1000){"ordinary network log line with completed query route and packet number $it no sensitive field"}
 val mixed=List(1000){i->when(i%5){0->ordinary[i];1->"authorization: bearer TEST";2->"https://user:secret@example.org/path?q=private";3->"token=synthetic 192.0.2.1";else->"network 2001:db8::1 ſecret=x Key=sample"}}
 check(mixed.map(PriorRedactor::redact)==mixed.map(LogRedactor::redact))
 bench("plain-redactor-J",{ordinary.map(PriorRedactor::redact)},{ordinary.map(LogRedactor::redact)})
 bench("mixed-redactor-J",{mixed.map(PriorRedactor::redact)},{mixed.map(LogRedactor::redact)})
}
}
