package io.weave.client.ui

import io.weave.client.domain.ExitMonogram
import java.util.LinkedList
import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Test

/** All generators are finite or seeded. Failures print the replay seed or generated input. */
class OfflineUiPropertiesTest {
    @Test fun latestCompletedReadOrWriteNeverGoesBackwards() {
        repeat(192) { seed ->
            val random = Random(seed)
            val order = LocalRuleSnapshotOrder()
            val outstanding = mutableListOf<Pair<Int, Long>>()
            var published = -1
            repeat(128) { step ->
                when (random.nextInt(4)) {
                    0 -> { order.localWritePublished(); published = step }
                    1 -> if (outstanding.isNotEmpty()) {
                        val (started, token) = outstanding.removeAt(random.nextInt(outstanding.size))
                        val expected = started > published
                        assertEquals("seed=$seed step=$step", expected, order.acceptRead(token))
                        if (expected) published = started
                        assertFalse("duplicate seed=$seed step=$step", order.acceptRead(token))
                    }
                    2 -> if (outstanding.isNotEmpty()) outstanding.removeAt(random.nextInt(outstanding.size))
                    else -> outstanding.add(step to order.beginRead())
                }
            }
        }
    }

    @Test fun onlyTheSameUnfinishedPreviewMayConfirm() {
        val identities = listOf(null, "", "same-title-1", "same-title-2", "编号", "🪷")
        for (shown in identities) for (tapped in identities) for (finished in identities) {
            for (busy in listOf(false, true)) {
                val expected = !busy && shown != null && shown == tapped && shown != finished
                assertEquals("shown=$shown tapped=$tapped finished=$finished busy=$busy",
                    expected, ExternalImportPreviewOwner.canConfirm(shown, tapped, busy, finished))
                assertEquals(busy && shown != null && shown == tapped,
                    ExternalImportPreviewOwner.isRunning(shown, tapped, busy))
                assertEquals(busy, ExternalImportPreviewOwner.isRunning(shown, tapped, busy) xor
                    ExternalImportPreviewOwner.isBlockedByOtherImport(shown, tapped, busy))
            }
        }
    }

    @Test fun compactBadgeKeepsWholeUnicodeScalar() {
        val random = Random(32072)
        repeat(12_000) {
            val code = random.nextInt(Character.MAX_CODE_POINT + 1)
            if (code in 0xd800..0xdfff) return@repeat
            val initial = String(Character.toChars(code))
            val result = RouteBadgeMonogram.first(initial + " · 后续 🇭🇰")
            assertEquals("U+" + code.toString(16), initial, result)
        }
        assertEquals("", RouteBadgeMonogram.first(""))
    }

    @Test fun regionFlagsWinAndLatinAliasesCannotGlueToOtherWords() {
        for (a in 0..25) for (b in 0..25) {
            val flag = String(intArrayOf(0x1f1e6 + a, 0x1f1e6 + b), 0, 2)
            assertEquals("${'A'+a}${'A'+b}", ExitMonogram.of("tokyo/$flag/香港🇸🇬"))
        }
        for ((alias, region) in mapOf("tokyo" to "JP", "singapore" to "SG", "hong kong" to "HK",
                "usa" to "US", "newfoundland-amsterdam" to "NL")) {
            for (stop in listOf(" ","!",".","_","0","台","💬")) {
                assertEquals(region, ExitMonogram.of("$stop${alias.uppercase()}$stop"))
            }
            if (!alias.contains('-')) for (c in 'a'..'z') {
                assertNull(ExitMonogram.of("$c$alias$c"))
                assertEquals(region, ExitMonogram.of("$c$alias$c / $alias"))
            }
        }
    }

    @Test fun endpointWidthsChooseLeastIntrusiveLayoutThatFits() {
        val random = Random(24816)
        repeat(15_000) {
            val available = random.nextInt(8193)
            val control = random.nextInt(available + 1)
            val text = random.nextInt(10000)
            val fit = ConnectionEndpointFit.choose(text, available, control)
            assertEquals(text > available, fit == ConnectionEndpointFit.SCROLL)
            assertEquals(text.toLong() + control <= available, fit == ConnectionEndpointFit.INLINE)
            assertTrue(ConnectionEndpointFit.choose(text, available + 1, control).ordinal <= fit.ordinal)
        }
    }

