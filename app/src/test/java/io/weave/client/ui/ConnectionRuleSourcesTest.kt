package io.weave.client.ui

import io.weave.client.domain.ProxyNode
import io.weave.client.domain.Subscription
import org.junit.Assert.*
import org.junit.Test
import kotlin.random.Random

class ConnectionRuleSourcesTest {
    private fun node(s: String, n: String, name: String = "name") = ProxyNode(n, name, "", s, "ss", null)
    private fun subscription(id: String, name: String = "source") = Subscription(id, name, 0)
    private fun checkParity(last: String?, nodes: List<ProxyNode>, sources: List<Subscription>) {
        assertSame(nodes.firstOrNull { last == "node.${it.subscriptionId}.${it.id}" }, connectionRuleObservedNode(last, nodes))
        assertSame(sources.firstOrNull { last == "sub.${it.id}.auto" }, connectionRuleObservedSubscription(last, sources))
    }

    @Test fun arbitraryUtf16AndAmbiguousAliasesKeepFirstOwner() {
        val fields = listOf("", "a", "s.", ".x", "a.b", "分组", "🧭", "\uD800", "\uDC00", "\u0000", "foo\n", "auto")
        val nodes = fields.flatMap { s -> fields.map { n -> node(s, n) } }
        val sources = fields.map { subscription(it) }
        for (n in nodes) checkParity("node.${n.subscriptionId}.${n.id}", nodes, sources)
        for (s in sources) checkParity("sub.${s.id}.auto", nodes, sources)
        val first = node("a.b", "c", "first")
        val second = node("a", "b.c", "second")
        assertSame(first, connectionRuleObservedNode("node.a.b.c", listOf(first,second)))
        val firstSub = subscription("x", "first")
        assertSame(firstSub, connectionRuleObservedSubscription("sub.x.auto", listOf(firstSub, subscription("x"))))
    }

    @Test fun unrelatedAndMalformedTerminalsNeverMatch() {
        val nodes = listOf(node("a","b"), node("",""))
        val sources = listOf(subscription("a"), subscription(""))
        for (last in listOf(null,"","DIRECT","REJECT","DEFAULT","group.a","Node.a.b","node.a.b.extra","node.a","node..", "sub..auto","sub.a.autO","sub.a.auto.extra","sub.auto")) {
            checkParity(last,nodes,sources)
        }
        checkParity("node.a.b",emptyList(),emptyList())
    }

    @Test fun largeAndRepeatedOwnersRemainIdentical() {
        val nodes=List(4096){ i -> node("p${i%32}","id${i/32}") }
        val sources=List(32){ subscription("p$it") }
        for(i in listOf(0,1,127,1024,4095)) {
            val n=nodes[i];checkParity("node.${n.subscriptionId}.${n.id}",nodes,sources)
        }
        for(i in listOf(0,31)) checkParity("sub.p$i.auto",nodes,sources)
        val random=Random(202)
        repeat(500) {
            val term = if(it%3==0) "node."+random.nextInt()+".id" else if(it%3==1) "sub.p"+random.nextInt(64)+".auto" else random.nextInt().toString()
            checkParity(term,nodes.take(64),sources)
        }
    }
}
