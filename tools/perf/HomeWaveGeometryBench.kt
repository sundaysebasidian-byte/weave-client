package io.weave.client.ui

import kotlin.math.sqrt
import kotlin.random.Random

/** Host JVM geometry only. Timings exclude drawing, the Android runtime and display refresh. */
object HomeWaveGeometryBench {
    @Volatile private var sink = 0.0

    @JvmStatic fun main(args: Array<String>) {
        val random = Random(1209)
        val x = FloatArray(1536) { random.nextFloat() * 2160f - 540f }
        val y = FloatArray(x.size) { random.nextFloat() * 4800f - 1200f }
        fun run(cached: Boolean): Double {
            val w = 1080f
            val h = 2400f
            var observed = 0.0
            var lastX = Float.NaN
            var lastY = Float.NaN
            var far = 0f
            repeat(x.size * 150) { frame ->
                val index = frame / 150
                val cx = x[index]
                val cy = y[index]
                if (cached) {
                    if (lastX != cx || lastY != cy) {
                        far = farthestWaveCorner(cx, cy, w, h)
                        lastX = cx; lastY = cy
                    }
                } else {
                    fun d(dx: Float, dy: Float) = sqrt(dx * dx + dy * dy)
                    far = maxOf(d(cx, cy), d(cx-w,cy), d(cx,cy-h), d(cx-w,cy-h))
                }
                observed += (far * ((frame % 150) / 150f)).coerceAtLeast(1f)
            }
            return observed
        }
        check(run(false).toBits() == run(true).toBits())
        val ns = Array(2) { LongArray(15) }
        for (turn in -10 until 15) for (half in 0..1) {
            val mode = (turn + 10 + half) % 2
            val start = System.nanoTime()
            sink = run(mode == 1)
            if (turn >= 0) ns[mode][turn] = System.nanoTime() - start
        }
        val before = ns[0].sorted()[7] / 1e6
        val after = ns[1].sorted()[7] / 1e6
        println("230400 frames; 1536 origins; identical sum")
        println("host geometry only, alternating paired medians: baseline_ms=$before candidate_ms=$after speedup=${before/after}")
    }
}
