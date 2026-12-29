package io.weave.client.ui

import io.weave.client.domain.ProxyNode
import io.weave.client.core.ipc.controlId
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test

class LauncherFavoritesEmptyRegressionTest {
    private fun node(id: String, sub: String, hidden: Boolean = false) =
        ProxyNode(id, "Raw $id", "", sub, "ss", null, hidden = hidden)
    @Test fun emptyFavoritesOrEnabledSourcesOrCatalogProduceNoEntries() {
        val n = node("id", "provider")
        assertEquals(emptyList<LauncherEntry>(), launcherFavorites(listOf(n), emptySet(), setOf("provider")))
        assertEquals(emptyList<LauncherEntry>(), launcherFavorites(listOf(n), setOf("provider/id"), emptySet()))
        assertEquals(emptyList<LauncherEntry>(), launcherFavorites(emptyList(), setOf("provider/id"), setOf("provider")))
    }
    @Test fun nonemptySparseFavoritesRetainFirstVisibleExactOpaqueEntryAndOrder() {
        val a = node("id", "provider")
        val hidden = node("h", "provider", true)
        val other = node("other", "另")
        val same = a.copy(alias = "Renamed")
        val entries = launcherFavorites(listOf(hidden, other, a, same, a.copy(subscriptionId = "disabled")),
            setOf("provider/id", "provider/h", "另/other", "disabled/id"), setOf("provider", "另"))
        assertEquals(listOf(other, a), entries.map { it.node })
        assertSame(other, entries[0].node)
        assertSame(a, entries[1].node)
        assertEquals(listOf(other, a).map { "wv-" + UUID.nameUUIDFromBytes(it.controlId().encodeToByteArray()) }, entries.map { it.id })
    }
    @Test fun unusualSeparatorIdsStillUseOriginalExactConcatenationAndDedup() {
        val first = node("b/c", "a")
        val second = node("c", "a/b")
        val duplicate = first.copy(alias = "Late")
        val entries = launcherFavorites(listOf(first, second, duplicate), setOf("a/b/c"), setOf("a", "a/b"))
        assertEquals(listOf(first, second), entries.map { it.node })
        assertEquals(listOf(first, second).map { "wv-" + UUID.nameUUIDFromBytes(it.controlId().encodeToByteArray()) }, entries.map { it.id })
    }
}
