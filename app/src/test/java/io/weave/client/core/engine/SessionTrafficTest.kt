package io.weave.client.core.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SessionTrafficTest {
    @Test fun totalsCombineBothCountersWithoutWrapping() {
        assertEquals(0L, sessionTraffic(longArrayOf(0, 0))?.totalBytes)
        assertEquals(42L, sessionTraffic(longArrayOf(12, 30))?.totalBytes)
        assertEquals(Long.MAX_VALUE, sessionTraffic(longArrayOf(Long.MAX_VALUE - 1, 2))?.totalBytes)
    }

    @Test fun shareDoesNotInventProgressForAnEmptySession() {
        assertNull(sessionTraffic(longArrayOf(0, 0))?.downloadShare)
        assertEquals(0f, sessionTraffic(longArrayOf(12, 0))?.downloadShare)
        assertEquals(1f, sessionTraffic(longArrayOf(0, 12))?.downloadShare)
        assertEquals(0.75f, sessionTraffic(longArrayOf(3, 9))?.downloadShare)
        assertEquals(0.5f, sessionTraffic(longArrayOf(Long.MAX_VALUE, Long.MAX_VALUE))?.downloadShare)
    }

    @Test fun missingOrInvalidCountersAreNotReportedAsZero() {
        assertNull(sessionTraffic(longArrayOf(4)))
        assertNull(sessionTraffic(longArrayOf(-1, 0)))
        assertNull(sessionTraffic(longArrayOf(0, -1)))
    }
}
