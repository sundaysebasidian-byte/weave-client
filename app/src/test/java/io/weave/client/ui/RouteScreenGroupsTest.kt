package io.weave.client.ui

import io.weave.client.domain.AppRoute
import io.weave.client.domain.RouteKind
import io.weave.client.domain.RouteTarget
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RouteScreenGroupsTest {
    @Test fun onePassMaintainsOrderAndFilterMatchesNamesAndPackages() {
        val routes = List(500) { i ->
            AppRoute("fixture.$i", "Fixture $i", "A",
                RouteTarget(RouteKind.entries[i % RouteKind.entries.size], "Fixture exit"), 0)
        }
        var reads = 0
        val tracked = object : AbstractList<AppRoute>() {
            override val size = routes.size
            override fun get(index: Int): AppRoute = routes[index].also { reads++ }
        }
        val groups = groupRoutes(tracked)
        assertEquals(500, groups.size)
        assertEquals(500, reads)
        assertEquals(routes.filter { it.target.kind == RouteKind.DIRECT }, groups.direct)
        assertEquals(routes.filter { it.target.kind == RouteKind.BLOCK }, groups.blocked)
        assertEquals(groups, groupRoutes(routes, " "))
        assertEquals(groupRoutes(routes.filter { it.appName.contains("Fixture 42") }), groupRoutes(routes, "  FIXTURE 42 "))
        assertEquals(groupRoutes(routes, "fixture.42"), groupRoutes(routes, "fixture 42"))
        assertEquals(11, groupRoutes(routes, "fixture.42").size)
        assertEquals(0, groupRoutes(routes, "missing").size)
        assertTrue(groupRoutes(routes, "missing").isEmpty)
    }
    @Test fun combinedLabelAndPackageStillSelectsOnlyTheMatchingRule() {
        val target = RouteTarget(RouteKind.DIRECT, "Direct")
        val work = AppRoute("tools.work.chat", "Messages", "A", target, 0)
        val personal = AppRoute("tools.personal.chat", "Messages", "A", target, 0)
        assertEquals(listOf(work), groupRoutes(listOf(personal, work), "messages tools.work").direct)
        assertEquals(listOf(work), groupRoutes(listOf(personal, work), "TOOLS.WORK messages").direct)
    }

    @Test fun supersededQueryStopsBeforeWalkingTheCatalog() {
        val routes = List(4096) { AppRoute("pkg.$it", "App $it", "A", RouteTarget(RouteKind.DIRECT, ""), 0) }
        var checks = 0
        org.junit.Assert.assertThrows(java.util.concurrent.CancellationException::class.java) {
            groupRoutes(routes, "absent") { if (++checks == 2) throw java.util.concurrent.CancellationException() }
        }
        assertEquals(2, checks)
    }

}
