package io.weave.client.ui

import io.weave.client.domain.ProxyNode
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import java.util.concurrent.CancellationException
import org.junit.Test

class RoutePickerNodeOrderTest {
    private fun node(id: String, rawName: String, provider: String = "fixture") =
        ProxyNode(id, rawName, "", provider, "VLESS", latencyMs = null)

    @Test fun exactLegacyOrderingAndFilteringKeepKnownLastScoreAndStableNames() {
        val nodes = listOf(
            node("other", "Zulu", "other"),
            node("known-max", "Known"),
            node("first", "Same"),
            node("unknown", "Alpha"),
            node("second", "Same"),
            node("favorite", "Zulu"),
            node("case", "same"),
            node("spaced", " the same "),
        )
        val scores = mapOf("Known" to Int.MAX_VALUE, "Same" to 34, "same" to -1)
        val favorites = setOf("fixture/favorite", "fixture/second")
        val ranked = orderRoutePickerNodes(nodes, favorites, false, "", scoreFor = scores::get)
        assertEquals(listOf("second", "favorite", "case", "first", "known-max", "spaced", "unknown", "other"),
            ranked.map { it.id })
        assertEquals(listOf("first", "second"), orderRoutePickerNodes(
            nodes.filter { it.name == "Same" }, emptySet(), false, "", scoreFor = scores::get
        ).map { it.id }) // stable equal-key rows preserve their input order

        for (only in listOf(false, true)) {
            for (query in listOf("", "  ", "same", " Same ", "missing")) {
                val expected = previous(nodes, favorites, only, query, scores::get)
                assertEquals(expected, orderRoutePickerNodes(nodes, favorites, only, query, scoreFor = scores::get))
                assertEquals(previous(nodes, emptySet(), only, query, scores::get),
                    orderRoutePickerNodes(nodes, emptySet(), only, query, scoreFor = scores::get))
            }
        }
    }

    @Test fun emptyHealthRanksTheSameRowsWithoutCollapsingEqualNames() {
        val rows = listOf(node("3", "b"), node("2", "a"), node("1", "a", "other"))
        for (query in listOf("", " ", "a")) for (only in listOf(true, false)) {
            for (favorites in listOf(emptySet(), setOf("fixture/3"))) {
                assertEquals(previous(rows, favorites, only, query) { null },
                    orderRoutePickerNodes(rows.asSequence().asIterable(), favorites, only, query, scoreFor = null))
            }
        }
    }

    @Test fun repeatedSortComparisonsDoNotReReadScores() {
        val nodes = (0 until 512).map { node("id-$it", "Node ${it.toString().padStart(3, '0')}") }.shuffled(Random(76))
        var before = 0
        val expected = previous(nodes, emptySet(), false, "node") { rawName ->
            before++
            rawName.takeLast(3).toInt() % 31
        }
        var after = 0
        val actual = orderRoutePickerNodes(nodes, emptySet(), false, "node") { rawName ->
            after++
            rawName.takeLast(3).toInt() % 31
        }
        assertEquals(expected, actual)
        assertEquals(512, after)
        assertTrue("legacy score reads=$before; new score reads=$after", before > after * 5)
        assertEquals(emptyList<ProxyNode>(), orderRoutePickerNodes(nodes, emptySet(), false, "absent") {
            error("Filtered rows do not need a score")
        })
    }

    @Test fun noFavoritesNeverReadsCandidateRows() {
        val mustNotRead = Iterable<ProxyNode> { error("No favorite can match") }
        assertEquals(emptyList<ProxyNode>(), orderRoutePickerNodes(mustNotRead, emptySet(), true, "", scoreFor = null))
    }

    @Test fun manyScoredNodesPreserveOrderAtTheIntegerAndMissingBoundaries() {
        val rows = List(4096) { i -> node("$i", "Node ${i % 1003}") }.shuffled(Random(227))
        val favorites = rows.filterIndexed { i, _ -> i % 17 == 0 }.map { "fixture/${it.id}" }.toSet()
        val score: (String) -> Int? = { raw ->
            val n = raw.substringAfter(' ').toInt()
            when (n % 7) { 0 -> null; 1 -> Int.MAX_VALUE; 2 -> Int.MIN_VALUE; else -> 128 + n * 13 }
        }
        assertEquals(previous(rows, favorites, false, "", score), orderRoutePickerNodes(rows, favorites, false, "", scoreFor = score))
    }

    @Test fun favoritesKeepCompositeKeysWithLegacySeparatorsAndEmptyComponents() {
        val rows = listOf(node("b/c", "one", "a"), node("c", "two", "a/b"), node("", "three", ""),
            node("abc", "four", ""), node("abc", "five", "p"))
        val cases = listOf(setOf("p/abc", "/"), setOf("a/b/c", "/abc"), setOf("broken"), emptySet())
        for (favorites in cases) for (only in listOf(true, false)) {
            assertEquals(previous(rows, favorites, only, "") { null },
                orderRoutePickerNodes(rows, favorites, only, "", scoreFor = null))
        }
    }

