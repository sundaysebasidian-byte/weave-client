package io.weave.client.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import io.weave.client.domain.ProxyNode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal class RankedPickerNodes(val scope: Any, val rows: List<ProxyNode>)

@Composable
internal fun rememberRankedPickerNodes(
    nodes: List<ProxyNode>,
    health: NodeHealthIndex,
    favorites: Set<String> = emptySet(),
    favoritesOnly: Boolean = false,
    subscriptionId: String? = null,
): RankedPickerNodes? {
    // Updated latency can reorder the same selectable rows. A different provider, catalog,
    // or favorites-only selection invalidates those rows immediately.
    val scope = remember(nodes, subscriptionId, favoritesOnly, favorites.takeIf { favoritesOnly }) { Any() }
    val providerRows = remember(nodes, subscriptionId) { PickerProviderRows(nodes, subscriptionId) }
    val rank = remember(providerRows, health, favorites, favoritesOnly) {
        { checkActive: () -> Unit ->
            val score: ((String) -> Int?)? = if (health.isEmpty) null else { name -> health[name]?.qualityScoreMs }
            if (favoritesOnly && favorites.isEmpty()) emptyList()
            else {
                val candidates = providerRows.get(checkActive)
                orderRoutePickerNodes(candidates, favorites, favoritesOnly, "",
                    checkActive.takeIf { candidates.size > 512 }, score)
            }
        }
    }
    val ranked = rememberNodeProjection(nodes.size, scope, rank)
    return remember(scope, ranked) { ranked?.let { RankedPickerNodes(scope, it) } }
}

@Composable
internal fun rememberFilteredPickerNodes(ranked: RankedPickerNodes?, query: String): List<ProxyNode>? {
    if (ranked == null) return null
    val term = query.trim()
    if (term.isEmpty()) return ranked.rows
    val scope = remember(ranked.scope, term) { Any() }
    val filter = remember(ranked, term) {
        { checkActive: () -> Unit ->
            ranked.rows.filterIndexed { index, node ->
                if (index % 128 == 0) checkActive()
                node.name.contains(term, ignoreCase = true) || node.protocol.contains(term, ignoreCase = true)
            }
        }
    }
    return rememberNodeProjection(ranked.rows.size, scope, filter, debounceMillis = 90)
}

@Composable
internal fun <T> rememberNodeProjection(
    size: Int,
    scope: Any,
    project: (() -> Unit) -> T,
    debounceMillis: Long = 0,
    asyncAbove: Int = 512,
): T? {
    if (size <= asyncAbove) return remember(project) { project {} }
    val result = produceState<Pair<Any, T>?>(null, scope, project) {
        if (debounceMillis > 0) delay(debounceMillis)
        val projected = withContext(Dispatchers.Default) { project { ensureActive() } }
        value = scope to projected
    }
    return result.value?.takeIf { it.first === scope }?.second
}

/** Presentation only: compute each candidate's sort keys once, not on every comparison. */
internal fun orderRoutePickerNodes(
    nodes: Iterable<ProxyNode>,
    favorites: Set<String>,
    favoritesOnly: Boolean,
    query: String,
    checkActive: (() -> Unit)? = null,
    scoreFor: ((rawName: String) -> Int?)?,
): List<ProxyNode> {
    if (favoritesOnly && favorites.isEmpty()) return emptyList()
    val hasQuery = query.isNotBlank()
    // Before a health run (with no favorites), the only ordering key is the name.
    if (scoreFor == null && favorites.isEmpty() && !hasQuery) {
        if (checkActive == null) return nodes.sortedBy { it.name }
        val ordered = ArrayList<ProxyNode>()
        for ((index, node) in nodes.withIndex()) {
            if (index % 128 == 0) checkActive()
            ordered.add(node)
        }
        ordered.sortWith(checkingOrder(compareBy { it.name }, checkActive))
        checkActive()
        return ordered
    }
    val isFavorite = favoritePickerKeys(favorites)
    val ranked = ArrayList<RankedPickerNode>()
    for ((index, node) in nodes.withIndex()) {
        if (checkActive != null && index % 128 == 0) checkActive()
        if (hasQuery && !node.name.contains(query, ignoreCase = true)) continue
        val favorite = isFavorite(node)
        if (favoritesOnly && !favorite) continue
        ranked.add(RankedPickerNode(node, favorite, scoreFor?.invoke(node.name)))
    }
    ranked.sortWith(if (checkActive == null) ROUTE_PICKER_ORDER else checkingOrder(ROUTE_PICKER_ORDER, checkActive))
    checkActive?.invoke()
    return ranked.map { it.node }
}

/** Abandon an obsolete sort before it can consume a full worker time slice. */
private fun <T> checkingOrder(order: Comparator<T>, checkActive: () -> Unit): Comparator<T> {
    var compared = 0
    return Comparator { first, second ->
        if (compared++ % 128 == 0) checkActive()
        order.compare(first, second)
    }
}

private fun favoritePickerKeys(favorites: Set<String>): (ProxyNode) -> Boolean {
    if (favorites.isEmpty()) return { false }
    val byProvider = HashMap<String, MutableSet<String>>()
    for (key in favorites) {
        val slash = key.indexOf('/')
        if (slash == -1) continue // No provider/node pair can produce this legacy key.
        if (key.lastIndexOf('/') != slash) {
            // Older or unusual IDs may themselves contain separators. Keep original matching
            // for such keys rather than picking a different split point.
            return { "${it.subscriptionId}/${it.id}" in favorites }
        }
        byProvider.getOrPut(key.substring(0, slash)) { HashSet() }.add(key.substring(slash + 1))
    }
    return { node -> byProvider[node.subscriptionId]?.contains(node.id) == true }
}

private data class RankedPickerNode(val node: ProxyNode, val favorite: Boolean, val score: Int?)

private val ROUTE_PICKER_ORDER = Comparator<RankedPickerNode> { a, b ->
    if (a.favorite != b.favorite) return@Comparator if (a.favorite) -1 else 1
    val left = a.score
    val right = b.score
    if (left == null && right != null) return@Comparator 1
    if (left != null && right == null) return@Comparator -1
    if (left != null && right != null) {
        val byScore = left.compareTo(right)
        if (byScore != 0) return@Comparator byScore
    }
    a.node.name.compareTo(b.node.name)
}
