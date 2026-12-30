package io.weave.client.core.diagnostics
import org.junit.Assert.*
import org.junit.Test
class LeakNoRouteTest {
    private fun test(a:LeakPath,b:LeakPath):LeakResult =
        LeakReport.of(LeakEvidence(a,b,emptySet(),emptySet(),false,emptyList(),null,null,null),1)
            .results.single{it.finding.name.startsWith("TUNNEL_")}
    @Test fun noRouteCannotClaimTunnelProtection() {
        val row=test(LeakPath.NONE,LeakPath.NONE)
        assertEquals("TUNNEL_UNKNOWN",row.finding.name)
        assertEquals(LeakVerdict.UNKNOWN,row.finding.verdict)
        assertTrue(row.evidence.isEmpty())
    }
    @Test fun allRemainingEightSourceRouteCombinationsKeepOriginalMeaning() {
        for(a in LeakPath.entries) for(b in LeakPath.entries) {
            if(a==LeakPath.NONE && b==LeakPath.NONE)continue
            val row=test(a,b);val expected=if(a==LeakPath.OUTSIDE||b==LeakPath.OUTSIDE)"TUNNEL_BYPASSED" else if(a==LeakPath.TUNNEL&&b==LeakPath.TUNNEL)"TUNNEL_ALL" else "TUNNEL_ONE_FAMILY"
            assertEquals(expected,row.finding.name);assertEquals(if(expected=="TUNNEL_BYPASSED")LeakVerdict.LEAK else LeakVerdict.SAFE,row.finding.verdict)
        }
    }
}