    @Test fun bothRankingPathsCheckCancellationInsideTheSort() {
        val rows = List(4096) { node("$it", "Node ${it % 1023}") }.shuffled(Random(56))
        for (score in listOf<((String) -> Int?)?>(null, { it.length })) {
            val expected = orderRoutePickerNodes(rows, emptySet(), false, "", scoreFor = score)
            var checks = 0
            val projected = orderRoutePickerNodes(rows, emptySet(), false, "", { checks++ }, score)
            assertEquals(expected, projected)
            val scanChecks = rows.size / 128
            assertTrue("sort should be interruptible", checks > scanChecks + 2)
            var completedChecks = 0
            assertThrows(CancellationException::class.java) {
                orderRoutePickerNodes(rows, emptySet(), false, "", {
                    if (++completedChecks == scanChecks + 2) throw CancellationException()
                }, score)
            }
        }
    }

    @Test fun cachedNameOrderPreservesExactRankingAcrossScoreRefreshes() {
        val names = listOf("🚀", "中", "a", "A", "Ζ", "AA", "Same", "Same")
        val rows = List(4097) { node("id-$it", names[it % names.size], if (it % 3 == 0) "a/b" else "p") }
            .shuffled(Random(78))
        val provider = PickerProviderRows(rows, null)
        val named = provider.nameOrder(rows) {}
        for (scores in listOf<Map<String, Int>>(emptyMap(), mapOf("AA" to Int.MIN_VALUE, "中" to Int.MAX_VALUE,
            "Same" to -1, "🚀" to 0))) {
            for (only in listOf(false, true)) {
                val fav = setOf("a/b/id-0", "p/id-7", "p/id-100")
                assertEquals(orderRoutePickerNodes(rows, fav, only, "", scoreFor = scores::get),
                    orderNamedPickerNodes(named, fav, only, {}, scores::get))
            }
        }
    }

    @Test fun protocolCacheKeepsUnicodeOrderAndCancellation() {
        val rows = List(2049) {
            node("id-$it", if (it % 3 == 0) "Kelvin" else "区域节点").copy(
                protocol = if (it % 2 == 0) "VLESS" else "协议-$it",
            )
        }
        for (query in listOf("协议", "k", "区域", "vl", "协议-1977", "missing", "")) {
            assertEquals(rows.filter { it.name.contains(query, true) || it.protocol.contains(query, true) },
                filterNamedPickerRows(rows, query) {})
        }
        var checks = 0
        assertThrows(CancellationException::class.java) {
            filterNamedPickerRows(rows, "vl") { if (++checks == 2) throw CancellationException() }
        }
    }

    @Test fun typedExtensionsReuseOnlyMatchingRowsOfThisRankingIncludingProtocolHits() {
        val rows = List(10_000) { i ->
            when (i % 100) {
                0 -> node("n$i", "Tokyo-$i")
                1 -> node("p$i", "Beta").copy(protocol = "TOKYO")
                else -> node("a$i", "Alpha")
            }
        }
        val scope = Any()
        val picker = RankedPickerNodes(scope, rows)
        for (term in listOf("Tok", "Toky", "Tokyo", "Tokyo-1", "To", "TOK", "Beta", "不存在", "不存在1", "")) {
            val query = picker.Search(term)
            if (term == "Toky") assertEquals(200, query.size)
            if (term == "To" || term == "TOK" || term == "Beta") assertEquals(rows.size, query.size)
            val expected = rows.filter { it.name.contains(term, true) || it.protocol.contains(term, true) }
            assertEquals(expected, query.run {})
        }
        picker.Search("Tok").run {}
        val newOrder = RankedPickerNodes(scope, rows.reversed())
        assertEquals(rows.size, newOrder.Search("Tokyo").size)
        assertEquals(picker.Search("Tokyo").run {}.reversed(), newOrder.Search("Tokyo").run {})
    }

    @Test fun changingAsciiCaseWhileExtendingASelectiveQueryReusesTheNarrowedCatalog() {
        val source = List(4096) { i -> node("id-$i", if (i < 4) "Tokyo-$i" else "London-$i") }
        var reads = 0
        val counted = object : AbstractList<ProxyNode>() {
            override val size = source.size
            override fun get(index: Int) = source[index].also { reads++ }
        }
        val picker = RankedPickerNodes(Any(), counted)
        val initial = picker.Search("tok").run {}
        assertEquals(4, initial.size)
        reads = 0
        assertEquals(initial, picker.Search("TOKY").run {})
        assertEquals("Case-only prefix edits must scan only the narrowed result", 4, reads)
    }

