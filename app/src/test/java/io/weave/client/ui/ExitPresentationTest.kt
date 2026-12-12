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
