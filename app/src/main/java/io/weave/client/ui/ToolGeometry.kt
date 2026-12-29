package io.weave.client.ui

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

// Logical coordinates use a 360-wide canvas. Text and touch targets stay in Compose units.
internal fun toolX(x: Float, rtl: Boolean): Float = if (rtl) 360f - x else x

internal fun toolLine(count: Int, width: Float, point: OneStroke.(Int, Float) -> Unit): OneStroke =
    OneStroke(count).apply {
        for (i in 0 until count) point(i, i.toFloat() / (count - 1))
        taper(count, width, 1.2f)
    }

internal fun speedKnots(download: Double?, upload: Double?): OneStroke {
    fun valid(speed: Double?) = speed?.takeIf { it.isFinite() && it >= 0 }
    val down = valid(download)
    val up = valid(upload)
    val peak = maxOf(down ?: 0.0, up ?: 0.0)
    fun radius(speed: Double?): Float = when {
        speed == null -> 0f
        peak == 0.0 -> 36f
        else -> (78 * sqrt(speed / peak)).toFloat().coerceAtLeast(36f)
    }
    val first = radius(down)
    val second = radius(up)
    // Keep a true crossing even for a very small sample; give the larger knot room on either side.
    val balanced = minOf(first, second) > 60f || down == null || up == null
    val left = if (balanced) .28f else if (second > first) .24f else .33f
    val right = if (balanced) .72f else if (second > first) .67f else .76f
    val split = if (balanced) .5f else if (second > first) .42f else .58f
    return toolLine(420, 6f) { i, u ->
        x[i] = 8f + 344f * u
        y[i] = 168f
        val start = u < split
        val r = if (start) first else second
        val center = if (start) left else right
        val span = if (balanced) .4f else if (r > 60f) .46f else .32f
        val q = (u - center) / span + .5f
        if (q > 0 && q < 1) {
            x[i] += r * sin(2 * PI * q).toFloat()
            y[i] -= r * .95f * (1 - cos(2 * PI * q)).toFloat()
        }
    }
}

internal fun looseEnd(right: Boolean) = toolLine(120, 5f) { i, u ->
    val sag = (u - .7f).coerceAtLeast(0f)
    val delta = 10 * sin(5f * u) + sag * sag * 330
    x[i] = toolX(10 + 130 * u, right)
    y[i] = 90 + if (right) -delta else delta
}

internal fun captureSpiral() = toolLine(700, 5.5f) { i, u ->
    val angle = PI * (10 * u - .5)
    val r = 46 + 84 * u
    x[i] = 180 + r * cos(angle).toFloat()
    y[i] = 145 + r * sin(angle).toFloat()
}.apply { measure(count) }

/** Outer turns are longer, so a point index alone is not a byte fraction. */
internal fun spiralIndex(line: OneStroke, fraction: Float): Int {
    val distance = line.length.last() * fraction.coerceIn(0f, 1f)
    val index = line.length.binarySearch(distance)
    if (index >= 0) return index
    val next = (-index - 1).coerceIn(1, line.count - 1)
    return if (line.length[next] - distance < distance - line.length[next - 1]) next else next - 1
}

internal fun captureFraction(bytes: Long, limit: Long): Float =
    if (limit <= 0) 0f else (bytes.toDouble() / limit).toFloat().coerceIn(0f, 1f)

internal fun certificateGroups(count: Int): List<IntRange> =
    if (count <= 4) List(count.coerceAtLeast(0)) { it..it }
    else listOf(0..0, 1..count - 2, count - 1..count - 1)

internal fun certificateRing(center: Float, radius: Float, broken: Boolean) = toolLine(180, 6f) { i, u ->
    val angle = -PI / 2 + .25 + 2 * PI * u * (if (broken) .86 else 1.0)
    x[i] = center + radius * cos(angle).toFloat()
    y[i] = 90 + radius * sin(angle).toFloat()
}

internal data class HopMark(val index: Int, val x: Float, val y: Float, val delay: Double?)

