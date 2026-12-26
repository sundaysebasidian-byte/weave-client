package io.weave.client.core.vpn

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class ConnectionGuardTest {
    private val active = GuardSession(pid = 45, started = 200L, boot = 4)

    @Test fun updateCanOutrunTheExitRecordAndOldNetworkTeardown() = runBlocking {
        val waits = mutableListOf<Long>()
        var checks = 0
        assertTrue(awaitUpgradeHandoff({ true }, { ++checks == 3 }) { waits.add(it) })
        assertEquals(3, checks)
        assertEquals(listOf(350L, 750L, 1_500L), waits)
        waits.clear()
        assertTrue(awaitUpgradeHandoff({ true }, { true }) { waits.add(it) })
        assertEquals(listOf(350L), waits)
    }

    @Test fun handoffHonorsStopAndNeverWaitsIndefinitelyForAnotherVpn() = runBlocking {
        var active = true
        var checks = 0
        assertFalse(awaitUpgradeHandoff({ active }, { ++checks > 1 }) { if (checks > 0) active = false })
        assertEquals(1, checks)
        var elapsed = 0L
        assertFalse(awaitUpgradeHandoff({ true }, { false }) { elapsed += it })
        assertEquals(2_600L, elapsed)
        assertFalse(awaitUpgradeHandoff({ false }, { error("already stopped") }) { fail() })
    }

    @Test fun delayedProcessLossCannotRestartAStoppedOrDifferentSession() {
        assertTrue(active.recentLoss(45, 4, 210, 30_210))
        assertFalse(active.recentLoss(45, 4, 210, 30_211))
        assertFalse(active.recentLoss(45, 4, 199, 220))
        assertFalse(active.recentLoss(45, 4, 221, 220))
        assertFalse(active.recentLoss(45, 5, 210, 220))
        assertFalse(active.recentLoss(46, 4, 210, 220))
        assertFalse(GuardSession().recentLoss(0, 4, 210, 220))
    }

    @Test fun recoveryRequiresTheRightOsEvent() {
        assertFalse(active.permitsResume(ResumeTrigger.BOOT, 4, null, false))
        assertTrue(active.permitsResume(ResumeTrigger.BOOT, 5, null, false))
        assertFalse(active.permitsResume(ResumeTrigger.UPDATE, 4, null, false))
        assertFalse(active.permitsResume(ResumeTrigger.UPDATE, 5, null, true))
        assertTrue(active.permitsResume(ResumeTrigger.UPDATE, 4, null, true))
        assertTrue(GuardSession().permitsResume(ResumeTrigger.UPDATE, 4, null, true))
        assertFalse(active.permitsResume(ResumeTrigger.RECREATE, 5, null, false))
        assertTrue(active.permitsResume(ResumeTrigger.RECREATE, 4, GuardEvent(Interruption.MEMORY, 300), false))
    }

    @Test fun stopEvidenceWinsButCannotCancelANewerSession() {
        val stopped = GuardEvent(Interruption.SYSTEM_STOP, 201)
        for (trigger in ResumeTrigger.entries) {
            val boot = if (trigger == ResumeTrigger.BOOT) 5 else 4
            assertFalse(active.permitsResume(trigger, boot, stopped, true))
            assertTrue(active.permitsResume(trigger, boot, stopped.copy(time = 199), true))
        }
    }

    @Test fun exitHistoryDoesNotMisattributeAnOldCrashOrAReboot() {
        val crash = GuardEvent(Interruption.CRASH, 201)
        val old = crash.copy(time = 199)
        assertEquals(crash, active.interrupted(crash, 4, true))
        assertNull(active.interrupted(old, 4, false))
        assertEquals(Interruption.UNKNOWN, active.interrupted(old, 4, true)?.reason)
        assertNull(active.interrupted(null, 5, true))
        assertNull(GuardSession().interrupted(crash, 4, true))
    }

    @Test fun vendorAdviceDoesNotImplyAnyPermissionState() {
        assertEquals(BackgroundGuide.VIVO, backgroundGuide("BBK", "iQOO"))
        assertEquals(BackgroundGuide.XIAOMI, backgroundGuide("Xiaomi", "Poco"))
        assertEquals(BackgroundGuide.OPPO, backgroundGuide("OnePlus", "unknown"))
        assertEquals(BackgroundGuide.HUAWEI, backgroundGuide("HONOR", "Honor"))
        assertEquals(BackgroundGuide.SAMSUNG, backgroundGuide(" samsung ", "Android"))
        assertEquals(BackgroundGuide.ANDROID, backgroundGuide("Google", "Pixel"))
        assertEquals(BackgroundGuide.ANDROID, backgroundGuide("", ""))
    }

    @Test fun memoryRequestsAreCoalescedButUiHidingIsNotPressure() {
        val budget = TrimBudget()
        assertFalse(budget.acquire(20, 0))
        assertFalse(budget.acquire(5, 0))
        assertTrue(budget.acquire(10, 0))
        assertFalse(budget.acquire(80, 59_999))
        assertTrue(budget.acquire(40, 60_000))
    }

    @Test fun hiddenDashboardSkipsNativeReadsAndReadsAgainOnWake() {
        var samples = 0
        fun read() = ++samples
        repeat(100) { read() }
        assertEquals(100, samples)
        samples = 0
        repeat(100) { assertNull(TrafficNotificationPolicy.dashboardSample(false, ::read)) }
        assertEquals(0, samples)
        assertEquals(1, TrafficNotificationPolicy.dashboardSample(true, ::read))
        println("Dashboard native sample requests for 100 off-screen IPC calls: before=100 after=0 wake=$samples")
    }

    @Test fun trimReclaimsOnlyExpiredOwnersDuringIdlePeriods() {
        var now = 0L
        val cache = SocketUidAttributionCache(nowMillis = { now })
        repeat(2047) { cache.resolve(17, "old-$it", 1001) }
        now = 10_000
        cache.resolve(17, "active", 1002)
        assertEquals(0, cache.trimExpired())
        now++
        val reclaimed = cache.trimExpired()
        assertEquals(2047, reclaimed)
        println("UID cache across an idle pressure signal: before=2048 after=${2048 - reclaimed} valid=1")
        assertEquals(0, cache.trimExpired())
        assertEquals(1002, cache.resolve(17, "active", -1))
        assertEquals(-1, cache.resolve(17, "old-3", -1))
    }

    @Test fun crashesRestartAFewTimesAndAStopNever() {
        val crash = android.app.ApplicationExitInfo.REASON_CRASH_NATIVE
        val stop = android.app.ApplicationExitInfo.REASON_USER_REQUESTED
        fun recent(count: Int, age: Long = 60_000L) = List(count) { crash to age }
        assertTrue(restartsAfterLoss(crash, recent(4)))
        assertFalse(restartsAfterLoss(crash, recent(5)))
        assertTrue(restartsAfterLoss(crash, recent(1) + recent(9, age = 700_000L)))
        assertTrue(restartsAfterLoss(android.app.ApplicationExitInfo.REASON_LOW_MEMORY, recent(9)))
        assertFalse(restartsAfterLoss(stop, emptyList()))
    }

    @Test fun anUpdatePauseEndsWithTheBootOrAfterTenMinutes() {
        val paused = GuardSession(boot = 4, updating = 1_000L)
        assertTrue(paused.pausedForUpdate(4, 601_000L))
        assertFalse(paused.pausedForUpdate(4, 601_001L))
        assertFalse(paused.pausedForUpdate(5, 2_000L))
        assertFalse(active.pausedForUpdate(4, 2_000L))
    }

    @Test fun interruptionsAreKeptOnceNewestFirstAndBounded() {
        val crash = GuardEvent(Interruption.CRASH, 300)
        val once = active.noted(crash)
        assertEquals(crash, once.last)
        assertEquals(once, once.noted(crash.copy()))
        assertEquals(once, once.noted(null))
        val many = (1..15L).fold(once) { session, n -> session.noted(GuardEvent(Interruption.MEMORY, 1_000 * n)) }
        assertEquals(GuardSession.MAX_EVENTS, many.history.size)
        assertEquals((15L downTo 6L).map { it * 1_000 }, many.history.map { it.time })
    }

    @Test fun aFlappingNetworkIsOneEntryUntilItHasBeenQuiet() {
        fun lost(time: Long) = GuardEvent(Interruption.NETWORK, time)
        val flapping = active.noted(lost(1_000)).noted(lost(40_000)).noted(lost(90_000))
        assertEquals(listOf(lost(90_000)), flapping.history)
        assertEquals(2, flapping.noted(lost(150_001)).history.size)
        assertEquals(2, flapping.noted(GuardEvent(Interruption.CRASH, 90_001)).history.size)
    }

    @Test fun anInterruptionFromAnOlderVersionStartsTheList() {
        val crash = GuardEvent(Interruption.CRASH, 300)
        assertEquals(listOf(crash), GuardSession(last = crash).history)
    }


    @Test fun replayingAnOlderInterruptionDoesNotMoveTheLastMarkerBackwards() {
        val old = GuardEvent(Interruption.MEMORY, 100L)
        val recent = GuardEvent(Interruption.NETWORK, 200L, pending = true)
        val state = GuardSession(last = recent, history = listOf(recent, old))
        assertEquals(state, state.noted(old.copy()))
        assertEquals(recent, state.noted(old.copy()).last)
    }

}
