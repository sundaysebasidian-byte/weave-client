package io.weave.client.ui

import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VisibleRingShareTest {
    @Test
    fun `steady traffic does not restart the outline on every sample`() {
        var down = 500_000_000L
        var up = 20_000_000L
        val targets = List(300) {
            down += 5_000_000L + it * 1_000L
            up += 200_000L
            visibleRingShare(down.toFloat() / (down + up))
        }
        assertTrue(targets.zipWithNext().count { (a, b) -> a != b } <= 2)
    }

    @Test
    fun `the drawn share stays within half a step and keeps its ends`() {
        for (i in 0..10_000) assertTrue(abs(visibleRingShare(i / 10_000f) - i / 10_000f) <= 0.00051f)
        assertEquals(0f, visibleRingShare(null))
        assertEquals(0f, visibleRingShare(0f))
        assertEquals(1f, visibleRingShare(1f))
    }
}
