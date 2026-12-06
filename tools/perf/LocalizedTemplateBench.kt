package io.weave.client.ui

import java.io.File
import java.util.Base64
import kotlin.system.measureNanoTime

// Compile alongside the production class and the base revision with only its class name changed
// to BaselineLocale. Input lines are UTF-8/base64 dynamic templates from the shipped catalogs.
private data class Sample(val key: String, val args: Array<Pair<String, String>>)
@Volatile private var sink = 0L

fun main(args: Array<String>) {
    val templates = File(args.single()).readLines().map { Base64.getDecoder().decode(it).toString(Charsets.UTF_8) }
    val entries = templates.indices.associate { "dynamic:$it" to templates[it] }
    val old = BaselineLocale("bench", entries)
    val fresh = StagedComposeLocale("bench", entries)
    val slot = Regex("""[{]([A-Za-z_][A-Za-z0-9_]*)[}]""")
    val samples = templates.mapIndexed { i, text ->
        Sample(i.toString(), slot.findAll(text).map { it.groupValues[1] }.distinct().map { it to "数据{$it}·☎" }.toList().toTypedArray())
    }
    for ((key, values) in samples) check(old.format(key, *values) == fresh.format(key, *values))
    val before = LongArray(9)
    val after = LongArray(9)
    for (i in -4..8) {
        for (legacy in listOf(i % 2 == 0, i % 2 != 0)) {
            val elapsed = measureNanoTime {
                var total = 0L
                repeat(60) {
                    for ((key, values) in samples)
                        total += (if (legacy) old.format(key, *values) else fresh.format(key, *values)).hashCode()
                }
                sink = total
            }
            if (i >= 0) (if (legacy) before else after)[i] = elapsed
        }
    }
    println("templates=${samples.size} calls=${samples.size * 60} pairs=9 " +
        "baseline_ms=${before.sorted()[4]/1e6} candidate_ms=${after.sorted()[4]/1e6}")
}
