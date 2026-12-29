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
    pendingRetryNetworkType: Int? = null,
    cancelRetry: () -> Unit = {},
    schedule: (intervalMillis: Long, networkType: Int) -> Int,
): Boolean {
    if (hours <= 0) {
        if (pendingIntervalMillis != null || pendingRetryNetworkType != null) cancel()
        return true
    }
    val interval = TimeUnit.HOURS.toMillis(hours.toLong())
    val network = if (unmeteredOnly) JobInfo.NETWORK_TYPE_UNMETERED else JobInfo.NETWORK_TYPE_ANY
    // A retry that was scheduled with ANY must not wake the app on a now-disallowed link.
    // Keep compatible (including already stricter) pending retries and the regular job.
    if (unmeteredOnly && pendingRetryNetworkType != null && pendingRetryNetworkType != network) cancelRetry()
    // Replacing the same job would restart its period.
    if (pendingIntervalMillis == interval && pendingNetworkType == network) return true
    return schedule(interval, network) == JobScheduler.RESULT_SUCCESS
}

/** Failed background updates are tried again before the next regular run, less often each time. */
internal object SubscriptionRetryPolicy {
    private val DELAYS_MINUTES = longArrayOf(10, 30, 90)

    /** Null once the retries are used up or the regular run comes first anyway. */
    fun delayMillis(attempt: Int, intervalHours: Int): Long? {
        val delay = DELAYS_MINUTES.getOrNull(attempt)?.let(TimeUnit.MINUTES::toMillis) ?: return null
        return delay.takeIf { it < TimeUnit.HOURS.toMillis(intervalHours.toLong()) }
    }
}
