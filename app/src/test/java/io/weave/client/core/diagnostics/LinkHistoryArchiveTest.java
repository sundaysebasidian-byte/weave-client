package io.weave.client.core.diagnostics;

import java.io.IOException;
import static org.junit.Assert.*;
import org.junit.Test;

/** Rebuilds the gate across changes of foreground/process, with independent write failures. */
public class LinkHistoryArchiveTest {
    private static class Disk implements LinkHistoryArchive.Storage {
        boolean allowed, refuseErase, refuseRevoke, refuseRead;
        String data; int reads, writes, erases;
        public boolean hasConsent() { return allowed; }
        public void setConsent(boolean enabled) throws IOException {
            if (!enabled && refuseRevoke) throw new IOException("cannot revoke");
            allowed=enabled;
        }
        public String readHistory() throws IOException {
            reads++;
            if (refuseRead) throw new IOException("synthetic temporary read failure");
            return data;
        }
        public void writeHistory(String raw){ writes++; data=raw; }
        public void eraseHistory() throws IOException {
            if (refuseErase) throw new IOException("cannot erase");
            erases++; data=null;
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

    @Test public void optingBackInStartsEmptyRegardlessOfOrphanedBytesOrPreviousStorageFailures() throws Exception {
        for (int mask=0; mask<8; mask++) for (String orphan : new String[]{"", "synthetic leftover", null}) {
            Disk d = new Disk();
            LinkHistoryArchive gate = new LinkHistoryArchive(d);
            gate.enable();
            d.data = orphan;
            d.refuseRevoke = (mask & 1) != 0;
            d.refuseErase = (mask & 2) != 0;
            try {
                gate.disable();
                assertFalse(d.refuseRevoke || d.refuseErase);
            } catch (IOException expected) {
                assertTrue(d.refuseRevoke || d.refuseErase);
            }
            d.refuseRevoke = d.refuseErase = false;
            // A successful retry makes revocation durable before any later reader starts.
            assertNull(gate.load());
            assertFalse(d.allowed);
            if ((mask & 4) != 0) gate = new LinkHistoryArchive(d);
            d.data = orphan; // independently reintroduced non-authoritative file
            int readsBefore = d.reads;
            assertTrue(gate.enable().entries().isEmpty());
            assertEquals(readsBefore, d.reads);
            assertTrue(new LinkHistoryArchive(d).load().entries().isEmpty());
        }
    }

    @Test public void retryAfterStorageFailureDoesNotChangePreviouslySavedHistory() throws Exception {
        for (int entries : new int[]{0, 1, 2, 7, 63, 64}) for (int retryCount=1; retryCount<=5; retryCount++) {
            for (boolean restart : new boolean[]{false, true}) {
                Disk disk = new Disk();
                LinkHistoryArchive original = new LinkHistoryArchive(disk);
                LinkTimeline fixture = original.enable();
                for (int i=0;i<entries;i++) fixture.observe(100+i, LinkTimeline.Transport.OTHER,
                    i % 2 == 0 ? LinkTimeline.Validation.YES : LinkTimeline.Validation.NO);
                String saved = fixture.encode();
                disk.writeHistory(saved);
                int writes = disk.writes;
                disk.refuseRead = true;
                for (int i=0;i<retryCount;i++) {
                    LinkHistoryArchive check = restart ? new LinkHistoryArchive(disk) : original;
                    assertThrows(IOException.class, check::load);
                    assertEquals(saved, disk.data);
                    assertTrue(disk.allowed);
                    assertEquals(writes, disk.writes);
                    assertEquals(0, disk.erases);
                }
                disk.refuseRead = false;
                LinkHistoryArchive recovered = restart ? new LinkHistoryArchive(disk) : original;
                assertEquals(saved, recovered.load().encode());
                assertEquals(1+retryCount, disk.reads);
                assertEquals(writes, disk.writes);
                assertEquals(0, disk.erases);
            }
        }
    }
}
