package io.weave.client.core.vpn

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlinx.coroutines.*

class NetworkRecoveryPolicyTest {
    @Test fun failedRecoveryHoldsSelectionAcrossSuspendedCleanup() = runBlocking {
        val pending = DeferredRuntimeReload()
        val resumed = CompletableDeferred<Unit>()
        var reserved = true
        var published = false
        val worker = launch(start = CoroutineStart.UNDISPATCHED) {
            NetworkRecoveryPolicy.finishFailedAttempt({ resumed.await() }) { publish ->
                assertTrue(reserved)
                published = publish
                reserved = false
            }
        }
        assertTrue(reserved && !published)
        pending.request("previous")
        pending.request("selected")
        pending.request() // a background settings refresh must not erase the selected probe
        resumed.complete(Unit)
        worker.join()
        assertTrue(published && !reserved && pending.requested)
        assertEquals("selected", pending.takeProbe())
        assertTrue(!pending.requested)
        assertEquals(null, pending.takeProbe())
        pending.request("cancelled"); pending.clear()
        assertEquals(null, pending.takeProbe())
    }

    @Test fun foregroundReloadRechecksLiveOwnershipBeforeLaunching() {
        val connected = io.weave.client.domain.ConnectionState.CONNECTED
        val error = io.weave.client.domain.ConnectionState.ERROR
        val pending = DeferredRuntimeReload()
        assertTrue(pending.canLaunchReload(connected, true, false, false, "selected"))
        // Outbound failure between initial admission and foreground setup completing.
        assertTrue(!pending.canLaunchReload(error, true, false, false, "selected"))
        assertTrue(!pending.canLaunchReload(error, true, false, false, null))
        assertEquals("selected", pending.takeProbe())
        assertTrue(!pending.canLaunchReload(connected, true, true, false, "stopped"))
        assertTrue(!pending.canLaunchReload(error, false, false, false, "cold"))
        assertTrue(!pending.requested)
    }

    @Test fun cancelledCleanupReleasesWithoutPublishingAnError() = runBlocking {
        var published: Boolean? = null
        val worker = launch(start = CoroutineStart.UNDISPATCHED) {
            NetworkRecoveryPolicy.finishFailedAttempt({ awaitCancellation() }) { published = it }
        }
        assertEquals(null, published)
        worker.cancelAndJoin()
        assertEquals(false, published)
        // Cancellation thrown by the adapter itself is not necessarily a cancelled coroutine.
        assertTrue(runCatching {
            NetworkRecoveryPolicy.finishFailedAttempt({ throw CancellationException() }) { published = it }
        }.exceptionOrNull() is CancellationException)
        assertEquals(false, published)
        NetworkRecoveryPolicy.finishFailedAttempt({ error("native stop failed") }) { published = it }
        assertEquals(true, published)
    }

    @Test fun aRefreshDuringRetryKeepsItsOwnerButCannotResurrectAStoppedTunnel() {
        for (state in io.weave.client.domain.ConnectionState.entries) {
            for (runtime in listOf(false, true)) for (stopping in listOf(false, true)) {
                assertEquals(state == io.weave.client.domain.ConnectionState.ERROR && runtime && !stopping,
                    NetworkRecoveryPolicy.awaitsRecovery(state, runtime, stopping))
            }
        }
    }

    @Test
    fun `backoff is bounded and increases between attempts`() {
        val delays = NetworkRecoveryPolicy.retryDelays()

        assertArrayEquals(longArrayOf(500L, 1_500L, 3_000L, 6_000L, 12_000L), delays)
        assertTrue(delays.all { it > 0L })
        assertTrue(delays.indices.drop(1).all { index -> delays[index] > delays[index - 1] })
    }

    @Test
    fun `disconnect after grant expiry rebuilds the working VPN without the expired listener`() {
        val previouslyInstalled = setOf("expired-guest", "active-guest")
        val installed = NetworkRecoveryPolicy.runtimeForRetry(previouslyInstalled, true) { setOf("active-guest") }
        assertEquals(setOf("active-guest"), installed)
        assertEquals(emptySet<String>(), NetworkRecoveryPolicy.runtimeForRetry(installed, true) { emptySet() })
        assertTrue(runCatching {
            NetworkRecoveryPolicy.runtimeForRetry(previouslyInstalled, true) { error("profile temporarily unavailable") }
        }.isFailure)
        assertEquals("normal-vpn", NetworkRecoveryPolicy.runtimeForRetry("normal-vpn", false) { error("no grant reads") })
    }

    @Test
    fun `schedule is copied so callers cannot mutate the policy`() {
        val first = NetworkRecoveryPolicy.retryDelays()
        first[0] = Long.MAX_VALUE

        assertEquals(500L, NetworkRecoveryPolicy.retryDelays().first())
    }
}
