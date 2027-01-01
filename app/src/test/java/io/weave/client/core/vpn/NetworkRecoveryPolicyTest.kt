package io.weave.client.core.vpn

import io.weave.client.core.vpn.NetworkRecoveryPolicy.PathCheck
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NetworkRecoveryPolicyTest {
    @org.junit.Test fun updateAcknowledgementRequiresTheRealDescriptorClose() = kotlinx.coroutines.runBlocking {
        var attempts = 0
        val descriptor = java.io.Closeable {
            if (++attempts == 1) throw java.io.IOException("synthetic descriptor close failure")
        }
        val route = NetworkRecoveryPolicy.Handover<java.io.Closeable>()
        route.takeOver(descriptor, retireCore = {}, duplicate = { Unit })
        org.junit.Assert.assertTrue(route.hasRoute)
        org.junit.Assert.assertThrows(java.io.IOException::class.java) { route.closeForUpdate() }
        org.junit.Assert.assertTrue(route.hasRoute)
        route.closeForUpdate()
        org.junit.Assert.assertFalse(route.hasRoute)
        org.junit.Assert.assertEquals(2, attempts)
    }

    @Test
    fun `backoff is bounded and increases between attempts`() {
        val delays = NetworkRecoveryPolicy.retryDelays()

        assertArrayEquals(longArrayOf(500L, 1_500L, 3_000L, 6_000L, 12_000L), delays)
        assertTrue(delays.all { it > 0L })
        assertTrue(delays.indices.drop(1).all { index -> delays[index] > delays[index - 1] })
    }

    @Test
    fun `a long outage is retried forever at a slow pace`() {
        val waits = (0..40).map(NetworkRecoveryPolicy::retryDelay)
        assertEquals(NetworkRecoveryPolicy.retryDelays().toList(), waits.take(5))
        assertEquals(listOf(30_000L, 60_000L, 120_000L, 300_000L), waits.drop(5).take(4))
        assertTrue(waits.drop(8).all { it == 300_000L })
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

    @Test fun healthyTunnelIsNotRebuiltAndOneTransientRouteMissIsTolerated() = runBlocking {
        val waits = mutableListOf<Long>()
        val first = NetworkRecoveryPolicy.checkPath({ true }, { true }, settle = { waits += it })
        assertEquals(PathCheck.READY, first)
        assertEquals(listOf(500L), waits)
        waits.clear()
        var checks = 0
        val second = NetworkRecoveryPolicy.checkPath({ true }, { ++checks == 2 }, settle = { waits += it })
        assertEquals(PathCheck.READY, second)
        assertEquals(listOf(500L, 1_500L), waits)
    }

    @Test fun persistentMissingSystemRouteRequestsOneRecovery() = runBlocking {
        var checks = 0
        val result = NetworkRecoveryPolicy.checkPath({ true }, { checks++; false }, settle = {})
        assertEquals(PathCheck.RECONNECT, result)
        assertEquals(2, checks)
    }

    @Test fun ambiguousSnapshotDoesNotHideConfirmedRouteLoss() = runBlocking {
        val reports = listOf(null, false, false).iterator()
        val waits = mutableListOf<Long>()
        val result = NetworkRecoveryPolicy.checkPath({ true }, reports::next) { waits += it }
        assertEquals(PathCheck.RECONNECT, result)
        assertEquals(listOf(500L, 1_500L, 1_500L), waits)
    }

    @Test fun aRouteThatReturnsAfterAmbiguousSamplesDoesNotRequestReplacement() = runBlocking {
        val reports = listOf(false, null, true).iterator()
        val result = NetworkRecoveryPolicy.checkPath({ true }, reports::next, settle = {})
        assertEquals(PathCheck.READY, result)
    }

    @Test fun uncertainSnapshotsBreakTheConsecutiveMissingRun() = runBlocking {
        val reports = listOf(false, null, false, null).iterator()
        val waits = mutableListOf<Long>()
        val result = NetworkRecoveryPolicy.checkPath({ true }, reports::next) { waits += it }
        assertEquals(PathCheck.UNKNOWN, result)
        assertEquals(listOf(500L, 1_500L, 1_500L, 1_500L), waits)
    }

    @Test fun callbackInvalidatesTheSessionWhileAnAmbiguousObservationIsSettling() = runBlocking {
        var current = true
        var checks = 0
        val result = NetworkRecoveryPolicy.checkPath({ current }, { checks++; null }) {
            if (checks == 2) current = false
        }
        assertEquals(PathCheck.STALE, result)
        assertEquals(2, checks)
    }

    @Test fun controllerTimeoutIsNotAReasonToDropAHealthyTunnel() = runBlocking {
        // The production decision deliberately takes no controller or diagnostics dependency.
        val result = NetworkRecoveryPolicy.checkPath({ true }, { true }, settle = {})
        assertEquals(PathCheck.READY, result)
        assertEquals(PathCheck.READY, NetworkRecoveryPolicy.beforeReplacement({ true }, false) { true })
        assertEquals(PathCheck.UNKNOWN, NetworkRecoveryPolicy.beforeReplacement({ true }, false) { null })
        assertEquals(PathCheck.UNKNOWN, NetworkRecoveryPolicy.checkPath({ true }, { null }, settle = {}))
    }

    @Test fun aRouteThatReturnedDuringQueueBackoffOrValidationCancelsReplacement() = runBlocking {
        var route = false
        assertEquals(PathCheck.RECONNECT, NetworkRecoveryPolicy.checkPath({ true }, { route }, settle = {}))
        assertEquals(PathCheck.RECONNECT, NetworkRecoveryPolicy.beforeReplacement({ true }, false) { route })
        route = true
        assertEquals(PathCheck.READY, NetworkRecoveryPolicy.beforeReplacement({ true }, false) { route })
        var current = true
        assertEquals(PathCheck.STALE, NetworkRecoveryPolicy.beforeReplacement({ current }, false) {
            current = false
            false
        })
        assertEquals(PathCheck.STALE, NetworkRecoveryPolicy.beforeReplacement({ false }, true) { false })
        // Native socket protection failure is different from losing the local status endpoint.
        assertEquals(PathCheck.RECONNECT, NetworkRecoveryPolicy.beforeReplacement({ true }, true) { true })
    }

    @Test fun failedStartupKeepsTheReplacementDescriptorUntilTheNextHandoverOrStop() = runBlocking {
        val events = mutableListOf<String>()
        val handover = NetworkRecoveryPolicy.Handover<java.io.Closeable>()
        val first = java.io.Closeable { events += "close1" }
        val second = java.io.Closeable { events += "close2" }
        val start = runCatching {
            handover.takeOver(first, { events += "stop old core" }) { error("startup failed") }
        }
        assertTrue(start.isFailure)
        assertEquals(listOf("stop old core"), events)
        events += "replacement established"
        handover.takeOver(second, { events += "retire failed core" }) { events += "core receives fd" }
        assertEquals(listOf("stop old core", "replacement established", "close1",
            "retire failed core", "core receives fd"), events)
        handover.close()
        handover.close()
        assertEquals(listOf("close1", "close2"), events.filter { it.startsWith("close") })
    }

    @Test fun repeatedHandoverKeepsOnlyTheCurrentRouteAndClosesEachExactlyOnce() = runBlocking {
        val handover = NetworkRecoveryPolicy.Handover<java.io.Closeable>()
        val closed = mutableListOf<Int>()
        repeat(100) { index ->
            val route = java.io.Closeable { closed += index }
            handover.takeOver(route, retireCore = {
                assertEquals(index, closed.size)
            }) { assertTrue(it === route) }
        }
        handover.close()
        handover.close()
        assertEquals((0 until 100).toList(), closed)
    }

    @Test fun supersededChecksCannotRebuildOrClaimSuccess() = runBlocking {
        for (ready in listOf(false, true)) {
            var current = true
            val during = NetworkRecoveryPolicy.checkPath({ current }, { current = false; ready }, settle = {})
            assertEquals(PathCheck.STALE, during)
            val before = NetworkRecoveryPolicy.checkPath({ false }, { error("stale request") }, settle = {})
            assertEquals(PathCheck.STALE, before)
        }
    }

    @Test
    fun `schedule is copied so callers cannot mutate the policy`() {
        val first = NetworkRecoveryPolicy.retryDelays()
        first[0] = Long.MAX_VALUE

        assertEquals(500L, NetworkRecoveryPolicy.retryDelays().first())
    }

    @Test fun delayedCompletionMustRecheckTheSystemVpnRoute() = runBlocking {
        val reports = listOf(true, false, false).iterator()
        val waits = mutableListOf<Long>()
        val result = NetworkRecoveryPolicy.checkPath({ true }, reports::next, { true }) { waits += it }
        assertEquals(PathCheck.RECONNECT, result)
        assertEquals(listOf(500L, 1500L), waits)
        var current = true
        val stale = NetworkRecoveryPolicy.checkPath({ current }, { true }, {
            current = false
            true
        }) {}
        assertEquals(PathCheck.STALE, stale)
    }

    @Test fun missingOrUnknownRoutesNeverWaitForTheSecondFamily() = runBlocking {
        for (initial in listOf(false, null)) {
            val reports = listOf(initial, true).iterator()
            val waits = mutableListOf<Long>()
            val result = NetworkRecoveryPolicy.checkPath({ true }, reports::next, {
                error("Only a healthy first sample may wait")
            }) { waits += it }
            assertEquals(PathCheck.READY, result)
            assertEquals(listOf(500L, 1500L), waits)
        }
    }
}
