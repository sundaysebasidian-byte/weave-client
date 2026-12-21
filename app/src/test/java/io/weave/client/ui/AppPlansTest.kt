package io.weave.client.ui

import io.weave.client.domain.*
import org.junit.Assert.*
import org.junit.Test

class AppPlansTest {
    private val target = RouteTarget(RouteKind.FIXED, "private name", "sub1", "node1")
    private val a = AppRoute("one.app", "one", "o", target, 0L)
    private val b = a.copy(packageName = "two.app")

    @Test fun exportCarriesNoNamesAndRequiresExactDestination() {
        val text = encodePlan(listOf(a))
        assertFalse(text.contains(target.label))
        assertEquals(target, decodePlan(text, listOf(target))[a.packageName])
        assertNull(decodePlan(text, listOf(target.copy(subscriptionId = "sub2"))).values.single())
        assertThrows(IllegalArgumentException::class.java) { decodePlan(encodePlan(listOf(a, a)), emptyList()) }
    }

    @Test fun fixedExitsRetainOrderAndIdentityEvenWhenProvidersShareNodeIds() {
        val subscriptions = listOf(Subscription("sub1", "One", 1), Subscription("sub2", "Two", 2))
        val nodes = listOf(
            ProxyNode("shared", "First", "", "sub2", "HTTP", null),
            ProxyNode("missing", "Unavailable", "", "removed", "HTTP", null),
            ProxyNode("shared", "Second", "", "sub1", "HTTP", null),
            ProxyNode("next", "Last", "", "sub2", "HTTP", null),
        )
        val direct = RouteTarget(RouteKind.DIRECT, "Direct")
        val exits = mutableListOf(direct)
        exits.appendAppPlanFixedExits(subscriptions + subscriptions.first(), nodes)
        assertEquals(listOf(
            direct,
            RouteTarget(RouteKind.FIXED, "First", "sub2", "shared"),
            RouteTarget(RouteKind.FIXED, "Second", "sub1", "shared"),
            RouteTarget(RouteKind.FIXED, "Last", "sub2", "next"),
        ), exits)
    }

    @Test fun emptyAndSingleProviderSelectionsStayScoped() {
        val nodes = listOf(
            ProxyNode("a", "Local", "", "live", "HTTP", null),
            ProxyNode("b", "Unavailable", "", "other", "HTTP", null),
        )
        val exits = mutableListOf<RouteTarget>()
        exits.appendAppPlanFixedExits(emptyList(), nodes)
        exits.appendAppPlanFixedExits(listOf(Subscription("live", "Live", 1)), emptyList())
        assertTrue(exits.isEmpty())
        exits.appendAppPlanFixedExits(listOf(Subscription("live", "Live", 1)), nodes)
        assertEquals(listOf(RouteTarget(RouteKind.FIXED, "Local", "live", "a")), exits)
    }

    @Test fun onlyReviewedChangesAreAppliedInPlace() {
        val direct = a.copy(target = RouteTarget(RouteKind.DIRECT, "direct"))
        assertEquals(listOf(direct, b), plannedRoutes(listOf(a, b), mapOf(a.packageName to direct)))
        assertEquals(listOf(b), plannedRoutes(listOf(a, b), mapOf(a.packageName to null)))
        assertThrows(IllegalArgumentException::class.java) { plannedRoutes(listOf(a), mapOf(b.packageName to a)) }
        assertEquals(setOf("one.app"), packageList("one.app\n one.app # repeat"))
    }
}
