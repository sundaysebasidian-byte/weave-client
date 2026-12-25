package io.weave.client.subscription

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.os.PersistableBundle
import android.util.Log
import androidx.core.app.NotificationCompat
import io.weave.client.MainActivity
import io.weave.client.R
import io.weave.client.WeaveLocales
import io.weave.client.core.vpn.WeaveVpnService
import io.weave.client.core.ipc.CoreClient
import io.weave.client.data.AppRouteStore
import io.weave.client.data.LanShareGrantStore
import io.weave.client.data.ProfileStorage
import io.weave.client.data.RuntimeSettingsStore
import io.weave.client.domain.RouteKind
import io.weave.client.domain.RouteTarget
import io.weave.client.routing.CustomProxyGroup
import io.weave.client.routing.CustomProxyGroupStore
import io.weave.client.routing.NodeRef
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext

/** Optional scheduled refresh of HTTPS subscriptions; off unless the user enables it. */
object SubscriptionUpdateScheduler {
    private const val JOB_ID = 4107
    internal const val RETRY_JOB_ID = 4109
    private const val ATTEMPT = "attempt"

    @Synchronized fun sync(context: Context): Boolean {
        val (hours, unmeteredOnly) = RuntimeSettingsStore(context).subscriptionAutoUpdateSchedule()
        val scheduler = context.getSystemService(JobScheduler::class.java) ?: return hours <= 0
        val pending = scheduler.getPendingJob(JOB_ID)
        @Suppress("DEPRECATION")
        return synchronizeSubscriptionSchedule(
            hours = if (hours <= 0) 0 else SubscriptionSecretStore(context).schedulerHours(hours),
            unmeteredOnly = unmeteredOnly,
            pendingIntervalMillis = pending?.intervalMillis,
            pendingNetworkType = pending?.networkType,
            cancel = {
                scheduler.cancel(JOB_ID)
                scheduler.cancel(RETRY_JOB_ID)
            },
            schedule = { interval, networkType ->
                val job = JobInfo.Builder(JOB_ID, ComponentName(context, SubscriptionUpdateJobService::class.java))
                    .setPeriodic(interval)
                    .setRequiredNetworkType(networkType)
                    .setRequiresBatteryNotLow(true)
                    .setPersisted(true)
                    .build()
                scheduler.schedule(job)
            },
        )
    }

    internal fun attempt(params: JobParameters): Int =
        if (params.jobId == RETRY_JOB_ID) params.extras.getInt(ATTEMPT).coerceAtLeast(1) else 0

    /** [attempt] counts the retries already made. False means that this was the last one. */
    internal fun retryLater(context: Context, attempt: Int): Boolean {
        val (hours, unmeteredOnly) = RuntimeSettingsStore(context).subscriptionAutoUpdateSchedule()
        if (hours <= 0) return false
        val delay = SubscriptionRetryPolicy.delayMillis(attempt, SubscriptionSecretStore(context).schedulerHours(hours)) ?: return false
        val scheduler = context.getSystemService(JobScheduler::class.java) ?: return false
        val job = JobInfo.Builder(RETRY_JOB_ID, ComponentName(context, SubscriptionUpdateJobService::class.java))
            .setMinimumLatency(delay)
            .setRequiredNetworkType(if (unmeteredOnly) JobInfo.NETWORK_TYPE_UNMETERED else JobInfo.NETWORK_TYPE_ANY)
            .setRequiresBatteryNotLow(true)
            .setPersisted(true)
            .setExtras(PersistableBundle().apply { putInt(ATTEMPT, attempt + 1) })
            .build()
        return scheduler.schedule(job) == JobScheduler.RESULT_SUCCESS
    }

    internal fun cancelRetry(context: Context) {
        context.getSystemService(JobScheduler::class.java)?.cancel(RETRY_JOB_ID)
    }
}

class SubscriptionUpdateJobService : JobService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var running: Job? = null
    private var runningId = 0
    private var jobRevision = 0L

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(WeaveLocales.wrap(newBase))
    }

    override fun onStartJob(params: JobParameters): Boolean {
        // The regular run and a retry cover the same subscriptions, so one of them is enough.
        if (running != null && runningId != params.jobId) return false
        running?.cancel()
        val revision = ++jobRevision
        runningId = params.jobId
        val attempt = SubscriptionUpdateScheduler.attempt(params)
        running = scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    SubscriptionAutoUpdater(this@SubscriptionUpdateJobService).run(attempt)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                // Never log the exception message: it can contain a subscription host.
                Log.w(LOG_TAG, "Scheduled refresh failed: ${error.javaClass.simpleName}")
            }
            if (revision == jobRevision) {
                running = null
                jobFinished(params, false)
            }
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        if (runningId != params.jobId) return false
        jobRevision++
        running?.cancel()
        running = null
        return true
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private companion object {
        const val LOG_TAG = "WeaveSubscriptionJob"
    }
}

