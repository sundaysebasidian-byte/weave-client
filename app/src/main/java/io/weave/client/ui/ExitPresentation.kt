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
    var hasHintSeparator = false
    val collisions = mutableMapOf<String, MutableList<ProxyNode>>()
    nodes.forEachIndexed { index, node ->
        if (index % 128 == 0) checkActive()
        if (node.subscriptionId != subscriptionId) return@forEachIndexed
        val label = node.displayName
        if (!hasHintSeparator && '·' in label) hasHintSeparator = true
        val previous = first.putIfAbsent(label, node) ?: return@forEachIndexed
        collisions.getOrPut(label) { mutableListOf(previous) }.add(node)
    }
    if (collisions.isEmpty()) return emptyMap()
    // A provider may already use a literal name such as "JP · Tokyo". Keep those
    // labels untouched and disambiguate our own hints, independently of search order.
    val reserved = if (hasHintSeparator) first.keys else emptySet()
    return buildMap {
        for ((label, sameName) in collisions) {
            checkActive()
            val unique = uniqueFlagCodes(sameName)
            sameName.forEachIndexed { index, node ->
                if (index % 128 == 0) checkActive()
                put(node.id, nameHint(node, index, unique, label, reserved))
            }
        }
    }
}

private fun uniqueFlagCodes(nodes: List<ProxyNode>): Boolean {
    if (nodes.size > 26 * 26) return false
    val seen = HashSet<String>()
    return nodes.all { seen.add(flagCode(it.name) ?: return false) }
}

private fun nameHint(
    node: ProxyNode, index: Int, unique: Boolean, label: String, reserved: Set<String>,
): String {
    val code = flagCode(node.name)
    val base = when {
        code == null -> "#${index + 1}"
        unique -> code
        else -> "$code #${index + 1}"
    }
    if (reserved.isEmpty()) return base
    var hint = base
    var ordinal = 2
    while ("$hint · $label" in reserved) hint = "$base (${ordinal++})"
    return hint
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
    val label = node.displayName
    return hints[node.id]?.let { "$it · $label" } ?: label
}

/** The selection is still keyed by provider and node ID; never persist this decorated label. */
internal fun RouteTarget.selectedPickerLabel(hints: Map<String, String>): String? {
    if (kind != RouteKind.FIXED || label == INVALID_EXIT_LABEL) return null
    return hints[nodeId ?: return null]?.let { "$it · $label" }
}

/**
 * Runtime samples have a synthetic ID and no subscription ID. Resolve against the current
 * selection, not the first node whose shortened name matches. Don't relabel a different live exit.
 */
internal fun fixedExitDisplayName(
    target: RouteTarget,
    nodes: List<ProxyNode>,
    liveName: String?,
    checkActive: () -> Unit = {},
): String? {
    val provider = target.subscriptionId ?: return null
    if (target.kind != RouteKind.FIXED || target.nodeId == null || target.label == INVALID_EXIT_LABEL) return null
    val lastChar = target.label.lastOrNull() ?: return null
    val matches = ArrayList<ProxyNode>()
    val reserved = HashSet<String>()
    val suffix = " · ${target.label}"
    nodes.forEachIndexed { index, node ->
        if (index % 128 == 0) checkActive()
        if (node.subscriptionId != provider) return@forEachIndexed
        val raw = node.alias ?: node.name
        // Removing a prefix cannot change the suffix. Exclude unrelated rows before
        // decoding decorations and allocating a display string. Keep blank/trimmed names.
        if (raw.isNotEmpty()) {
            val last = raw.last()
            if (last == lastChar) {
                if (!raw.endsWith(target.label)) return@forEachIndexed
            } else if (!last.isWhitespace()) return@forEachIndexed
        }
        val label = node.alias ?: NodeDisplayName.core(raw)
        if (label == target.label) matches.add(node)
        else if (label.endsWith(suffix)) reserved.add(label)
    }
    if (matches.size < 2) return matches.singleOrNull()?.takeIf {
        it.id == target.nodeId && (liveName == null || liveName == it.name)
    }?.alias
    val selected = matches.firstOrNull { it.id == target.nodeId } ?: return null
    val visible = if (liveName == null || liveName == selected.name) {
        selected
    } else {
        matches.singleOrNull { it.name == liveName } ?: return null
    }
    // The picker map keeps the last hint for a repeated legacy ID. Resolve only the
    // selected row here, without constructing a map or formatting every other hint.
    val index = matches.indexOfLast { it.id == visible.id }
    val hint = nameHint(matches[index], index, uniqueFlagCodes(matches), target.label, reserved)
    return "$hint · ${target.label}"
}
