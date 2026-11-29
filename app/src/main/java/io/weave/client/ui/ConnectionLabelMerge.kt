package io.weave.client.ui

import io.weave.client.core.diagnostics.CoreConnection

internal fun mergeConnectionLabels(
    previous: Map<Int, String>, added: Map<Int, String>, connections: List<CoreConnection>,
): Map<Int, String> {
    if (added.isEmpty()) return previous
    if (previous.size + added.size <= 512) return previous + added
    val active = connections.mapTo(HashSet()) { it.uid }
    // Keep the previous order for surviving UIDs and apply the new labels last. Build only the
    // final map: a filter intermediate and a second copy are unnecessary on a polling screen.
    return buildMap(minOf(previous.size, active.size) + added.size) {
        for ((uid, label) in previous) if (uid in active) put(uid, label)
        putAll(added)
    }
}
