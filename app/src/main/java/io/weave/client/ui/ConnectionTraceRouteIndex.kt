package io.weave.client.ui

import io.weave.client.domain.AppRoute

/** A route and its label have the same UID owner; retain the last route for shared UIDs. */
internal fun indexConnectionTraceRoutes(routes: List<AppRoute>, getUid: (String) -> Int?): Map<Int, AppRoute> =
    buildMap {
        for (route in routes) {
            val uid = getUid(route.packageName) ?: continue
            put(uid, route)
        }
    }
