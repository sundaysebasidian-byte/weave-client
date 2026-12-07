package io.weave.client.subscription

import org.junit.Assert.*
import org.junit.Test

class SubscriptionUpdatePreviewTest {
    @Test fun orderedAndReorderedRefreshesMatchExactOccurrenceRemovalOracle() {
        val random = java.util.Random(3041)
        fun parsed() = ParsedNode(listOf("North", "north", "north ", "南")[random.nextInt(4)],
            listOf("HTTP", "http", "socks5")[random.nextInt(3)])
        repeat(1000) {
            val before = List(random.nextInt(24)) { index -> parsed().let { StoredNode(index.toString(), it.name, it.protocol) } }
            val after = before.map { ParsedNode(it.name, it.protocol) }.toMutableList()
            repeat(random.nextInt(6)) { if (after.isNotEmpty()) after.removeAt(random.nextInt(after.size)) }
            repeat(random.nextInt(6)) { after.add(random.nextInt(after.size + 1), parsed()) }
            if (random.nextBoolean()) java.util.Collections.shuffle(after, random)
            val expected = after.toMutableList().let { remaining ->
                before.filterNot { remaining.remove(ParsedNode(it.name, it.protocol)) }
            }
            assertEquals(expected, removedByRefresh(before, after))
        }
    }

    @Test fun duplicateRemovalRetainsTheAffectedNodeId() {
        val old = listOf(StoredNode("one", "Tokyo", "http"), StoredNode("two", "Tokyo", "http"))
        assertEquals(listOf("two"), unmatchedOccurrences(old, listOf("Tokyo" to "http"), { it.name to it.protocol }, { it }).map { it.id })
        assertTrue(unmatchedOccurrences(old, listOf("Tokyo" to "http", "Tokyo" to "http"), { it.name to it.protocol }, { it }).isEmpty())
    }
    @Test fun protocolChangeAndNewDuplicateAppearInPreview() {
        val nodes = listOf(ParsedNode("Tokyo", "http"), ParsedNode("Tokyo", "http"), ParsedNode("Osaka", "hysteria2"))
        assertEquals(listOf(nodes[1], nodes[2]), unmatchedOccurrences(nodes, listOf("Tokyo" to "http", "Osaka" to "http"), { it.name to it.protocol }, { it }))
    }
    @Test fun directOccurrenceCountsMatchPreviousOutputAndReadEachSideOnce() {
        val random = kotlin.random.Random(82)
        val labelPool = listOf("東京", "TOKYO", "Tokyo", "🗼 Yokohama", " x ", "x")
        val protocolPool = listOf("http", "HTTP", "ss")
        repeat(160) { iteration ->
            val old = List(if (iteration == 0) 0 else random.nextInt(48)) { index ->
                StoredNode("old-$index", labelPool.random(random), protocolPool.random(random))
            }
            val next = List(if (iteration == 1) 0 else random.nextInt(48)) {
                ParsedNode(labelPool.random(random), protocolPool.random(random))
            }
            var oldReads = 0
            var nextReads = 0
            val removed = unmatchedOccurrences(old, next,
                { oldReads++; it.name to it.protocol }, { nextReads++; it.name to it.protocol })
            assertEquals(if (next.isEmpty()) 0 else old.size, oldReads)
            assertEquals(if (old.isEmpty()) 0 else next.size, nextReads)
            assertEquals(previousUnmatchedOccurrences(old, next.map { it.name to it.protocol }) {
                it.name to it.protocol
            }.map { it.id }, removed.map { it.id })

            val added = unmatchedOccurrences(next, old, { it.name to it.protocol }, { it.name to it.protocol })
            val expected = previousUnmatchedOccurrences(next, old.map { it.name to it.protocol }) {
                it.name to it.protocol
            }
            assertEquals(expected.size, added.size)
            expected.zip(added).forEach { (before, after) -> assertSame(before, after) }
        }
    }

    private fun <T, K> previousUnmatchedOccurrences(items: List<T>, otherKeys: List<K>, key: (T) -> K): List<T> {
        val remaining = otherKeys.groupingBy { it }.eachCount().toMutableMap()
        return items.filter { item ->
            val value = key(item)
            val count = remaining[value] ?: 0
            if (count == 0) true else { remaining[value] = count - 1; false }
        }
    }

