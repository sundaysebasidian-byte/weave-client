package io.weave.client.core.diagnostics;

import java.io.IOException;
import static org.junit.Assert.*;
import org.junit.Test;

/** Rebuilds the gate across changes of foreground/process, with independent write failures. */
public class LinkHistoryArchiveTest {
    private static class Disk implements LinkHistoryArchive.Storage {
        boolean allowed, refuseErase, refuseRevoke;
        String data; int reads;
        public boolean hasConsent() { return allowed; }
        public void setConsent(boolean enabled) throws IOException {
            if (!enabled && refuseRevoke) throw new IOException("cannot revoke");
            allowed=enabled;
        }
        public String readHistory(){ reads++; return data; }
        public void writeHistory(String raw){data=raw;}
        public void eraseHistory() throws IOException {
            if (refuseErase) throw new IOException("cannot erase");
            data=null;
        }
    }
    @Test public void failedWipeCannotReviveConsentOnForegroundOrInANewProcess() throws Exception {
        Disk d = new Disk(); LinkHistoryArchive gate=new LinkHistoryArchive(d);
        LinkTimeline j=gate.enable(); j.observe(9,LinkTimeline.Transport.WIFI,LinkTimeline.Validation.YES);
        d.writeHistory(j.encode()); assertTrue(d.allowed); d.refuseErase=true;
        assertThrows(IOException.class, gate::disable);
        assertFalse(d.allowed); assertNotNull(d.data);
        assertThrows(IOException.class, gate::load);  // foreground again: no old sample is read
        LinkHistoryArchive rebuilt=new LinkHistoryArchive(d);
        assertThrows(IOException.class, rebuilt::load);
        assertEquals(0,d.reads);
        d.refuseErase=false; assertNull(rebuilt.load()); assertNull(d.data); assertFalse(d.allowed);
        assertNotNull(rebuilt.enable()); assertTrue(d.allowed); assertTrue(rebuilt.load().entries().isEmpty());
    }
    @Test public void orphanedValidDataIsNotConsent() throws Exception {
        Disk d=new Disk();
        LinkTimeline j=new LinkTimeline(); j.observe(3,LinkTimeline.Transport.CELLULAR, LinkTimeline.Validation.NO);
        d.data=j.encode(); assertNull(new LinkHistoryArchive(d).load());
        assertNull(d.data); assertEquals(0,d.reads);
    }
    @Test public void missingArchiveNeverReenablesItselfOnStaleConsent() throws Exception {
        Disk d=new Disk(); LinkHistoryArchive gate=new LinkHistoryArchive(d); gate.enable();
        d.refuseRevoke=true;
        assertThrows(IOException.class,gate::disable); assertNull(d.data);
        assertNull(new LinkHistoryArchive(d).load());
    }
}
