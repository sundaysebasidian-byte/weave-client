package io.weave.client.ui

import io.weave.client.domain.ProxyNode
import kotlin.system.measureNanoTime

/** CPU work per edit, excluding UI, ranking, coroutine scheduling and debounce. */
fun main() {
    val rows = List(8192) { index ->
        val city = if (index % 64 == 0) "🇯🇵 Tokyo" else "London"
        ProxyNode("node-$index", "$city-$index", "", "fixture", "VLESS", null)
    }
    val sequences = mapOf(
        "flag" to listOf("🇯🇵", "🇯🇵 T", "🇯🇵 To", "🇯🇵 T"),
        "text" to listOf("Tokyo", "Tokyo-", "Tokyo-1", "Tokyo-"),
        "unrelated" to listOf("London-4", "London-1", "London-9", "London-7"),
    )
    for ((name, terms) in sequences) {
        val picker = RankedPickerNodes(Any(), rows)
        val expected = terms.map { term ->
            rows.filter { it.name.contains(term, true) || it.protocol.contains(term, true) }
        }
        terms.forEachIndexed { i, term -> check(picker.Search(term).run {} == expected[i]) }
        var matches = 0L
        var candidates = 0L
        fun batch(): Long = measureNanoTime {
            repeat(8) {
                for (term in terms) {
                    val search = picker.Search(term)
                    if (search.cached == null) candidates += search.size
                    matches += search.run {}.size
                }
            }
        }
        repeat(10) { batch() }
        matches = 0
        candidates = 0
        val times = List(21) { batch() / (8 * terms.size) }.sorted()
        check(matches == 21L * 8 * expected.sumOf { it.size })
        println("$name median_ns_per_edit=${times[10]} rows_per_sequence=${candidates / (21 * 8)} matches=$matches")
    }
}
