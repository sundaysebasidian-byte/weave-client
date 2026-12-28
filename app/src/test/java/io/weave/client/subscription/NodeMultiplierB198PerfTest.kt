package io.weave.client.subscription

import io.weave.client.benchmark.B198HostPairs
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Test

private const val NUMBER = """([0-9]{1,5}(?:\.[0-9]{1,4})?)"""
private const val MULTIPLIER_SUFFIX = '倍'
private val multiplierPattern = Regex(
    """(?<![A-Za-z0-9.])(?:$NUMBER\s*[xX×$MULTIPLIER_SUFFIX]|[xX×]\s*$NUMBER)(?![A-Za-z0-9.])""",
)

private fun priorMultiplier(name: String): Double? {
    var value: Double? = null
    for (match in multiplierPattern.findAll(name)) {
        val next = (match.groups[1] ?: match.groups[2])?.value?.toDoubleOrNull() ?: return null
        if (next <= 0 || value != null && value != next) return null
        value = next
    }
    return value
}

class NodeMultiplierB198PerfTest {
    @Test fun actualMatcherParityAndHostWork() {
        val pairs=B198HostPairs();val rng=Random(198)
        val examples=listOf("Tokyo","🇯🇵 Tokyo 1.5×","x1 and 1倍","x1 and x2","AB1.5x","1.23456x",
            "上海 12倍","x 0","x123456", "x 1.0019","foo.x2","x1.2.3","a×2","مرحبا", "x1 and x1")
        for(s in examples)assertEquals(priorMultiplier(s),nodeMultiplier(s))
        repeat(8005){
            val s=examples[rng.nextInt(examples.size)]+List(rng.nextInt(0,8)){
                " a9x×倍._ "[rng.nextInt(" a9x×倍._ ".length)]}.joinToString("")
            assertEquals(priorMultiplier(s),nodeMultiplier(s))
        }
        val cohorts=mapOf(
            "plain" to List(1024){"region node $it"},
            "mixed" to List(1024){examples[it%examples.size]+" #$it"},
            "rated" to List(1024){"node $it ${it%97+1}.25×"}
        )
        for((name,rows) in cohorts){
            fun run(prior:Boolean):List<Double?> {var out=emptyList<Double?>();repeat(40){out=rows.map{if(prior)priorMultiplier(it)else nodeMultiplier(it)}};return out}
            pairs.run("multiplier-$name",{run(true)},{run(false)})
        }
    }
}
