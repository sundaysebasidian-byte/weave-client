package io.weave.client.routing

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import io.weave.client.core.ipc.CoreClient
import io.weave.client.core.vpn.WeaveVpnService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

internal object SignedRuleUpdateScheduler {
    private const val ID = 4108
    private val mutableRevision = MutableStateFlow(0L)
    val revision = mutableRevision.asStateFlow()
    fun published() = mutableRevision.update { it + 1 }

    @Synchronized fun reconcile(context: Context, store: RemoteRuleSetStore) {
        val sets = store.list()
        val scheduler = context.getSystemService(JobScheduler::class.java) ?: return
        if (sets.none { it.autoRefresh && it.supportsScheduledVerification }) {
            scheduler.cancel(ID)
        } else if (scheduler.getPendingJob(ID) == null) {
            val candidate = JobInfo.Builder(ID, ComponentName(context, SignedRuleUpdateJob::class.java))
                .setPeriodic(TimeUnit.HOURS.toMillis(24))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_UNMETERED)
                .setRequiresBatteryNotLow(true)
                .setPersisted(true)
                .build()
            check(scheduler.schedule(candidate) == JobScheduler.RESULT_SUCCESS)
        }
    }
}

/** Separate cadence from subscription updates. Persisted opt-in is rechecked around each fetch. */
class SignedRuleUpdateJob : JobService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var running: Job? = null
    private var revision = 0L

    override fun onStartJob(params: JobParameters): Boolean {
        running?.cancel()
        val token = ++revision
        running = scope.launch {
            try {
                withContext(Dispatchers.IO) { runOnce(applicationContext) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // Previous signed rule generations are kept; never log sources or label data.
            } finally {
                if (token == revision) jobFinished(params, false)
            }
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        revision++
        running?.cancel()
        running = null
        return false // no immediate retries outside the next unmetered period
    }

    override fun onDestroy() {
        revision++
        scope.cancel()
        super.onDestroy()
    }

    private suspend fun runOnce(context: Context) {
        val store = RemoteRuleSetStore(context)
        val now = System.currentTimeMillis()
        val due = store.scheduledSets(now)
        if (due.isEmpty()) return
        withContext(NonCancellable + Dispatchers.Main.immediate) { CoreClient.attach(context) }
        var changed = false
        try {
            if (!CoreClient.awaitConnected()) return
            for (candidate in due) {
                currentCoroutineContext().ensureActive()
                try {
                    store.refreshScheduled(candidate, now)
                    changed = true
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    // Continue independently: one stale or invalid source does not block others.
                }
            }
        } finally {
            withContext(NonCancellable + Dispatchers.Main.immediate) {
                if (changed) {
                    SignedRuleUpdateScheduler.published()
                    WeaveVpnService.reloadIfRunning(context)
                }
                CoreClient.detach()
            }
        }
    }
}
