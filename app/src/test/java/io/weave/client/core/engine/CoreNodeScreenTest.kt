package io.weave.client.core.engine

import io.weave.client.core.bridge.NativeCoreException
import io.weave.client.domain.SkippedNodeNotice
import io.weave.client.routing.CustomProxyGroup
import io.weave.client.routing.NodeRef
import io.weave.client.subscription.ClashYamlCodec
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CoreNodeScreenTest {
    private fun node(name: String, type: String = "ss", port: Int = 1) = mapOf<String, Any?>("name" to name, "type" to type, "port" to port)

    /** Answers like the pinned core: it stops at the first node it refuses. */
    private class FakeCore(val indexed: Boolean = true, val refuse: (Map<String, Any?>) -> String?) {
        var calls = 0
        fun validate(config: String): Result<Unit> {
            calls++
            val provider = (ClashYamlCodec.read(config)["proxy-providers"] as Map<*, *>)["probe"] as Map<*, *>
            val nodes = ClashYamlCodec.nodeList(provider["payload"])
            assertEquals("the core drops repeated names", nodes.size, nodes.map { it["name"] }.toSet().size)
            nodes.forEachIndexed { index, node ->
                refuse(node)?.let {
                    val place = if (indexed) "proxy $index error: $it" else it
                    return Result.failure(NativeCoreException("parse proxy provider probe error: $place"))
                }
            }
            return Result.success(Unit)
        }
    }

    @Test fun onlyRefusedNodesAreLeftOut() = runBlocking {
        val nodes = (1..200).map { node("n$it", port = it) }
        val bad = setOf(3, 77, 78, 200)
        for (indexed in listOf(true, false)) {
            val core = FakeCore(indexed) { if (it["port"] in bad) "ss cipher error" else null }
            val screen = CoreNodeScreen()
            assertFalse(screen.hasRefused("sub"))
            assertTrue(screen.screen(mapOf("sub" to nodes, "good" to nodes.take(2)), core::validate))
            assertEquals(nodes.filterNot { it["port"] in bad }, screen.usable("sub", nodes))
            assertFalse(screen.hasRefused("good"))
            assertTrue("${core.calls} calls", core.calls <= if (indexed) 6 else 70)
        }
    }

    @Test fun anUnknownProtocolIsRefusedInOneStep() = runBlocking {
        val nodes = (1..300).map { node("n$it", if (it % 2 == 0) "future" else "ss", it) }
        val core = FakeCore { if (it["type"] == "future") "unsupport proxy type: future" else null }
        val screen = CoreNodeScreen()
        assertTrue(screen.screen(mapOf("sub" to nodes), core::validate))
        assertEquals(150, screen.usable("sub", nodes).size)
        assertEquals(2, core.calls)
    }

    @Test fun nodesAreNotBlamedForOtherFailures() = runBlocking {
        val screen = CoreNodeScreen()
        assertFalse(screen.screen(mapOf("sub" to listOf(node("a")))) { Result.failure(NativeCoreException("dns is broken")) })
        assertFalse(screen.screen(mapOf("sub" to listOf(node("a")))) { Result.success(Unit) })
        assertFalse(screen.hasRefused("sub"))
    }

    @Test fun aSlowCoreCannotDelayTheConnectionForLong() = runBlocking {
        var clock = 0L
        val screen = CoreNodeScreen { clock }
        val nodes = (1..100).map { node("n$it", port = it) }
        val core = FakeCore { "every node" }
        screen.screen(mapOf("sub" to nodes)) { clock += 5_000_000_000L; core.validate(it) }
        assertEquals(4, core.calls)
    }

    @Test fun aChangedNodeGetsAnotherChance() = runBlocking {
        val screen = CoreNodeScreen()
        val core = FakeCore { "bad port" }
        screen.screen(mapOf("sub" to listOf(node("a", port = 1))), core::validate)
        assertEquals(1, screen.usable("sub", listOf(node("a", port = 1), node("a", port = 2))).size)
    }

    @Test fun noticeSurvivesTheTripBetweenProcesses() {
        val notice = checkNotNull(SkippedNodeNotice.of(4, listOf("a:b", "c\u001Fx", "d", "e")))
        assertEquals("4 (a:b · c x · d …)", notice.summary)
        assertEquals(notice, SkippedNodeNotice.decode(notice.encode()))
        val imported = notice.copy(names = "", subscription = "Plan")
        assertEquals(imported, SkippedNodeNotice.decode(imported.encode()))
        assertEquals("4", imported.summary)
        assertNull(SkippedNodeNotice.of(0, emptyList()))
        assertNull(SkippedNodeNotice.decode("新配置已安全生效"))
    }

    @Test fun groupsKeepTheirWorkingMembers() {
        fun ref(id: String) = NodeRef("sub", id)
        val refused = setOf(ref("x"))::contains
        val group = CustomProxyGroup(name = "g", members = listOf(ref("a"), ref("x")), entry = ref("x"), entryFallbacks = listOf(ref("b")))
        val kept = group.without(refused)
        assertEquals(listOf(ref("a")), kept.members)
        assertEquals(ref("b"), kept.entry)
        assertEquals(emptyList<NodeRef>(), kept.entryFallbacks)
        // Nothing usable is left, so the group must stay broken and be blocked, not become empty.
        assertEquals(listOf(ref("x")), group.copy(members = listOf(ref("x"))).without(refused).members)
        assertEquals(listOf(ref("x")), group.copy(via = listOf(ref("x")), entry = ref("b"), entryFallbacks = emptyList()).without(refused).via)
        val intact = CustomProxyGroup(name = "g", members = listOf(ref("a")))
        assertTrue(intact === intact.without(refused))
    }

    @Test fun siblingDialersBecomeTopLevelOutbounds() {
        val nodes = listOf(
            node("exit") + ("dialer-proxy" to "middle"), node("middle") + ("dialer-proxy" to "entry"), node("entry"),
            node("group") + ("dialer-proxy" to "Some group"), node("a") + ("dialer-proxy" to "b"), node("b") + ("dialer-proxy" to "a"),
        )
        val dialers = SiblingDialers("weave:12345678:", nodes)
        val resolved = dialers.resolve().associateBy { it["name"] }
        val outbounds = dialers.outbounds.associateBy { it["name"] }
        assertEquals("dialer:weave:12345678:middle", resolved.getValue("exit")["dialer-proxy"])
        assertEquals("dialer:weave:12345678:entry", outbounds.getValue("dialer:weave:12345678:middle")["dialer-proxy"])
        assertFalse(outbounds.getValue("dialer:weave:12345678:entry").containsKey("dialer-proxy"))
        assertEquals("Some group", resolved.getValue("group")["dialer-proxy"])
        assertEquals(nodes.map { it["name"] }, dialers.resolve().map { it["name"] })
        val plain = listOf(node("a"))
        assertTrue(plain === SiblingDialers("p", plain).resolve())
    }
}
