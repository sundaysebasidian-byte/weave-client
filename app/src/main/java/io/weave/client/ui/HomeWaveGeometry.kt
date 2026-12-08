package io.weave.client.ui

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt

/** Choose the farthest x and y separately; their corner is also farthest in Euclidean distance.
 * The source can be outside the overlay while the page is scrolling.
 */
internal fun farthestWaveCorner(x: Float, y: Float, width: Float, height: Float): Float {
    val dx = max(abs(x), abs(width - x))
    val dy = max(abs(y), abs(height - y))
    return sqrt(dx * dx + dy * dy)
}
