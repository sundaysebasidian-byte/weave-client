package io.weave.client.subscription

import java.util.concurrent.TimeUnit
import org.junit.Test
import org.junit.Assert.*

class SourceCadenceTest {
    @Test fun providerHoursApplyOnlyToInheritedSchedulesAndShareOneWakeup() {
        val hour = TimeUnit.HOURS.toMillis(1)
        val updated = 50 * hour
        val inherit = SourceCadence.INHERIT
        assertFalse(inherit.due(updated + hour - 1, updated, 24, 1))
        assertTrue(inherit.due(updated + hour, updated, 24, 1))
        assertFalse(inherit.due(updated + 24 * hour, updated, 6, 48))
        assertTrue(inherit.due(updated + 48 * hour, updated, 6, 48))
        for (invalid in listOf(null, 0, -1, 721)) assertEquals(24, inherit.effective(24, invalid))
        assertEquals(0, inherit.effective(0, 1))
        assertEquals(0, SourceCadence.PAUSED.effective(24, 1))
        assertEquals(6, SourceCadence.SIX.effective(24, 1))
        assertEquals(2, SourceCadence.sharedHours(24, sequenceOf(10, 6, 0, 721)))
        assertEquals(1, SourceCadence.sharedHours(6, sequenceOf(6, 7)))
        assertEquals(7, SourceCadence.sharedHours(24, sequenceOf(7)))
        assertEquals(24, SourceCadence.sharedHours(24, sequenceOf(0)))
        assertEquals(0, SourceCadence.sharedHours(0, sequenceOf(1)))
    }

    @Test fun doesNotReadEncryptedSourcePreferencesAfterReachingMinimum() {
        val never = sequence<SourceCadence> { error("no override can shorten this interval") }
        assertEquals(6, SourceCadence.schedulerHours(6, never))
        assertEquals(2, SourceCadence.schedulerHours(2, never))
        val partial = sequence { yield(SourceCadence.PAUSED); yield(SourceCadence.SIX); error("wasted read") }
        assertEquals(6, SourceCadence.schedulerHours(168, partial))
        assertEquals(24, SourceCadence.schedulerHours(168, sequenceOf(SourceCadence.DAILY)))
    }

    @Test fun disablingAlwaysOverridesAProviderPreference() {
        for (c in SourceCadence.entries) assertFalse(c.due(100, null, 0))
        assertFalse(SourceCadence.PAUSED.due(100, null, 6))
        assertEquals(SourceCadence.PAUSED, SourceCadence.stored("bad"))
        assertEquals(SourceCadence.INHERIT, SourceCadence.stored(null))
    }
    @Test fun anUnknownClockNeverRefreshesAndARollbackRecovers() {
        assertFalse(SourceCadence.WEEKLY.due(0, null, 6))
        assertTrue(SourceCadence.WEEKLY.due(100, 101, 6))
        assertTrue(SourceCadence.INHERIT.due(100, null, 6))
    }
    @Test fun differentSourcesUseIndependentWindows() {
        val updated = TimeUnit.DAYS.toMillis(9)
        val now = updated + TimeUnit.HOURS.toMillis(6) - TimeUnit.MINUTES.toMillis(30)
        assertFalse(SourceCadence.SIX.due(now - 1, updated, 24))
        assertTrue(SourceCadence.SIX.due(now, updated, 24))
        assertFalse(SourceCadence.DAILY.due(now, updated, 24))
        assertFalse(SourceCadence.WEEKLY.due(updated + TimeUnit.DAYS.toMillis(6), updated, 6))
        assertEquals(6, SourceCadence.schedulerHours(24, sequenceOf(SourceCadence.WEEKLY,SourceCadence.SIX)))
        assertEquals(0, SourceCadence.schedulerHours(0, sequenceOf(SourceCadence.SIX)))
    }
    @Test fun scheduleRejectionKeepsSavedChoiceAndRetryDoesNotRewriteIt() {
        var stored = SourceCadence.INHERIT
        val first = submitSourceCadence({ stored = SourceCadence.SIX }) {
            assertEquals(SourceCadence.SIX, stored)
            false
        }
        assertEquals(SourceCadenceSubmission.SCHEDULE_PENDING, first)
        stored = SourceCadence.DAILY // another writer's change before retry
        val retry = submitSourceCadence(null) {
            assertEquals(SourceCadence.DAILY, stored)
            true
        }
        assertEquals(SourceCadenceSubmission.DONE, retry)
    }

    @Test fun savingAndPlatformErrorsRemainDistinctAndCancellationPropagates() {
        assertEquals(SourceCadenceSubmission.SAVE_FAILED, submitSourceCadence({ error("commit") }) {
            throw AssertionError("Must not schedule an unsuccessful save")
        })
        assertEquals(SourceCadenceSubmission.SCHEDULE_PENDING, submitSourceCadence({}) { error("scheduler") })
        assertThrows(java.util.concurrent.CancellationException::class.java) {
            submitSourceCadence({}) { throw java.util.concurrent.CancellationException() }
        }
    }

