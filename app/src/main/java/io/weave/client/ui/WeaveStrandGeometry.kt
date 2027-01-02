package io.weave.client.ui

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

private const val TAU_F = (2 * PI).toFloat()

/** Fixed sample positions; one sine/cosine pair per phase shift rather than one sine per point. */
internal class StrandWave(count: Int, turns: Float) {
    private val sine = FloatArray(count)
    private val cosine = FloatArray(count)
    private var phaseSin = 0f
    private var phaseCos = 1f

    init {
        // Step a unit vector by a fixed angle, using doubles to avoid accumulating float error.
        val step = TAU_F.toDouble() * turns / (count - 1)
        val s = sin(step)
        val c = cos(step)
        var x = 1.0
        var y = 0.0
        for (i in 0 until count) {
            sine[i] = y.toFloat()
            cosine[i] = x.toFloat()
            val nextX = x * c - y * s
            y = x * s + y * c
            x = nextX
        }
    }

    fun shift(phase: Float) {
        phaseSin = sin(phase)
        phaseCos = cos(phase)
    }

    fun value(i: Int): Float = sine[i] * phaseCos + cosine[i] * phaseSin
}

internal const val FAILED_REVEAL = 0.48f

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

    private val wave = StrandWave(count, 0.8f)
    private val envelope = FloatArray(count) { sin(PI.toFloat() * (it.toFloat() / (count - 1))) }
    // Window changes only on resize. Keep the unit loop independent of the breathing radius.
    private val loopX = FloatArray(count)
    private val loopY = FloatArray(count)
    private var loopWindow = Float.NaN

    private fun prepareLoop(window: Float) {
        if (window == loopWindow) return
        loopWindow = window
        val lead = 0.5f - window / 2f
        for (i in 0 until count) {
            val q = (i.toFloat() / (count - 1) - lead) / window
            val phi = if (q > 0f && q < 1f) TAU_F * q else 0f
            loopX[i] = sin(phi)
            loopY[i] = 1f - cos(phi)
        }
    }

    private var tapered = 0
    private var fullWidth = 0f
    private var tipWidth = 0f

    fun visiblePoints(reveal: Float, writing: Boolean): Int =
        if (writing) (count * minOf(1f, 0.02f + reveal * 1.02f)).roundToInt().coerceIn(2, count) else count

    /**
     * Places the visible prefix. [radius] is the loop's size (0 for a straight thread), [drift] the idle
     * swell and [driftPhase] its travel, [sag] how far the end of a failed attempt drops over the
     * last [sagSpan] of the visible part, not of the unpainted line.
     */
    fun shape(
        x0: Float, x1: Float, base: Float, radius: Float, window: Float,
        drift: Float, driftPhase: Float, sag: Float = 0f, sagSpan: Float = 0.16f, drawn: Int = count,
    ) {
        val last = count - 1
        if (radius > 0f) prepareLoop(window)
        wave.shift(driftPhase)
        for (i in 0 until drawn) {
            val u = i.toFloat() / last
            var px = x0 + (x1 - x0) * u
            var py = base + drift * wave.value(i) * envelope[i]
            if (radius > 0f) {
                px += radius * loopX[i]
                py -= radius * loopY[i] * 0.7f
            }
            if (sag > 0f) {
                val visible = i.toFloat() / (drawn - 1)
                val d = ((visible - (1f - sagSpan)) / sagSpan).coerceIn(0f, 1f)
                py += sag * d * d
            }
            x[i] = px
            y[i] = py
        }
    }

    /** A calligraphic taper over the first [drawn] points: fine at both ends, full in the middle. */
    fun taper(drawn: Int, maxWidth: Float, minWidth: Float) {
        // The phase moves at display refresh rate; stroke widths only change during reveal or resize.
        if (drawn == tapered && maxWidth == fullWidth && minWidth == tipWidth) return
        tapered = drawn
        fullWidth = maxWidth
        tipWidth = minWidth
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

    /** First segment for the measured prefix, including repeated zero-length points.
     * Equivalent to advancing while length[i+1] <= along, capped at drawn-2.
     */
    fun segmentAt(along: Float, drawn: Int): Int {
        var low = 0
        var high = drawn - 2
        while (low < high) {
            val middle = (low + high) ushr 1
            if (length[middle + 1] <= along) low = middle + 1 else high = middle
        }
        return low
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

/** The original twelve nested glint washes are independent of time and geometry.
 * Compute the exact Float expressions once; do not retune their colour or width.
 */
internal object StrandGlintWashes {
    const val COUNT = 12
    private val reaches = FloatArray(COUNT)
    private val alphas = FloatArray(COUNT)
    init {
        var below = 0f
        for (wash in 0 until COUNT) {
            val reach = 1f - (wash + 0.5f) / COUNT
            val light = cos(PI.toFloat() / 2f * reach).let { it * it }
            reaches[wash] = reach
            alphas[wash] = 1f - (1f - light) / (1f - below)
            below = light
        }
    }
    fun reach(index: Int): Float = reaches[index]
    fun alpha(index: Int): Float = alphas[index]
}