    @Test fun routingLabelsAreIndependentOfCollectionTypeAndNeverAlterInput() {
        val samples = listOf("", " ", "\u00a0", "\u2003", "日本", "🇭🇰", " → ", " · ", "x")
        val random = Random(2914)
        repeat(4000) {
            val rule = samples.random(random)
            val chain = List(random.nextInt(8)) { samples.random(random) }
            val joined = chain.reversed().joinToString(" → ")
            val expected = listOf(rule, joined).filterNot(String::isBlank).joinToString(" · ")
            for (copy in listOf(ArrayList(chain), LinkedList(chain))) {
                assertEquals("rule=$rule chain=$chain", expected, ConnectionRowLabel.format(rule, copy))
                assertEquals(chain, copy)
            }
        }
    }

    @Test fun pickerExcludesRoutedPackagesButKeepsLauncherOrderAndOwnership() {
        val random = Random(16486)
        repeat(1500) {
            val apps = MutableList(random.nextInt(50)) { "app.${random.nextInt(24)}" }
            val routes = List(random.nextInt(24)) { "app.${random.nextInt(40)}" }
            val original = apps.toList()
            val result = AppPickerFilter.unrouted(apps, routes, { it }, { it })
            assertEquals(apps.filterNot(routes::contains), result)
            result.clear()
            assertEquals(original, apps)
        }
    }

    @Test fun terminalNoticesPartitionNamesWithoutTouchingInputsWhileRunning() {
        val random = Random(833)
        repeat(1200) {
            // bit 0 means succeeded; bit 1 means review. Review always outranks failure.
            val rows = List(random.nextInt(70)) { random.nextInt(0, 20) }
            val result = SubscriptionRefreshNoticeNames.collect(false, rows,
                { it and 1 != 0 }, { it and 2 != 0 }, Int::toString)
            assertEquals(rows.filter { it and 2 != 0 }.map(Int::toString), result.review())
            assertEquals(rows.filter { it and 3 == 0 }.map(Int::toString), result.failed())
            val pending = SubscriptionRefreshNoticeNames.collect(true, rows, { error("outcome read early") },
                { error("review read early") }, { error("name read early") })
            assertTrue(pending.review().isEmpty() && pending.failed().isEmpty())
        }
    }

    @Test fun chartEvidenceNeverInventsMeasurementsAndScalesMonotonically() {
        val random = Random(1766)
        repeat(12000) {
            val scale = random.nextInt(1, 200000)
            val a = random.nextInt(scale + 1)
            val b = random.nextInt(a, scale + 1)
            val x = observedLatencyFraction(a, 1, scale)!!
            val y = observedLatencyFraction(b, 2, scale)!!
            assertTrue(x in 0f..y && y <= 1f)
            assertNull(observedLatencyFraction(a, 0, scale))
            assertNull(observedLatencyFraction(b, 1, b - 1))
            assertEquals(x, observedLatencyFraction(a * 2, 1, scale * 2)!!, 0f)
            assertEquals(observedHeadersShare(scale.toLong(), a.toLong())!!,
                observedHeadersShare(scale * 2L, a * 2L)!!, 0f)
            assertNull(observedHeadersShare(scale.toLong(), scale + 1L))
        }
        assertNull(observedLatencyFraction(null, 1, 10))
        assertNull(observedLatencyFraction(1, 1, null))
    }

    @Test fun reversingSwipeOrReadingDirectionMirrorsOnlyTheHorizontalStep() {
        val random = Random(8895)
        repeat(6000) {
            val dx = random.nextInt(-300, 301).toFloat()
            val dy = random.nextInt(-300, 301).toFloat()
            val minimum = random.nextInt(1, 100).toFloat()
            val step = swipeStep(dx, dy, minimum, false)
            assertTrue(step in -1..1)
            assertEquals(-step, swipeStep(dx, dy, minimum, true))
            assertEquals(-step, swipeStep(-dx, dy, minimum, false))
            assertEquals(step, swipeStep(dx, -dy, minimum, false))
            if (kotlin.math.abs(dy) >= kotlin.math.abs(dx)) assertEquals(0, step)
            val preview = swipePreviewOffset(dx, minimum, 12f)
            assertEquals(-preview, swipePreviewOffset(-dx, minimum, 12f))
        }
    }
}
