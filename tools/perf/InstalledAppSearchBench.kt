package io.weave.client.ui

import io.weave.client.apps.InstalledApp
import kotlin.system.measureNanoTime

/** Host-only search work. The picker delay is reported separately and never slept here. */
fun main() {
    val apps = List(4096) { InstalledApp("fixture.pkg.$it", "Editor $it", "E", 0) }
    val workloads = mapOf(
        "backspace" to listOf("editor 31", "editor 317", "editor 31", "editor 318"),
        "unrelated" to listOf("editor 31", "editor 17", "editor 99", "editor 15"),
    )
    for ((name, edits) in workloads) {
        val search = InstalledAppSearch(apps)
        val expected = edits.map { matchingInstalledApps(apps, it) {} }
        edits.forEachIndexed { i, term -> check(search.query(term).run {} == expected[i]) }
        var rows = 0L
        var delay = 0L
        fun batch(): Long = measureNanoTime {
            repeat(32) {
                for (term in edits) {
                    val query = search.query(term)
                    delay += query.debounceMillis
                    rows += query.run {}.size
                }
            }
        }
        repeat(12) { batch() }
        rows = 0
        delay = 0
        val samples = List(31) { batch() / (32 * edits.size) }.sorted()
        check(rows == 31L * 32 * expected.sumOf { it.size })
        println("$name median_ns_per_edit=${samples[15]} planned_delay_ms_per_sequence=${delay / (31 * 32)} rows=$rows")
    }
}
