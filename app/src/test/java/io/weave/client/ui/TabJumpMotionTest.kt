package io.weave.client.ui

import kotlinx.coroutines.Job
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TabJumpMotionTest {
    @Test
    fun `neighbouring tabs slide and farther tabs jump directly`() {
        assertTrue(TabJumpPolicy.slides(0f, 1))
        assertTrue(TabJumpPolicy.slides(2f, 1))
        assertTrue(TabJumpPolicy.slides(1.4f, 2))
        assertFalse(TabJumpPolicy.slides(0f, 2))
        assertFalse(TabJumpPolicy.slides(3f, 0))
        assertFalse(TabJumpPolicy.slides(0.2f, 3))
    }

    @Test
    fun `a jump hides the arriving page until it fades in and restores it afterwards`() {
        val motion = TabJumpMotion()
        val token = motion.begin(from = 0f, to = 2)
        assertTrue(motion.active)
        assertEquals(0f, motion.arrival)
        assertEquals(1f, motion.direction)
        assertEquals(0f, motion.pill)

        motion.end(token)
        assertFalse(motion.active)
        assertEquals(1f, motion.arrival)
        assertEquals(0f, motion.direction)
        assertNull(motion.pill)
    }

    @Test
    fun `a superseded jump finishing late cannot reset the newer jump`() {
        val motion = TabJumpMotion()
        val first = motion.begin(from = 0f, to = 3)
        val second = motion.begin(from = 3f, to = 0)

        motion.end(first)
        assertTrue(motion.active)
        assertEquals(-1f, motion.direction)

        motion.end(second)
        assertFalse(motion.active)
    }

    @Test
    fun `only the latest tap keeps running`() {
        val navigation = TabNavigationJob()
        val first = Job()
        navigation.replace(first)
        assertTrue(navigation.running)

        val second = Job()
        navigation.replace(second)
        assertTrue(first.isCancelled)
        assertFalse(second.isCancelled)

        navigation.cancel()
        assertTrue(second.isCancelled)
        assertFalse(navigation.running)
    }
}
