package io.weave.client.core.diagnostics

import io.weave.client.core.engine.mihomoNodePrefix
import io.weave.client.domain.ProxyNode
import java.util.UUID
import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Test

class TrafficNodeOpaqueIdentityTest {
    private fun node(provider:String,id:String,name:String,alias:String?=null)=ProxyNode(id,name,"",provider,"ss",null,alias=alias)
    private fun row(terminal:String?)=CoreConnection("a",101,"","tcp","fixture","Match",emptyList(),0,0,"",observedTerminal=terminal)
    private fun terminal(n:ProxyNode)=mihomoNodePrefix(n.subscriptionId)+n.name
    private fun uuid(n:ProxyNode)=UUID.nameUUIDFromBytes((n.subscriptionId+"\u0000"+n.id).encodeToByteArray()).toString()

    @Test fun exactLegacyUuidVersionVariantAndIdentityAcrossAllUtf16Units() {
        val problematic=listOf("","a","\u0000","a\u0000b","🌧","名","\uD800","\uDC00","\uD800\uDC00","x\uD800","\uDC00x","é","e\u0301")
        val nodes=problematic.flatMapIndexed { i,sub -> problematic.mapIndexed { j,id -> node(sub,id,"unique-$i-$j") }}
        val actual=TrafficNodes(nodes)
        for(n in nodes) {
            val key=requireNotNull(actual.key(row(terminal(n))))
            assertEquals(uuid(n),key)
            assertEquals(3,UUID.fromString(key).version());assertEquals(2,UUID.fromString(key).variant())
        }
        val more=List(65536){i->node("id-"+i.toChar(),"node-"+i.toChar(),"tile-$i")}
        // Distinct names keep all terminal keys separate, even when UTF-16 is malformed.
        val index=TrafficNodes(more)
        for(n in more) assertEquals(uuid(n),index.key(row(terminal(n))))
    }

    @Test fun duplicateTerminalAndIdentityKeepExactFirstAndLastBehavior() {
        val a=node("01234567-one","first","shared","First label")
        val b=node("01234567-two","second","shared","Last label")
        val c=node("p","id","old","Old")
        val d=node("p","id","new","New")
        val index=TrafficNodes(listOf(a,b,c,d))
        assertNull(index.key(row(terminal(a))));assertNull(index.key(row(terminal(b))))
        assertEquals("First label",index.label(uuid(a)));assertEquals("Last label",index.label(uuid(b)))
        assertEquals(uuid(c),index.key(row(terminal(c))));assertEquals(uuid(d),index.key(row(terminal(d))))
        assertEquals("New",index.label(uuid(c)))
        assertNull(index.key(row("DIRECT")));assertNull(index.key(row(null)))
        assertEquals("…12345678",index.label("abcdefgh12345678"))
        assertNull(TrafficNodes(listOf(a,a)).key(row(terminal(a))))
    }

    @Test fun independentCatalogsAndInterleavedProvidersKeepReferenceProjection() {
        val random=Random(2027)
        repeat(500){
            val rows=List(random.nextInt(0,80)){i->node("provider-"+random.nextInt(5),"id-"+random.nextInt(8),"name-"+random.nextInt(40),"alias-$i")}
            val refs=HashMap<String,String?>();val labels=HashMap<String,String>()
            for(n in rows){val t=terminal(n);val k=uuid(n);refs[t]=if(t in refs)null else k;labels[k]=n.displayName}
            val index=TrafficNodes(rows)
            for((t,k) in refs)assertEquals(k,index.key(row(t)))
            for((k,v) in labels)assertEquals(v,index.label(k))
            assertNull(TrafficNodes(emptyList()).key(row(rows.firstOrNull()?.let(::terminal))))
        }
    }
}
