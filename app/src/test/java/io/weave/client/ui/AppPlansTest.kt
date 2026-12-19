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

    @Test fun onlyReviewedChangesAreAppliedInPlace() {
        val direct = a.copy(target = RouteTarget(RouteKind.DIRECT, "direct"))
        assertEquals(listOf(direct, b), plannedRoutes(listOf(a, b), mapOf(a.packageName to direct)))
        assertEquals(listOf(b), plannedRoutes(listOf(a, b), mapOf(a.packageName to null)))
        assertThrows(IllegalArgumentException::class.java) { plannedRoutes(listOf(a), mapOf(b.packageName to a)) }
        assertEquals(setOf("one.app"), packageList("one.app\n one.app # repeat"))
    }
}
