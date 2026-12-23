package io.weave.client.subscription

import android.app.job.JobInfo
import android.app.job.JobScheduler
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SubscriptionScheduleTest {
    @Test fun rejectedScheduleIsNotReportedAsAcceptedOrRepeated() {
        var calls = 0
        val accepted = synchronizeSubscriptionSchedule(6, true, null, null, { error("Unexpected cancel") }) { millis, network ->
            calls++
            assertEquals(21_600_000L, millis)
            assertEquals(JobInfo.NETWORK_TYPE_UNMETERED, network)
            JobScheduler.RESULT_FAILURE
        }
        assertFalse(accepted)
        assertEquals(1, calls)
    }

    @Test fun changedConstraintSchedulesAndMatchingJobIsLeftAlone() {
        var calls = 0
        assertTrue(synchronizeSubscriptionSchedule(6, true, 21_600_000L, JobInfo.NETWORK_TYPE_ANY, {}) { _, network ->
            calls++
            assertEquals(JobInfo.NETWORK_TYPE_UNMETERED, network)
            JobScheduler.RESULT_SUCCESS
        })
        assertTrue(synchronizeSubscriptionSchedule(6, true, 21_600_000L, JobInfo.NETWORK_TYPE_UNMETERED, {}) { _, _ ->
            error("Unchanged jobs must not be rescheduled")
        })
        assertEquals(1, calls)
    }

    @Test fun disablingCancelsOnlyAnExistingJob() {
        var cancelled = 0
        for (pending in listOf(null, 21_600_000L)) {
            assertTrue(synchronizeSubscriptionSchedule(0, false, pending, JobInfo.NETWORK_TYPE_ANY, { cancelled++ }) { _, _ ->
                error("Disabled refresh must not schedule")
            })
        }
        assertEquals(1, cancelled)
    }

    @Test fun failedUpdatesAreRetriedAFewTimesAndNeverLaterThanTheNextRegularOne() {
        val minutes = (0..4).map { SubscriptionRetryPolicy.delayMillis(it, 24)?.div(60_000) }
        assertEquals(listOf(10L, 30L, 90L, null, null), minutes)
        assertEquals(null, SubscriptionRetryPolicy.delayMillis(0, 0))
        assertEquals(null, SubscriptionRetryPolicy.delayMillis(2, 1))
    }
}
