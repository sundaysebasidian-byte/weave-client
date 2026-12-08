package io.weave.client.ui

/** Compare original measurements, never localized glyphs or a mantissa in another unit. */
internal class RollingReadingDirection {
    private var previous = -1L

    fun update(measurement: Long): Boolean {
        val before = previous
        previous = measurement
        return before < 0 || measurement < 0 || measurement >= before
    }
}
