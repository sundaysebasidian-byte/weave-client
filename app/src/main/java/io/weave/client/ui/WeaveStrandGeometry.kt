package io.weave.client.ui

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

private const val TAU_F = (2 * PI).toFloat()

/**
 * The home screen's one stroke: a thread drawn across the page that, once connected, ties a single
 * loop at its middle. Points are written into arrays that live as long as the drawing surface, so
 * a frame never allocates.
 *
 * The loop is a prolate cycloid over the middle [window] of the line. Because it is symmetric, its
 * self-crossing always sits on the centre line; [crossing] finds where along the loop that is.
 */
internal class OneStroke(val count: Int) {
    val x = FloatArray(count)
    val y = FloatArray(count)
    val width = FloatArray(count)
    /** Path length from the first point, filled by [measure]. */
    val length = FloatArray(count)

    /**
     * Places every point. [radius] is the loop's size (0 for a straight thread), [drift] the idle
     * swell and [driftPhase] its travel, [sag] how far the end of a failed attempt drops over the
     * last [sagSpan] of the line.
     */
    fun shape(
        x0: Float, x1: Float, base: Float, radius: Float, window: Float,
        drift: Float, driftPhase: Float, sag: Float = 0f, sagSpan: Float = 0.16f,
    ) {
        val last = count - 1
        val lead = 0.5f - window / 2f
        for (i in 0..last) {
            val u = i.toFloat() / last
            var px = x0 + (x1 - x0) * u
            var py = base + drift * sin(TAU_F * u * 0.8f + driftPhase) * sin(PI.toFloat() * u)
            val q = (u - lead) / window
            if (radius > 0f && q > 0f && q < 1f) {
                val phi = TAU_F * q
                px += radius * sin(phi)
                py -= radius * (1f - cos(phi)) * 0.7f
            }
            if (sag > 0f) {
                val d = ((u - (1f - sagSpan)) / sagSpan).coerceIn(0f, 1f)
                py += sag * d * d
            }
            x[i] = px
            y[i] = py
        }
    }

    /** A calligraphic taper over the first [drawn] points: fine at both ends, full in the middle. */
    fun taper(drawn: Int, maxWidth: Float, minWidth: Float) {
        val last = (drawn - 1).coerceAtLeast(1)
        for (i in 0 until drawn) {
            width[i] = minWidth + (maxWidth - minWidth) * sqrt(sin(PI.toFloat() * i / last).coerceAtLeast(0f))
        }
    }

    /** Fills [length] for the first [drawn] points and returns the total. */
    fun measure(drawn: Int): Float {
        length[0] = 0f
        for (i in 1 until drawn) {
            val dx = x[i] - x[i - 1]
            val dy = y[i] - y[i - 1]
            length[i] = length[i - 1] + sqrt(dx * dx + dy * dy)
        }
        return length[drawn - 1]
    }

    companion object {
        /**
         * Where the loop crosses itself, as a fraction of the loop window for the first pass; the
         * second pass is at 1 minus it. Null when the loop is too small to cross.
         */
        fun crossing(span: Float, radius: Float): Float? {
            // The two passes meet where 2·span·q + 2·radius·sin(2πq) = span, for q in (0, ½).
            if (span <= 0f || radius * TAU_F <= span * 1.0001f) return null
            fun f(q: Float) = 2f * span * q + 2f * radius * sin(TAU_F * q) - span
            var lo = 0f
            var hi = 0.4999f
            if (f(hi) <= 0f) return null
            repeat(28) {
                val mid = (lo + hi) / 2f
                if (f(mid) < 0f) lo = mid else hi = mid
            }
            return (lo + hi) / 2f
        }
    }
}

/** 100 seconds contains whole cycles of every motion on the home screen (.06, .07, .1 and .08 Hz).
 * Keep the Float phase small so a 120 Hz delta doesn't round to zero on long-lived dashboards.
 * Frame steps here are capped to <1s, so only a single wrap is possible.
 */
internal fun advanceWeaveClock(current: Float, delta: Float): Float {
    val next = current + delta
    return if (next >= 100f) next - 100f else next
}