/** The rise denotes progress through the route. A missing reply has a position but no latency. */
internal fun hopMarks(delays: List<Double?>, canvasWidth: Float, targetWidth: Float): List<HopMark> {
    if (delays.isEmpty() || canvasWidth <= 0f || targetWidth <= 0f) return emptyList()
    val target = 360f * (targetWidth / canvasWidth)
    val margin = (target / 2).coerceIn(30f, 180f)
    val span = 360f - 2 * margin
    val count = (span / target).toInt().coerceAtMost(delays.lastIndex) + 1
    val samples = delays.map { it?.takeIf { ms -> ms.isFinite() && ms >= 0 } }
    val peak = samples.filterNotNull().maxOrNull() ?: 0.0
    var high = 0.0
    val rises = samples.map { ms ->
        if (ms != null) high = maxOf(high, ms)
        if (ms == null || peak == 0.0) null else (high / peak).toFloat()
    }
    return List(count) { i ->
        // Round the selected hop number, not its screen position. Rounding both can overlap hit boxes.
        val t = if (count == 1) .5f else i.toFloat() / (count - 1)
        val index = if (count == 1) delays.lastIndex else (t * delays.lastIndex).roundToInt()
        // Interpolate the position of a hollow marker only, never the reading.
        val before = (index downTo 0).firstOrNull { rises[it] != null }
        val after = (index..delays.lastIndex).firstOrNull { rises[it] != null }
        val rise = when {
            count == 1 || peak == 0.0 -> t
            before != null && after != null && before != after -> {
                val start = checkNotNull(rises[before])
                start + (checkNotNull(rises[after]) - start) * (index - before) / (after - before)
            }
            else -> rises[index] ?: before?.let { rises[it] } ?: 0f
        }
        HopMark(index, margin + span * t, 210 - 168 * (.16f * t + .84f * rise), samples[index])
    }
}

internal fun hopStrand(marks: List<HopMark>): OneStroke? {
    val only = marks.singleOrNull()
    // One hop still has a beginning: the device itself.
    if (only != null) return toolLine(48, 5f) { i, u ->
        x[i] = 8f + (only.x - 8f) * u
        y[i] = flowHeight(only.y + 42f, only.y, u)
    }
    if (marks.isEmpty()) return null
    return toolLine(1 + 16 * marks.lastIndex, 5f) { i, u ->
        val p = u * marks.lastIndex
        val k = p.toInt().coerceAtMost(marks.lastIndex - 1)
        val t = p - k
        val a = marks[(k - 1).coerceAtLeast(0)].y
        val b = marks[k].y
        val c = marks[k + 1].y
        val d = marks[(k + 2).coerceAtMost(marks.lastIndex)].y
        x[i] = marks[k].x + t * (marks[k + 1].x - marks[k].x)
        val slope = (b - c) * 2
        val incoming = (a - c).coerceIn(0f, slope)
        val outgoing = (b - d).coerceIn(0f, slope)
        y[i] = flowHeight(b, c, t) + .5f * t * (1 - t) * (t * outgoing - (1 - t) * incoming)
    }
}

internal fun flowHeight(from: Float, to: Float, u: Float) = from + (to - from) * u * u * (3 - 2 * u)

internal enum class ToolMotif { LOOP, GUARD, RETURN, LINK, PACK, PASS }

internal fun toolMotif(kind: ToolMotif, active: Boolean): OneStroke = toolLine(240, 5f) { i, u ->
    val a = 2 * PI * u
    x[i] = 8 + 344 * u
    y[i] = 60f
    when (kind) {
        ToolMotif.GUARD -> {
            val angle = a * (if (active) 1.0 else .84) - PI / 2 + if (active) 0.0 else .5
            x[i] = 180 + 51 * cos(angle).toFloat()
            y[i] += 51 * sin(angle).toFloat()
        }
        ToolMotif.RETURN -> {
            x[i] = 180 - 96 * sin(a).toFloat()
            y[i] += 40 * sin(2 * a).toFloat()
        }
        ToolMotif.PACK -> {
            x[i] = 180 + 90 * cos(a).toFloat()
            y[i] += 32 * sin(a * 3).toFloat()
        }
        ToolMotif.LINK -> y[i] += 25 * sin(a).toFloat()
        ToolMotif.PASS -> y[i] += 12 * sin(2 * a).toFloat()
        ToolMotif.LOOP -> {
            val t = ((u - .3f) / .4f).coerceIn(0f, 1f)
            x[i] += 60 * sin(2 * PI * t).toFloat()
            y[i] += 44 * cos(2 * PI * t).toFloat()
        }
    }
}

/** A mark on a figure. A hollow one stands for a missing reply. */
internal data class FigureDot(val x: Float, val y: Float, val hollow: Boolean = false)

internal class MeasureFigure(val lines: List<OneStroke>, val dots: List<FigureDot> = emptyList())

internal const val MEASURE_FIGURE_HEIGHT = 150f

