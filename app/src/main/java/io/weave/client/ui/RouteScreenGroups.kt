package io.weave.client.ui

import io.weave.client.domain.AppRoute
import io.weave.client.domain.RouteKind

internal data class RouteScreenGroups(
    val proxied: List<AppRoute>, val direct: List<AppRoute>, val blocked: List<AppRoute>,
) {
    val isEmpty get() = proxied.isEmpty() && direct.isEmpty() && blocked.isEmpty()
}

internal fun groupRoutes(routes: List<AppRoute>, query: String = "", checkActive: () -> Unit = {}): RouteScreenGroups {
    val proxied = ArrayList<AppRoute>()
    val direct = ArrayList<AppRoute>()
    val blocked = ArrayList<AppRoute>()
    val term = query.trim()
    for ((index, route) in routes.withIndex()) {
        if (index % 128 == 0) checkActive()
        if (term.isNotEmpty() && !route.appName.contains(term, ignoreCase = true) &&
            !route.packageName.contains(term, ignoreCase = true)) continue
        when (route.target.kind) {
            RouteKind.AUTO, RouteKind.FIXED, RouteKind.GROUP -> proxied.add(route)
            RouteKind.DIRECT -> direct.add(route)
            RouteKind.BLOCK -> blocked.add(route)
        }
    }
    return RouteScreenGroups(proxied, direct, blocked)
}
