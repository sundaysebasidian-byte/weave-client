package io.weave.client.core.vpn

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

class AutomaticVpnStartTest {
    @Test fun offlineWaitIsPassiveAndResumesOnce() = runBlocking {
        val gate = AutomaticVpnStart()
        var network = false
        var starts = 0
        var waits = 0
        val run = async(start = CoroutineStart.UNDISPATCHED) {
            gate.await({ true }, { network }, { waits++ }) { ++starts }
        }
        repeat(8) { gate.changed() }
        assertEquals(0, starts)
        assertFalse(run.isCompleted)
        network = true
        gate.changed()
        assertEquals(1, withTimeout(2000) { run.await() })
        assertEquals(1, waits)
    }

    @Test fun eventBetweenEligibilityAndTunSetupIsNotLost() = runBlocking {
        val gate = AutomaticVpnStart()
        var starts = 0
        val result = withTimeout(2000) {
            gate.await({ true }, { true }, {}) {
                if (++starts == 1) { gate.changed(); null } else "installed"
            }
        }
        assertEquals("installed", result)
        assertEquals(2, starts)
    }

    @Test fun stopOrLostConsentWhileOfflineCannotReviveOnLaterWifi() = runBlocking {
        val gate = AutomaticVpnStart()
        var permitted = true
        var online = false
        val run = async(start = CoroutineStart.UNDISPATCHED) {
            gate.await({ permitted }, { online }, {}) { error("stale start") }
        }
        permitted = false
        online = true
        gate.changed()
        assertNull(withTimeout(2000) { run.await() })
    }

    @Test fun cancellationDisarmsWaitingService() = runBlocking {
        val gate = AutomaticVpnStart()
        var online = false
        val run = async(start = CoroutineStart.UNDISPATCHED) {
            gate.await({ true }, { online }, {}) { error("destroyed service revived") }
        }
        run.cancelAndJoin()
        online = true
        gate.changed()
        assertTrue(run.isCancelled)
    }

    @Test fun boundedManualWaitTimesOutWithoutReplayingAfterNetworkReturns() = runBlocking {
        val gate = AutomaticVpnStart()
        var calls = 0
        val error = runCatching {
            gate.await({ true }, { false }, {}, maxOfflineMs = 25) { ++calls }
        }.exceptionOrNull()
        assertEquals(RuntimeFailure.UNDERLYING_NETWORK, (error as RuntimeFailureException).failure)
        gate.changed()
        assertEquals(0, calls)
    }

    @Test fun handoverResumesManualStartAndDoesNotLimitNativeSetup() = runBlocking {
        val gate = AutomaticVpnStart()
        var ready = false
        val start = async(start = CoroutineStart.UNDISPATCHED) {
            gate.await({ true }, { ready }, {}, maxOfflineMs = 100) {
                kotlinx.coroutines.delay(150)
                "connected"
            }
        }
        ready = true
        gate.changed()
        assertEquals("connected", withTimeout(2000) { start.await() })
    }

    @Test fun stickyRestartRetriesLateSystemRouteWithoutReopeningTheActivity() = runBlocking {
        var attempts = 0
        var stopped = 0
        val gate = AutomaticVpnStart()
        val result = gate.startOnStableRoute(true, { true }, { true }, { stopped++ }) {
            if (++attempts == 1) fail(RuntimeFailure.VPN_ROUTE_NOT_READY)
            "connected"
        }
        assertEquals("connected", result)
        assertEquals(2, attempts)
        assertEquals(1, stopped)
    }

    @Test fun revokeDuringStickyBackoffDisarmsRetry() = runBlocking {
        var authorized = true
        var attempts = 0
        val result = AutomaticVpnStart().startOnStableRoute<String>(true, { authorized }, { true },
            { authorized = false }) {
            attempts++
            fail(RuntimeFailure.VPN_ROUTE_NOT_READY)
        }
        assertNull(result)
        assertEquals(1, attempts)
    }

    @Test fun invalidProfileAndManualRouteFailuresAreNotRetried() = runBlocking {
        for ((automatic, failure) in listOf(true to RuntimeFailure.NODE_CONFIGURATION,
            false to RuntimeFailure.VPN_ROUTE_NOT_READY)) {
            val error = runCatching {
                AutomaticVpnStart().startOnStableRoute<String>(automatic, { true }, { true },
                    { error("unexpected retry") }) { fail(failure) }
            }.exceptionOrNull()
            assertEquals(failure, (error as RuntimeFailureException).failure)
        }
    }

    @Test fun invalidConfigurationIsNotRetried() = runBlocking {
        val gate = AutomaticVpnStart()
        var attempts = 0
        val cause = IllegalArgumentException("invalid profile")
        val failure = runCatching {
            gate.await({ true }, { true }, { error("unexpected wait") }) { attempts++; throw cause }
        }.exceptionOrNull()
        assertSame(cause, failure)
        assertEquals(1, attempts)
    }

    @Test fun automaticStartOutlivesAPassingFaultButNotABrokenProfile() = runBlocking {
        val gate = AutomaticVpnStart()
        var tries = 0
        val started = withTimeout(5000) {
            gate.startOnStableRoute(true, { true }, { true }, {}) {
                if (++tries < 2) error("core busy") else "connected"
            }
        }
        assertEquals("connected", started)
        tries = 0
        assertTrue(runCatching {
            gate.startOnStableRoute<String>(true, { true }, { true }, {}) {
                tries++
                fail(RuntimeFailure.NODE_CONFIGURATION)
            }
        }.isFailure)
        assertEquals(1, tries)
    }
    @Test fun patientBackoffRetainsRouteChangeDuringSettling() = runBlocking {
        val gate = AutomaticVpnStart(settleMillis = 20)
        val retry = async(start = CoroutineStart.UNDISPATCHED) {
            gate.pauseBeforeRetry(NetworkRecoveryPolicy.retryDelays().size)
        }
        gate.changed()
        withTimeout(2000) { retry.await() }
    }



    @Test fun nativeAttemptTimeDoesNotConsumeOfflineBudgetAfterAnEarlierWait() = runBlocking {
        var online = false
        var calls = 0
        val gate = AutomaticVpnStart()
        val pending = async(start = CoroutineStart.UNDISPATCHED) {
            gate.await({ true }, { online }, {}, maxOfflineMs = 100) {
                if (++calls == 1) {
                    kotlinx.coroutines.delay(175)
                    gate.changed()
                    null
                } else "connected"
            }
        }
        online = true
        gate.changed()
        assertEquals("connected", withTimeout(2000) { pending.await() })
        assertEquals(2, calls)
    }

}
