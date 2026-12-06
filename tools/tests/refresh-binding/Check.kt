package io.weave.client.subscription

import java.util.concurrent.Executor
import java.util.concurrent.LinkedBlockingQueue
import kotlinx.coroutines.*

private class ManualExecutor : Executor {
    private val queue = LinkedBlockingQueue<Runnable>()
    override fun execute(command: Runnable) { queue += command }
    fun drainOne() = queue.remove().run()
}

/** Cancel just after attach but before the original worker can resume. No timing or network required. */
fun main() {
    val main = ManualExecutor()
    val io = ManualExecutor()
    val owner = main.asCoroutineDispatcher()
    val worker = io.asCoroutineDispatcher()
    var binds = 0
    var releases = 0
    var fetches = 0
    val scope = CoroutineScope(worker)
    val job = scope.launch {
        withRefreshBinding(owner, worker, { binds++ }, { releases++ }) { fetches++ }
    }
    io.drainOne(); main.drainOne()
    check(binds == 1 && releases == 0)
    job.cancel()
    io.drainOne()
    if (releases == 0 && !job.isCompleted) main.drainOne()
    if (!job.isCompleted) io.drainOne()
    check(job.isCompleted && job.isCancelled && fetches == 0)
    println("binds=$binds releases=$releases downloads=$fetches")
    check(binds == releases)
    scope.cancel()
}
