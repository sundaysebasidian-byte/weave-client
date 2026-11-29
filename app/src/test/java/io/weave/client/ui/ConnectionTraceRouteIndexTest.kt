package io.weave.client.ui

import io.weave.client.domain.AppRoute
import io.weave.client.domain.RouteKind
import io.weave.client.domain.RouteTarget
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class ConnectionTraceRouteIndexTest {
    private fun route(id: String) = AppRoute("test.$id", "App $id", id, RouteTarget(RouteKind.DIRECT, "Fixture"), 0)

    @Test fun sharedUidsUseTheSameLastRouteAndLabelAndMissingPackagesStayAbsent() {
        val routes = listOf(route("a"), route("b"), route("gone"), route("c"))
        val all = mapOf("test.a" to 4, "test.b" to 9, "test.c" to 4)
        val visits = mutableListOf<String>()
        val indexed = indexConnectionTraceRoutes(routes) { packageName -> visits += packageName; all[packageName] }
        assertEquals(listOf(4, 9), indexed.keys.toList())
        assertEquals(routes.map { it.packageName }, visits)
        assertSame(routes[3], indexed[4])
        assertEquals("App c", indexed[4]?.appName)
    }
}
