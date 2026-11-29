package io.weave.client.subscription

import android.app.job.JobInfo
import android.app.job.JobScheduler
import java.util.concurrent.TimeUnit

/** Report the platform's acceptance, not merely that a request was issued. */
internal fun synchronizeSubscriptionSchedule(
    hours: Int,
    unmeteredOnly: Boolean,
    pendingIntervalMillis: Long?,
    pendingNetworkType: Int?,
    cancel: () -> Unit,
    schedule: (intervalMillis: Long, networkType: Int) -> Int,
): Boolean {
    if (hours <= 0) {
        if (pendingIntervalMillis != null) cancel()
        return true
    }
    val interval = TimeUnit.HOURS.toMillis(hours.toLong())
    val network = if (unmeteredOnly) JobInfo.NETWORK_TYPE_UNMETERED else JobInfo.NETWORK_TYPE_ANY
    // Replacing the same job would restart its period.
    if (pendingIntervalMillis == interval && pendingNetworkType == network) return true
    return schedule(interval, network) == JobScheduler.RESULT_SUCCESS
}
