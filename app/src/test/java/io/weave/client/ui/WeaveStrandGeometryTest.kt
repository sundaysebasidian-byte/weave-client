package io.weave.client.ui

import kotlin.math.PI
import kotlin.math.min
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Test

class WeaveStrandGeometryTest {
    @Test fun emptyOrUnorderedBoundsEmitOnlyTheMove() {
        for ((start, end) in listOf(0f to 0f, 0f to Float.NaN, Float.NaN to 10f)) {
            var calls = 0
            writePairedWeaveStrands(start, end, 4f, 10f, 1f, 1f, 1f, 1f, 0f, 2f, 0f, floatArrayOf()) { first, _, _, _ ->
                check(first && ++calls == 1)
            }
            assertEquals(1, calls)
        }
    }

    @Test fun pairedPathsPreserveBothCoordinatesAndTheShuttleTip() {
        for (width in listOf(173f, 392.5f, 1080f)) for (step in listOf(4f, 10.5f)) {
            val start = -width * 0.03f
            val h = 196f
            val cy = h / 2f
            val amp = min(h * 0.32f, width * 0.2f) * 0.81f
            val tau = (2 * PI).toFloat()
            val k = tau * 2f / width
            val rippleK = tau * 3f / width
            val ripple = amp * 0.12f
            val drop = width * 0.16f
            val grid = fixedStrandWaves(start, start + width * 1.06f, step, k)
            for (reveal in listOf(0f, 0.002f, 0.48f, 0.99999994f, 1f)) for (fr in listOf(0f, 0.3f, 1f)) {
                for (phase in listOf(-23.71f, 0f, 4.3f)) {
                    val end = start + width * 1.06f * reveal
                    fun single(x: Float, sign: Float): Float {
                        var v = cy + sign * amp * sin(k * x) + ripple * sin(rippleK * x + phase)
                        if (fr > 0f) {
                            val d = ((x - (end - drop)) / drop).coerceIn(0f, 1f)
                            v += fr * h * 0.22f * d * d
                        }
                        return v
                    }
                    var nextX = start
                    var finished = false
                    val tipY = writePairedWeaveStrands(start, end, step, cy, amp, k,
                        ripple, rippleK, phase, drop, fr * h * 0.22f, grid) { first, x, a, b ->
                        check(!finished)
                        assertEquals(nextX.toRawBits(), x.toRawBits())
                        assertEquals(x == start, first)
                        assertEquals(single(x, -1f).toRawBits(), a.toRawBits())
                        assertEquals(single(x, 1f).toRawBits(), b.toRawBits())
                        finished = x == end
                        nextX = min(x + step, end)
                    }
                    check(finished)
                    assertEquals(single(end, -1f).toRawBits(), tipY.toRawBits())
                }
            }
        }
    }
    @Test fun wrappingPreservesAllDrawnWavesAndLongSessionsKeepMoving() {
        for (speed in listOf(0.05f, 0.09f, 0.15f, 0.42f)) {
            val from = 99.999f
            val delta = 1f / 120f
            val to = advanceWeaveClock(from, delta)
            check(to > 0f && to < delta)
            val tau = (2 * PI).toFloat()
            for (phase in listOf(0f, 0.7f, 2.1f, 4f)) {
                assertEquals(sin(phase - tau * speed * (from + delta)), sin(phase - tau * speed * to), 0.00005f)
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
