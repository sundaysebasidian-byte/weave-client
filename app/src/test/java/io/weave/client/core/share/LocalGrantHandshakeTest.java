package io.weave.client.core.share;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import org.junit.Test;
import static org.junit.Assert.*;

public class LocalGrantHandshakeTest {
    private final ByteArrayOutputStream written = new ByteArrayOutputStream();
    private boolean verify(boolean owned, byte... reply) throws Exception {
        return LocalGrantHandshake.verify(new ByteArrayInputStream(reply), written, () -> owned, "fixture", "test");
    }
    @Test public void appliedReceiptSeparatesEndpointIdentityAndCredential() {
        String original = ConfiguredGrant.receipt("10.0.0.1", "first", "test");
        assertEquals(original, ConfiguredGrant.receipt("10.0.0.1", "first", "test"));
        assertNotEquals(original, ConfiguredGrant.receipt("10.0.0.2", "first", "test"));
        assertNotEquals(original, ConfiguredGrant.receipt("10.0.0.1", "second", "test"));
        assertNotEquals(original, ConfiguredGrant.receipt("10.0.0.1", "first", "different"));
        assertEquals(43, original.length());
    }
    @Test public void unknownOwnerSendsNothing() throws Exception {
        assertFalse(verify(false, (byte)5, (byte)2, (byte)1, (byte)0));
        assertEquals(0, written.size());
    }
    @Test public void noPasswordMethodDoesNotSendCredential() throws Exception {
        assertFalse(verify(true, (byte)5, (byte)0));
        assertArrayEquals(new byte[]{5,1,2}, written.toByteArray());
    }
    @Test public void exactAcceptedGrantAndNoProxyRequest() throws Exception {
        assertTrue(verify(true, (byte)5, (byte)2, (byte)1, (byte)0));
        assertArrayEquals(new byte[]{5,1,2,1,7,'f','i','x','t','u','r','e',4,'t','e','s','t'}, written.toByteArray());
    }
    @Test public void rejectedGrantNeverConfirmed() throws Exception {
        assertFalse(verify(true, (byte)5, (byte)2, (byte)1, (byte)1));
    }
    @Test public void incompleteHandshakeNeverConfirmed() throws Exception {
        assertFalse(verify(true, (byte)5, (byte)2, (byte)1));
    }
}
