package io.weave.client.core.vpn

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel

/**
 * The last resort when every process of the app is gone. After repeated losses Android itself may wait
 * for an hour before it restarts the VPN. Exists only while the user wants to be connected.
 */
class ConnectionWatchJob : JobService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val owner = WatchJobOwner(scope)

    override fun onStartJob(params: JobParameters): Boolean {
        owner.start(params.jobId, { ConnectionGuard(applicationContext).resumeIfLost() }) {
            jobFinished(params, false)
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        owner.stop(params.jobId)
        return false
    }

    override fun onDestroy() {
        owner.stopAll()
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val ID = 4111
        private const val PERIOD_MS = 15 * 60_000L // the shortest that Android accepts

        fun watch(context: Context, wanted: Boolean) {
            val scheduler = context.getSystemService(JobScheduler::class.java) ?: return
            if (!wanted) return scheduler.cancel(ID)
            if (scheduler.getPendingJob(ID) != null) return
            val job = JobInfo.Builder(ID, ComponentName(context, ConnectionWatchJob::class.java)).setPeriodic(PERIOD_MS).build()
            if (scheduler.schedule(job) != JobScheduler.RESULT_SUCCESS) Log.w("ConnectionGuard", "Cannot watch the connection")
        }
    }
}
