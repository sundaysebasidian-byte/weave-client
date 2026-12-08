package io.weave.client.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RollingReadingDirectionTest {
    @Test fun unitRolloverDoesNotReverseTheRoll() {
        val dir = RollingReadingDirection()
        assertTrue(dir.update(1023 * 1024L)) // 1023 KB/s
        assertTrue(dir.update(1024 * 1024L)) // 1.0 MB/s
        assertFalse(dir.update(1023 * 1024L))
    }
    @Test fun aMissingSampleDoesNotInferADirectionAndLargeCountsStayExact() {
        val dir = RollingReadingDirection()
        assertTrue(dir.update(Long.MAX_VALUE))
        assertFalse(dir.update(Long.MAX_VALUE - 1))
        assertTrue(dir.update(-1))
        assertTrue(dir.update(17))
        assertFalse(dir.update(3))
        assertTrue(dir.update(3))
    }
}
