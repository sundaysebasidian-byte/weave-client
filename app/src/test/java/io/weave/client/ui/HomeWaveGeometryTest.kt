package io.weave.client.ui

import kotlin.math.sqrt
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Test

class HomeWaveGeometryTest {
    @Test fun distanceMatchesAllFourCornersInsideAndOutsideTheViewport() {
        val random = Random(1209)
        repeat(20000) {
            val w = random.nextInt(4097).toFloat()
            val h = random.nextInt(8193).toFloat()
            val x = (random.nextFloat() * 4f - 1.5f) * w
            val y = (random.nextFloat() * 4f - 1.5f) * h
            fun distance(cx: Float, cy: Float): Float {
                val dx = x - cx
                val dy = y - cy
                return sqrt(dx * dx + dy * dy)
            }
            val expected = maxOf(distance(0f, 0f), distance(0f, h), distance(w, 0f), distance(w, h))
            assertEquals(expected.toRawBits(), farthestWaveCorner(x, y, w, h).toRawBits())
        }
    }
}
