package io.weave.client.ui

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WeaveStrandGeometryTest {
    @Test fun aStraightThreadRunsEdgeToEdgeAndRests() {
        val stroke = OneStroke(161)
        stroke.shape(x0 = 10f, x1 = 390f, base = 100f, radius = 0f, window = 0.3f, drift = 0f, driftPhase = 1.3f)
        assertEquals(10f, stroke.x.first(), 0f)
        assertEquals(390f, stroke.x.last(), 0.001f)
        for (i in 1 until stroke.count) {
            assertTrue(stroke.x[i] > stroke.x[i - 1])
            assertEquals(100f, stroke.y[i], 0f)
        }
    }

    @Test fun theLoopRisesAboveTheThreadAndCrossesOnTheCentreLine() {
        for (width in listOf(320f, 411f, 1080f)) for (fill in listOf(0.4f, 0.5f, 0.62f)) {
            val stroke = OneStroke(401)
            val x0 = width * 0.06f
            val x1 = width * 0.94f
            val window = 0.3f
            val radius = (x1 - x0) * window * fill
            stroke.shape(x0, x1, base = 200f, radius = radius, window = window, drift = 0f, driftPhase = 0f)
            // Nothing dips below the thread; the top of the loop is 1.4 radii above it.
            assertTrue(stroke.y.all { it <= 200f + 0.001f })
            assertEquals(200f - radius * 1.4f, stroke.y.min(), radius * 0.01f)
            val span = (x1 - x0) * window
            val q = OneStroke.crossing(span, radius) ?: error("no crossing for $width/$radius")
            val lead = 0.5f - window / 2f
            fun at(u: Float): Pair<Float, Float> {
                val phi = 2 * PI.toFloat() * ((u - lead) / window)
                val x = x0 + (x1 - x0) * u + radius * sin(phi)
                val y = 200f - radius * (1f - kotlin.math.cos(phi)) * 0.7f
                return x to y
            }
            val (ax, ay) = at(lead + window * q)
            val (bx, by) = at(lead + window * (1f - q))
            assertTrue("passes should meet at $width/$radius", hypot(ax - bx, ay - by) < 0.05f)
            assertEquals((x0 + x1) / 2f, ax, 0.05f)
        }
    }

    @Test fun aLoopTooSmallToCrossHasNoCrossing() {
        assertNull(OneStroke.crossing(span = 100f, radius = 0f))
        assertNull(OneStroke.crossing(span = 100f, radius = 100f / (2 * PI.toFloat()) * 0.99f))
        assertNull(OneStroke.crossing(span = 0f, radius = 10f))
    }

    @Test fun theTaperIsFineAtBothEndsAndFullInTheMiddle() {
        val stroke = OneStroke(81)
        stroke.taper(81, maxWidth = 3f, minWidth = 0.3f)
        assertEquals(0.3f, stroke.width[0], 0.0001f)
        assertEquals(0.3f, stroke.width[80], 0.01f)
        assertEquals(3f, stroke.width[40], 0.0001f)
        // A partly written stroke tapers to a point at its leading tip.
        stroke.taper(20, maxWidth = 3f, minWidth = 0.3f)
        assertEquals(0.3f, stroke.width[19], 0.01f)
    }

    @Test fun lengthAccumulatesAlongTheDrawnPart() {
        val stroke = OneStroke(5)
        stroke.shape(0f, 40f, 0f, 0f, 0.3f, 0f, 0f)
        assertEquals(40f, stroke.measure(5), 0.0001f)
        assertEquals(20f, stroke.measure(3), 0.0001f)
    }

    @Test fun aFailedAttemptDropsOnlyTheEnd() {
        val stroke = OneStroke(101)
        stroke.shape(0f, 100f, 50f, 0f, 0.3f, 0f, 0f, sag = 20f)
        assertEquals(50f, stroke.y[80], 0f)
        assertEquals(70f, stroke.y[100], 0.0001f)
        assertTrue(stroke.y[95] in 50f..70f)
    }

    @Test fun wrappingPreservesEveryMotionAndLongSessionsKeepMoving() {
        for (hz in listOf(0.06f, 0.07f, 0.1f, 0.08f)) {
            val from = 99.999f
            val delta = 1f / 120f
            val to = advanceWeaveClock(from, delta)
            check(to > 0f && to < delta)
            val tau = (2 * PI).toFloat()
            for (phase in listOf(0f, 0.7f, 2.1f, 4f)) {
                assertTrue(abs(sin(phase - tau * hz * (from + delta)) - sin(phase - tau * hz * to)) < 0.0001f)
            }
        }
        var elapsed = 0f
        repeat(1_000_000) {
            val next = advanceWeaveClock(elapsed, 0.35f / 120f)
            check(next != elapsed && next >= 0f && next < 100f)
            elapsed = next
        }
    }
}
