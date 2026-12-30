package io.weave.client.core.quality
import io.weave.client.domain.ProxyNode
import java.io.File
import org.junit.Test
import org.junit.Assert.*
import org.junit.Rule
import org.junit.rules.TemporaryFolder
class ProbeHistoryFieldRangeTest {
 @get:Rule val temp=TemporaryFolder()
 @Test fun signedUnicodeOverflowAndTransportStillMatchExactArchivedReference() {
  val dir=temp.root;val first=ProbeHistory(dir);val old=OldProbeHistory(dir);val day=22000L
  first.configure(1,day)
  val node=ProxyNode("id","n","","s","ss",null)
  first.record(first.consent()!!.token,day,day,1,"s",listOf(io.weave.client.core.engine.NodeHealthSnapshot("n","ss",42)),listOf(node))
  val f=File(dir,"day-$day");val key=f.readText().split(' ')[1]
  val values=listOf("0","1","+1","-0","-1","١","１２","01","2147483648","9223372036854775807","9223372036854775808","", "+","１２x","1​","-")
  val random=kotlin.random.Random(20709)
  val rows=List(6000){ val t=values.random(random);val a=values.random(random);val s=values.random(random);val delay=values.random(random);val tr=listOf(""," WIFI"," MOBILE"," ALL"," WIFIx"," wifi").random(random);"$t $key $a $s $delay$tr" }+
      listOf("9223372036854775807 $key +1 ١ １２ MOBILE","+1 $key 1 1 40 WIFI","0 $key 1 -0 -")
  f.writeText(rows.joinToString("\n"))
  for(t in ProbeTransport.entries)assertEquals(old.daily(day,Long.MAX_VALUE,"s",node.id,t).toString(),first.daily(day,Long.MAX_VALUE,"s",node.id,t).toString())
  assertEquals(old.report(day,Long.MAX_VALUE,1,listOf(node)),first.report(day,Long.MAX_VALUE,1,listOf(node)))
 }
}