    @Test fun alertsRemainQuietForUnknownAndStableWithinOneThreshold() {
        fun at(used: Long, total: Long, end: Long?, now: Long) = SubscriptionAlert.evaluate(used,total,end,now).key
        assertNull(at(0,0,null,100))
        assertNull(at(10,100,TimeUnit.DAYS.toMillis(5),100))
        assertEquals(at(90,100,null,100),at(99,100,null,100))
        assertNotEquals(at(90,100,null,100),at(100,100,null,100))
        assertNotEquals(at(10,100,101,100),at(10,100,101,102))
        assertNull(at(0,100,Long.MAX_VALUE,1))
    }
    @Test fun recoveryAndMissingFieldsNeverReplayTheOtherThreshold() {
        var state: String? = "LOW:SOON:9000" // persisted by the previous release
        fun poll(used: Long, total: Long, ends: Long?, now: Long = 1000, posted: Boolean = true): List<String?> {
            val notices = mutableListOf<String?>()
            state = SubscriptionAlert.evaluate(used, total, ends, now).deliver(state) {
                notices.add(it.key); posted
            }
            return notices
        }
        assertEquals(emptyList<String>(), poll(0, 100, 9000))
        assertEquals("OK:SOON:9000", state)
        assertEquals(listOf("LOW:NONE:0"), poll(95, 100, 9000))
        assertEquals(emptyList<String>(), poll(0, 0, null))
        assertEquals("LOW:SOON:9000", state)
        assertEquals(emptyList<String>(), poll(95, 100, 9000))
        assertEquals(listOf("OK:EXPIRED:9000"), poll(0, 0, 9000, now = 9000))
        assertEquals(emptyList<String>(), poll(95, 100, 9000, now = 1000)) // clock rollback
        assertEquals(listOf("EXHAUSTED:NONE:0"), poll(100, 100, null))
        assertEquals(emptyList<String>(), poll(95, 100, null))
        val renewal = TimeUnit.DAYS.toMillis(30)
        assertEquals(emptyList<String>(), poll(95, 100, renewal))
        assertEquals(listOf("OK:SOON:$renewal"), poll(95, 100, renewal, now = renewal - 1))
    }

    @Test fun unsuccessfulPostDoesNotLoseIndependentRecoveryOrSuppressRetry() {
        val alreadyLow = "LOW:NONE:0"
        val expiresSoon = SubscriptionAlert.evaluate(0, 100, 9000, 1000)
        val pending = expiresSoon.deliver(alreadyLow) { assertEquals("OK:SOON:9000", it.key); false }
        assertNull(pending) // quota reset is real even though the separate expiry notice failed
        val lowAgain = SubscriptionAlert.evaluate(95, 100, 9000, 1100)
        val delivered = lowAgain.deliver(pending) { assertEquals("LOW:SOON:9000", it.key); true }
        assertEquals("LOW:SOON:9000", delivered)
        assertEquals(delivered, lowAgain.deliver(delivered) { error("stable retry was replayed") })
    }

    @Test fun aShortRenewalAfterExpiryWarnsOnceEvenWithoutAnInterveningQuietPoll() {
        val expired = "LOW:EXPIRED:1000"
        val renewed = SubscriptionAlert.evaluate(95,100,5000,2000)
        val pending = renewed.deliver(expired) { assertEquals("OK:SOON:5000",it.key); false }
        assertEquals(expired,pending)
        val saved = renewed.deliver(pending) { assertEquals("OK:SOON:5000",it.key); true }
        assertEquals("LOW:SOON:5000",saved)
        assertEquals(saved,renewed.deliver(saved) { error("duplicate warning") })
        // Extending the same not-yet-expired plan by a minute does not spam its warning.
        assertEquals("LOW:SOON:6000",SubscriptionAlert.evaluate(95,100,6000,2000).deliver(saved) { error("duplicate warning") })
    }

    @Test fun quotaUsesActualIntegerBytesEvenAtExtremeValues() {
        assertEquals(QuotaPressure.OK,quotaPressure(89,100))
        assertEquals(QuotaPressure.LOW,quotaPressure(90,100))
        assertEquals(QuotaPressure.UNKNOWN,quotaPressure(10,0))
        assertEquals(QuotaPressure.OK,quotaPressure(9,11))
        assertEquals(QuotaPressure.LOW,quotaPressure(Long.MAX_VALUE-1,Long.MAX_VALUE))
        assertEquals(QuotaPressure.EXHAUSTED,quotaPressure(Long.MAX_VALUE,Long.MAX_VALUE))
    }
}
