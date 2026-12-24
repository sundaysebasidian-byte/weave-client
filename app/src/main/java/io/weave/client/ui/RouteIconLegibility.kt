package io.weave.client.ui

import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/** Select only the backing; never recolor or flatten the package manager's artwork. */
internal object RouteIconLegibility {
    const val LIGHT_MATTE = 0xFFF1F3F5.toInt()
    const val DARK_MATTE = 0xFF24282D.toInt()
    const val MID_MATTE = 0xFF767676.toInt()
    private val linear = DoubleArray(256) { index ->
        val channel = index / 255.0
        if (channel <= 0.04045) channel / 12.92 else ((channel + 0.055) / 1.055).pow(2.4)
    }
    private val lightLuma = luminance(LIGHT_MATTE)
    private val darkLuma = luminance(DARK_MATTE)

    private val midLuma = luminance(MID_MATTE)

    enum class Matte { MISSING, PLATE, THEME, LIGHT, DARK, MID }

    class Samples {
        private var visibleWeight = 0
        private var visibleSamples = 0
        private var opaque = 0
        private var count = 0
        private var lightScore = 0.0
        private var darkScore = 0.0
        private var lightReadable = 0
        private var darkReadable = 0
        private var midReadable = 0

        fun add(argb: Int) {
            count++
            val alpha = argb ushr 24
            if (alpha >= 248) opaque++
            if (alpha < 16) return
            visibleSamples++
            visibleWeight += alpha
            val lightContrast = contrast(luminance(blend(argb, LIGHT_MATTE, alpha)), lightLuma)
            val darkContrast = contrast(luminance(blend(argb, DARK_MATTE, alpha)), darkLuma)
            lightScore += alpha * min(4.5, lightContrast)
            darkScore += alpha * min(4.5, darkContrast)
            // A two-tone cutout can have balanced averages while either extreme hides one tone.
            if (lightContrast >= 3.0) lightReadable += alpha
            if (darkContrast >= 3.0) darkReadable += alpha
            if (contrast(luminance(blend(argb, MID_MATTE, alpha)), midLuma) >= 3.0) midReadable += alpha
        }

        // One or a few coincident grid hits are not enough to classify thin strokes.
        fun isSparse(): Boolean = visibleSamples * 12 <= count

        fun matte(): Matte = when {
            visibleWeight == 0 -> Matte.MISSING
            // A full-bleed icon already owns its background.
            opaque * 100 >= count * 94 -> Matte.THEME
            // So does a round or squared-off one; a second plate behind it only shows as dark corners.
            opaque * 100 >= count * 62 -> Matte.PLATE
            // Use gray only when it reveals substantially more of the image than either fixed extreme.
            midReadable - max(lightReadable, darkReadable) >= visibleWeight * 0.20 -> Matte.MID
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
