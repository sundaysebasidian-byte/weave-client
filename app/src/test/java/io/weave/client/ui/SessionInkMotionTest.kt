package io.weave.client.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionInkMotionTest {
    @Test fun initialForegroundOrReconnectCountersDoNotFabricateTraffic() {
        val motion = SessionInkMotion()
        assertFalse(motion.observe(100_000, 0))
        assertFalse(motion.observe(100_000, 0))
        assertTrue(motion.observe(100_000, 100))
        motion.advance(0.3f)
        assertTrue(motion.strength > 0f)
        assertFalse(motion.observe(7, 0))
        assertEquals(0f, motion.strength, 0f)
        assertFalse(SessionInkMotion().observe(64_000, 5_000))
    }

    @Test fun oneByteHasASubtleFinitePassAndABurstIsFasterAndStronger() {
        val light = SessionInkMotion()
        val burst = SessionInkMotion()
        light.observe(0, 0)
        burst.observe(0, 0)
        light.observe(1, 0)
        burst.observe(0, 10_000_000)
        assertEquals(0f, light.strength, 0f)
        light.advance(0.33f)
        burst.advance(0.33f)
        assertTrue(burst.progress > light.progress)
        assertTrue(burst.strength > light.strength)
        light.advance(2f)
        burst.advance(2f)
        assertFalse(light.active)
        assertFalse(burst.active)
        assertEquals(0f, light.progress, 0f)
        assertFalse(light.observe(1, 0))
    }

    @Test fun lateFollowUpKeepsCurrentSweepAndThenSettlesRatherThanRepeatingIndefinitely() {
        val motion = SessionInkMotion()
        motion.observe(0, 0)
        motion.observe(1, 0)
        motion.advance(1.0f)
        val before = motion.progress
        assertTrue(motion.observe(1_000_000, 0))
        assertEquals(before, motion.progress, 0f)
        motion.advance(0.5f)
        assertEquals(0f, motion.progress, 0f)
        assertTrue(motion.active)
        motion.advance(2f)
        assertFalse(motion.active)
    }

    @Test fun separateMonotoneCountersDoNotLoseTrafficAtSaturatedTotal() {
        val motion = SessionInkMotion()
        assertFalse(motion.observe(Long.MAX_VALUE, 7))
        assertTrue(motion.observe(Long.MAX_VALUE, 8))
        motion.advance(2f)
        assertFalse(motion.active)
        assertFalse(motion.observe(Long.MAX_VALUE, 8))
        val both = SessionInkMotion()
        both.observe(0, 0)
        assertTrue(both.observe(Long.MAX_VALUE, Long.MAX_VALUE))
        both.advance(0.3f)
        assertTrue(both.strength.isFinite())
    }
}
