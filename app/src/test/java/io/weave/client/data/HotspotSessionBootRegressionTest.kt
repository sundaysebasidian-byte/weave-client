package io.weave.client.data

import org.junit.Assert.*
import org.junit.Test

class HotspotSessionBootRegressionTest {
    @Test fun unknownCounterNeverRemembersAHotspotForRestart() {
        for (boot in listOf(-1, -2, Int.MIN_VALUE)) {
            assertNull(HotspotSessionPolicy.remember(true, false, { boot }, { error("unneeded clock") }))
            assertNull(HotspotSessionPolicy.remember(true, true, { boot }, { error("unproven boot") }))
        }
    }

    @Test fun legacyUnknownBootMarkerCannotAuthorizeAutomaticReturn() {
        for (record in listOf("-1:0", "-1:1234", "-2:0", "7:0", "7:1234", null)) {
            assertFalse(HotspotSessionPolicy.canReturn(record, 1234, { -1 }))
        }
        assertFalse(HotspotSessionPolicy.canReturn("-2:0", 1234, { -2 }))
        assertFalse(HotspotSessionPolicy.canReturn("-1:0", 1234, { 8 }))
    }

    @Test fun unavailableCounterClearsRememberedSessionAndCannotAuthorize() {
        val unavailable = { throw SecurityException("boot unavailable") }
        assertNull(HotspotSessionPolicy.remember(true, false, unavailable, { error("unproven clock") }))
        assertFalse(HotspotSessionPolicy.canReturn("9:0", 1234, unavailable))
        assertFalse(HotspotSessionPolicy.canReturn("-1:0", 1234, unavailable))
        assertNull(HotspotSessionPolicy.remember(false, true, unavailable, { error("manual off") }))
    }

    @Test fun knownBootIdentityStillReturnsAndManualOffNeedsNoClock() {
        for (boot in listOf(0,1,9,Int.MAX_VALUE)) {
            val record=HotspotSessionPolicy.remember(true,false,{boot},{error("active needs no time")})
            assertEquals("$boot:0",record)
            assertTrue(HotspotSessionPolicy.canReturn(record,1234,{boot}))
        }
        assertNull(HotspotSessionPolicy.remember(false,false,{error("off needs no boot")},{error("off needs no clock")}))
        assertFalse(HotspotSessionPolicy.canReturn("8:0",1234,{9}))
    }

    @Test fun knownBootClosedSessionKeepsExactPriorTenMinuteWindow() {
        var reads = 0
        val record = HotspotSessionPolicy.remember(true,true,{8},{++reads;1000L})
        assertEquals("8:1000",record)
        assertEquals(1,reads)
        assertFalse(HotspotSessionPolicy.canReturn(record,999,{8}))
        assertTrue(HotspotSessionPolicy.canReturn(record,1000,{8}))
        assertTrue(HotspotSessionPolicy.canReturn(record,601000,{8}))
        assertFalse(HotspotSessionPolicy.canReturn(record,601001,{8}))
        assertFalse(HotspotSessionPolicy.canReturn(record,1000,{9}))
        for (invalid in listOf(null, "", "8", "x:0", "8:x")) assertFalse(HotspotSessionPolicy.canReturn(invalid,1234,{8}))
    }
}
