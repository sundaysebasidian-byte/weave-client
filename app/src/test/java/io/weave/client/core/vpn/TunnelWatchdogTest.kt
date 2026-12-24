package io.weave.client.core.vpn

import io.weave.client.core.vpn.TunnelWatchdog.Answer
import io.weave.client.core.vpn.TunnelWatchdog.Verdict
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class TunnelWatchdogTest {
    private var answer = Answer.YES
    private var current = true
    private var asked = 0
    private val watchdog = TunnelWatchdog({ current }, { asked++; answer }, {})

    @Test fun silenceAfterAnAnswerIsAStallOnlyOnce() = runBlocking {
        assertEquals(Verdict.FINE, watchdog.check())
        answer = Answer.NO
        assertEquals(Verdict.STALLED, watchdog.check())
        assertEquals("the next tunnel has not proven anything yet", Verdict.FINE, watchdog.check())
        answer = Answer.YES
        assertEquals(Verdict.FINE, watchdog.check())
        answer = Answer.NO_ROUTE
        assertEquals("a route that vanished counts too", Verdict.STALLED, watchdog.check())
    }

    @Test fun aTunnelThatNeverAnsweredIsBlockedAfterTwoRounds() = runBlocking {
        answer = Answer.NO
        assertEquals(Verdict.FINE, watchdog.check())
        assertEquals(Verdict.BLOCKED, watchdog.check())
        assertEquals("reported once", Verdict.FINE, watchdog.check())
        watchdog.reset()
        assertEquals(Verdict.FINE, watchdog.check())
        answer = Answer.YES
        assertEquals(Verdict.FINE, watchdog.check())
    }

    @Test fun withoutARouteThereIsNothingToLearn() = runBlocking {
        answer = Answer.NO_ROUTE
        repeat(5) { assertEquals(Verdict.FINE, watchdog.check()) }
        assertEquals(5, asked)
    }

    @Test fun oneLostPacketOrAnEndedSessionIsFine() = runBlocking {
        var turn = 0
        val lossy = TunnelWatchdog({ true }, { if (++turn == 2) Answer.NO else Answer.YES }, {})
        repeat(2) { assertEquals(Verdict.FINE, lossy.check()) }
        assertEquals(3, turn)
        val ending = TunnelWatchdog({ current }, { current = false; Answer.NO }, {})
        assertEquals(Verdict.FINE, ending.check())
    }
}
