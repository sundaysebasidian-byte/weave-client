package io.weave.client.ui

import kotlin.math.min
import kotlin.math.sin

/** Grid positions are accumulated in Float just as the renderer does, not reconstructed as i * step. */
internal fun fixedStrandWaves(start: Float, end: Float, step: Float, k: Float): FloatArray {
    var x = start
    var count = 0
    while (x < end) {
        count++
        x += step
    }
    x = start
    return FloatArray(count) {
        sin(k * x).also { x += step }
    }
}

/** Both strands share the same ripple and sag. Emit both heights from one sample. */
internal inline fun writePairedWeaveStrands(
    start: Float, end: Float, step: Float, cy: Float, amp: Float, k: Float,
    ripple: Float, rippleK: Float, phase: Float, drop: Float, frayHeight: Float,
    regularWaves: FloatArray,
    point: (first: Boolean, x: Float, a: Float, b: Float) -> Unit,
): Float {
    var x = start
    var i = 0
    while (true) {
        // The reveal can end between grid points. Always evaluate that exact endpoint.
        val wave = amp * (if (x < end) regularWaves[i] else sin(k * x))
        val offset = ripple * sin(rippleK * x + phase)
        var a = (cy - wave) + offset
        var b = (cy + wave) + offset
        if (frayHeight > 0f) {
            val d = ((x - (end - drop)) / drop).coerceIn(0f, 1f)
            val sag = frayHeight * d * d
            a += sag
            b += sag
        }
        point(i == 0, x, a, b)
        if (!(x < end)) return a
        i++
        x = min(x + step, end)
    }
}
