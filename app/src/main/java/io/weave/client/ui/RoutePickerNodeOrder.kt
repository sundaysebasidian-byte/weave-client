package io.weave.client.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import io.weave.client.domain.ProxyNode
import io.weave.client.domain.RouteKind
import io.weave.client.domain.RouteTarget
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

private const val PACKED_RANKING_LIMIT = 16384

internal class RankedPickerNodes(val scope: Any, val rows: List<ProxyNode>)

@Composable
internal fun rememberFixedExitDisplayName(
    target: RouteTarget?,
    nodes: List<ProxyNode>,
    liveName: String? = null,
): String? {
    if (target == null || target.kind != RouteKind.FIXED) return null
    val project = remember(nodes, target, liveName) {
        { check: () -> Unit -> fixedExitDisplayName(target, nodes, liveName, check) }
    }
    return rememberNodeProjection(nodes.size, project, project)
}

@Composable
internal fun rememberPickerNameHints(nodes: List<ProxyNode>, subscriptionId: String): Map<String, String>? {
    val project = remember(nodes, subscriptionId) {
        { checkActive: () -> Unit -> pickerNameHints(nodes, subscriptionId, checkActive) }
    }
    return rememberNodeProjection(nodes.size, project, project)
}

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
                if (!favoritesOnly && candidates.size in 513..PACKED_RANKING_LIMIT) {
                    val byName = providerRows.nameOrder(candidates, checkActive)
                    orderNamedPickerNodes(byName, favorites, favoritesOnly, checkActive, score)
                } else orderRoutePickerNodes(candidates, favorites, favoritesOnly, "",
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
            filterNamedPickerRows(ranked.rows, term, checkActive)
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

internal fun filterNamedPickerRows(
    rows: List<ProxyNode>, term: String, checkActive: () -> Unit,
): List<ProxyNode> {
    if (term.isEmpty()) return rows
    val needle = CaseFoldNeedle(term)
    if (rows.size <= 512 || term.all { it in '0'..'9' }) return rows.filterIndexed { index, node ->
        if (index % 128 == 0) checkActive()
        needle.foundIn(node.name) || needle.foundIn(node.protocol)
    }
    // Usually a handful of protocol strings are shared by thousands of rows. Preserve exact
    // JVM Unicode matching and compute the answer once per distinct protocol per query.
    val protocolMatches = HashMap<String, Boolean>(8)
    return rows.filterIndexed { index, node ->
        if (index % 128 == 0) checkActive()
        val matches = protocolMatches[node.protocol] ?: needle.foundIn(node.protocol).also {
            if (protocolMatches.size < 16) protocolMatches[node.protocol] = it
        }
        matches || needle.foundIn(node.name)
    }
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
    val needle = CaseFoldNeedle(query)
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
        if (hasQuery && !needle.foundIn(node.name)) continue
        val favorite = isFavorite(node)
        if (favoritesOnly && !favorite) continue
        ranked.add(RankedPickerNode(node, favorite, scoreFor?.invoke(node.name)))
    }
    ranked.sortWith(if (checkActive == null) ROUTE_PICKER_ORDER else checkingOrder(ROUTE_PICKER_ORDER, checkActive))
    checkActive?.invoke()
    return ranked.map { it.node }
}

/**
 * Re-rank the already stable name order without allocating one boxed rank object per node.
 * Each key fits in 63 bits: favorite tier (1), signed score plus null sentinel (33), rank (29).
 */
internal fun orderNamedPickerNodes(
    byName: List<ProxyNode>,
    favorites: Set<String>,
    favoritesOnly: Boolean,
    checkActive: () -> Unit,
    scoreFor: ((String) -> Int?)?,
): List<ProxyNode> {
    if (favorites.isEmpty() && !favoritesOnly && scoreFor == null) return byName
    val favoriteKey = favoritePickerKeys(favorites)
    val keys = LongArray(byName.size)
    var count = 0
    byName.forEachIndexed { rank, node ->
        if (rank % 128 == 0) checkActive()
        val favorite = favoriteKey(node)
        if (!favoritesOnly || favorite) {
            val score = scoreFor?.invoke(node.name)?.let { it.toLong() - Int.MIN_VALUE }
                ?: (1L shl 32)
            keys[count++] = (if (favorite) 0L else 1L shl 62) or (score shl 29) or rank.toLong()
        }
    }
    checkActive()
    // The production caller limits the size of this non-interruptible sort. Check before and after.
    java.util.Arrays.sort(keys, 0, count)
    checkActive()
    return List(count) { index ->
        if (index % 128 == 0) checkActive()
        byName[(keys[index] and ((1L shl 29) - 1)).toInt()]
    }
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
