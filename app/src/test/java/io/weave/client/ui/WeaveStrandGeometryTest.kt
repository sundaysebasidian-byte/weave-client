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

    @Test fun failedConnectionDropsTheVisibleTipNotTheUndrawnHalf() {
        val stroke = OneStroke(161)
        val drawn = stroke.visiblePoints(FAILED_REVEAL, writing = true)
        assertEquals(82, drawn)
        for (n in listOf(2, 10, drawn, 122, stroke.count)) {
            stroke.shape(0f, 360f, 100f, 18f, 0.3f, 3f, -0.7f, drawn = n)
            val before = stroke.y.copyOf(n)
            stroke.shape(0f, 360f, 100f, 18f, 0.3f, 3f, -0.7f, sag = 44f, drawn = n)
            assertEquals(44f, stroke.y[n - 1] - before.last(), 0.001f)
            for (i in 0..(0.84f * (n - 1)).toInt()) assertEquals(before[i], stroke.y[i], 0f)
        }
        // Returning to the idle page after failure draws the full width again.
        assertEquals(161, stroke.visiblePoints(0.48f, writing = false))
        stroke.shape(0f, 360f, 100f, 0f, 0.3f, 0f, 0f)
        assertTrue(stroke.y.all { it == 100f })
    }

    @Test fun reusedTaperTracksRevealAndDensityChanges() {
        val stroke = OneStroke(161)
        for (n in listOf(161, 161, 52, 82, 161, 2, 161)) for (scale in listOf(1f, 1f, 2.75f)) {
            val maxWidth = 2.3f * scale
            val minWidth = 0.25f * scale
            stroke.taper(n, maxWidth, minWidth)
            for (i in 0 until n) {
                val fraction = kotlin.math.sqrt(sin(PI.toFloat() * i / (n - 1)).coerceAtLeast(0f))
                assertEquals(minWidth + (maxWidth - minWidth) * fraction, stroke.width[i], 0f)
            }
        }
    }

    @Test fun travellingWavesStaySubPixelCloseToTheOriginalAcrossTheClockWrap() {
        val stroke = OneStroke(161)
        val companion = StrandWave(stroke.count, 1.3f)
        val tau = (2 * PI).toFloat()
        for (t in listOf(0f, 0.008f, 2.7f, 54f, 99.999f)) {
            val phase = -tau * 0.06f * t
            stroke.shape(0f, 1080f, 120f, 0f, 0.3f, 20f, phase)
            for (offset in listOf(0f, 1.7f, 3.1f)) {
                companion.shift(tau * 0.07f * t + offset)
                for (i in 0 until stroke.count) {
                    val u = i.toFloat() / (stroke.count - 1)
                    val oldY = 120f + 20f * sin(tau * u * 0.8f + phase) * sin(PI.toFloat() * u)
                    assertEquals(oldY, stroke.y[i], 0.0002f)
                    val oldSway = sin(tau * (0.07f * t + u * 1.3f) + offset)
                    assertEquals(oldSway, companion.value(i), 0.00001f)
                }
            }
        }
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

    @Test fun resizingAndPartialRevealDoNotReuseThePreviousLoop() {
        val stroke = OneStroke(161)
        for (window in listOf(0.3f, 0.08f, 0f, 0.3f)) {
            for (radius in listOf(20f, 0f, 30f)) {
                stroke.shape(0f, 400f, 100f, radius, window, 0f, 0f)
                for (i in 0 until stroke.count) {
                    val u = i / 160f
                    val q = (u - (0.5f - window / 2f)) / window
                    val angle = if (q > 0f && q < 1f) 2f * PI.toFloat() * q else 0f
                    assertEquals(400f * u + radius * sin(angle), stroke.x[i], 0.0001f)
                    assertEquals(100f - radius * (1f - kotlin.math.cos(angle)) * 0.7f, stroke.y[i], 0.0001f)
                }
            }
        }
        assertEquals(3, stroke.visiblePoints(0f, writing = true))
    }

    @Test fun glintWashesPreserveEveryOriginalFloatBit() {
        var below = 0f
        assertEquals(12, StrandGlintWashes.COUNT)
        for (wash in 0 until 12) {
            val reach = 1f - (wash + 0.5f) / 12
            val light = kotlin.math.cos(PI.toFloat() / 2f * reach).let { it * it }
            val alpha = 1f - (1f - light) / (1f - below)
            assertEquals(reach.toRawBits(), StrandGlintWashes.reach(wash).toRawBits())
            assertEquals(alpha.toRawBits(), StrandGlintWashes.alpha(wash).toRawBits())
            below = light
        }
    }

    @Test fun measuredSegmentSearchMatchesOldScanAcrossWidthsRevealAndCoincidentPoints() {
        val stroke = OneStroke(161)
        var queries = 0
        fun verify(drawn: Int, at: Float) {
            var previous = 0
            while (previous < drawn - 2 && stroke.length[previous + 1] <= at) previous++
            assertEquals("drawn=$drawn length=$at", previous, stroke.segmentAt(at, drawn))
            queries++
        }
        for (width in listOf(320f, 411f, 1080f, 2400f)) {
            for (radius in listOf(0f, 18f, 54f)) {
                for (phase in listOf(0f, 0.7f, 2.1f, 4.0f)) {
                    for (drawn in listOf(2, 25, 82, 161)) {
                        stroke.shape(0f, width, 110f, radius, 0.3f, 5f, phase, drawn = drawn)
                        val total = stroke.measure(drawn)
                        verify(drawn, -1f)
                        verify(drawn, total + 1)
                        for (i in 0 until drawn) {
                            val at = stroke.length[i]
                            verify(drawn, at)
                            if (i + 1 < drawn) verify(drawn, (at + stroke.length[i + 1]) / 2f)
                        }
                    }
                }
            }
        }
        // A degenerate zero-length prefix has repeated boundary values.
        stroke.shape(0f, 0f, 0f, 0f, 0.3f, 0f, 0f)
        for (drawn in listOf(2, 3, 17, 161)) {
            stroke.measure(drawn)
            for (at in listOf(-1f, 0f, 1f)) verify(drawn, at)
        }
        assertTrue(queries > 25_000)
    }
}
