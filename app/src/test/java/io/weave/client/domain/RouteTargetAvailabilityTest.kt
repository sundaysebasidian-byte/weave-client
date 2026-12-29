package io.weave.client.domain

import org.junit.Assert.*
import org.junit.Test

class RouteTargetAvailabilityTest {
    private val metadataOnly = Subscription("a", "A", 18, hasRuntimePayload = false)
    private val usable = Subscription("b", "B", 1)
    private val node = ProxyNode("still-available", "Fixture", "", usable.id, "http", null)

    @Test fun aRemovedLastGroupIsNotAnAvailableExit() {
        val target = RouteTarget(RouteKind.GROUP, "Removed", groupId = "removed")
        assertFalse(target.hasLiveSubscriptionExit(emptyList(), emptyList(), emptyList()))
    }

    @Test fun checksNodeWithinSelectedLiveSubscriptionBeforeWriting() {
        val subscriptions = listOf(metadataOnly, usable)
        assertTrue(RouteTarget(RouteKind.FIXED, "", usable.id, node.id).hasLiveSubscriptionExit(subscriptions, listOf(node)))
        assertFalse(RouteTarget(RouteKind.FIXED, "", usable.id, "removed").hasLiveSubscriptionExit(subscriptions, listOf(node)))
        assertFalse(RouteTarget(RouteKind.FIXED, "", usable.id, node.id).hasLiveSubscriptionExit(subscriptions, listOf(node.copy(subscriptionId = metadataOnly.id))))
        assertFalse(RouteTarget(RouteKind.AUTO, "", metadataOnly.id).hasLiveSubscriptionExit(subscriptions, listOf(node)))
        assertFalse(RouteTarget(RouteKind.AUTO, "", "removed").hasLiveSubscriptionExit(subscriptions, listOf(node)))
        assertTrue(RouteTarget(RouteKind.DIRECT, "").hasLiveSubscriptionExit(emptyList(), emptyList()))
    }
    @Test fun manualProviderIsAvailableOnlyForItsExplicitNode() {
        val manual = usable.copy(id = "manual", manualNode = true)
        val fixed = RouteTarget(RouteKind.FIXED, "", manual.id, node.id)
        val auto = RouteTarget(RouteKind.AUTO, "", manual.id)
        val nodes = listOf(node.copy(subscriptionId = manual.id), node)
        assertFalse(auto.hasLiveSubscriptionExit(listOf(manual, usable), nodes))
        assertTrue(fixed.hasLiveSubscriptionExit(listOf(manual, usable), nodes))
        assertTrue(RouteTarget(RouteKind.AUTO, "", usable.id).hasLiveSubscriptionExit(listOf(manual, usable), nodes))
        assertFalse(fixed.hasLiveSubscriptionExit(listOf(manual.copy(hasRuntimePayload = false)), nodes))
    }
}
