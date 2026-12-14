package io.weave.client.ui

import io.weave.client.domain.ProxyNode
import io.weave.client.domain.RouteKind
import io.weave.client.domain.RouteTarget
import java.util.concurrent.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ExitPresentationTest {
    private fun node(id: String, name: String, provider: String = "A") =
        ProxyNode(id, name, "", provider, "test", null)

    @Test fun onlyTheCollidingProviderLabelsGainCountryHints() {
        val nodes = listOf(node("one", "🇯🇵 Tokyo-01"), node("two", "🇺🇸 Tokyo-01"),
            node("three", "🇨🇦 Paris"), node("four", "Paris", "B"))
        val hints = pickerNameHints(nodes, "A")
        assertEquals(mapOf("one" to "JP", "two" to "US"), hints)
        assertEquals(listOf("JP · Tokyo-01", "US · Tokyo-01", "Paris"),
            nodes.take(3).map { pickerDisplayName(it, hints) })
        assertEquals("🇯🇵 Tokyo-01", nodes.first().name)
        assertEquals("US · Tokyo-01", pickerDisplayName(nodes[1], hints))
    }

    @Test fun duplicateOrEscapedDecorationsRemainDistinctWithoutLeakingIds() {
        val nodes = listOf("🇯🇵 Tokyo-01", "🇯🇵 Tokyo-01", "Tokyo-01", "✈ Tokyo-01", """\u2708 Tokyo-01""")
            .mapIndexed { index, name -> node("private-address-$index.example", name) }
        val hints = pickerNameHints(nodes, "A")
        val labels = nodes.map { pickerDisplayName(it, hints) }
        assertEquals(nodes.size, labels.distinct().size)
        assertTrue(labels.all { it.endsWith("Tokyo-01") && "private-address" !in it })
        // An independently ranked or filtered view uses the same hints.
        assertEquals(labels.reversed(), nodes.reversed().map { pickerDisplayName(it, hints) })
    }

    @Test fun copiesNeverTranslateFixedNodeOrGroupNamesEvenWhenTheyMatchActions() {
        val translate: (String) -> String = { "app:$it" }
        listOf(RouteKind.FIXED, RouteKind.GROUP).forEach { kind ->
            for (name in listOf("直连", "自动选择", "断开", "1 个节点")) {
                assertEquals(name, RouteTarget(kind, name).exitLabel(translate))
            }
            assertEquals("app:$INVALID_EXIT_LABEL", RouteTarget(kind, INVALID_EXIT_LABEL).exitLabel(translate))
        }
        for (kind in listOf(RouteKind.DIRECT, RouteKind.BLOCK, RouteKind.AUTO)) {
            assertEquals("app:直连", RouteTarget(kind, "直连").exitLabel(translate))
        }
    }

    @Test fun selectedFixedExitMatchesPickerEvenWhenNamesAndProtocolsAreIdentical() {
        val target = RouteTarget(RouteKind.FIXED, "Tokyo-01", "A", "two")
        for ((names, expected) in listOf(
            listOf("🇯🇵 Tokyo-01", "🇺🇸 Tokyo-01") to "US · Tokyo-01",
            listOf("Tokyo-01", "Tokyo-01") to "#2 · Tokyo-01",
            listOf("🇯🇵 Tokyo-01", "🇯🇵 Tokyo-01") to "JP #2 · Tokyo-01",
        )) {
            val nodes = listOf(node("one", names[0]), node("one", names[0], "B"), node("two", names[1]))
            assertEquals(expected, target.selectedPickerLabel(pickerNameHints(nodes, "A")))
            assertEquals(expected, fixedExitDisplayName(target, nodes, null))
            assertEquals(expected, fixedExitDisplayName(target, nodes, names[1]))
        }
        assertEquals(RouteTarget(RouteKind.FIXED, "Tokyo-01", "A", "two"), target)
    }

    @Test fun staleMissingAndDifferentLiveExitsNeverBorrowTheSavedSelectionHint() {
        val target = RouteTarget(RouteKind.FIXED, "Tokyo-01", "A", "two")
        val nodes = listOf(node("one", "🇯🇵 Tokyo-01"), node("two", "🇺🇸 Tokyo-01"))
        assertEquals("JP · Tokyo-01", fixedExitDisplayName(target, nodes, nodes.first().name))
        assertEquals(null, fixedExitDisplayName(target, nodes, "unknown"))
        assertEquals(null, fixedExitDisplayName(target, nodes.takeLast(1), null))
        assertEquals(null, fixedExitDisplayName(target.copy(subscriptionId = "B"), nodes, null))
        assertEquals(null, fixedExitDisplayName(target.copy(nodeId = "missing"), nodes, null))
        assertEquals(null, fixedExitDisplayName(target.copy(label = INVALID_EXIT_LABEL), nodes, null))
        assertEquals(null, fixedExitDisplayName(target.copy(kind = RouteKind.GROUP), nodes, null))
    }

    @Test fun generatedHintsNeverImpersonateLiteralLabelsInTheSameProvider() {
        val names = listOf("🇯🇵 Tokyo-01", "🇺🇸 Tokyo-01", "JP · Tokyo-01", "US · Tokyo-01",
            "JP (2) · Tokyo-01", "🇭🇰 US (2) · Tokyo-01 ")
        val nodes = names.mapIndexed { i, name -> node("$i", name) } +
            node("unrelated", "JP (3) · Tokyo-01", "B")
        val hints = pickerNameHints(nodes, "A")
        val labels = nodes.take(names.size).map { pickerDisplayName(it, hints) }
        assertEquals(listOf("JP (3) · Tokyo-01", "US (3) · Tokyo-01", "JP · Tokyo-01", "US · Tokyo-01",
            "JP (2) · Tokyo-01", "US (2) · Tokyo-01"), labels)
        val target = RouteTarget(RouteKind.FIXED, "Tokyo-01", "A", "0")
        assertEquals(labels[0], fixedExitDisplayName(target, nodes, null))
        assertEquals(labels[1], fixedExitDisplayName(target, nodes, names[1]))
        assertEquals(null, fixedExitDisplayName(target, nodes, names[2]))
    }

    @Test fun ordinalHintsAlsoAvoidExistingLabelsAndFollowTheProviderOrder() {
        val names = listOf("🇯🇵 JP", "🇯🇵 JP", "JP", "JP #1 · JP", "#3 · JP")
        val nodes = names.mapIndexed { i, name -> node("$i", name) }
        val hints = pickerNameHints(nodes, "A")
        val labels = nodes.map { pickerDisplayName(it, hints) }
        assertEquals(names.size, labels.distinct().size)
        for (i in 0..2) {
            val target = RouteTarget(RouteKind.FIXED, "JP", "A", "$i")
            assertEquals(labels[i], fixedExitDisplayName(target, nodes, null))
        }
    }

    @Test fun fixedExitTracksPickerAcrossTrimmingEscapedNamesAndLargeCollisionGroups() {
        for (names in listOf(
            listOf(" ", "", "未命名节点", "#1 · 未命名节点"),
            listOf("🇪🇺 東京\u2003", " 東京 ", """\u2708 東京""", "東京", "New東京"),
            listOf("🇯🇵", "🇯🇵 ", " 🇯🇵"),
            List(2049) { if (it % 2 == 0) "🇯🇵 Tokyo" else "🇺🇸 Tokyo" },
        )) {
            val nodes = names.mapIndexed { i, name -> node("$i", name) }
            val hints = pickerNameHints(nodes, "A")
            for (i in listOf(0, 1, 2, names.lastIndex)) {
                val target = RouteTarget(RouteKind.FIXED, io.weave.client.domain.NodeDisplayName.core(names[i]), "A", "$i")
                assertEquals(target.selectedPickerLabel(hints), fixedExitDisplayName(target, nodes, null))
            }
        }
    }

    @Test fun largeCatalogCanBeCancelledDuringProjection() {
        val nodes = List(10_000) { node("id-$it", "🇯🇵 Tokyo-$it") }
        var checks = 0
        assertThrows(CancellationException::class.java) {
            pickerNameHints(nodes, "A") { if (++checks == 3) throw CancellationException() }
        }
        assertEquals(3, checks)
        assertTrue(pickerNameHints(nodes, "A").isEmpty())
    }
}
