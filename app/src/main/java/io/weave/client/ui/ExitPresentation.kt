package io.weave.client.ui

import io.weave.client.domain.NodeDisplayName
import io.weave.client.domain.ProxyNode
import io.weave.client.domain.RouteKind
import io.weave.client.domain.RouteTarget

/** Names imported from a provider or chosen by a user are not translation keys. */
internal fun RouteTarget.exitLabel(copy: (String) -> String): String =
    if ((kind == RouteKind.FIXED || kind == RouteKind.GROUP) && label != INVALID_EXIT_LABEL) label
    else copy(label)

/**
 * Only ambiguous labels receive hints. Use the provider's original order before ranking, search or
 * favorites. Never derive the visible or spoken hint from a host, address, credential or node ID.
 */
internal fun pickerNameHints(
    nodes: List<ProxyNode>,
    subscriptionId: String,
    checkActive: () -> Unit = {},
): Map<String, String> {
    val first = HashMap<String, ProxyNode>()
    val collisions = mutableMapOf<String, MutableList<ProxyNode>>()
    nodes.forEachIndexed { index, node ->
        if (index % 128 == 0) checkActive()
        if (node.subscriptionId != subscriptionId) return@forEachIndexed
        val label = NodeDisplayName.core(node.name)
        val previous = first.putIfAbsent(label, node) ?: return@forEachIndexed
        collisions.getOrPut(label) { mutableListOf(previous) }.add(node)
    }
    if (collisions.isEmpty()) return emptyMap()
    return buildMap {
        for (sameName in collisions.values) {
            checkActive()
            val codes = sameName.map { flagCode(it.name) }
            val unique = codes.none { it == null } && codes.toSet().size == codes.size
            sameName.forEachIndexed { index, node ->
                if (index % 128 == 0) checkActive()
                val code = codes[index]
                val hint = if (unique) checkNotNull(code) else listOfNotNull(code, "#${index + 1}").joinToString(" ")
                put(node.id, hint)
            }
        }
    }
}

private fun flagCode(name: String): String? {
    val raw = name.trimStart()
    if (raw.length < 4) return null
    val first = raw.codePointAt(0) - 0x1F1E6
    val second = raw.codePointAt(2) - 0x1F1E6
    if (first !in 0..25 || second !in 0..25) return null
    return "${'A' + first}${'A' + second}"
}

internal fun pickerDisplayName(node: ProxyNode, hints: Map<String, String>): String {
    val label = NodeDisplayName.core(node.name)
    return hints[node.id]?.let { "$it · $label" } ?: label
}
