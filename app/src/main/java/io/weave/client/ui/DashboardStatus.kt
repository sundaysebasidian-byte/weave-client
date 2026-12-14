package io.weave.client.ui

import io.weave.client.domain.DashboardState
import io.weave.client.domain.StartupCheck
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

/** Resolve the display state and the fail-closed connection gate in the same snapshot. */
internal fun DashboardState.finishStartupCheck(subscriptionsLoaded: Boolean, coreAvailable: Boolean): DashboardState =
    copy(
        startupCheck = if (subscriptionsLoaded) StartupCheck.COMPLETE else StartupCheck.SUBSCRIPTIONS_FAILED,
        coreAvailable = subscriptionsLoaded && coreAvailable,
        statusMessage = if (subscriptionsLoaded && !coreAvailable) "Mihomo 原生库未能加载" else statusMessage,
    )

/** A snackbar may finish before the shell notices a newer status from the ViewModel. */
internal fun MutableStateFlow<DashboardState>.clearDisplayedStatus(displayed: String) {
    update { current ->
        if (current.statusMessage == displayed) current.copy(statusMessage = null) else current
    }
}
