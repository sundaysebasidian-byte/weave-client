package io.weave.client.domain

import org.junit.Assert.assertEquals
import org.junit.Test

class SubscriptionTargetReconcilerTest {
    private val subscription = Subscription(
        id = "subscription-1",
        name = "Renamed",
        nodeCount = 1,
    )
    private val node = ProxyNode(
        id = "node-1",
        name = "Remaining",
        region = "",
        subscriptionId = subscription.id,
        protocol = "openvpn",
        latencyMs = null,
    )

    // Exercise the two production paths with the same subscription fixture.
    private fun refresh(
        target: RouteTarget, subscription: Subscription, nodes: List<ProxyNode>, allowBlock: Boolean,
    ): RouteTarget {
        val sources = listOf(subscription)
        if (!allowBlock) return requireNotNull(RouteReferenceSanitizer.defaultTarget(target, sources, nodes))
        val route = AppRoute("test.app", "App", "A", target, 0L)
        return RouteReferenceSanitizer.routes(listOf(route), sources, nodes).single().target
    }

    @Test
    fun `renaming subscription refreshes auto target label`() {
        val refreshed = refresh(
            target = RouteTarget(
                kind = RouteKind.AUTO,
                label = "Old · 自动选择",
                subscriptionId = subscription.id,
            ),
            subscription = subscription,
            nodes = listOf(node),
            allowBlock = true,
        )

        assertEquals("自动选择", refreshed.label)
    }

    @Test
    fun `existing fixed node is retained with refreshed label`() {
        val refreshed = refresh(
            target = RouteTarget(
                kind = RouteKind.FIXED,
                label = "Old · Remaining",
                subscriptionId = subscription.id,
                nodeId = node.id,
            ),
            subscription = subscription,
            nodes = listOf(node),
            allowBlock = true,
        )

        assertEquals(RouteKind.FIXED, refreshed.kind)
        assertEquals("Remaining", refreshed.label)
        assertEquals(node.id, refreshed.nodeId)
    }

    @Test
    fun `removed fixed app node blocks rather than switching exit`() {
        val refreshed = refresh(
            target = RouteTarget(
                kind = RouteKind.FIXED,
                label = "Old · Removed",
                subscriptionId = subscription.id,
                nodeId = "removed-node",
            ),
            subscription = subscription,
            nodes = listOf(node),
            allowBlock = true,
        )

        assertEquals(RouteKind.BLOCK, refreshed.kind)
        assertEquals(subscription.id, refreshed.subscriptionId)
        assertEquals("removed-node", refreshed.nodeId)
        assertEquals("出口已失效，请重新选择", refreshed.label)
    }

    @Test fun `missing default remains fixed and requires explicit reselection`() {
        val target = RouteTarget(RouteKind.FIXED, "old", subscription.id, "gone")
        val next = refresh(target, subscription, listOf(node), false)
        assertEquals(RouteKind.FIXED, next.kind)
        assertEquals("gone", next.nodeId)
    }

    @Test fun `subscription reconciliation distinguishes invalid group and explicit blocks`() {
        val retired = RouteTarget(RouteKind.BLOCK, "旧", groupId = "retired")
        val fixed = RouteTarget(RouteKind.BLOCK, "旧", subscription.id, "missing")
        val manual = RouteTarget(RouteKind.BLOCK, "旧")
        val targets = listOf(retired, fixed, manual)
        val labels = listOf("出口已失效，请重新选择", "出口已失效，请重新选择", "阻止联网")
        for ((index, target) in targets.withIndex()) {
            assertEquals(target.copy(label = labels[index]), refresh(
                target, subscription, listOf(node), allowBlock = true,
            ))
            assertEquals(target, refresh(
                target, subscription, listOf(node), allowBlock = false,
            ))
        }
    }
}
