package io.weave.client.benchmark

import io.weave.client.core.diagnostics.EvidenceRoute
import io.weave.client.core.diagnostics.evidenceRoute
import java.lang.management.ManagementFactory
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Test

private val priorProviderTerminal = Regex("weave:[0-9A-Fa-f]{8}:.+")
private fun priorRoute(terminal: String?): EvidenceRoute = when (terminal) {
    "DIRECT", "WEAVE-DIRECT" -> EvidenceRoute.DIRECT
    "REJECT", "REJECT-DROP" -> EvidenceRoute.REJECT
    else -> if (terminal != null && priorProviderTerminal.matches(terminal)) EvidenceRoute.PROXY else EvidenceRoute.UNKNOWN
}
private fun verifyRoute(value: String?)=assertEquals(priorRoute(value),evidenceRoute(value))
private fun routeChange(s:String,index:Int,c:Char)=s.toCharArray().also{it[index]=c}.concatToString()
private val endings=listOf("node", "香港 01", "ümlaut", "🙂", "\uD800", "\uDC00", "a\u0000b", "x\u000By", "x\u000Cy", "\t", ":", "  ")
private val breaks=listOf("\n","\r","\r\n","\u0085","\u2028","\u2029")
private fun validRoute(i:Int)="weave:${i.toString(16).padStart(8,'0')}:${endings[i%endings.size]}"
private fun invalidRoute(i:Int):String?=when(i%8){
    0->"WEAVE:abcd0123:node";1->"weave:abcd012z:node";2->"weave:abcd0123:";3->"weave:abcd0123";
    4->"weave:abcd0123:prefix${breaks[(i/8)%breaks.size]}suffix";5->"weave:abcd012:node";6->null;else->"ordinary-node-$i"
}
class B198RouteClassifierParityTest {
    @Test fun exactPublishedPatternAcrossUtf16AndLineTerminators() {
        var cases=0
        val explicit=listOf(null,"","DIRECT","WEAVE-DIRECT","REJECT","REJECT-DROP","direct","weave-direct",
            "weave:00000000:node","weave:FFFFFFFF:node","weave:abcdef01:","weave:abcd0123:🙂","weave:abcd0123:\uD800",
            "weave:abcd0123:\uDC00","weave:abcd0123:a\u0000b","weave:abcd0123: \t","weave:abcd0123:node\r\n","weave:abcd0123:node\u0085")
        for(s in explicit){verifyRoute(s);cases++}
        for(i in 0 until 192){verifyRoute(validRoute(i));verifyRoute(invalidRoute(i));cases+=2}
        for(suffix in endings)for(line in breaks)for(pos in 0..suffix.length){
            verifyRoute("weave:abcd0123:"+suffix.substring(0,pos)+line+suffix.substring(pos));cases++
        }
        val original="weave:aBcD0123:node🙂"
        val chars=("0123456789abcdefABCDEFgGzZ-:+_ .\n\r\t\u0085\u2028\u2029\u0000\uFF10\uD800\uDC00").toCharArray()
        for(i in original.indices)for(c in chars){verifyRoute(routeChange(original,i,c));cases++}
        for(i in 0..original.length){verifyRoute(original.take(i));verifyRoute("x"+original.take(i));cases+=2}
        val rng=Random(398)
        repeat(24000){i->
            val s=when(i%4){
                0->List(rng.nextInt(0,64)){rng.nextInt(65536).toChar()}.joinToString("")
                1->"weave:abcd0123:"+List(rng.nextInt(0,64)){rng.nextInt(65536).toChar()}.joinToString("")
                2->routeChange(original,rng.nextInt(original.length),rng.nextInt(65536).toChar())
                else->validRoute(i)+breaks[i%breaks.size]
            };verifyRoute(s);cases++
        }
        println("B198-ROUTE-PARITY exactOracleCases=$cases")
    }
}
internal fun runRouteProfile(fork:Int){
    val runtime=ManagementFactory.getRuntimeMXBean();val worker=System.getProperty("org.gradle.test.worker")?:error("worker")
    println("B198-Q-WORKER class=B198Q${(90+fork).toString().padStart(3,'0')} kind=general scope=route-classifier warmup=100 fork=$fork worker=$worker pid=${runtime.name.substringBefore('@')} start=${runtime.startTime}")
    val plain=listOf("DIRECT","WEAVE-DIRECT","REJECT","REJECT-DROP")
    val cases=listOf("route-provider-192" to List(192){validRoute(it)},"route-mixed-192" to List(192){i->when(i%4){0->validRoute(i);1->plain[i%plain.size];2->invalidRoute(i);else->validRoute(i)}},
        "route-invalid-192" to List(192){invalidRoute(it)},"route-direct-192" to List(192){plain[it%plain.size]})
    val host=B198HostPairs()
    for((label,rows) in cases){for(row in rows)verifyRoute(row);fun work(old:Boolean):Int{var out=0;repeat(16){for(row in rows)out+=(if(old)priorRoute(row)else evidenceRoute(row)).ordinal};return out};host.run(label,{work(true)},{work(false)})}
}
