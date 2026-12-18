package io.weave.client.ui

import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/** Select only the backing; never recolor or flatten the package manager's artwork. */
internal object RouteIconLegibility {
    const val LIGHT_MATTE = 0xFFF1F3F5.toInt()
    const val DARK_MATTE = 0xFF24282D.toInt()
    private val linear = DoubleArray(256) { index ->
        val channel = index / 255.0
        if (channel <= 0.04045) channel / 12.92 else ((channel + 0.055) / 1.055).pow(2.4)
    }
    private val lightLuma = luminance(LIGHT_MATTE)
    private val darkLuma = luminance(DARK_MATTE)

    enum class Matte { MISSING, THEME, LIGHT, DARK }

    class Samples {
        private var visibleWeight = 0
        private var opaque = 0
        private var count = 0
        private var lightScore = 0.0
        private var darkScore = 0.0

        fun add(argb: Int) {
            count++
            val alpha = argb ushr 24
            if (alpha >= 248) opaque++
            if (alpha < 16) return
            visibleWeight += alpha
            lightScore += alpha * min(4.5, contrast(luminance(blend(argb, LIGHT_MATTE, alpha)), lightLuma))
            darkScore += alpha * min(4.5, contrast(luminance(blend(argb, DARK_MATTE, alpha)), darkLuma))
        }

        fun matte(): Matte = when {
            visibleWeight == 0 -> Matte.MISSING
            // A full-bleed icon already owns its background, and a balanced cutout can follow the theme.
            opaque * 100 >= count * 94 -> Matte.THEME
            lightScore - darkScore > visibleWeight * 0.30 -> Matte.LIGHT
            darkScore - lightScore > visibleWeight * 0.30 -> Matte.DARK
            else -> Matte.THEME
        }
    }

    fun contrast(a: Double, b: Double) = (max(a, b) + 0.05) / (min(a, b) + 0.05)

    private fun luminance(rgb: Int): Double =
        0.2126 * linear[(rgb ushr 16) and 255] + 0.7152 * linear[(rgb ushr 8) and 255] + 0.0722 * linear[rgb and 255]

    private fun blend(pixel: Int, matte: Int, alpha: Int): Int {
        fun channel(shift: Int): Int {
            val foreground = (pixel ushr shift) and 255
            val background = (matte ushr shift) and 255
            return (foreground * alpha + background * (255 - alpha) + 127) / 255
        }
        return (channel(16) shl 16) or (channel(8) shl 8) or channel(0)
    }
}
