package io.weave.client.routing

import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class SignedRuleRefreshBindingTest {
    private class Fixture : AutoCloseable {
        // Coroutine debug mode appends coroutine labels to thread names. The actual
        // executor-owned Thread identity is the ownership contract, not its display name.
        private val ownerThread = AtomicReference<Thread>()
        private val workerThread = AtomicReference<Thread>()
        val owner = Executors.newSingleThreadExecutor {
            Thread(it, "signed-rule-test-owner").also(ownerThread::set)
        }.asCoroutineDispatcher()
        val worker = Executors.newSingleThreadExecutor {
            Thread(it, "signed-rule-test-worker").also(workerThread::set)
        }.asCoroutineDispatcher()
        fun assertWorker() = assertSame(workerThread.get(), Thread.currentThread())
        val held = AtomicInteger()
        var published = 0
        var detached = 0
        fun attach() {
            assertSame(ownerThread.get(), Thread.currentThread())
            assertEquals(1, held.incrementAndGet())
        }
        fun detach() {
            assertSame(ownerThread.get(), Thread.currentThread())
            assertEquals(0, held.decrementAndGet())
            detached++
        }
        fun publish() {
            assertSame(ownerThread.get(), Thread.currentThread())
            assertEquals(1, held.get())
            published++
        }
        suspend fun run(refresh: suspend (() -> Unit) -> Unit) =
            withContext(worker) { withSignedRuleRefreshBinding(owner, worker, ::attach, ::detach, ::publish, refresh) }
        override fun close() { owner.close(); worker.close() }
    }

    @Test fun cancellationDuringAttachReleasesReferenceBeforeWorkerDispatch() = runBlocking {
        Fixture().use { f ->
            lateinit var job: Job
            var entered = false
            job = launch(f.worker, start = CoroutineStart.LAZY) {
                withSignedRuleRefreshBinding(f.owner, f.worker,
                    attach = { f.attach(); job.cancel() },
                    detach = f::detach, publish = f::publish,
                ) { entered = true }
            }
            job.start()
            withTimeout(3000) { job.join() }
            assertTrue(job.isCancelled)
            assertFalse(entered)
            assertEquals("reference acquired during cancelled handoff", 0, f.held.get())
            assertEquals(1, f.detached)
            assertEquals(0, f.published)
        }
    }

    @Test fun throwingPublicationCannotSkipDetach() = runBlocking {
        Fixture().use { f ->
            val failure = IllegalStateException("fixture publication failed")
            val result = runCatching {
                withContext(f.worker) {
                    withSignedRuleRefreshBinding(f.owner, f.worker, f::attach, f::detach,
                        publish = { f.publish(); throw failure }) { committed -> committed() }
                }
            }
            // Debug stack-trace recovery may wrap the original throwable in an equal
            // type/message copy. Still require the exact fixture failure as the original object.
            val observed = result.exceptionOrNull()
            assertEquals(failure.javaClass, observed?.javaClass)
            assertEquals(failure.message, observed?.message)
            assertSame(failure, if (observed === failure) observed else observed?.cause)
            assertEquals("publication failure leaked reference", 0, f.held.get())
            assertEquals(1, f.detached)
            assertEquals(1, f.published)
        }
    }

    @Test fun stoppedWorkerStillPublishesAnAlreadyCommittedRuleGenerationOnce() = runBlocking {
        Fixture().use { f ->
            val reached = CompletableDeferred<Unit>()
            val job = launch(f.worker) {
                withSignedRuleRefreshBinding(f.owner, f.worker, f::attach, f::detach, f::publish) { committed ->
                    f.assertWorker()
                    committed(); committed()
                    reached.complete(Unit)
                    awaitCancellation()
                }
            }
            withTimeout(3000) { reached.await() }
            withTimeout(3000) { job.cancelAndJoin() }
            assertEquals(1, f.published)
            assertEquals(1, f.detached)
            assertEquals(0, f.held.get())
        }
    }

    @Test fun ordinarySuccessNoCommitAndFailureKeepTheExistingPublicationContract() = runBlocking {
        Fixture().use { f ->
            f.run { committed -> assertEquals(1, f.held.get()); committed(); committed() }
            assertEquals(1, f.published)
            f.run { _ -> assertEquals(1, f.held.get()) }
            assertEquals(1, f.published)
            assertTrue(runCatching { f.run { _ -> error("uncommitted failure") } }.isFailure)
            assertEquals(1, f.published)
            assertEquals(3, f.detached)
            assertEquals(0, f.held.get())
        }
    }
}
