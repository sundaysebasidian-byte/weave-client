package io.weave.client.core.quality

import io.weave.client.core.diagnostics.CoreConnection
import io.weave.client.domain.ProxyNode
import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Test

/** Preserve exact fixed and observed alias semantics, including ambiguity and original object identity. */
class ThroughputIdentifyParityTest {
    private val UID = 12345
    private fun formerIdentify(rows: List<CoreConnection>, uid: Int, nodes: List<ProxyNode>): ProxyNode? {
        val connection = rows.singleOrNull {
            it.uid == uid && it.destination in setOf("speed.cloudflare.com:443", "speed.cloudflare.com")
        } ?: return null
        val selected = connection.chain.filter { it.startsWith("node.") }
        if (selected.size > 1) return null
        val observed = connection.observedTerminal
        if (observed != null && io.weave.client.core.diagnostics.evidenceRoute(observed) !=
            io.weave.client.core.diagnostics.EvidenceRoute.PROXY) return null
        val fixed = selected.singleOrNull()
        if (observed == null && fixed == null) return null
        return nodes.singleOrNull {
            (fixed == null || fixed == "node.${it.subscriptionId}.${it.id}") &&
                (observed == null || observed == io.weave.client.core.engine.mihomoNodePrefix(it.subscriptionId) + it.name)
        }
    }
    private fun node(id:String,sub:String,name:String):ProxyNode=ProxyNode(id,name,"",sub,"ss",null)
    private fun row(i:Int,uid:Int,dest:String,chain:List<String>,observed:String?):CoreConnection=CoreConnection("c$i",uid,"synthetic","tcp",dest,"rule",chain,0,0,"",observedTerminal=observed)
    private fun fixed(n:ProxyNode)="node.${n.subscriptionId}.${n.id}"
    private fun observed(n:ProxyNode)="weave:${n.subscriptionId.take(8)}:${n.name}"
    private fun same(rows: List<CoreConnection>, nodes: List<ProxyNode>, uid: Int = UID): ProxyNode? {
        val expected = formerIdentify(rows, uid, nodes)
        val actual = ThroughputSamples.identify(rows, uid, nodes)
        assertSame(expected, actual)
        return actual
    }
    @Test fun identifyMatchesFormerAliasRulesAndReturnsTheSameNodeObject() {
        val random=Random(19959)
        val subs=listOf("abcdef12-provider","ABCDEF34-more","short","", "a.b","a","abcde\uD83D\uDE80","abcde\uD800x","abcdef12.","12345678","ffffffff-六")
        val ids=listOf("one","two","", "a.b","👋","\uD800","long-"+"字".repeat(104),".",".c","b.c")
        val names=listOf("Tokyo 🚀","ordinary","汉字","", "node.thing","a\nb","\uD800","🧪\u2028suffix","x".repeat(200),":", "other")
        val endpoints=listOf("speed.cloudflare.com","speed.cloudflare.com:443","speed.cloudflare.com:0443","SPEED.CLOUDFLARE.COM:443","speed.cloudflare.com/","speed.cloudflare.com.evil","")
        var checked=0
        for(seed in 0 until 5000){
            val n=listOf(0,1,2,7,48,76)[seed%6]
            val raw=List(n){i->node(ids[random.nextInt(ids.size)]+if(i%4==0)i.toString()else"",subs[random.nextInt(subs.size)],names[random.nextInt(names.size)])}
            val nodes=if(seed%7==0&&raw.isNotEmpty())raw+raw.first().copy(alias="duplicate")else raw
            val winner=raw.getOrNull(seed%maxOf(n,1))?:node("none","abcdef12","missing")
            val chain=when(seed%6){0->listOf("DIRECT");1->listOf("proxy",fixed(winner));2->listOf(fixed(winner),fixed(winner));3->listOf("node.","weave");4->listOf(fixed(winner),"node.other");else->emptyList()}
            val obs=when((seed/6)%7){0->null;1->observed(winner);2->"WEAVE-DIRECT";3->"REJECT";4->"weave:abcdef12:unknown";5->"weave:bad:malformed";else->"weave:12345678:"}
            val dst=endpoints[(seed/42)%endpoints.size]
            val rows=buildList{add(row(0,UID+1,"speed.cloudflare.com",chain,obs));add(row(1,UID,dst,chain,obs));if(seed%11==0)add(row(2,UID,"speed.cloudflare.com:443",chain,obs))}
            same(rows,nodes);checked++
            // Always exercise valid selected winner shape independent of false paths.
            if(n>0){same(listOf(row(1,UID,"speed.cloudflare.com",listOf(fixed(winner)),null)),nodes);same(listOf(row(1,UID,"speed.cloudflare.com:443",listOf("group"),observed(winner))),nodes);checked+=2}
        }
        val x=node("c","a.b","x");val y=node("b.c","a","y")
        check(same(listOf(row(0,UID,"speed.cloudflare.com",listOf(fixed(x)),null)),listOf(x,y))==null);checked++
        val z=node("id","abcdef12-1","name")
        check(same(listOf(row(0,UID,"speed.cloudflare.com:443",listOf(fixed(z)),observed(z))),listOf(z))===z);checked++
        assertEquals(13_334, checked)
    }
}
