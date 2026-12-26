package io.weave.client.core.control

import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Test

class AppControlsTest {
    private val day = LocalDate.of(2027, 3, 4)
    private val awake = DeviceState(offScreen = false, metered = false)
    private fun limit(name: String, bytes: Long, stop: Boolean = true, period: LimitPeriod = LimitPeriod.DAY) =
        AppControl(name, limitBytes = bytes, stopAtLimit = stop, period = period)

    @Test fun savedRowsRoundTripAndABrokenRowRefusesAsMuchAsItCan() {
        val rows = listOf(
            AppControl("a", offScreen = true), AppControl("a", metered = true),
            AppControl("a", offScreen = true, metered = true, limitBytes = 5, period = LimitPeriod.DAY, stopAtLimit = false),
        )
        rows.forEach { assertEquals(it, AppControl.decode("a", it.encode())) }
        listOf(null, 3, "", "1;;0;M;stop", "2;S;0;M;stop", "1;X;0;M;stop", "1;S;-1;M;stop", "1;S;x;M;stop", "1;S;0;W;stop",
            "1;S;0;M;maybe", "1;S;0;M", "1;SS;0;M;stop", "1;;${Long.MAX_VALUE};M;stop").forEach { raw ->
            val broken = AppControl.decode("a", raw)
            assertTrue("$raw", broken.damaged && broken.offScreen && broken.metered)
        }
    }

    @Test fun screenAndBillingDecideWhichAppsAreRefused() {
        val ledger = AppControlLedger()
        val apps = mapOf(AppControl("screen", offScreen = true) to 10_001, AppControl("metered", metered = true) to 10_002)
        fun blocked(off: Boolean, metered: Boolean) =
            ledger.policy(apps, DeviceState(off, metered)).filter { it.block }.map { it.uid }
        assertEquals(emptyList<Int>(), blocked(off = false, metered = false))
        assertEquals(listOf(10_001), blocked(off = true, metered = false))
        assertEquals(listOf(10_002), blocked(off = false, metered = true))
        assertEquals(listOf(10_001, 10_002), blocked(off = true, metered = true))
    }

    @Test fun backgroundHoldsUntilTheAppIsKnownToBeOnScreen() {
        val app = AppControl("one", background = true)
        assertEquals("1;B;0;M;stop", app.encode())
        assertEquals(app, AppControl.decode("one", app.encode()))
        val apps = mapOf(app to 10_001, AppControl("two", background = true) to 10_002)
        fun blocked(visible: Set<Int>) =
            AppControlLedger().policy(apps, awake.copy(onScreen = visible)).filter { it.block }.map { it.uid }
        assertEquals(listOf(10_001, 10_002), blocked(emptySet()))
        assertEquals(listOf(10_002), blocked(setOf(10_001)))
    }

    @Test fun onlyDifferencesAreCountedAndTheCoreGetsTheSameTotal() {
        val app = limit("a", 1_000)
        val apps = mapOf(app to 10_001)
        val ledger = AppControlLedger(mapOf("a" to SavedUsage(day.toString(), 300, 0)))
        // The counter an app starts from is unknown, so nothing may be refused yet.
        assertEquals(emptyList<LimitAlert>(), ledger.observe(apps, emptyMap(), day))
        assertFalse(ledger.ready(apps))
        assertEquals(CoreAppPolicy(10_001, false, meter = true), ledger.policy(apps, awake).single())
        ledger.observe(apps, mapOf(10_001 to 5_000), day)
        assertTrue(ledger.ready(apps))
        assertEquals(300, ledger.used("a"))
        ledger.observe(apps, mapOf(10_001 to 5_200), day)
        assertEquals(500, ledger.used("a"))
        val policy = ledger.policy(apps, awake).single()
        assertEquals(500, 5_200 + policy.offset)
        assertEquals(1_000, policy.limit)
        assertEquals(mapOf("a" to SavedUsage(day.toString(), 500, 0)), ledger.saved())
    }

    @Test fun eachReminderComesOnceAndANewPeriodStartsOver() {
        val apps = mapOf(limit("a", 1_000) to 10_001)
        val ledger = AppControlLedger()
        fun at(counted: Long, date: LocalDate = day) = ledger.observe(apps, mapOf(10_001 to counted), date).map { it.percent }
        assertEquals(emptyList<Int>(), at(0))
        assertEquals(emptyList<Int>(), at(799))
        assertEquals(listOf(80), at(800))
        assertEquals(emptyList<Int>(), at(900))
        assertEquals(listOf(100), at(1_200))
        assertEquals(emptyList<Int>(), at(1_300))
        assertEquals(emptyList<Int>(), at(1_300, day.plusDays(1)))
        assertEquals(0, ledger.used("a"))
        assertEquals(1_000, ledger.policy(apps, awake).single().let { it.limit })
        assertEquals(listOf(100), at(9_000, day.plusDays(1)))
    }

    @Test fun remindersSurviveARestartAndARaisedLimitRemindsAgain() {
        val saved = mapOf("a" to SavedUsage(day.toString(), 900, 80))
        val restarted = AppControlLedger(saved)
        assertTrue(restarted.observe(mapOf(limit("a", 1_000) to 1), mapOf(1 to 0), day).isEmpty())
        val raised = mapOf(limit("a", 2_000) to 1)
        assertTrue(restarted.observe(raised, mapOf(1 to 0), day).isEmpty())
        assertEquals(80, restarted.observe(raised, mapOf(1 to 800), day).single().percent)
    }

    @Test fun remindOnlyNeverStopsTheApp() {
        val apps = mapOf(limit("a", 100, stop = false) to 1)
        val ledger = AppControlLedger()
        ledger.observe(apps, mapOf(1 to 0), day)
        val alert = ledger.observe(apps, mapOf(1 to 500), day).single()
        assertFalse(alert.stopped)
        assertEquals(CoreAppPolicy(1, false, meter = true), ledger.policy(apps, awake).single())
    }

