package io.weave.client.ui

import io.weave.client.domain.ConnectionState
import io.weave.client.domain.DashboardState
import io.weave.client.domain.RouteTarget
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

internal data class ExitPickerStatus(val vpnConnected: Boolean, val defaultTarget: RouteTarget?)

internal fun DashboardState.exitPickerStatus() =
    ExitPickerStatus(connectionState == ConnectionState.CONNECTED, defaultRouteTarget)

/** Traffic counters, transient status copy and active-node latency cannot affect an exit choice. */
internal fun Flow<DashboardState>.exitPickerStatuses(): Flow<ExitPickerStatus> = flow {
    var previous: ExitPickerStatus? = null
    collect { dashboard ->
        val connected = dashboard.connectionState == ConnectionState.CONNECTED
        val target = dashboard.defaultRouteTarget
        if (previous?.vpnConnected != connected || previous?.defaultTarget != target) {
            val status = ExitPickerStatus(connected, target)
            previous = status
            emit(status)
        }
    }
}
