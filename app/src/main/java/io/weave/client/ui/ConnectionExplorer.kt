package io.weave.client.ui

import androidx.compose.foundation.clickable
import androidx.compose.ui.platform.testTag
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.weave.client.domain.TrafficFormat
import io.weave.client.R
import io.weave.client.core.diagnostics.CoreConnection

internal enum class Transport { ALL, TCP, UDP, OTHER }

internal enum class SocketOrder { DEFAULT, TOTAL, DOWN, UP, OLDEST, NEWEST }

internal data class SocketOptions(
    val order: SocketOrder = SocketOrder.DEFAULT,
    val uid: Int? = null,
    val transport: Transport = Transport.ALL,
    val route: ConnectionRouteKind? = null,
) {
    fun project(
        rows: List<CoreConnection>, term: String, labels: Map<Int, ConnectionLabel>, check: () -> Unit,
    ): List<CoreConnection> {
        val matches = filterConnectionRows(rows, term, labels, check)
        if (this == SocketOptions()) return matches
        val result = matches.filterIndexedTo(ArrayList()) { index, row ->
            if (index % 128 == 0) check()
            if (uid != null && row.uid != uid) return@filterIndexedTo false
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
)

internal fun groupSockets(
    rows: List<CoreConnection>,
    labels: Map<Int, ConnectionLabel>,
    order: SocketOrder = SocketOrder.DEFAULT,
    check: () -> Unit,
): List<SocketGroup> {
    val owners = LinkedHashMap<Int?, MutableList<CoreConnection>>()
    rows.forEachIndexed { index, row ->
        if (index % 128 == 0) check()
        owners.getOrPut(row.uid.takeIf { it > 0 }) { ArrayList() }.add(row)
    }
    val groups = owners.map { (uid, sockets) ->
        check()
        val owner = uid?.let(labels::get)
        val name = owner?.takeIf { it.text.isNotBlank() && sockets.all(it::appliesTo) }?.text
        var sent = 0L
        var received = 0L
        var measured = 0
        for (socket in sockets) {
            if (!socket.hasMeasuredCounters) continue
            sent = saturatedSum(sent, socket.uploadBytes)
            received = saturatedSum(received, socket.downloadBytes)
            measured++
        }
        SocketGroup(uid, name, sockets.size, measured, sent, received)
    }
    // For age, the first socket in each group already has the requested extreme timestamp.
    if (order == SocketOrder.OLDEST || order == SocketOrder.NEWEST) return groups
    return groups.sortedWith(compareByDescending<SocketGroup> { it.measured > 0 }
        .thenByDescending {
            when (order) {
                SocketOrder.UP -> it.sent
                SocketOrder.DOWN -> it.received
                else -> saturatedSum(it.sent, it.received)
            }
        }.thenByDescending { it.count })
}

@Composable
internal fun SocketGroupRow(group: SocketGroup, open: (Int) -> Unit) {
    val name = group.label ?: group.uid?.let { "UID $it" } ?: stringResource(R.string.library_unknown)
    val totals = if (group.measured == 0) "—" else
        "↓ ${TrafficFormat.bytes(group.received)}   ↑ ${TrafficFormat.bytes(group.sent)}"
    val action = if (group.uid == null) Modifier else Modifier.testTag("socket-uid-${group.uid}")
        .clickable { open(group.uid) }
    LiquidGlassPanel(modifier = Modifier.fillMaxWidth().then(action), shape = RoundedCornerShape(WeaveUiTokens.radiusMedium)) {
        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(name, style = MaterialTheme.typography.titleSmall, translate = false)
            Text(totals, translate = false)
            Text(
                stringResource(R.string.library_measured, group.measured, group.count),
                color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall,
                translate = false,
            )
        }
    }
}
