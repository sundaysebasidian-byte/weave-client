package io.weave.client.routing

import io.weave.client.domain.ProxyNode
import org.junit.Assert.*
import org.junit.Test

class GroupMemberGraphTest {
    private fun fixed(id: String, ref: NodeRef = NodeRef("a","one"), entry: NodeRef? = null) =
        CustomProxyGroup(id = id, name = id, members = listOf(ref), entry = entry)
    private fun nested(id: String, vararg refs: String) =
        CustomProxyGroup(id = id, name = id, members = emptyList(), childGroups = refs.toList())
    private fun filtered(id:String, f:MemberFilter) = CustomProxyGroup(id=id,name=id,members=emptyList(),memberFilter=f)
    private val a = listOf(GroupNode("one","Asia Fast","SS"),GroupNode("two","Asia slow","ss"),
        GroupNode("three","Asia Fast","VMESS")).associateBy { it.id }
    private val b = mapOf("one" to GroupNode("one", "Asia Fast","ss"))

    @Test fun selectiveIndexKeepsProviderOrderAndDoesNotShareDuplicateNodeIds() {
        val rows = listOf(
            ProxyNode("other", "Before", "", "ignored", "ss", null),
            ProxyNode("one", "Initial", "", "a", "ss", null),
            ProxyNode("two", "Second", "", "a", "ss", null),
            ProxyNode("one", "Changed", "", "a", "ss", null),
            ProxyNode("one", "Changed", "", "offline", "ss", null),
        )
        val selected = filtered("live", MemberFilter("a"))
        val offline = filtered("unavailable", MemberFilter("offline"))
        val graph = groupGraph(listOf(selected, offline), rows, setOf("a"))
        assertEquals(listOf(NodeRef("a", "one"), NodeRef("a", "two")), graph.resolve("live")!!.group.members)
        assertNull(graph.resolve("unavailable"))
        val superseded = filtered("old-name", MemberFilter("a", include = "Initial"))
        assertNull(groupGraph(listOf(superseded), rows).resolve("old-name"))
        val unopened = object : AbstractList<ProxyNode>() {
            override val size = 10_000
            override fun get(index: Int): ProxyNode = error("No group needs this catalog")
        }
        assertNull(groupGraph(listOf(offline), unopened, setOf("a")).resolve("unavailable"))
    }

    @Test fun filtersExactProviderProtocolLiteralIncludesAndExcludesAndUpdatesOnNextCatalog() {
        val filter = filtered("filter",MemberFilter("a","ASIA","slow","sS"))
        val groups = listOf(filter)
        fun resolve(catalog: Map<String,GroupNode>) = GroupMemberGraph(groups) { if (it=="a") catalog else b }.resolve("filter")
        assertEquals(setOf(NodeRef("a","one")),resolve(a)!!.leaves)
        val refresh = a - "one" + ("next" to GroupNode("next","Asia Fast","SS"))
        assertEquals(setOf(NodeRef("a","next")),resolve(refresh)!!.leaves)
        assertNull(resolve(emptyMap()))
        assertFalse(MemberFilter("a",".*").matches("Asia","SS"))
        assertFalse(MemberFilter("a","x".repeat(65)).valid())
    }

    @Test fun nestingPreservesChildStrategyAndChainInsteadOfFlatteningOrRoutingDirect() {
        val f=fixed("chain",entry=NodeRef("b","one")).copy(strategy=CustomGroupStrategy.FAILOVER)
        val other=filtered("dynamic",MemberFilter("b"))
        val root=nested("outer",f.id,other.id)
        val graph=GroupMemberGraph(listOf(root,f,other)) { if (it=="a") a else b }
        val parent=graph.resolve(root.id)!!
        assertEquals(listOf(f.id,other.id),parent.group.childGroups)
        assertTrue(parent.group.members.isEmpty())
        assertEquals(setOf("a","b"),parent.subscriptions)
        assertEquals(setOf("outer","chain","dynamic"),parent.groupIds)
        assertEquals(f,graph.resolve("chain")!!.group)
    }

    @Test fun cyclesUnknownAndOverdepthRejectOnlyDependentGroups() {
        val base=fixed("leaf")
        val rows=listOf(base,nested("a","b"),nested("b","a"),nested("self","self"),nested("missing","absent"),
            nested("2","leaf"),nested("3","2"),nested("4","3"),nested("5","4"),nested("all","2","a"))
        val graph=GroupMemberGraph(rows) { a }
        for (bad in listOf("a","b","self","missing","5","all")) assertNull(bad,graph.resolve(bad))
        assertEquals(4,graph.resolve("4")?.depth);assertEquals(setOf(NodeRef("a","one")),graph.resolve("leaf")!!.leaves)
    }

    @Test fun overflowAndUnavailableCatalogFailClosedWithoutTruncatingOrSkippingAChild() {
        val filter=filtered("d",MemberFilter("a")); val root=nested("n","d","gone"); val absent=fixed("gone",NodeRef("missing","node"))
        val huge=(0..128).map { GroupNode(it.toString(),"test $it","ss") }.associateBy { it.id }
        assertNull(GroupMemberGraph(listOf(filter)) { huge }.resolve("d"))
        val graph=GroupMemberGraph(listOf(root,filter,absent)) { if (it=="a") a else emptyMap() }
        assertNotNull(graph.resolve("d")); assertNull(graph.resolve("n"))
    }
}
