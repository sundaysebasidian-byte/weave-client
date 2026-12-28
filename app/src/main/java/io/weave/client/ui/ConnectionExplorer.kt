package io.weave.client.ui

import androidx.compose.foundation.clickable
import androidx.compose.material.icons.rounded.Close
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.draw.scale
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.weave.client.domain.TrafficFormat
import io.weave.client.R
import io.weave.client.core.diagnostics.CoreConnection

internal fun ownedConnectionIds(rows: List<CoreConnection>, uid: Int, installation: ConnectionLabel): List<String> {
    if (uid <= 0 || installation.text.isBlank() || installation.installedAt == null) return emptyList()
    val result = ArrayList<String>()
    for (row in rows) if (row.uid == uid && installation.appliesTo(row)) result.add(row.id)
    return result
}

/** An explicit anchor also covers moves beyond LazyColumn's nearby key window. */
@Composable
internal fun KeepConnectionPosition(
    state: LazyListState, rows: List<CoreConnection>, groups: List<SocketGroup>?, overview: Boolean,
) {
    DisposableEffect(state, rows, groups, overview) {
        val index = state.firstVisibleItemIndex
        val offset = state.firstVisibleItemScrollOffset
        val key = state.layoutInfo.visibleItemsInfo.firstOrNull { it.index == index }?.key
        if (!state.isScrollInProgress && key is String) {
            val next = when {
                index == 0 && offset == 0 -> 0
                groups != null -> groups.indexOfFirst { "app:${it.uid}" == key }
                else -> rows.indexOfFirst { it.id == key }.let { if (it >= 0 && overview) it + 1 else it }
            }
            if (next >= 0) state.requestScrollToItem(next, offset)
        }
        onDispose {}
    }
}

internal enum class Transport { ALL, TCP, UDP, OTHER }

internal enum class SocketOrder { DEFAULT, TOTAL, DOWN, UP, OLDEST, NEWEST, SPEED, APP }

internal data class SocketOptions(
    val order: SocketOrder = SocketOrder.DEFAULT,
    val uid: Int? = null,
    val transport: Transport = Transport.ALL,
    val route: ConnectionRouteKind? = null,
    val matchUnknown: Boolean = false,
    val flow: FlowFilter? = null,
) {
    fun project(
        rows: List<CoreConnection>, term: String, labels: Map<Int, ConnectionLabel>, check: () -> Unit,
    ): List<CoreConnection> {
        val matches = filterConnectionRows(rows, term, labels, matchUnknown, check)
        if (this == SocketOptions()) return matches
        val result = matches.filterIndexedTo(ArrayList()) { index, row ->
            if (index % 128 == 0) check()
            if (uid != null && row.uid != uid) return@filterIndexedTo false
            if (flow != null && !flow.matches(row)) return@filterIndexedTo false
            val protocol = when {
                row.network.equals("tcp", true) -> Transport.TCP
                row.network.equals("udp", true) -> Transport.UDP
                else -> Transport.OTHER
            }
            (transport == Transport.ALL || transport == protocol) && (route == null || connectionRouteKind(row) == route)
        }
        check()
        when (order) {
            SocketOrder.DEFAULT -> Unit
            SocketOrder.SPEED -> result.sortByDescending { it.bytesPerSecond }
            SocketOrder.APP -> {
                val keyed = result.mapIndexed { index, row ->
                    if (index % 128 == 0) check()
                    row to (labels[row.uid]?.takeIf { it.appliesTo(row) }?.text ?: "\uffff")
                }.sortedWith(compareBy<Pair<CoreConnection, String>> { it.second }.thenBy { it.first.uid })
                check()
                return keyed.map { it.first }
            }
            SocketOrder.OLDEST -> result.sortWith(compareBy(nullsLast<java.time.Instant>()) { it.startedAtInstant })
            SocketOrder.NEWEST -> result.sortByDescending { it.startedAtInstant }
            SocketOrder.UP -> result.sortByDescending { if (it.hasMeasuredCounters) it.uploadBytes else null }
            SocketOrder.DOWN -> result.sortByDescending { if (it.hasMeasuredCounters) it.downloadBytes else null }
            SocketOrder.TOTAL -> result.sortByDescending {
                if (it.hasMeasuredCounters) saturatedSum(it.uploadBytes, it.downloadBytes) else null
            }
        }
        return result
    }
}

@Composable
internal fun SocketTools(current: SocketOptions, apply: (SocketOptions) -> Unit) {
    LibraryTools("socket-tools", current, SocketOptions(), apply) { draft, update ->
        ToolChoices(R.string.library_sort, SocketOrder.entries, draft.order, {
            when (it) {
                SocketOrder.DEFAULT -> R.string.library_default
                SocketOrder.SPEED -> R.string.auto_speed
                SocketOrder.APP -> R.string.net_apps
                SocketOrder.TOTAL -> R.string.library_total
                SocketOrder.UP -> R.string.library_up
                SocketOrder.DOWN -> R.string.library_down
                SocketOrder.OLDEST -> R.string.library_oldest
                SocketOrder.NEWEST -> R.string.library_newest
            }
        }) { update(draft.copy(order = it)) }
        ToolChoices(R.string.library_protocol, Transport.entries, draft.transport, {
            when (it) {
                Transport.ALL -> R.string.library_all
                Transport.TCP -> R.string.library_tcp
                Transport.UDP -> R.string.library_udp
                Transport.OTHER -> R.string.library_other
            }
        }) { update(draft.copy(transport = it)) }
        ToolChoices(R.string.library_exit, listOf(null) + ConnectionRouteKind.entries, draft.route, {
            when (it) {
                null -> R.string.library_all
                ConnectionRouteKind.PROXY -> R.string.net_proxy
                ConnectionRouteKind.DIRECT -> R.string.net_direct
                ConnectionRouteKind.REJECT -> R.string.library_block
                ConnectionRouteKind.UNKNOWN -> R.string.library_unknown
            }
        }) { update(draft.copy(route = it)) }
    }
}