/** The directory shows each tool as a small copy of the figure its result is drawn with. */
internal fun measureFigure(tool: MeasureTool): MeasureFigure = when (tool) {
    MeasureTool.SPEED -> MeasureFigure(listOf(speedKnots(1.0, .45).apply { for (i in y.indices) y[i] = (y[i] - 94) * .92f + 75 }))
    MeasureTool.TLS -> MeasureFigure(List(3) { certificateRing(108f + 72 * it, 48f, false).moveY(-15f) })
    MeasureTool.PATH -> {
        val marks = hopMarks(listOf(4.0, 8.0, 28.0, null, 36.0), 360f, 60f).map { it.copy(y = (it.y - 126) * .72f + 75) }
        MeasureFigure(listOfNotNull(hopStrand(marks)), marks.map { FigureDot(it.x, it.y, it.delay == null) })
    }
    MeasureTool.COMPARE -> {
        val lines = List(3) { row ->
            toolLine(120, 6f) { i, u ->
                x[i] = 14 + (332 - 62 * row) * u
                y[i] = flowHeight(75f, 23f + 52 * row, u) + 5 * row * sin(4 * PI * u).toFloat()
            }
        }
        MeasureFigure(lines, listOf(FigureDot(14f, 75f)) + lines.map { FigureDot(it.x.last(), it.y.last()) })
    }
    MeasureTool.UDP -> MeasureFigure(
        listOf(certificateRing(180f, 56f, false).moveY(-15f)),
        // Separate packets passing through; none sits on the ring itself.
        List(9) { 20f + 40 * it }.map { FigureDot(it, 75 + 9 * sin(4 * PI * it / 360).toFloat()) },
    )
    MeasureTool.BATCH -> MeasureFigure(listOf(toolLine(480, 6f) { i, u ->
        val q = u * BATCH_LOOPS.size
        val loop = q.toInt().coerceAtMost(BATCH_LOOPS.lastIndex)
        val angle = 2 * PI * (q - loop)
        x[i] = 8 + 344 * u + BATCH_LOOPS[loop] * .8f * sin(angle).toFloat()
        y[i] = 138 - BATCH_LOOPS[loop] * (1 - cos(angle)).toFloat()
    }))
    MeasureTool.ENTRIES -> {
        val lines = List(3) { row ->
            toolLine(120, 4f) { i, u ->
                x[i] = 14 + 332 * u
                y[i] = 23 + 52f * row + 6 * sin(4 * PI * u + row).toFloat()
            }
        }
        MeasureFigure(lines, lines.flatMapIndexed { row, line ->
            List(4) { column ->
                val i = (column + 1) * line.count / 5
                FigureDot(line.x[i], line.y[i], hollow = row + column == 3)
            }
        })
    }
}

private val BATCH_LOOPS = floatArrayOf(38f, 60f, 30f, 48f)

private fun OneStroke.moveY(by: Float) = apply { for (i in y.indices) y[i] += by }

/** One line draws the body, then the shackle. [open] swings the shackle's free end up from the body. */
internal fun OneStroke.padlock(open: Float) {
    val foot = 38f
    val top = 122 - 46 * sqrt(sqrt(1 - (foot / 62) * (foot / 62) * (foot / 62) * (foot / 62)))
    val start = PI + acos((foot / 62).toDouble() * (foot / 62))
    val turn = -.5 * open.coerceIn(0f, 1f)
    fun rounded(v: Double) = (if (v < 0) -1 else 1) * sqrt(abs(v)).toFloat()
    val body = count * 3 / 5
    for (i in 0 until count) {
        if (i < body) {
            val angle = start + 2 * PI * i / (body - 1)
            x[i] = 180 + 62 * rounded(cos(angle))
            y[i] = 122 + 46 * rounded(sin(angle))
        } else {
            // Straight leg, half circle, straight leg, measured from the fixed foot.
            val arc = PI * foot
            val along = (i - body + 1f) / (count - body) * (2 * SHACKLE_LEG + arc)
            val angle = ((along - SHACKLE_LEG) / foot).coerceIn(0.0, PI)
            val dx = foot * (1 - cos(angle))
            val dy = -foot * sin(angle) - if (along < SHACKLE_LEG) along else
                minOf(SHACKLE_LEG, 2 * SHACKLE_LEG + arc - along)
            x[i] = (180 - foot + dx * cos(turn) - dy * sin(turn)).toFloat()
            y[i] = (top + dx * sin(turn) + dy * cos(turn)).toFloat()
        }
    }
    taper(count, 6f, 1.6f)
}

private const val SHACKLE_LEG = 20.0
