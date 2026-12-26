package io.weave.client.ui

import androidx.compose.ui.text.style.TextDirection
import io.weave.client.core.diagnostics.FailureReason
import io.weave.client.core.quality.ProbeHistory
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.cos
import kotlin.math.sin

class MeasurementPlotsTest {
    @Test fun arcsAndTouchSlopMirrorAroundTheVerticalAxis() {
        for (index in 0 until 5) {
            val angle = Math.toRadians(index * 72.0 + 36)
            for (radius in listOf(76f, 100f, 124f)) {
                val dx = sin(angle).toFloat() * radius
                val dy = -cos(angle).toFloat() * radius
                assertEquals(index, evidenceAt(dx, dy, 100f, 24.01f, false))
                assertEquals(index, evidenceAt(-dx, dy, 100f, 24.01f, true))
            }
        }
        assertNull(evidenceAt(0f, 0f, 100f, 24f, false))
        assertNull(evidenceAt(Float.MAX_VALUE, Float.MAX_VALUE, 100f, 24f, false))
        assertNull(evidenceAt(0f, 125f, 100f, 24f, true))
    }

    @Test fun prioritizeRealExposureOverReviewsAndErrorsAndIgnoreUntestedAreas() {
        assertNull(preferredEvidence(emptyList()))
        assertNull(preferredEvidence(List(5) { EvidenceTone.QUIET }))
        assertEquals(0, preferredEvidence(List(5) { EvidenceTone.FAILED }))
        assertEquals(1, preferredEvidence(listOf(EvidenceTone.OBSERVED, EvidenceTone.UNKNOWN)))
        assertEquals(2, preferredEvidence(listOf(EvidenceTone.FAILED, EvidenceTone.ATTENTION, EvidenceTone.EXPOSURE)))
    }

    @Test fun timeWindowsLeaveGapsAndDoNotTreatFailuresAsZeroLatency() {
        val today = Long.MAX_VALUE
        val sample = ProbeHistory.Daily(today, 1, 1, 2, Int.MAX_VALUE)
        assertTrue(probeDays(emptyList(), today, false).isEmpty())
        assertTrue(probeDays(listOf(sample.copy(attempts = 0)), today, false).isEmpty())
        assertTrue(probeDays(listOf(sample.copy(day = today - 30)), today, false).isEmpty())
        val week = probeDays(listOf(sample), today, false)
        assertEquals(7, week.size)
        assertEquals(Int.MAX_VALUE, week.last().median)
        assertEquals(0.5, week.last().rate!!, 0.0)
        assertTrue(week.dropLast(1).all { it.rate == null && it.median == null })
        val failures = listOf(0L, 7L, 29L).map { sample.copy(day = today - it, successes = 0, median = null) }
        val month = probeDays(failures, today, false)
        val rtl = probeDays(failures, today, true)
        assertEquals(30, month.size)
        assertEquals(3, month.count { it.rate == 0.0 })
        assertTrue(month.all { it.median == null })
        month.indices.forEach { assertEquals(1f - month[it].x, rtl[it].x, 0f) }
    }

    @Test fun noEmptyMetersAndFiniteResultsAtExtremes() {
        assertNull(meterFraction(null, 500.0))
        assertNull(meterFraction(0.0, 0.0))
        assertNull(meterFraction(Double.NaN, Double.MAX_VALUE))
        assertEquals(1f, meterFraction(Double.MAX_VALUE, Double.MAX_VALUE))
        assertEquals(0.5f, meterFraction(750.0, 1500.0))
        assertEquals("88.4", compactReading(88.4, 2))
        assertEquals("10", compactReading(10.0, 1))
        assertEquals("100", compactReading(100.0, 0))
        assertTrue(compactReading(Double.MAX_VALUE, 1).length < 16)
        assertEquals(WeaveStatusTone.CAUTION, measureFailureTone(FailureReason.REJECTED))
        assertEquals(WeaveStatusTone.CAUTION, measureFailureTone(FailureReason.CONTROL))
        assertEquals(WeaveStatusTone.CRITICAL, measureFailureTone(FailureReason.TIMEOUT))
    }

    @Test fun expirationDoesNotOverflowOrMakeFutureCertificatesLookValid() {
        assertNull(validity(1, 1, 1))
        assertNull(validity(2, 1, 1))
        assertEquals(0.5f, validity(Long.MIN_VALUE, Long.MAX_VALUE, 0)!!.fraction, 0f)
        assertEquals(WeaveStatusTone.CRITICAL, validity(1, 3, 0)!!.tone)
        assertEquals(WeaveStatusTone.CAUTION, validity(1, 3, 2)!!.tone)
        val expired = validity(1, 3, Long.MAX_VALUE)!!
        assertEquals(0f, expired.fraction, 0f)
        assertEquals(WeaveStatusTone.CRITICAL, expired.tone)
        assertEquals(14L, validity(0, 14L * 86_400_000, 0)!!.days)
    }

    @Test fun arabicUiKeepsMeasuredUnitsAfterNumbersAndStatusInItsOwnDirection() {
        for (value in listOf("48 ms", "3.7 KB", "1 min 30 s", "12 Mbps")) {
            assertEquals(TextDirection.Ltr, readingDirection(value))
        }
        assertEquals(TextDirection.Content, readingDirection("لم يتم الاختبار"))
        assertEquals(TextDirection.Content, readingDirection("3 أيام"))
    }

    @Test fun limitsUseTheSameWarningThresholdAsNotifications() {
        assertNull(limitMeter(0, 0))
        assertNull(limitMeter(null, 10))
        assertNull(limitMeter(-1, 10))
        assertEquals(WeaveStatusTone.POSITIVE, limitMeter(79, 100)!!.tone)
        assertEquals(WeaveStatusTone.CAUTION, limitMeter(80, 100)!!.tone)
        assertEquals(WeaveStatusTone.CAUTION, limitMeter(Long.MAX_VALUE - 1, Long.MAX_VALUE)!!.tone)
        assertEquals(WeaveStatusTone.CRITICAL, limitMeter(100, 100)!!.tone)
        assertEquals(1f, limitMeter(Long.MAX_VALUE, 1)!!.fraction, 0f)
    }
}
