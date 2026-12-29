package io.weave.client.core.diagnostics
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Test

class EvidenceRouteTerminalBoundaryTest {
    private val reference = Regex("weave:[0-9A-Fa-f]{8}:.+")
    private fun expected(value: String?): EvidenceRoute = when(value) {
        "DIRECT", "WEAVE-DIRECT" -> EvidenceRoute.DIRECT
        "REJECT", "REJECT-DROP" -> EvidenceRoute.REJECT
        else -> if(value != null && reference.matches(value)) EvidenceRoute.PROXY else EvidenceRoute.UNKNOWN
    }
    @Test fun preservesEveryBmpSuffixAndHexPosition() {
        for (i in 0..65535) {
            val c=i.toChar(); val suffix="weave:0123aBcD:$c";assertEquals(expected(suffix),evidenceRoute(suffix))
            val hex="weave:0123aBc$c:xyz";assertEquals(expected(hex),evidenceRoute(hex))
        }
    }
    @Test fun preservesMalformedAliasesAndActualTerminalNames() {
        val r=Random(206);val fixed=listOf(null,"DIRECT","WEAVE-DIRECT","REJECT","REJECT-DROP","direct","","weave:01234567:","weave:01234567:节点😀","weave:01234567:one\r\ntwo","weave:01234567:😀\u2028x")
        for (x in fixed) assertEquals(expected(x),evidenceRoute(x))
        repeat(6000) { val c=buildString {repeat(r.nextInt(0,64)){append(r.nextInt(65536).toChar())}};val x=when(it%3){0->"weave:01abCDEf:$c";1->"weave:$c:x";else->c};assertEquals(expected(x),evidenceRoute(x)) }
    }
}
