package io.weave.client.ui
import io.weave.client.domain.ProxyNode
import io.weave.client.routing.NodeRef
import org.junit.Assert.*
import org.junit.Test
import kotlin.random.Random
class RouteNodeNamesTest {
 private fun node(p:String,i:String,n:String,alias:String?=null,hidden:Boolean=false)=ProxyNode(i,n,"",p,"http",null,hidden=hidden,alias=alias)
 private fun legacy(rows:List<ProxyNode>,selection:List<NodeRef>?,check:(()->Unit)?=null):Map<NodeRef,String>{
  if(selection==null)return rows.associate { NodeRef(it.subscriptionId,it.id) to (it.alias?:it.name) }
  if(selection.isEmpty())return emptyMap()
  val ix=selection.groupBy { it.subscriptionId }.mapValues{(_,refs)->refs.associateBy(NodeRef::nodeId)}
  return buildMap { var i=0;for(n in rows){if(check!=null&&i++%128==0)check();val t=ix[n.subscriptionId]?.get(n.id);if(t!=null)put(t,n.alias?:n.name)} }
 }
 @Test fun singletonLastCatalogLabelAndExactTargetReference(){val ref=NodeRef("p","x");val a=listOf(node("p","x","first"),node("q","x","other"),node("p","x","last","actual",true));val r=routeNodeNames(a,listOf(ref));assertEquals(listOf(ref to "actual"),r.entries.map{it.key to it.value});assertSame(ref,r.keys.first())}
 @Test fun duplicateSelectedRefLastIdentityAndCatalogOrder(){val a=NodeRef("p","1");val last=NodeRef("p","1");val b=NodeRef("q","1");val rows=listOf(node("q","1","q"),node("p","1","p"),node("p","1","last"));val out=routeNodeNames(rows,listOf(a,b,last));assertEquals(listOf(b to "q",last to "last"),out.entries.map{it.key to it.value});assertSame(b,out.keys.first());assertSame(last,out.keys.last())}
 @Test fun cancellationAndNullEmptySemantics(){val rows=List(513){node("p","$it","$it")};val ref=NodeRef("p","1");for(s in listOf(null,emptyList(),listOf(ref),listOf(ref,NodeRef("p","2")))){var a=0;var b=0;assertEquals(legacy(rows,s){a++},routeNodeNames(rows,s){b++});assertEquals(a,b)};var c=0;assertThrows(IllegalStateException::class.java){routeNodeNames(rows,listOf(ref)){if(++c==3)error("cancelled")}};assertEquals(3,c)}
 @Test fun randomizedReferenceOrderAndCallbacks(){val rng=Random(2810);repeat(300){val n=rng.nextInt(0,600);val rows=List(n){node("p${rng.nextInt(8)}","id${rng.nextInt(65)}","名-$it",if(rng.nextBoolean())"别名$it" else null,rng.nextBoolean())};val chosen=when(it%5){0->null;1->emptyList();2->listOf(NodeRef("p0","id0"));else->List(rng.nextInt(2,200)){NodeRef("p${rng.nextInt(9)}","id${rng.nextInt(70)}")}};val input=if(it%2==0)rows else java.util.LinkedList(rows);var a=0;var b=0;val x=legacy(input,chosen){a++};val y=routeNodeNames(input,chosen){b++};assertEquals(x.entries.toList(),y.entries.toList());assertEquals(a,b);x.keys.zip(y.keys).forEach{(u,v)->if(chosen!=null)assertSame(u,v)}}}
}
