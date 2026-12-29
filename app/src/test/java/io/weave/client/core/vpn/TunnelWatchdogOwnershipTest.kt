package io.weave.client.core.vpn

import io.weave.client.core.vpn.TunnelWatchdog.Answer
import io.weave.client.core.vpn.TunnelWatchdog.Verdict
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class TunnelWatchdogOwnershipTest {
    private fun await(latch: CountDownLatch) = assertTrue("probe did not reach its barrier", latch.await(5, TimeUnit.SECONDS))

    @Test fun oldAnswerAfterResetDoesNotProveNewTunnel() = runBlocking {
        val entered=CountDownLatch(1); val release=CountDownLatch(1)
        val first=AtomicBoolean(true)
        val watchdog=TunnelWatchdog({true}, {
            if (first.getAndSet(false)) { entered.countDown(); await(release); Answer.YES } else Answer.NO
        }, {})
        val old=async(Dispatchers.IO) { watchdog.check() }
        try { await(entered); watchdog.reset() } finally { release.countDown() }
        assertEquals(Verdict.FINE,old.await())
        assertEquals("new tunnel has no proof",Verdict.FINE,watchdog.check())
        assertEquals(Verdict.BLOCKED,watchdog.check())
    }

    @Test fun canceledBlockingProbeCannotProveSameTunnelAfterScreenRestart() = runBlocking {
        val entered=CountDownLatch(1); val release=CountDownLatch(1)
        val first=AtomicBoolean(true)
        val watchdog=TunnelWatchdog({true},{
            if(first.getAndSet(false)){entered.countDown();await(release);Answer.YES}else Answer.NO
        },{})
        val old=async(Dispatchers.IO){watchdog.check()}
        try { await(entered);old.cancel() } finally{release.countDown()}
        old.cancelAndJoin()
        assertEquals("retired job's answer cannot prove tunnel",Verdict.FINE,watchdog.check())
        assertEquals(Verdict.BLOCKED,watchdog.check())
    }

    @Test fun oldFinalSilenceAfterResetDoesNotCountAsNewRefusal() = runBlocking {
        val entered=CountDownLatch(1);val release=CountDownLatch(1)
        val asked=AtomicInteger()
        val watchdog=TunnelWatchdog({true},{ _ ->
            if(asked.incrementAndGet()==TunnelWatchdog.ATTEMPTS*2){entered.countDown();await(release)}
            Answer.NO
        },{})
        assertEquals(Verdict.FINE,watchdog.check())
        val old=async(Dispatchers.IO){watchdog.check()}
        try { await(entered);watchdog.reset() }finally{release.countDown()}
        assertEquals(Verdict.FINE,old.await())
        assertEquals("new tunnel's first actual silence round",Verdict.FINE,watchdog.check())
        assertEquals(Verdict.BLOCKED,watchdog.check())
    }

    @Test fun jobScheduledWithRetiredOwnerDoesNotProbeSuccessor() = runBlocking {
        val asked=AtomicInteger()
        val watchdog=TunnelWatchdog({true},{asked.incrementAndGet();Answer.YES},{})
        val owner=watchdog.currentOwner()
        watchdog.reset()
        assertEquals(Verdict.FINE,watchdog.check(owner))
        assertEquals("obsolete job must not probe new tunnel",0,asked.get())
        assertEquals(Verdict.FINE,watchdog.check())
        assertEquals(1,asked.get())
    }

    @Test fun answerAfterHealthEndsCannotSetProof() = runBlocking {
        val healthy=AtomicBoolean(true);val first=AtomicBoolean(true)
        val watchdog=TunnelWatchdog({healthy.get()},{
            if(first.getAndSet(false)){healthy.set(false);Answer.YES}else Answer.NO
        },{})
        assertEquals(Verdict.FINE,watchdog.check())
        healthy.set(true)
        assertEquals("unowned answer after loss of health is not proof",Verdict.FINE,watchdog.check())
        assertEquals(Verdict.BLOCKED,watchdog.check())
    }
}
