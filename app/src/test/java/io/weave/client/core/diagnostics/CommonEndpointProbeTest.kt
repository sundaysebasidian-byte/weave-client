package io.weave.client.core.diagnostics

import java.net.SocketTimeoutException
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.CancellationException
import org.junit.Assert.assertThrows
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CommonEndpointProbeTest {
    @Test
    fun `http responses prove reachability while preserving status`() {
        val transport = CommonEndpointHttpTransport { url, _ ->
            if (url == "https://x.com/") {
                CommonEndpointHttpResponse(statusCode = 403, elapsedMillis = 24)
            } else {
                CommonEndpointHttpResponse(statusCode = 204, elapsedMillis = 18)
            }
        }

        val report = runBlocking {
            CommonEndpointProbe(transport = transport).run(now = 123L)
        }

        assertEquals(123L, report.generatedAtEpochMillis)
        assertEquals(CommonEndpointState.ATTENTION, report.results.first().state)
        assertEquals(403, report.results.first().statusCode)
        assertEquals(CommonEndpointProbe.COMMON_ENDPOINTS.size - 1, report.availableCount)
        assertEquals(3, report.unlockResults.size)
    }

    @Test
    fun `timeouts are bounded and marked as attention`() {
        val report = runBlocking {
            CommonEndpointProbe(
                transport = CommonEndpointHttpTransport { _, _ -> throw SocketTimeoutException() },
            ).run()
        }

        assertTrue(report.results.isNotEmpty())
        assertTrue(report.results.all { it.state == CommonEndpointState.ATTENTION })
        assertTrue(report.results.all { it.latencyMs == null })
        assertTrue(report.results.all { it.failure == EndpointFailure.TIMEOUT && it.statusCode == null })
    }

    @Test
    fun `fixed endpoint probes run concurrently`() {
        val active = AtomicInteger()
        val maximum = AtomicInteger()
        val transport = CommonEndpointHttpTransport { _, _ ->
            val current = active.incrementAndGet()
            maximum.updateAndGet { previous -> maxOf(previous, current) }
            try {
                Thread.sleep(35)
                CommonEndpointHttpResponse(statusCode = 204, elapsedMillis = 35)
            } finally {
                active.decrementAndGet()
            }
        }

        runBlocking { CommonEndpointProbe(transport = transport).run() }

        assertTrue("expected concurrent site probes", maximum.get() >= 2)
        assertTrue("probe concurrency must remain bounded", maximum.get() <= 3)
    }

    @Test
    fun `redirects never prove final destination reachability`() {
        val transport = CommonEndpointHttpTransport { url, _ ->
            CommonEndpointHttpResponse(
                statusCode = if (url.contains("netflix")) 302 else 302,
                elapsedMillis = 20,
            )
        }

        val report = runBlocking {
            CommonEndpointProbe(transport = transport).run()
        }

        assertEquals(
            CommonEndpointState.ATTENTION,
            report.results.first { it.endpoint.id == "netflix" }.state,
        )
        assertEquals(
            CommonEndpointState.ATTENTION,
            report.results.first { it.endpoint.id == "x" }.state,
        )
    }

    @Test fun `each completed endpoint is published without duplicate results`() {
        val seen = java.util.concurrent.ConcurrentLinkedQueue<String>()
        val report = runBlocking {
            CommonEndpointProbe(CommonEndpointHttpTransport { _, _ -> CommonEndpointHttpResponse(204, 3) })
                .run(onResult = { seen.add(it.endpoint.id) })
        }
        assertEquals(report.results.map { it.endpoint.id }.toSet(), seen.toSet())
        assertEquals(9, seen.size)
    }

    @Test fun `cancellation is not translated into a connection failure`() {
        val seen = AtomicInteger()
        assertThrows(CancellationException::class.java) {
            runBlocking {
                CommonEndpointProbe(CommonEndpointHttpTransport { _, _ -> throw CancellationException("cancelled") })
                    .run(onResult = { seen.incrementAndGet() })
            }
        }
        assertEquals(0, seen.get())
    }

    @Test fun `do not fabricate a minimum or maximum timing`() = runBlocking {
        for (raw in listOf(-1L, 0L, 12001L)) {
            val report = CommonEndpointProbe(CommonEndpointHttpTransport { _, _ ->
                CommonEndpointHttpResponse(204, raw)
            }).run()
            assertTrue(report.results.all { it.latencyMs == raw.takeIf { it >= 0 }?.toInt() })
        }
    }

    @Test fun `dns error category excludes raw request details`() {
        val report = runBlocking {
            CommonEndpointProbe(CommonEndpointHttpTransport { _, _ -> throw java.net.UnknownHostException("private-secret.example") }).run()
        }
        assertTrue(report.results.all { it.failure == EndpointFailure.DNS && !it.detail.contains("private-secret") })
    }

    @Test fun `cancelling common endpoint probe disconnects in flight connection`() = runBlocking {
        val disconnected = kotlinx.coroutines.CompletableDeferred<Unit>()
        val entered = kotlinx.coroutines.CompletableDeferred<Unit>()
        val gate = java.util.concurrent.CountDownLatch(1)
        val transport = UrlConnectionCommonEndpointTransport { url ->
            object : java.net.HttpURLConnection(url) {
                override fun connect() {}
                override fun disconnect() {
                    disconnected.complete(Unit)
                    gate.countDown()
                }
                override fun usingProxy(): Boolean = false
                override fun getResponseCode(): Int {
                    entered.complete(Unit)
                    gate.await(5, java.util.concurrent.TimeUnit.SECONDS)
                    throw java.io.IOException("disconnected")
                }
            }
        }
        val job = launch(kotlinx.coroutines.Dispatchers.IO) {
            CommonEndpointProbe(transport, timeoutMillis = 5_000).run()
        }
        entered.await()
        job.cancel()
        kotlinx.coroutines.withTimeout(1_500) { job.join() }
        kotlinx.coroutines.withTimeout(1_500) { disconnected.await() }
    }

    @Test fun `an unexpected login page at the 204 endpoint is not a successful probe`() = runBlocking {
        val report = CommonEndpointProbe(CommonEndpointHttpTransport { _, _ ->
            CommonEndpointHttpResponse(200, 1)
        }).run()
        val google = report.results.single { it.endpoint.id == "google" }
        assertEquals(CommonEndpointState.ATTENTION, google.state)
        assertEquals(200, google.statusCode)
        assertEquals(report.results.size - 1, report.availableCount)
    }

    @Test fun `wall clock deadline closes a live read that ignores interruption`() = runBlocking {
        val reading = kotlinx.coroutines.CompletableDeferred<Unit>()
        val closed = kotlinx.coroutines.CompletableDeferred<Unit>()
        val stop = java.util.concurrent.CountDownLatch(1)
        val transport = UrlConnectionCommonEndpointTransport { url ->
            object : java.net.HttpURLConnection(url) {
                override fun connect() {}
                override fun disconnect() {
                    stop.countDown()
                    closed.complete(Unit)
                }
                override fun usingProxy() = false
                override fun getResponseCode(): Int {
                    reading.complete(Unit)
                    val limit = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(5)
                    while (stop.count != 0L) {
                        val remaining = limit - System.nanoTime()
                        if (remaining <= 0L) break
                        try {
                            stop.await(remaining, java.util.concurrent.TimeUnit.NANOSECONDS)
                        } catch (_: InterruptedException) {
                            // Model a platform read that only unblocks when the socket closes.
                        }
                    }
                    throw java.io.IOException("read interrupted")
                }
            }
        }
        val result = kotlinx.coroutines.CompletableDeferred<Throwable?>()
        val job = launch {
            result.complete(runCatching { transport.get("https://example.test/", 750) }.exceptionOrNull())
        }
        try {
            kotlinx.coroutines.withTimeout(2_000) {
                reading.await()
                assertTrue(result.await() is SocketTimeoutException)
                // Closing is deliberately asynchronous; wait for evidence rather than racing it.
                closed.await()
            }
        } finally {
            stop.countDown()
            job.cancel()
        }
    }

    @Test
    fun `a region the service does not cover is reported even though the site answers`() = runBlocking {
        suspend fun gpt(region: String?) = CommonEndpointProbe(CommonEndpointHttpTransport { url, _ ->
            CommonEndpointHttpResponse(200, 5, region.takeIf { url.endsWith("/trace") })
        }).run().results.single { it.endpoint.id == "gpt" }
        assertTrue(gpt("HK").regionBlocked)
        assertEquals(CommonEndpointState.ATTENTION, gpt("HK").state)
        assertEquals(CommonEndpointState.VERIFIED, gpt("JP").state)
        assertEquals("JP", gpt("JP").region)
        assertEquals(CommonEndpointState.VERIFIED, gpt(null).state)
        assertEquals("US", CommonEndpointProbe.region("fl=1\nip=192.0.2.1\nloc=US\ntls=TLSv1.3\n"))
        assertEquals(null, CommonEndpointProbe.region("loc=<b>\n"))
    }

    @Test
    fun `a link check is one request and only an empty 204 counts`() = runBlocking {
        val asked = mutableListOf<String>()
        suspend fun check(status: Int, millis: Long = 40) = CommonEndpointProbe(CommonEndpointHttpTransport { url, _ ->
            asked += url
            CommonEndpointHttpResponse(statusCode = status, elapsedMillis = millis)
        }).checkLink()
        assertEquals(40, check(204))
        assertEquals(1, check(204, millis = 0))
        assertEquals(null, check(200))
        assertEquals(List(3) { CommonEndpointProbe.LINK_CHECK_URL }, asked)
        assertEquals(null, CommonEndpointProbe(CommonEndpointHttpTransport { _, _ -> throw SocketTimeoutException() }).checkLink())
    }
}
