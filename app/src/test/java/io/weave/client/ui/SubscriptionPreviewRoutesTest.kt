package io.weave.client.ui

import io.weave.client.domain.AppRoute
import io.weave.client.domain.RouteKind
import io.weave.client.domain.RouteTarget
import org.junit.Assert.assertEquals
import org.junit.Test

class SubscriptionPreviewRoutesTest {
    @Test fun noRemovalDoesNotInspectRules() {
        val unread = object : AbstractList<AppRoute>() {
            override val size get() = 4_096
            override fun get(index: Int): AppRoute = error("unnecessary rule scan")
        }
        assertEquals(emptyList<String>(), affectedPreviewApps(unread, "fixture", emptySet()))
    }

    @Test fun matchesProviderAndRemovedIdWithoutDeduplicatingAppNames() {
        fun route(label: String, provider: String, id: String?) =
            AppRoute(label, label, "X", RouteTarget(RouteKind.FIXED, "", provider, id), 0L)
        val rules = listOf(route("one", "A", "12"), route("ignored", "B", "12"),
            route("one", "A", "1"), route("null", "A", null), route("two", "A", "12"))
        assertEquals(listOf("one", "one", "two"), affectedPreviewApps(rules, "A", setOf("1", "12")))
    }
}
