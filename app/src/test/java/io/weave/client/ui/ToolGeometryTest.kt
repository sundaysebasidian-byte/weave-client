package io.weave.client.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolGeometryTest {
    private fun bounded(line: OneStroke, height: Float, maxWidth: Float, tip: Float = 1.2f) {
        for (i in line.x.indices) {
            assertTrue("x[$i]", line.x[i] in 0f..360f)
            assertTrue("y[$i]", line.y[i] in 0f..height)
            assertEquals(line.x[i], toolX(toolX(line.x[i], true), true), .0001f)
            assertEquals(line.x[i], toolX(line.x[i], false), 0f)
        }
        assertEquals(tip, line.width.first(), .01f)
        assertEquals(tip, line.width.last(), .01f)
        assertEquals(maxWidth, line.width.max(), .01f)
    }

    @Test fun emptyAndMissingDirectionsNeverProduceAnInventedKnot() {
        val empty = speedKnots(null, Double.NaN)
        assertTrue(empty.y.all { it == 168f })
        val single = speedKnots(null, 1.0)
        assertTrue(single.y.take(200).all { it == 168f })
        assertTrue(single.y.min() < 30f)
        for (rates in listOf(0.0 to 0.0, 186.0 to 42.0, Double.MAX_VALUE to .001, .001 to Double.MAX_VALUE, 1.0 to 1.0)) {
            val line = speedKnots(rates.first, rates.second)
            bounded(line, 180f, 6f)
            assertEquals(2, line.y.indices.count { i ->
                i > 0 && i < line.count - 1 && line.y[i] < line.y[i - 1] && line.y[i] <= line.y[i + 1]
            })
            assertTrue(line.y.take(210).min() < 110f && line.y.drop(210).min() < 110f)
        }
    }

    @Test fun sparseAndSilentRoutesKeepRealIndexesAndNoFakeDelays() {
        assertTrue(hopMarks(emptyList(), 320f, 60f).isEmpty())
        assertTrue(hopMarks(listOf(1.0), 0f, 48f).isEmpty())
        assertNull(hopStrand(emptyList()))
        val one = hopMarks(listOf(Double.MAX_VALUE), 360f, 48f)
        assertEquals(HopMark(0, 180f, 126f, Double.MAX_VALUE), one.single())
        // A single hop is reached from the device: the thread ends exactly on its mark.
        val single = checkNotNull(hopStrand(one))
        bounded(single, 272f, 5f)
        assertEquals(one[0].x, single.x.last(), .01f)
        assertEquals(one[0].y, single.y.last(), .01f)
        val silent = hopMarks(List(30) { if (it % 2 == 0) null else Double.NaN }, 320f, 48f)
        assertTrue(silent.all { it.delay == null })
        assertEquals(listOf(0, 6, 12, 17, 23, 29), silent.map { it.index })
        assertTrue(silent.zipWithNext().all { (a, b) -> a.y > b.y && a.x < b.x })
        bounded(checkNotNull(hopStrand(silent)), 272f, 5f)
        val uneven = hopMarks(listOf(.5, Double.MAX_VALUE, null, 9.0), 320f, 60f)
        val stroke = checkNotNull(hopStrand(uneven))
        assertTrue(stroke.y.indices.drop(1).all { stroke.y[it - 1] >= stroke.y[it] })
        assertNull(uneven[2].delay)
        assertEquals(9.0, uneven.last().delay)
    }

    @Test fun sparseHopsLeaveRoomForEveryTouchTargetInEitherDirection() {
        for (width in listOf(320f, 360f, 560f)) for (touch in listOf(48f, 60f)) {
            for (size in 2..32) {
                val marks = hopMarks(List(size) { it.toDouble() }, width, touch)
                assertEquals(0, marks.first().index)
                assertEquals(size - 1, marks.last().index)
                for (rtl in listOf(false, true)) {
                    val centers = marks.map { toolX(it.x, rtl) * width / 360 }.sorted()
                    assertTrue(centers.first() >= touch / 2 - .001f)
                    assertTrue(centers.last() <= width - touch / 2 + .001f)
                    assertTrue(centers.zipWithNext().all { (a, b) -> b - a >= touch - .001f })
                }
            }
        }
    }

    @Test fun mergedRingsKeepEveryCertificateAndWarningsHaveAnOpenArc() {
        for (count in 0..8) {
            val groups = certificateGroups(count)
            assertTrue(groups.size <= 4)
            assertEquals((0 until count).toList(), groups.flatMap { it.toList() })
        }
        val closed = certificateRing(92f, 58f, false)
        val broken = certificateRing(92f, 58f, true)
        bounded(closed, 175f, 6f)
        bounded(broken, 175f, 6f)
        assertEquals(closed.x.first(), closed.x.last(), .001f)
        assertTrue(broken.x.last() < broken.x.first() - 30)
        assertEquals(listOf(0..0, 1..6, 7..7), certificateGroups(8))
    }

    @Test fun captureProgressIsOnlyTheByteFraction() {
        assertEquals(0f, captureFraction(123, 0), 0f)
        assertEquals(0f, captureFraction(-1, Long.MAX_VALUE), 0f)
        assertEquals(.42f, captureFraction(42, 100), .001f)
        assertEquals(1f, captureFraction(Long.MAX_VALUE, 1), 0f)
        val spiral = captureSpiral()
        bounded(spiral, 290f, 5.5f)
        for (fraction in listOf(0f, .42f, .5f, 1f)) {
            val end = spiralIndex(spiral, fraction)
            assertEquals(fraction, spiral.length[end] / spiral.length.last(), .002f)
        }
    }

    @Test fun mirroredDisconnectAndStatusLinesStayInsideTheirFrames() {
        val left = looseEnd(false)
        val right = looseEnd(true)
        bounded(left, 180f, 5f)
        bounded(right, 180f, 5f)
        assertEquals(80f, right.x.last() - left.x.last(), .001f)
        for (i in left.x.indices) assertEquals(toolX(left.x[i], true), right.x[i], .001f)
        for (kind in ToolMotif.entries) for (on in listOf(false, true)) bounded(toolMotif(kind, on), 120f, 5f)
        assertEquals(20f, flowHeight(20f, 100f, 0f), 0f)
        assertEquals(60f, flowHeight(20f, 100f, .5f), 0f)
        assertEquals(100f, flowHeight(20f, 100f, 1f), 0f)
    }

    @Test fun everyMeasurementFigureFitsItsCard() {
        for (tool in MeasureTool.entries) {
            val figure = measureFigure(tool)
            assertTrue(tool.name, figure.lines.isNotEmpty())
            // Half the widest stroke must stay inside as well.
            for (line in figure.lines) for (i in line.x.indices) {
                assertTrue("$tool x[$i]=${line.x[i]}", line.x[i] in 3f..357f)
                assertTrue("$tool y[$i]=${line.y[i]}", line.y[i] in 3f..MEASURE_FIGURE_HEIGHT - 3)
            }
            for (dot in figure.dots) assertTrue("$tool $dot", dot.x in 9f..351f && dot.y in 9f..MEASURE_FIGURE_HEIGHT - 9)
        }
    }

    @Test fun padlockIsOneUnbrokenLineAndOnlyAClosedOneMeetsTheBody() {
        val line = OneStroke(260)
        for (open in listOf(0f, .5f, 1f)) {
            line.padlock(open)
            bounded(line, 180f, 6f, 1.6f)
            // The straight sides are the longest steps; nothing jumps across the picture.
            for (i in 1 until line.count) assertTrue("$open step $i",
                kotlin.math.hypot(line.x[i] - line.x[i - 1], line.y[i] - line.y[i - 1]) < 20f)
        }
        line.padlock(0f)
        val foot = line.y[0]
        assertEquals(foot, line.y.last(), .5f)
        assertEquals(360f, line.x[0] + line.x.last(), .5f)
        line.padlock(1f)
        assertTrue(line.y.last() < foot - 30f)
    }
}
