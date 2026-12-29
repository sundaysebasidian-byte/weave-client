package io.weave.client.ui

import androidx.compose.ui.graphics.toArgb
import io.weave.client.ui.theme.MonetArt
import kotlin.math.ceil

private const val COLUMNS = 72
private const val ROWS = 156

/** Smallest 8-bit glaze that keeps a brushstroke on the readable side of the ink. */
internal fun monetGlazeAlpha(ink: Int, glaze: Int, pixel: Int, minimum: Double): Int {
    val text = RouteIconLegibility.luminance(ink)
    val darken = text > RouteIconLegibility.luminance(glaze)
    fun readable(alpha: Int): Boolean {
        val background = RouteIconLegibility.luminance(RouteIconLegibility.blend(glaze, pixel, alpha))
        return (if (darken) text > background else text < background) &&
            RouteIconLegibility.contrast(text, background) >= minimum
    }
    if (readable(0)) return 0
    var low = 1
    var high = 255
    while (low < high) {
        val mid = (low + high) / 2
        if (readable(mid)) high = mid else low = mid + 1
    }
    return low
}

/**
 * Top-aligned cover keeps the same sky as a header grows. Cache the result for each
 * depth at decode time, so changing font size or folding a title needs no pixel reads.
 */
internal class MonetLighting private constructor(
    private val title: IntArray,
    private val body: IntArray,
    private val home: IntArray,
) {
    fun alpha(depth: Float, smallText: Boolean, fullScreen: Boolean): Int {
        val row = ceil(depth * ROWS).toInt().coerceIn(1, ROWS) - 1
        return when {
            fullScreen -> home[row]
            smallText -> body[row]
            else -> title[row]
        }
    }

    companion object {
        fun sample(
            art: MonetArt,
            dark: Boolean,
            width: Int,
            height: Int,
            homeWidth: Int,
            readRow: (Int, IntArray) -> Unit,
        ): MonetLighting {
            val ink = (if (dark) MonetArt.nightInk else art.ink).toArgb()
            val glaze = art.glaze(dark).toArgb()
            val title = Percentile()
            val body = Percentile()
            val home = if (homeWidth == width) body else Percentile()
            val pixels = IntArray(width)
            val left = (width - homeWidth) / 2
            fun samplePixel(x: Int): Int =
                if (dark) RouteIconLegibility.blend(0, pixels[x], 128) else pixels[x]

            for (row in 0 until ROWS) {
                readRow((2 * row + 1) * height / (2 * ROWS), pixels)
                for (column in 0 until COLUMNS) {
                    val x = (2 * column + 1) * width / (2 * COLUMNS)
                    val pixel = samplePixel(x)
                    title.add(monetGlazeAlpha(ink, glaze, pixel, 3.0))
                    body.add(monetGlazeAlpha(ink, glaze, pixel, 4.5))
                    if (home !== body) {
                        val homeX = left + (2 * column + 1) * homeWidth / (2 * COLUMNS)
                        home.add(monetGlazeAlpha(ink, glaze, samplePixel(homeX), 4.5))
                    }
                }
                title.finishRow(row)
                body.finishRow(row)
                if (home !== body) home.finishRow(row)
            }
            return MonetLighting(title.values, body.values, home.values)
        }
    }

    // After blending, at most 5% of samples can be too bright for light ink
    // (or too dark for dark ink). Keeping a histogram avoids sorting every row.
    private class Percentile {
        val values = IntArray(ROWS)
        private val counts = IntArray(256)
        private var total = 0

        fun add(alpha: Int) {
            counts[alpha]++
            total++
        }

        fun finishRow(row: Int) {
            var remaining = total - total / 20
            for (alpha in counts.indices) {
                remaining -= counts[alpha]
                if (remaining <= 0) {
                    values[row] = alpha
                    return
                }
            }
        }
    }
}
