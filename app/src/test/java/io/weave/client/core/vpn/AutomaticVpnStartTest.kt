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
}
