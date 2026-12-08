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

    @Test fun fixedNestedGroupStopsAfterItsLastRequiredMemberOrHop() {
        val chained = fixed("chained", entry = NodeRef("b", "one")).copy(
            via = listOf(NodeRef("b", "two"), NodeRef("b", "three")),
        )
        val parent = nested("parent", chained.id)
        val prefix = listOf(
            ProxyNode("one", "Manual exit", "", "a", "ss", null),
            ProxyNode("one", "Entry", "", "b", "ss", null),
            ProxyNode("two", "Hop", "", "b", "ss", null),
            ProxyNode("three", "Last hop", "", "b", "ss", null),
        )
        val large = object : AbstractList<ProxyNode>() {
            override val size = 10_000
            override fun get(index: Int): ProxyNode =
                prefix.getOrNull(index) ?: error("Group index read beyond the last required reference")
        }
        val graph = groupGraph(listOf(chained, parent), large)
        assertEquals(chained, graph.resolve("chained")!!.group)
        assertEquals(setOf(NodeRef("a", "one")), graph.resolve("parent")!!.leaves)
        assertEquals(setOf("a", "b"), graph.resolve("parent")!!.subscriptions)
        assertNull(groupGraph(listOf(chained, parent), prefix.dropLast(1)).resolve("parent"))
        assertNull(groupGraph(listOf(chained, parent), prefix, setOf("a")).resolve("parent"))
    }

    @Test fun mixedIndexStillReadsFilteredProviderThroughItsLastDuplicate() {
        val fixed = fixed("fixed", NodeRef("b", "one"))
        val filtered = filtered("filtered", MemberFilter("a", include = "match"))
        val sameProviderFixed = fixed("same-provider", NodeRef("a", "one"))
        val parent = nested("parent", fixed.id, filtered.id, sameProviderFixed.id)
        val rows = listOf(
            ProxyNode("one", "fixed", "", "b", "ss", null),
            ProxyNode("one", "match", "", "a", "ss", null),
            ProxyNode("two", "match", "", "a", "ss", null),
            ProxyNode("one", "updated", "", "a", "ss", null),
        )
        val graph = groupGraph(listOf(parent, fixed, filtered, sameProviderFixed), rows)
        assertEquals(listOf(NodeRef("a", "two")), graph.resolve("filtered")!!.group.members)
        assertEquals(
            linkedSetOf(NodeRef("b", "one"), NodeRef("a", "two"), NodeRef("a", "one")),
            graph.resolve("parent")!!.leaves,
        )
    }

    @Test fun earlyExitStillChecksForCancellationBeforeReturningTheGraph() {
        var polls = 0
        val cancelled = java.util.concurrent.CancellationException("cancelled")
        val failure = runCatching {
            groupGraph(listOf(fixed("fixed")), listOf(ProxyNode("one", "One", "", "a", "ss", null))) {
                if (++polls == 2) throw cancelled
            }
        }.exceptionOrNull()
        assertSame(cancelled, failure)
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
