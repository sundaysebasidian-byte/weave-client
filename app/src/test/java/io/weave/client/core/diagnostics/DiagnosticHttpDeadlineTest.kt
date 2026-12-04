package io.weave.client.core.diagnostics

import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Transport-level tests with inert URLConnection fixtures, no network or DNS. */
class DiagnosticHttpDeadlineTest {
    @Test fun deadlineReturnsBeforeUninterruptibleHeadersCanFinish() = runBlocking {
        val reading = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        val transport = UrlConnectionCommonEndpointTransport { url ->
            connection(url, read = {
                reading.complete(Unit)
                release.awaitIgnoringInterrupt()
                204
            })
        }
        try {
            val job = async(Dispatchers.IO) { runCatching { transport.get(URL_FIXTURE, 350) } }
            withTimeout(1_500) { reading.await() }
            val result = withTimeout(1_500) { job.await() }
            assertTrue(result.exceptionOrNull() is SocketTimeoutException)
            assertEquals(1L, release.count)
        } finally {
            release.countDown()
        }
    }

    @Test fun cancellationReturnsEvenWhenReadAndDisconnectBothBlock() = runBlocking {
        val reading = CompletableDeferred<Unit>()
        val closing = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        val transport = UrlConnectionCommonEndpointTransport { url ->
            connection(url, close = {
                closing.complete(Unit)
                release.awaitIgnoringInterrupt()
            }, read = {
                reading.complete(Unit)
                release.awaitIgnoringInterrupt()
                204
            })
        }
        try {
            val job = async(Dispatchers.IO) { transport.get(URL_FIXTURE, 5_000) }
            withTimeout(1_500) { reading.await() }
            withTimeout(1_500) { job.cancelAndJoin() }
            withTimeout(1_500) { closing.await() }
            assertTrue(job.isCancelled)
            assertEquals(1L, release.count)
        } finally {
            release.countDown()
        }
    }

    @Test fun deadlineAlsoBoundsOpeningTheConnection() = runBlocking {
        val opening = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        val closed = CompletableDeferred<Unit>()
        val transport = UrlConnectionCommonEndpointTransport { url ->
            opening.complete(Unit)
            release.awaitIgnoringInterrupt()
            connection(url, close = { closed.complete(Unit) }, read = {
                error("Cancellation should prevent starting a request after opening")
            })
        }
        try {
            val job = async(Dispatchers.IO) { runCatching { transport.get(URL_FIXTURE, 350) } }
            withTimeout(1_500) { opening.await() }
            val result = withTimeout(1_500) { job.await() }
            assertTrue(result.exceptionOrNull() is SocketTimeoutException)
        } finally {
            release.countDown()
        }
        withTimeout(1_500) { closed.await() }
    }

    @Test fun saturatedWorkersDoNotGrowAndCancelledQueueSlotsAreReusable() = runBlocking {
        val workersFull = CompletableDeferred<Unit>()
        val holding = java.util.concurrent.atomic.AtomicInteger()
        val openedQueued = java.util.concurrent.atomic.AtomicInteger()
        val release = CountDownLatch(1)
        val transport = UrlConnectionCommonEndpointTransport { url ->
            if (url.path == "/hold") {
                connection(url, read = {
                    if (holding.incrementAndGet() == 6) workersFull.complete(Unit)
                    release.awaitIgnoringInterrupt()
                    204
                })
            } else {
                if (url.path == "/cancelled") openedQueued.incrementAndGet()
                connection(url, read = { 204 })
            }
        }

        val workers = List(6) {
            async(start = CoroutineStart.UNDISPATCHED) { transport.get(URL_FIXTURE + "hold", 4_000) }
        }
        try {
            withTimeout(1_500) { workersFull.await() }
            val queue = List(6) {
                async(start = CoroutineStart.UNDISPATCHED) { transport.get(URL_FIXTURE + "cancelled", 4_000) }
            }
            val error = runCatching { transport.get(URL_FIXTURE + "overflow", 1_500) }.exceptionOrNull()
            assertTrue(error is DiagnosticBusyException)
            assertEquals(6, holding.get())
            queue.forEach { it.cancelAndJoin() }

            val admitted = async(start = CoroutineStart.UNDISPATCHED) {
                transport.get(URL_FIXTURE + "unblocked", 4_000)
            }
            release.countDown()
            assertEquals(204, withTimeout(1_500) { admitted.await() }.statusCode)
            assertEquals(0, openedQueued.get())
            workers.forEach { assertEquals(204, it.await().statusCode) }
        } finally {
            release.countDown()
        }
    }

    companion object {
        private const val URL_FIXTURE = "https://example.test/"
        private fun CountDownLatch.awaitIgnoringInterrupt() {
            val limit = System.nanoTime() + TimeUnit.SECONDS.toNanos(4)
            while (true) {
                val remaining = limit - System.nanoTime()
                if (remaining <= 0) return
                try {
                    await(remaining, TimeUnit.NANOSECONDS)
                    return
                } catch (_: InterruptedException) {
                    // Deliberately model platform work that ignores interrupt and disconnect.
                }
            }
        }

        private fun connection(url: URL, close: () -> Unit = {}, read: () -> Int) =
            object : HttpURLConnection(url) {
                override fun connect() {}
                override fun disconnect() = close()
                override fun usingProxy() = false
                override fun getResponseCode() = read()
            }
    }
}
