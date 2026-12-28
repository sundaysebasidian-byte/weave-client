package io.weave.client.core.diagnostics;
import static io.weave.client.core.diagnostics.LinkTimeline.Transport.*;
import static io.weave.client.core.diagnostics.LinkTimeline.Validation.*;
import static org.junit.Assert.*;
import org.junit.Test;

public class LinkTimelineTest {
    @Test public void rejectedObservationCannotCreateAnUnreadableHistory() {
        LinkTimeline journal = new LinkTimeline();
        for (LinkTimeline.Transport transport : LinkTimeline.Transport.values()) {
            for (LinkTimeline.Validation validation : LinkTimeline.Validation.values()) {
                String before = journal.encode();
                boolean changed = journal.observe(5, transport, validation);
                if (transport == NO_DEFAULT && validation != UNKNOWN) {
                    assertFalse(changed); assertEquals(before, journal.encode());
                }
                assertEquals(journal.encode(), LinkTimeline.decode(journal.encode()).encode());
            }
        }
    }
    @Test public void repeatedCallbacksDoNotInflateTheChart() {
        LinkTimeline j = new LinkTimeline();
        assertTrue(j.observe(1,WIFI,YES)); assertFalse(j.observe(3,WIFI,YES));
        assertTrue(j.observe(4,WIFI,NO)); assertTrue(j.observe(4,CELLULAR,YES));
        assertEquals(3,j.entries().size()); assertEquals(1,j.entries().get(0).minute);
    }
    @Test public void missingOrMalformedHeaderIsNotConsent() {
        for (String s : new String[]{"","on\n","WEAVE_LINK_TIMELINE_1","WEAVE_LINK_TIMELINE_1\n\n",
                "WEAVE_LINK_TIMELINE_1\n45,PRIVATE_SSID,YES\n","WEAVE_LINK_TIMELINE_1\n12,NO_DEFAULT,YES\n",
                "WEAVE_LINK_TIMELINE_1\n8,WIFI,NO\n7,ETHERNET,YES\n","WEAVE_LINK_TIMELINE_1\n01,WIFI,YES\n"})
            assertThrows(IllegalArgumentException.class, () -> LinkTimeline.decode(s));
        assertTrue(LinkTimeline.decode("WEAVE_LINK_TIMELINE_1\n").entries().isEmpty());
    }
    @Test public void canonicalDecodeRejectsOverflowUnicodeSeparatorsAndNoncanonicalTime() {
        String header = "WEAVE_LINK_TIMELINE_1\n";
        String valid = header + "0,WIFI,YES\n9223372036854775807,VPN_ONLY,UNKNOWN\n";
        assertEquals(valid, LinkTimeline.decode(valid).encode());
        for (String row : new String[]{"9223372036854775808,WIFI,YES\n", "-0,WIFI,YES\n",
                "+1,WIFI,YES\n", "01,WIFI,YES\n", "\u0661,WIFI,YES\n", "\uFF10,WIFI,YES\n",
                "1,WIFI,YES\r\n", "1,WIFI,YES,EXTRA\n", "1,WIFI,yes\n", "1,,YES\n",
                "1,WIFI,YES\n\n", "2,WIFI,YES\n1,CELLULAR,NO\n", "1,NO_DEFAULT,NO\n"})
            assertThrows(IllegalArgumentException.class, () -> LinkTimeline.decode(header + row));
    }
    @Test public void stableRoundTripAndNoOpaqueNetworkIdentifiers() {
        LinkTimeline j = new LinkTimeline();
        j.observe(22,WIFI,YES); j.observe(23,NO_DEFAULT,UNKNOWN);
        assertEquals("WEAVE_LINK_TIMELINE_1\n22,WIFI,YES\n23,NO_DEFAULT,UNKNOWN\n",j.encode());
        assertEquals(j.encode(), LinkTimeline.decode(j.encode()).encode());
    }
    @Test public void sevenDayLimitPrunesEvenWithoutAnIncomingChange() {
        LinkTimeline j = new LinkTimeline();
        j.observe(100,WIFI,YES); j.observe(101,CELLULAR,YES); j.observe(102,WIFI,YES);
        assertTrue(j.prune(100+7*24*60)); assertEquals(2,j.entries().size());
        assertTrue(j.prune(102+7*24*60)); assertTrue(j.entries().isEmpty());
    }
    @Test public void frequencyLimitAppliesToAvailableHistoryAndSerialization() {
        LinkTimeline j = new LinkTimeline();
        for(int i=0;i<99;i++) j.observe(10+i,i%2==0?WIFI:CELLULAR,YES);
        assertEquals(64,j.entries().size()); assertEquals(45,j.entries().get(0).minute);
        assertEquals(64,LinkTimeline.decode(j.encode()).entries().size());
        assertThrows(IllegalArgumentException.class,()->LinkTimeline.decode(j.encode()+"109,WIFI,YES\n"));
    }
    @Test public void rolledBackClockDoesNotExposeFutureHistory() {
        LinkTimeline j = new LinkTimeline(); j.observe(10,WIFI,YES); j.observe(20,CELLULAR,YES);
        j.observe(5,NO_DEFAULT,UNKNOWN);
        assertEquals(1,j.entries().size()); assertEquals(NO_DEFAULT,j.entries().get(0).transport);
    }
    @Test public void realTransportNotGuessedBehindVpnOrMultipleNetworks() {
        assertEquals(VPN_ONLY,LinkTimeline.transport(false,false,false,true));
        assertEquals(WIFI,LinkTimeline.transport(true,false,false,true));
        assertEquals(CELLULAR,LinkTimeline.transport(false,true,false,true));
        assertEquals(ETHERNET,LinkTimeline.transport(false,false,true,false));
        assertEquals(MULTIPLE,LinkTimeline.transport(true,true,false,true));
        assertEquals(OTHER,LinkTimeline.transport(false,false,false,false));
    }
    @Test public void invalidClockCannotPruneValidHistory() {
        LinkTimeline j = new LinkTimeline();
        assertTrue(j.observe(100, WIFI, YES));
        String before = j.encode();
        assertFalse(j.prune(-1));
        assertFalse(j.prune(Long.MIN_VALUE));
        assertEquals(before, j.encode());
        assertFalse(j.observe(-1, CELLULAR, NO));
        assertEquals(before, j.encode());
        assertTrue(j.observe(101, CELLULAR, NO));
        assertTrue(j.prune(100));
        assertEquals(before, j.encode());
    }
}