    @Test fun appsThatShareAnIdGetTheStrictestSetting() {
        val apps = mapOf(limit("a", 1_000) to 1, limit("b", 400) to 1, AppControl("c", offScreen = true) to 1)
        val ledger = AppControlLedger(mapOf("a" to SavedUsage(day.toString(), 900, 80)))
        ledger.observe(apps, mapOf(1 to 50), day)
        val policy = ledger.policy(apps, DeviceState(offScreen = true, metered = false)).single()
        assertTrue(policy.block)
        assertEquals(1_000, policy.limit)
        assertEquals(850, policy.offset)
    }

    @Test fun anUpdateKeepsUsageAndANewIdDoesNotInheritItsCounter() {
        val app = limit("a", 1_000)
        val ledger = AppControlLedger()
        ledger.observe(mapOf(app to 1), mapOf(1 to 0), day)
        ledger.observe(mapOf(app to 1), mapOf(1 to 300), day)
        ledger.observe(emptyMap(), mapOf(1 to 300), day, listed = listOf(app))
        assertEquals(300, ledger.used("a"))
        ledger.observe(mapOf(app to 2), mapOf(2 to 7_000), day)
        assertEquals(300, ledger.used("a"))
        ledger.observe(emptyMap(), emptyMap(), day)
        assertTrue(ledger.saved().isEmpty())
    }

    @Test fun policyTextIsWhatTheCoreReads() {
        val rows = listOf(CoreAppPolicy(7, true), CoreAppPolicy(8, false, true, -5, 9))
        assertEquals(
            """{"apps":[{"uid":7,"block":true,"meter":false,"offset":0,"limit":0},{"uid":8,"block":false,"meter":true,"offset":-5,"limit":9}],"watch":true,"watchEpoch":42}""",
            AppControlLedger.encode(rows, watchNodes = true, watchEpoch = 42),
        )
        assertEquals("""{"apps":[],"watch":false,"watchEpoch":0}""", AppControlLedger.encode(emptyList(), false, 0))
    }

    @Test fun savedUsageRejectsText() {
        assertEquals(SavedUsage("2027-03", 5, 80), SavedUsage.decode("2027-03;5;80"))
        listOf(null, 1, "", "a;b;c", "a;-1;0", "a;1;101", "a;1").forEach { assertNull(SavedUsage.decode(it)) }
        assertEquals("2027-03", LimitPeriod.MONTH.key(day))
    }


    @Test fun smallAndUnevenQuotasReachEightyPercentOnlyAtCeiling() {
        for (bytes in 1L..20L) {
            val ledger = AppControlLedger()
            val apps = mapOf(limit("a", bytes) to 1)
            val threshold = (bytes * 4 + 4) / 5
            for (used in 0L..bytes) {
                val alerts = ledger.observe(apps, mapOf(1 to used), day)
                val expected = when {
                    used == bytes -> listOf(100)
                    used == threshold && threshold < bytes -> listOf(80)
                    else -> emptyList()
                }
                assertEquals("limit=$bytes used=$used", expected, alerts.map { it.percent })
            }
        }
    }

    @Test fun restoredUsageSaturatesWithoutDisablingTheLimit() {
        val ledger = AppControlLedger(mapOf("a" to SavedUsage(day.toString(), Long.MAX_VALUE - 1, 100)))
        val apps = mapOf(limit("a", 100) to 1)
        ledger.observe(apps, mapOf(1 to 10L), day)
        ledger.observe(apps, mapOf(1 to 12L), day)
        assertEquals(Long.MAX_VALUE, ledger.used("a"))
        val policy = ledger.policy(apps, awake).single()
        assertEquals(100L, policy.limit)
        assertEquals(Long.MAX_VALUE - 12L, policy.offset)
    }

    @Test fun invalidNegativeCounterCannotReplaceLastGoodBaseline() {
        val ledger = AppControlLedger()
        val apps = mapOf(limit("a", 1000) to 1)
        ledger.observe(apps, mapOf(1 to 100L), day)
        ledger.observe(apps, mapOf(1 to -1L), day)
        ledger.observe(apps, mapOf(1 to 101L), day)
        assertEquals(1L, ledger.used("a"))
    }

    @Test fun unavailableNewUidCannotInheritPriorCounterBeforeObservation() {
        val app = limit("a", 1000)
        val ledger = AppControlLedger()
        ledger.observe(mapOf(app to 1), mapOf(1 to 100L), day)
        ledger.observe(mapOf(app to 1), mapOf(1 to 120L), day)
        val replacement = mapOf(app to 2)
        assertFalse(ledger.ready(replacement))
        assertEquals(CoreAppPolicy(2, false, meter = true), ledger.policy(replacement, awake).single())
        ledger.observe(replacement, mapOf(2 to 400L), day)
        assertTrue(ledger.ready(replacement))
        assertEquals(20L, ledger.used("a"))
    }



    @Test fun policyKeepsFirstStrictestAppWhenRemainingBytesTie() {
        val a = limit("a", 1000)
        val b = limit("b", 1200)
        val ledger = AppControlLedger(mapOf("a" to SavedUsage(day.toString(), 100, 0),
            "b" to SavedUsage(day.toString(), 300, 0)))
        val apps = linkedMapOf(a to 1, b to 1)
        ledger.observe(apps, mapOf(1 to 50L), day)
        assertEquals(1000L, ledger.policy(apps, awake).single().limit)
        assertEquals(50L, ledger.policy(apps, awake).single().offset)
        assertEquals(1200L, ledger.policy(linkedMapOf(b to 1, a to 1), awake).single().limit)
    }

}
