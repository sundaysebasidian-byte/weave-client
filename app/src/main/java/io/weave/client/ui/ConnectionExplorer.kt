package io.weave.client.ui

import androidx.compose.runtime.Composable
import io.weave.client.R
import io.weave.client.core.diagnostics.CoreConnection

internal enum class Transport { ALL, TCP, UDP, OTHER }

internal data class SocketOptions(
    val transport: Transport = Transport.ALL,
    val route: ConnectionRouteKind? = null,
) {
    fun project(
        rows: List<CoreConnection>, term: String, labels: Map<Int, ConnectionLabel>, check: () -> Unit,
    ): List<CoreConnection> {
        val matches = filterConnectionRows(rows, term, labels, check)
        if (this == SocketOptions()) return matches
        return matches.filterIndexed { index, row ->
            if (index % 128 == 0) check()
            val protocol = when {
                row.network.equals("tcp", true) -> Transport.TCP
                row.network.equals("udp", true) -> Transport.UDP
                else -> Transport.OTHER
            }
            (transport == Transport.ALL || transport == protocol) && (route == null || connectionRouteKind(row) == route)
        }
    }
}

@Composable
internal fun SocketTools(current: SocketOptions, apply: (SocketOptions) -> Unit) {
    LibraryTools("socket-tools", current, SocketOptions(), apply) { draft, update ->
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
