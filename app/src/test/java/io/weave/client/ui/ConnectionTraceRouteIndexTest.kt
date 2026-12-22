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
        val all = mapOf(4 to arrayOf("test.c", "test.a"), 9 to arrayOf("test.b"))
        val visits = mutableListOf<Int>()
        val indexed = indexConnectionTraceRoutes(routes, setOf(4, 9, 12)) { uid -> visits += uid; all[uid] }
        assertEquals(listOf(4, 9), indexed.keys.toList())
        assertEquals(listOf(4, 9, 12), visits)
        assertSame(routes[3], indexed[4])
        assertEquals("App c", indexed[4]?.appName)
    }

    @Test fun singleOverrideSkipsUnrelatedPackagesAndPreservesLastOwner() {
        val selected = route("selected")
        val visited = mutableListOf<Int>()
        val resolver: (Int) -> Array<String>? = { uid ->
            visited += uid
            when (uid) {
                2, 7 -> arrayOf("test.other.$uid", selected.packageName)
                8 -> arrayOf("test.unmatched")
                else -> null
            }
        }
        val result = indexConnectionTraceRoutes(listOf(selected), linkedSetOf(2, 7, 8, 11), resolver)
        assertEquals(listOf(2, 7, 8, 11), visited)
        assertEquals(setOf(7), result.keys)
        assertSame(selected, result[7])
        assertEquals(emptyMap<Int, AppRoute>(), indexConnectionTraceRoutes(listOf(selected), setOf(11), resolver))
    }

    @Test fun lookupsAreBoundedByDisplayedOwners() {
        val routes = List(2000) { route(it.toString()) }
        val visits = mutableListOf<Int>()
        val indexed = indexConnectionTraceRoutes(routes, setOf(7)) { uid ->
            visits += uid
            arrayOf("test.1999")
        }
        assertEquals(listOf(7), visits)
        assertSame(routes.last(), indexed[7])
        assertEquals(emptyMap<Int, AppRoute>(), indexConnectionTraceRoutes(routes, emptySet()) { error("No rows") })
        assertEquals(emptyMap<Int, AppRoute>(), indexConnectionTraceRoutes(emptyList(), setOf(1)) { error("No routes") })
    }
}
