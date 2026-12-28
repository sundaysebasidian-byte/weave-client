package io.weave.client.core.vpn

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** A JobService completion belongs to its current running instance, never an earlier stop. */
internal class WatchJobOwner(private val scope: CoroutineScope) {
    private class Run(val id: Int) {
        lateinit var job: Job
    }
    private var active: Run? = null

    @Synchronized fun start(id: Int, work: suspend () -> Unit, finished: () -> Unit) {
        stopAll()
        val run = Run(id)
        val job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                work()
            } finally {
                synchronized(this@WatchJobOwner) {
                    if (active === run && run.job.isActive) {
                        active = null
                        // jobFinished is safe from the worker thread. Keep stop and completion
                        // serialized so a retired instance cannot notify a successor's lifecycle.
                        finished()
                    }
                }
            }
        }
        run.job = job
        active = run
        job.start()
    }

    @Synchronized fun stop(id: Int) {
        if (active?.id == id) stopAll()
    }

    @Synchronized fun stopAll() {
        val old = active
        active = null
        old?.job?.cancel()
    }
}
