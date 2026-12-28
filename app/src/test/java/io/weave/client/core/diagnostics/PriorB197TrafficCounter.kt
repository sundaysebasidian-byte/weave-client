package io.weave.client.core.diagnostics

internal class PriorTrafficCounter {
    private var previous = emptyMap<String, ObservedCounter>()
    private val routeKeys = EvidenceRoute.entries.map { TrafficKey(EvidenceAxis.ROUTE, it.name) }
    private val ruleKeys = EvidenceRule.entries.map { TrafficKey(EvidenceAxis.RULE, it.name) }
    private var timestamp: Long? = null

    fun reset() {
        previous = emptyMap()
        timestamp = null
    }

    fun sample(rows: Iterable<ObservedCounter>, elapsed: Long): Map<TrafficKey, TrafficCount> {
        val before = previous
        val gap = timestamp?.let { elapsed - it }
        previous = buildMap {
            for (row in rows) if (row.id.isNotBlank() && row.lifetime.isNotBlank() && row.up >= 0 && row.down >= 0) put(row.id, row)
        }
        timestamp = elapsed
        if (gap == null || gap !in 1..6_000) return emptyMap()
        val result = mutableMapOf<TrafficKey, TrafficCount>()
        for (current in previous.values) {
            val old = before[current.id]
            val delta = when {
                old == null -> TrafficCount(appearances = 1)
                old.lifetime != current.lifetime || old.rule != current.rule || old.route != current.route ||
                    current.up < old.up || current.down < old.down -> continue
                current.up == old.up && current.down == old.down -> continue
                else -> TrafficCount(current.up - old.up, current.down - old.down)
            }
            val route = routeKeys[current.route.ordinal]
            val rule = ruleKeys[current.rule.ordinal]
            result[route] = result[route]?.plus(delta) ?: delta
            result[rule] = result[rule]?.plus(delta) ?: delta
            if (current.node != null && (old == null || old.node == current.node)) {
                val key = TrafficKey(EvidenceAxis.NODE, current.node)
                result[key] = result[key]?.plus(delta) ?: delta
            }
        }
        return result
    }
}