internal data class SocketGroup(
    val uid: Int?,
    val label: String?,
    val count: Int,
    val measured: Int,
    val sent: Long,
    val received: Long,
    val speed: Long? = null,
) {
    fun shareOf(total: Double): Float? =
        if (measured == 0 || total <= 0.0) null else ((sent.toDouble() + received) / total).toFloat().coerceIn(0f, 1f)
}

internal fun measuredTraffic(rows: List<CoreConnection>): Double =
    rows.sumOf { if (it.hasMeasuredCounters) it.uploadBytes.toDouble() + it.downloadBytes else 0.0 }

internal fun groupSockets(
    rows: List<CoreConnection>,
    labels: Map<Int, ConnectionLabel>,
    order: SocketOrder = SocketOrder.DEFAULT,
    check: () -> Unit,
): List<SocketGroup> {
    class Accumulator(val uid: Int?) {
        private val owner = uid?.let(labels::get)
        private var identified = owner?.text?.isNotBlank() == true
        private var count = 0
        private var measured = 0
        private var sent = 0L
        private var received = 0L
        private var speed: Long? = null

        fun add(row: CoreConnection) {
            count++
            if (identified && owner?.appliesTo(row) != true) identified = false
            if (!row.hasMeasuredCounters) return
            measured++
            sent = saturatedSum(sent, row.uploadBytes)
            received = saturatedSum(received, row.downloadBytes)
            row.bytesPerSecond?.let { speed = saturatedSum(speed ?: 0, it) }
        }

        fun group() = SocketGroup(uid, owner?.text?.takeIf { identified }, count, measured, sent, received, speed)
    }
    val owners = linkedMapOf<Int?, Accumulator>()
    rows.forEachIndexed { index, row ->
        if (index % 128 == 0) check()
        val id = row.uid.takeIf { it > 0 }
        owners.getOrPut(id) { Accumulator(id) }.add(row)
    }
    val groups = owners.values.map { it.group() }
    if (order == SocketOrder.APP) return groups.sortedWith(compareBy({ it.label ?: "\uffff" }, { it.uid }))
    if (order == SocketOrder.SPEED) return groups.sortedByDescending { it.speed }
    // For age, the first socket in each group already has the requested extreme timestamp.
    if (order == SocketOrder.OLDEST || order == SocketOrder.NEWEST) return groups
    // Keep the same stable lexicographic ordering without boxing per-comparison
    // measured, byte and count keys as Comparable values.
    return groups.sortedWith { left, right ->
        val coverage = (right.measured > 0).compareTo(left.measured > 0)
        if (coverage != 0) coverage else {
            val bytes = when (order) {
                SocketOrder.UP -> right.sent.compareTo(left.sent)
                SocketOrder.DOWN -> right.received.compareTo(left.received)
                else -> saturatedSum(right.sent, right.received).compareTo(saturatedSum(left.sent, left.received))
            }
            if (bytes != 0) bytes else right.count.compareTo(left.count)
        }
    }
}

@Composable
internal fun SocketGroupRow(group: SocketGroup, total: Double, close: (() -> Unit)? = null, open: (Int) -> Unit) {
    val name = group.label ?: group.uid?.let { "UID $it" } ?: stringResource(R.string.library_unknown)
    val count = stringResource(R.string.auto_socket_count, group.count)
    val fraction = group.shareOf(total)
    val coverage = if (group.measured < group.count) stringResource(R.string.library_measured, group.measured, group.count) else null
    val down = TrafficFormat.bytes(group.received).replace(".0 ", " ")
    val up = TrafficFormat.bytes(group.sent).replace(".0 ", " ")
    val speed = group.speed?.let { TrafficFormat.rate(it).replace(".0 ", " ") }
    val totals = if (group.measured > 0) {
        "${stringResource(R.string.library_down)} $down, ${stringResource(R.string.library_up)} $up"
    } else null
    val rate = if (speed == null) null else "${stringResource(R.string.auto_speed)} $speed"
    val share = fraction?.let { stringResource(R.string.auto_traffic_share, Math.round(it * 100)) }
    val description = listOfNotNull(name, count, totals, rate, share, coverage).joinToString(", ")
    val action = if (group.uid == null) Modifier else Modifier.testTag("socket-uid-${group.uid}")
        .clickable { open(group.uid) }
    LiquidGlassPanel(
        modifier = Modifier.fillMaxWidth().then(action).semantics(mergeDescendants = true) { contentDescription = description },
        shape = RoundedCornerShape(WeaveUiTokens.radiusLarge),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            Column(
                Modifier.weight(1f).padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(name, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall, translate = false,
                        maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                    Text(group.count.toString(), style = MaterialTheme.typography.labelLarge, translate = false)
                }
                if (group.measured > 0) Text(
                    "↓ $down   ↑ $up" + speed?.let { " · $it" }.orEmpty(),
                    style = MaterialTheme.typography.bodySmall.copy(textDirection = androidx.compose.ui.text.style.TextDirection.Ltr),
                    color = MaterialTheme.colorScheme.onSurfaceVariant, translate = false,
                )
                if (fraction != null && group.measured > 0) {
                    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
                    WeaveMeterBar(fraction, Modifier.fillMaxWidth().scale(if (rtl) -1f else 1f, 1f))
                }
                if (coverage != null) Text(
                    coverage, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall, translate = false,
                )
            }
            if (close != null) HeaderActionButton(
                androidx.compose.material.icons.Icons.Rounded.Close, stringResource(R.string.auto_close_app), close,
            )
        }
    }
}
