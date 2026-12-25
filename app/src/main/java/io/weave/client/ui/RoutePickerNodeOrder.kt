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

internal class RankedPickerNodes(
    val scope: Any,
    val rows: List<ProxyNode>,
    private val filter: (List<ProxyNode>, String, () -> Unit) -> List<ProxyNode> = { rows, term, check ->
        filterNamedPickerRows(rows, term, checkActive = check)
    },
) {
    // Keep two selective results for one ranking, including the previous edit for backspace.
    // A worker publishes both slots together only after completing a cancellable scan.
    private class Hit(val term: String, val rows: List<ProxyNode>)
    @Volatile private var recent = emptyList<Hit>()

    inner class Search(private val term: String) {
        // A trailing high surrogate may turn into a different character on the next edit.
        // Complete flags and other supplementary characters are safe prefix boundaries.
        private val reusable = rows.size > 512 && term.isNotEmpty() && !term.last().isHighSurrogate()
        // Filtering is case-insensitive; keep the same semantics when deciding whether
        // an edited query can reuse its narrower result.  Without this, changing the
        // case while extending a query (e.g. `tok` -> `TOKY`) needlessly rescanned the
        // full catalog and defeated the prefix cache.
        private val hit = if (reusable) recent.filter { term.startsWith(it.term, ignoreCase = true) }
            .maxByOrNull { it.term.length } else null
        private val input = hit?.rows ?: rows
        val size: Int get() = input.size
        val cached: List<ProxyNode>? get() = hit?.takeIf { it.term == term }?.rows

        fun run(checkActive: () -> Unit): List<ProxyNode> {
            val matches = cached ?: filter(input, term, checkActive)
            checkActive()
            if (reusable && cached == null && matches.size <= minOf(rows.size / 4, 2048)) {
                val previous = hit ?: recent.firstOrNull { it.term != term }
                recent = listOfNotNull(Hit(term, matches), previous)
            }
            return matches
        }
    }
}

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
    nameHints: Map<String, String>? = emptyMap(),
    /** Leave the rows as the provider listed them. */
    keepOrder: Boolean = false,
): RankedPickerNodes? {
    // Updated latency can reorder the same selectable rows. A different provider, catalog,
    // or favorites-only selection invalidates those rows immediately.
    val scope = remember(nodes, subscriptionId, favoritesOnly, favorites.takeIf { favoritesOnly }) { Any() }
    val providerRows = remember(nodes, subscriptionId) { PickerProviderRows(nodes, subscriptionId) }
    val rank = remember(providerRows, health, favorites, favoritesOnly, keepOrder) {
        { checkActive: () -> Unit ->
            val score: ((String) -> Int?)? = if (health.isEmpty) null else { name -> health[name]?.qualityScoreMs }
            if (keepOrder) providerRows.get(checkActive)
            else if (favoritesOnly && favorites.isEmpty()) emptyList()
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
    // Hints are assigned before sorting or filtering. A change of labels invalidates
    // searches, but need not start a second sort when the name projection completes.
    val searchScope = remember(scope, nameHints) { Any() }
    return remember(searchScope, ranked) {
        if (ranked == null || nameHints == null) null
        else RankedPickerNodes(searchScope, ranked) { rows, term, check ->
            filterNamedPickerRows(rows, term, nameHints, check)
        }
    }
}

@Composable
internal fun rememberFilteredPickerNodes(ranked: RankedPickerNodes?, query: String): List<ProxyNode>? {
    if (ranked == null) return null
    val term = query.trim()
    if (term.isEmpty()) return ranked.rows
    val scope = remember(ranked.scope, term) { Any() }
    val search = remember(ranked, term) { ranked.Search(term) }
    search.cached?.let { return it }
    val filter = remember(search) { search::run }
    // Skip the wait for a narrow prefix, not the async scope: a health/priority change can
    // replace the ranking and its prefix cache without invalidating the visible choices.
    val delayMs = if (search.size <= 4096) 0L else 90L
    return rememberNodeProjection(ranked.rows.size, scope, filter, debounceMillis = delayMs)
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
    rows: List<ProxyNode>, term: String, nameHints: Map<String, String> = emptyMap(), checkActive: () -> Unit,
): List<ProxyNode> {
    if (term.isEmpty()) return rows
    val needle = CaseFoldNeedle(term)
    val hasHints = nameHints.isNotEmpty()
    val crossesSeparator = '·' in term
    fun matchesName(node: ProxyNode): Boolean {
        if (needle.foundIn(node.name) || node.alias?.let(needle::foundIn) == true) return true
        if (!hasHints) return false
        val hint = nameHints[node.id] ?: return false
        // The core is already a substring of the raw name. Only a query spanning the
        // separator needs the full decorated label, e.g. "JP · Tokyo".
        return if (crossesSeparator) needle.foundIn(pickerDisplayName(node, nameHints))
            else needle.foundIn(hint)
    }
    if (rows.size <= 512 || term.all { it in '0'..'9' }) return rows.filterIndexed { index, node ->
        if (index % 128 == 0) checkActive()
        matchesName(node) || needle.foundIn(node.protocol)
    }
    // Usually a handful of protocol strings are shared by thousands of rows. Preserve exact
    // JVM Unicode matching and compute the answer once per distinct protocol per query.
    val protocolMatches = HashMap<String, Boolean>(8)
    return rows.filterIndexed { index, node ->
        if (index % 128 == 0) checkActive()
        val matches = protocolMatches[node.protocol] ?: needle.foundIn(node.protocol).also {
            if (protocolMatches.size < 16) protocolMatches[node.protocol] = it
        }
        matches || matchesName(node)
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
        if (hasQuery && !needle.foundIn(node.name) && node.alias?.let(needle::foundIn) != true) continue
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
    if (scoreFor == null) {
        // Without measurements the name order is final within each tier. A stable partition
        // avoids sorting the whole catalog for every star toggle, and keeps ties in input order.
        val starred = ArrayList<ProxyNode>()
        val ordinary = if (favoritesOnly) null else ArrayList<ProxyNode>(byName.size)
        byName.forEachIndexed { rank, node ->
            if (rank % 128 == 0) checkActive()
            if (favoriteKey(node)) starred.add(node) else ordinary?.add(node)
        }
        checkActive()
        if (ordinary == null || ordinary.isEmpty()) return starred
        if (starred.isEmpty()) return byName
        ordinary.addAll(0, starred)
        return ordinary
    }
    val keys = LongArray(byName.size)
    var count = 0
    byName.forEachIndexed { rank, node ->
        if (rank % 128 == 0) checkActive()
        val favorite = favoriteKey(node)
        if (!favoritesOnly || favorite) {
            val score = scoreFor(node.name)?.let { it.toLong() - Int.MIN_VALUE }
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
