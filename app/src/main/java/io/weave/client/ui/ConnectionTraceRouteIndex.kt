package io.weave.client.ui

import io.weave.client.domain.AppRoute

/** Resolve only visible UIDs. Preserve the last saved route for a shared UID. */
internal fun indexConnectionTraceRoutes(
    routes: List<AppRoute>,
    visibleUids: Set<Int>,
    packagesForUid: (Int) -> Array<String>?,
): Map<Int, AppRoute> {
    if (routes.isEmpty() || visibleUids.isEmpty()) return emptyMap()
    val owners = buildMap {
        for (uid in visibleUids) {
            packagesForUid(uid)?.forEach { put(it, uid) }
        }
    }
    return buildMap {
        for (route in routes) {
            val uid = owners[route.packageName] ?: continue
            put(uid, route)
        }
    }
}
