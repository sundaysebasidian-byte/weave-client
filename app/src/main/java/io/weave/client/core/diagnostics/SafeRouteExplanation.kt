package io.weave.client.core.diagnostics

import io.weave.client.domain.RouteKind

/** A local simulation receipt, deliberately not a real-network claim or an identifier dump. */
internal fun safeRouteExplanation(source: RouteDecisionSource, target: RouteKind?, states: List<LensState>): String = buildString {
    appendLine("Weave route explanation v1")
    appendLine("scope=LOCAL_SIMULATION")
    appendLine("decision=" + source.name)
    appendLine("target=" + (target?.name ?: "NO_EXIT"))
    for (state in LensState.entries) appendLine("checks." + state.name + "=" + states.count { it == state })
    append("No domain, IP, app, rule text, node or subscription identifiers. Not a live network test.")
}
