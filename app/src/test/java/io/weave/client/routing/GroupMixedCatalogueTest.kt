package io.weave.client.routing
import io.weave.client.domain.ProxyNode
import org.junit.Assert.*
import org.junit.Test

class GroupMixedCatalogueTest {
    private fun node(id:String,provider:String,name:String="match",hidden:Boolean=false) = ProxyNode(id,name,"",provider,"ss",null,hidden=hidden)
    private fun fixed(id:String,provider:String,node:String,entry:NodeRef?=null)=CustomProxyGroup(id=id,name=id,members=listOf(NodeRef(provider,node)),entry=entry)
    private fun dynamic(provider:String)=CustomProxyGroup(id="dynamic",name="dynamic",members=emptyList(),memberFilter=MemberFilter(provider,include="match"))
    @Test fun unrelatedFixedProviderNeedsOnlyExactExistenceButDynamicKeepsLastDuplicate() {
        val f=fixed("fixed","b","one",NodeRef("b","hop")); val d=dynamic("a");val both=fixed("same","a","one")
        val rows=listOf(node("one","b"),node("hop","b"),node("one","a"),node("two","a"),node("one","a","changed"),node("one","b",hidden=true))
        val graph=groupGraph(listOf(f,d,both),rows)
        assertEquals(f,graph.resolve("fixed")!!.group)
        assertEquals(listOf(NodeRef("a","two")),graph.resolve("dynamic")!!.group.members)
        assertEquals(both,graph.resolve("same")!!.group)
    }
    @Test fun mixedChecksEvery128RowsAndFinalBeforeReturning() {
        val f=fixed("fixed","b","one");val d=dynamic("a");val rows=listOf(node("one","b"),node("one","a"))+List(512){node("unused-$it","b")};var count=0
        val graph=groupGraph(listOf(f,d),rows){count++};assertEquals(6,count);assertNotNull(graph.resolve("fixed"));assertNotNull(graph.resolve("dynamic"))
        val cancelled=java.util.concurrent.CancellationException("fixture");var polls=0
        val err=runCatching{groupGraph(listOf(f,d),rows){if(++polls==6)throw cancelled}}.exceptionOrNull();assertSame(cancelled,err)
    }
    @Test fun unavailableOrMissingFixedHopStillRejectsAndFilterScopeRemains() {
        val f=fixed("fixed","b","one",NodeRef("b","absent"));val d=dynamic("a");val rows=listOf(node("one","b"),node("one","a"),node("two","a",hidden=true));val g=groupGraph(listOf(f,d),rows)
        assertNull(g.resolve("fixed"));assertEquals(listOf(NodeRef("a","one")),g.resolve("dynamic")!!.group.members)
        assertNull(groupGraph(listOf(f,d),rows,setOf("b")).resolve("dynamic"))
    }
}