    @Test fun cancellationWideQueriesAndSplitSurrogatesDoNotSeedPrefixReuse() {
        val rows = List(1024) { node("$it", if (it == 0) "𐐀 Special" else "Common") }
        val picker = RankedPickerNodes(Any(), rows)
        var checks = 0
        assertThrows(CancellationException::class.java) {
            picker.Search("Spec").run { if (++checks == 9) throw CancellationException() }
        }
        assertEquals(rows.size, picker.Search("Special").size)
        picker.Search("Com").run {}
        assertEquals(rows.size, picker.Search("Common").size)
        picker.Search("𐐀".take(1)).run {}
        assertEquals(rows.size, picker.Search("𐐀").size)
        assertEquals(rows.take(1), picker.Search("𐐀").run {})
    }

    @Test fun displayedHintsMatchAlongsideNamesAndProtocolsWithoutSearchingPrivateIds() {
        val duplicates = listOf(
            node("private-one", "🇯🇵 Tokyo"), node("private-two", "🇺🇸 Tokyo"),
            node("private-three", "JP · Tokyo"), node("four", "Paris"), node("five", "Paris"),
        )
        for (rows in listOf(duplicates, duplicates + List(1100) { node("item-$it", "Other $it") })) {
            val hints = pickerNameHints(rows, "fixture")
            val reversed = rows.reversed()
            for (query in listOf("JP (2)", "jp (2) · tok", "· PARIS", "US", "#2", "2", "🇯🇵", "vless", "private-")) {
                val expected = reversed.filter { it.name.contains(query, true) || it.protocol.contains(query, true) ||
                    pickerDisplayName(it, hints).contains(query, true) }
                assertEquals(query, expected, filterNamedPickerRows(reversed, query, hints) {})
            }
        }
    }

    @Test fun completeFlagsNarrowTheNextEditAndCancelSafely() {
        val rows = List(8192) { node("id-$it", if (it % 64 == 0) "🇯🇵 Tokyo-$it" else "London-$it") }
        val picker = RankedPickerNodes(Any(), rows)
        val matches = picker.Search("🇯🇵").run {}
        assertEquals(128, matches.size)
        val refinement = picker.Search("🇯🇵 Tok")
        assertEquals(matches.size, refinement.size)
        assertThrows(CancellationException::class.java) {
            refinement.run { throw CancellationException() }
        }
        assertEquals(null, picker.Search("🇯🇵 Tok").cached)
        assertEquals(matches, refinement.run {})
        assertEquals(matches, picker.Search("🇯🇵").cached)
        assertEquals(rows.size, picker.Search("🇯🇵 " + "𐐀".take(1)).size)
    }

    @Test fun unmeasuredStarsPartitionStablyAndStayCancellable() {
        val rows = List(1025) { node("id-$it", "tie", if (it % 5 == 0) "old/provider" else "p") }
        for (stars in listOf(setOf("p/id-7", "p/id-1"), setOf("old/provider/id-10"), setOf("absent/x"),
            rows.map { "${it.subscriptionId}/${it.id}" }.toSet())) {
            for (only in listOf(false, true)) {
                assertEquals(previous(rows, stars, only, "") { null },
                    orderNamedPickerNodes(rows, stars, only, {}, null))
            }
        }
        var checks = 0
        assertThrows(CancellationException::class.java) {
            orderNamedPickerNodes(rows, setOf("p/id-1"), false, {
                if (++checks == 2) throw CancellationException()
            }, null)
        }
    }

    private fun previous(
        nodes: List<ProxyNode>, favorites: Set<String>, favoritesOnly: Boolean, query: String, scoreFor: (String) -> Int?,
    ): List<ProxyNode> = nodes.filter {
        (!favoritesOnly || "${it.subscriptionId}/${it.id}" in favorites) &&
            (query.isBlank() || it.name.contains(query, ignoreCase = true))
    }.sortedWith(
        compareBy<ProxyNode> { "${it.subscriptionId}/${it.id}" !in favorites }.thenBy {
            scoreFor(it.name) == null
        }.thenBy {
            scoreFor(it.name) ?: Int.MAX_VALUE
        }.thenBy { it.name },
    )

    @Test fun backspaceRestoresThePriorSubsetAndNeverCrossesRankings() {
        val rows = List(10_000) { node("$it", if (it % 100 == 0) "Osaka-$it" else "Berlin-$it") }
        val picker = RankedPickerNodes(Any(), rows)
        val first = picker.Search("Osaka").run {}
        picker.Search("Osaka-1").run {}
        org.junit.Assert.assertSame(first, picker.Search("Osaka").cached)
        assertEquals(null, picker.Search("Osa").cached)
        assertEquals(null, RankedPickerNodes(picker.scope, rows.reversed()).Search("Osaka").cached)
        assertThrows(CancellationException::class.java) {
            picker.Search("Osaka-2").run { throw CancellationException() }
        }
        assertEquals(null, picker.Search("Osaka-2").cached)
        assertEquals(first.filter { it.name.startsWith("Osaka-2") }, picker.Search("Osaka-2").run {})
    }
}
