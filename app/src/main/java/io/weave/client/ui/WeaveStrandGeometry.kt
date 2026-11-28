package io.weave.client.ui

import kotlin.math.min
import kotlin.math.sin

/** Both strands share the same ripple and sag. Emit both heights from one sample. */
internal inline fun writePairedWeaveStrands(
    start: Float, end: Float, step: Float, cy: Float, amp: Float, k: Float,
    ripple: Float, rippleK: Float, phase: Float, drop: Float, frayHeight: Float,
    point: (first: Boolean, x: Float, a: Float, b: Float) -> Unit,
): Float {
    var x = start
    var first = true
    while (true) {
        val wave = amp * sin(k * x)
        val offset = ripple * sin(rippleK * x + phase)
        var a = (cy - wave) + offset
        var b = (cy + wave) + offset
        if (frayHeight > 0f) {
            val d = ((x - (end - drop)) / drop).coerceIn(0f, 1f)
            val sag = frayHeight * d * d
            a += sag
            b += sag
        }
        point(first, x, a, b)
        if (!(x < end)) return a
        first = false
        x = min(x + step, end)
    }
}