    @Test fun revisionsChangeEvenWhenSafeNodeLabelsStayTheSame() {
        val record = StoredSubscription("id", "name", 1, SubscriptionFormat.CLASH_YAML, listOf(StoredNode("one", "Tokyo", "http")), true)
        val baseline = subscriptionRevision(record, "password: a", "https://example.com/sub")
        assertEquals(baseline, subscriptionRevision(record, "password: a", "https://example.com/sub"))
        assertNotEquals(baseline, subscriptionRevision(record, "password: b", "https://example.com/sub"))
        assertNotEquals(baseline, subscriptionRevision(record.copy(name = "edited"), "password: a", "https://example.com/sub"))
        assertNotEquals(baseline, subscriptionRevision(record, "password: a", "https://example.com/new"))
    }

    @Test fun revisionMatchesPreviousBytesForEmptyAndUnicodeInputs() {
        val record = StoredSubscription("fixture", "测试 🚇", 1, SubscriptionFormat.CLASH_YAML,
            listOf(StoredNode("one", "节点", "http")), true)
        val cases = listOf("" to "", "small" to "fixture", "备注\u0000继续🚇" to "来源\uD800", "\uDC00尾" to "\uD800")
        for ((payload, source) in cases) {
            val actual = subscriptionRevision(record, payload, source)
            assertEquals(previousRevision(record, payload, source), actual)
            assertTrue(actual.matches(Regex("[0-9a-f]{64}")))
        }
    }

    @Test fun revisionMatchesPreviousBytesAtChunkBoundaries() {
        val record = StoredSubscription("fixture", "节点", 0, SubscriptionFormat.CLASH_YAML, emptyList(), false)
        val cases = listOf(
            ("x".repeat(1023) + "🚇" + "路".repeat(3073)) to
                ("路".repeat(341) + "🚇" + "y".repeat(2050)),
            ("x".repeat(1023) + "\uD800" + "y".repeat(1022) + "\uD800\uDC00" + "\uDC00" + "路".repeat(3073) + "\uD800") to
                ("路".repeat(342) + "\uDC00" + "\uD800"),
            ("x".repeat(1022) + "\uD800\uD801" + "尾".repeat(2050)) to
                ("\uD800".repeat(2050) + "\uDC00"),
        )
        for ((payload, source) in cases) {
            assertEquals(previousRevision(record, payload, source), subscriptionRevision(record, payload, source))
        }
    }

    @Test fun multiMegabyteRevisionPreservesLegacyBytesAtEveryUtf8Boundary() {
        val record = StoredSubscription("id", "名称", 0, SubscriptionFormat.CLASH_YAML, emptyList(), true)
        val payload = ("ab云🧶\uD800x\uDC00").repeat(160000)
        assertEquals(previousRevision(record, payload, "local"), subscriptionRevision(record, payload, "local"))
    }

    @Test fun addingOrRemovingAnEntireCatalogueDoesNotExtractAnyMatchKeys() {
        val nodes = (1..8192).toMutableList()
        val result = unmatchedOccurrences(nodes, emptyList<Int>(), { error("redundant") }, { error("redundant") })
        assertEquals(nodes, result)
        nodes.clear()
        assertEquals(8192, result.size)
        assertTrue(unmatchedOccurrences(nodes, result, { error("redundant") }, { error("redundant") }).isEmpty())
    }

    @Test fun transferMatchingDecryptsEachCandidateOnceEvenAcrossSameNameSelections() {
        val groups = mapOf("shared" to (0..70).toList(), "unselected" to listOf(100))
        var reads = 0
        val index = TransferSourceLookup(groups) {
            reads++
            check(it != 100)
            if (it < 2) "duplicate" else "source-$it"
        }
        assertNull(index.match("missing", "source-4"))
        assertEquals(0, reads)
        for (i in 2..70) assertEquals(i, index.match("shared", "source-$i"))
        assertNull(index.match("shared", "unavailable"))
        assertThrows(IllegalStateException::class.java) { index.match("shared", "duplicate") }
        assertEquals(71, reads)
    }

    private fun previousRevision(record: StoredSubscription, payload: String, source: String): String =
        java.security.MessageDigest.getInstance("SHA-256")
            .digest((record.toString() + "\u0000" + source + "\u0000" + payload).toByteArray())
            .joinToString("") { "%02x".format(it) }
}
