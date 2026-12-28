package io.weave.client.benchmark

import io.weave.client.core.diagnostics.EvidenceAxis
import io.weave.client.core.diagnostics.EvidenceRoute
import io.weave.client.core.diagnostics.EvidenceRule
import io.weave.client.core.diagnostics.TrafficKey
import java.lang.management.ManagementFactory
import java.util.UUID
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Test

private val originalNodeKey = Regex("[0-9a-f]{8}-[0-9a-f]{4}-3[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}")
private fun validKeys() = List(192) { UUID.nameUUIDFromBytes("weave-node-key-$it".toByteArray(Charsets.UTF_8)).toString() }
private fun change(s: String, index: Int, c: Char) = s.toCharArray().also { it[index] = c }.concatToString()
private fun invalidKey(s: String, index: Int) = when (index % 6) {
    0 -> change(s, 8, '_')
    1 -> change(s, 14, '4')
    2 -> change(s, 19, '7')
    3 -> change(s, 0, 'G')
    4 -> change(s, 35, '\uFF10')
    else -> change(s, 35, '\n')
}
private fun verify(value: String) = assertEquals(originalNodeKey.matches(value), TrafficKey(EvidenceAxis.NODE, value).valid())

class B198NodeKeyParityTest {
    @Test fun exactLowercaseUuidV3RegexOracleIncludingMalformedUtf16() {
        val valid = validKeys()
        val chars = ("0123456789abcdefABCDEF-+_: .\n\r\t\u0000\u00a0\uFF10\u0661\u2028\u2029\uD800\uDC00").toCharArray()
        var count=0
        for (s in valid) { verify(s); count++ }
        for (s in valid.take(8)) {
            for (i in s.indices) for (c in chars) { verify(change(s,i,c)); count++ }
            for (n in 0..40) { verify(s.take(n)); verify(s+"x".repeat(n)); count+=2 }
            for (x in listOf("\n", "\r", "\u0000", "\uD800", "\uDC00", "\uFF10", " ")) {
                verify(x+s);verify(s+x);count+=2
            }
        }
        val rng=Random(198)
        repeat(12000) { i ->
            val s=if(i%2==0) List(rng.nextInt(0,80)) { rng.nextInt(65536).toChar() }.joinToString("")
                else change(valid[i%valid.size],rng.nextInt(36),rng.nextInt(65536).toChar())
            verify(s);count++
        }
        for (x in EvidenceRoute.entries) check(TrafficKey(EvidenceAxis.ROUTE,x.name).valid())
        for (x in EvidenceRule.entries) check(TrafficKey(EvidenceAxis.RULE,x.name).valid())
        check(!TrafficKey(EvidenceAxis.ROUTE,"unknown-lowercase").valid())
        check(!TrafficKey(EvidenceAxis.RULE,"unknown-lowercase").valid())
        println("B198-UUID-PARITY exactOracleCases=$count routeRuleUnchanged=1")
    }
}
internal fun runNodeKeyProfile(fork: Int) {
    val runtime=ManagementFactory.getRuntimeMXBean()
    val worker=System.getProperty("org.gradle.test.worker")?:error("missing actual worker")
    val klass="B198Q${(87+fork).toString().padStart(3,'0')}"
    println("B198-Q-WORKER class=$klass kind=general scope=uuid-key warmup=100 fork=$fork worker=$worker pid=${runtime.name.substringBefore('@')} start=${runtime.startTime}")
    val valid=validKeys()
    val inputs=listOf(
        "uuid-valid-192" to valid,
        "uuid-mixed-192" to valid.mapIndexed { i,s->if(i%2==0)s else invalidKey(s,i) },
        "uuid-invalid-short-192" to valid.mapIndexed { i,s->if(i%2==0)s.take(i%35) else s+"x" },
        "uuid-invalid-36-192" to valid.mapIndexed { i,s->invalidKey(s,i) })
    val host=B198HostPairs()
    for((label,names) in inputs) {
        val keys=names.map { TrafficKey(EvidenceAxis.NODE,it) }
        for(k in keys) verify(k.name)
        fun work(old:Boolean):Int { var n=0;repeat(16){ for(k in keys) if(if(old) originalNodeKey.matches(k.name) else k.valid()) n++ };return n }
        host.run(label,{work(true)},{work(false)})
    }
}