/** One unattended pass over due subscriptions. */
internal class SubscriptionAutoUpdater(private val context: Context) {
    private val settings = RuntimeSettingsStore(context)
    private val repository by lazy { SubscriptionRepository(context) }
    private val notificationManager by lazy {
        context.getSystemService(NotificationManager::class.java)
            ?.takeIf { it.areNotificationsEnabled() }
            ?.also { manager ->
                manager.createNotificationChannel(
                    NotificationChannel(CHANNEL_ID, context.getString(R.string.updates_channel_name),
                        NotificationManager.IMPORTANCE_LOW).apply {
                        description = context.getString(R.string.updates_channel_description)
                    },
                )
            }
    }
    private val openAppIntent by lazy {
        PendingIntent.getActivity(
            context, 0, Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }

    suspend fun run(attempt: Int = 0) {
        val (hours) = settings.subscriptionAutoUpdateSchedule()
        if (hours <= 0) return
        val now = System.currentTimeMillis()
        val due = repository.loadScheduledMetadata(now, hours)
        if (due.isEmpty()) {
            if (attempt == 0) SubscriptionUpdateScheduler.cancelRetry(context)
            deliverSourceAlerts()
            return
        }

        // A background-only UI process has no mirrored VPN state until it binds to :vpn.
        // Obtain that state before choosing the subscription DNS route.
        try {
            withRefreshBinding(Dispatchers.Main.immediate, Dispatchers.IO, { CoreClient.attach(context) }, CoreClient::detach) {
                if (!CoreClient.awaitConnected()) {
                    SubscriptionUpdateScheduler.retryLater(context, attempt)
                    throw SubscriptionImportException("无法确认 VPN 状态，已推迟订阅更新")
                }
                refreshDue(due, attempt)
            }
        } finally {
            currentCoroutineContext().ensureActive()
            deliverSourceAlerts()
        }
        // Replacing a periodic job can stop its current run. Finish all alerts and detach
        // from the VPN before applying any interval changes from the downloaded metadata.
        if (!SubscriptionUpdateScheduler.sync(context)) {
            Log.w("WeaveSubscriptionJob", "Could not update the subscription schedule")
        }
    }

    private suspend fun refreshDue(due: List<io.weave.client.domain.Subscription>, attempt: Int) {

        val unnamed = context.getString(R.string.unnamed_subscription)
        var failed = 0
        var applied = false
        try {
            due.forEach { subscription ->
                currentCoroutineContext().ensureActive()
                val outcome = try {
                    repository.refreshIfStillScheduled(subscription.id, ::hoursAllowedNow) { pinnedNodeIds()[subscription.id].orEmpty() }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    failed++
                    null
                }
                when (outcome) {
                    is AutoRefreshOutcome.Updated -> {
                        if (outcome.runtimeChanged) applied = true
                        if (outcome.diff.added > 0 || outcome.diff.removed > 0) {
                            notify(
                                subscription.id.hashCode(),
                                context.getString(R.string.update_applied_title, outcome.name.subscriptionNameOr(unnamed)),
                                context.getString(
                                    R.string.update_applied_body,
                                    outcome.diff.added,
                                    outcome.diff.removed,
                                    outcome.diff.unchanged,
                                ),
                            )
                        }
                    }
                    is AutoRefreshOutcome.NeedsReview -> notify(
                        subscription.id.hashCode(),
                        context.getString(R.string.update_review_title, outcome.name.subscriptionNameOr(unnamed)),
                        context.getString(R.string.update_review_body),
                    )
                    null -> Unit
                }
            }
            if (failed == 0) {
                // A retry job may not cancel itself: that would stop the run which is about to finish.
                if (attempt == 0) SubscriptionUpdateScheduler.cancelRetry(context)
            } else if (!SubscriptionUpdateScheduler.retryLater(context, attempt)) {
                notify(
                    FAILURE_NOTIFICATION_ID,
                    context.getString(R.string.update_failed_title),
                    context.resources.getQuantityString(R.plurals.update_failed_body, failed, failed),
                )
            }
        } finally {
            if (applied) WeaveVpnService.reloadIfRunning(context)
        }
    }

    suspend fun runAuthorized(authorized: () -> Boolean): String {
        if (!authorized()) return "denied"
        val ids = repository.loadRemoteIds()
        val sources = repository.loadMetadata().filter { it.enabled && it.id in ids }
        if (sources.isEmpty()) return "no_sources"
        var changed = false
        var review = false
        var failed = false
        try {
            for (source in sources) {
                currentCoroutineContext().ensureActive()
                if (!authorized()) return "denied"
                try {
                    when (val result = repository.refreshAuthorized(source.id, authorized) { pinnedNodeIds()[source.id].orEmpty() }) {
                        is AutoRefreshOutcome.Updated -> if (result.runtimeChanged) changed = true
                        is AutoRefreshOutcome.NeedsReview -> review = true
                        null -> return "denied"
                    }
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { failed = true }
            }
        } finally {
            if (changed) WeaveVpnService.reloadIfRunning(context)
            io.weave.client.core.ipc.AutomationAccess.revisions.update { it + 1 }
            SubscriptionUpdateScheduler.sync(context)
        }
        return when {
            failed -> "failed"
            review -> "review_required"
            else -> "updated"
        }
    }

    private fun hoursAllowedNow(): Int {
        val (hours, unmeteredOnly) = settings.subscriptionAutoUpdateSchedule()
        if (hours <= 0 || !unmeteredOnly) return hours
        val manager = context.getSystemService(ConnectivityManager::class.java) ?: return 0
        return if (manager.isActiveNetworkMetered) 0 else hours
    }

    private fun pinnedNodeIds(): Map<String, Set<String>> = ProfileStorage.access(context) {
        scheduledRefreshPins(
            AppRouteStore(context).snapshot().map { it.target }, settings.defaultRouteTarget(),
            CustomProxyGroupStore(context).snapshot(),
            LanShareGrantStore(context).active().mapNotNull { it.node },
        )
    }

    private fun deliverSourceAlerts() {
        val manager = notificationManager ?: return
        if (manager.getNotificationChannel(CHANNEL_ID)?.importance == NotificationManager.IMPORTANCE_NONE) return
        SubscriptionSecretStore(context).deliverSourceAlerts(System.currentTimeMillis()) { id, alert ->
            val parts = listOfNotNull(
                when (alert.quota) {
                    QuotaPressure.EXHAUSTED -> R.string.source_quota_empty
                    QuotaPressure.LOW -> R.string.source_quota_low
                    else -> null
                },
                when (alert.expiry) {
                    SubscriptionAlert.ExpiryAlert.EXPIRED -> R.string.source_expired
                    SubscriptionAlert.ExpiryAlert.SOON -> R.string.source_expiring
                    else -> null
                },
            )
            // Tag rather than a provider-derived name. The notification contains no endpoint or account metadata.
            notify(id.hashCode(), context.getString(R.string.source_alert_title), parts.joinToString(" · ") { context.getString(it) },
                tag = "source-alert:$id")
        }
    }

    private fun notify(id: Int, title: String, body: String, tag: String? = null): Boolean {
        try {
            val manager = notificationManager ?: return false
            manager.notify(
                tag, id,
                NotificationCompat.Builder(context, CHANNEL_ID)
                    .setSmallIcon(R.drawable.ic_stat_weave)
                    .setContentTitle(title)
                    .setContentText(body)
                    .setStyle(NotificationCompat.BigTextStyle().bigText(body))
                    .setAutoCancel(true)
                    .setContentIntent(openAppIntent)
                    .build(),
            )
            return true
        } catch (_: SecurityException) {
            // Notification permission can be revoked during a long refresh batch.
            return false
        }
    }

    private companion object {
        const val CHANNEL_ID = "subscription_updates"
        const val FAILURE_NOTIFICATION_ID = 4108
    }
}

internal fun isScheduledRefreshDue(now: Long, updatedAt: Long?, interval: Long): Boolean =
    now > 0 && (updatedAt == null || updatedAt > now || updatedAt <= now - interval)

internal fun scheduledRefreshPins(
    appTargets: List<RouteTarget>,
    defaultTarget: RouteTarget?,
    groups: List<CustomProxyGroup>,
    sharedExits: List<NodeRef> = emptyList(),
): Map<String, Set<String>> {
    val pins = LinkedHashMap<String, MutableSet<String>>()
    fun add(subscriptionId: String, nodeId: String) {
        pins.getOrPut(subscriptionId) { linkedSetOf() }.add(nodeId)
    }
    fun addFixed(target: RouteTarget) {
        if (target.kind == RouteKind.FIXED && target.subscriptionId != null && target.nodeId != null) {
            add(target.subscriptionId, target.nodeId)
        }
    }
    fun addRef(ref: NodeRef) = add(ref.subscriptionId, ref.nodeId)
    appTargets.forEach(::addFixed)
    defaultTarget?.let(::addFixed)
    sharedExits.forEach(::addRef)
    for (group in groups) {
        group.nodeRefs.forEach(::addRef)
    }
    return pins
}
