package io.weave.client.ui

import io.weave.client.domain.AppRoute
import io.weave.client.domain.RouteKind

internal data class RouteScreenGroups(
    val proxied: List<AppRoute>, val direct: List<AppRoute>, val blocked: List<AppRoute>,
) {
    val size get() = proxied.size + direct.size + blocked.size
    val isEmpty get() = size == 0
}

internal fun groupRoutes(routes: List<AppRoute>, query: String = "", checkActive: () -> Unit = {}): RouteScreenGroups {
    val proxied = ArrayList<AppRoute>()
    val direct = ArrayList<AppRoute>()
    val blocked = ArrayList<AppRoute>()
    val terms = WeaveSearchTerms(query)
    for ((index, route) in routes.withIndex()) {
        if (index % 128 == 0) checkActive()
        if (!terms.matchesEitherField(route.appName, route.packageName)) continue
        when (route.target.kind) {
            RouteKind.AUTO, RouteKind.FIXED, RouteKind.GROUP -> proxied.add(route)
            RouteKind.DIRECT -> direct.add(route)
            RouteKind.BLOCK -> blocked.add(route)
        }
    }
    return RouteScreenGroups(proxied, direct, blocked)
}
