package io.weave.client.ui

import io.weave.client.domain.ConnectionState
import io.weave.client.domain.DashboardState
import io.weave.client.domain.RouteKind
import io.weave.client.domain.RouteTarget
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class ExitPickerStatusTest {
    @Test fun highVolumeTrafficUpdatesNeverReachThePickerButConnectionAndTargetChangesDo() = runBlocking {
        val disconnected = DashboardState()
        val connected = disconnected.copy(connectionState = ConnectionState.CONNECTED)
        val target = RouteTarget(RouteKind.AUTO, "Fixture subscription", subscriptionId = "s")
        val samples = buildList {
            add(disconnected)
            add(disconnected.copy(connectionState = ConnectionState.CONNECTING, coreAvailable = true))
            add(connected)
            repeat(1200) { i ->
                add(connected.copy(uploadBytesPerSecond = i.toLong(), statusMessage = "$i"))
            }
            add(connected.copy(defaultRouteTarget = target))
            add(disconnected.copy(defaultRouteTarget = target))
        }
        assertEquals(listOf(
            ExitPickerStatus(false, null),
            ExitPickerStatus(true, null),
            ExitPickerStatus(true, target),
            ExitPickerStatus(false, target),
        ), samples.asFlow().exitPickerStatuses().toList())
    }
}
