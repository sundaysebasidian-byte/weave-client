package io.weave.client.core.diagnostics;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import org.junit.Test;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public class BoundedCoreResponseUtf8Test {
    @Test
    public void exactByteLimitAndUtf8SpanningReadChunksKeepTheSameText() throws IOException {
        String text = "\ufeff" + "a".repeat(8188) + "\ud83d\ude80/北京";
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        assertEquals(text, BoundedCoreResponse.readUtf8(new ByteArrayInputStream(bytes), bytes.length));
        assertEquals("", BoundedCoreResponse.readUtf8(new ByteArrayInputStream(new byte[0]), 0));
    }

    @Test
    public void byteClientKeepsRawBytesWhileTextClientKeepsReplacementDecoding() throws IOException {
        byte[] bytes = {'a', (byte) 0xc2, ' ', (byte) 0xe2, (byte) 0x82};
        assertEquals("a\ufffd \ufffd", BoundedCoreResponse.readUtf8(new ByteArrayInputStream(bytes), bytes.length));
        assertTrue(Arrays.equals(bytes,
                BoundedCoreResponse.readBytes(new ByteArrayInputStream(bytes), bytes.length)));
    }

    @Test
    public void oversizePrecedesLaterIoErrorButWithinLimitIoErrorIsUnchanged() {
        IOException failure = new IOException("fixture read interrupted");
        try {
            BoundedCoreResponse.readUtf8(malformedThenFails(failure), 0);
            fail("Oversize must be rejected at the first chunk");
        } catch (IllegalStateException expected) {
            assertEquals("Local response too large", expected.getMessage());
        } catch (IOException wrong) {
            throw new AssertionError("Oversize must take precedence", wrong);
        }

        try {
            BoundedCoreResponse.readUtf8(malformedThenFails(failure), 1);
            fail("An interrupted reply must not return decoded partial text");
        } catch (IOException actual) {
            assertSame(failure, actual);
        }
    }

    @Test
    public void controllerDecodesOnlyItsBodyAndKeepsTruncatedUtf8Replacement() throws IOException {
        byte[] prefix = "HTTP/1.0 200 OK\r\nX: 你好\r\n\r\n🚀".getBytes(StandardCharsets.UTF_8);
        byte[] wire = Arrays.copyOf(prefix, prefix.length + 2);
        wire[prefix.length] = (byte) 0xe2;
        wire[prefix.length + 1] = (byte) 0x82;
        InputStream shortReads = new ByteArrayInputStream(wire) {
            @Override public int read(byte[] target, int offset, int length) {
                return super.read(target, offset, Math.min(length, 3));
            }
        };
        assertEquals("🚀\ufffd", BoundedCoreResponse.readControllerBody(shortReads, wire.length, 200, 299));
    }

    @Test
    public void controllerPreservesTheExistingDecodedCharacterHeaderLimit() throws IOException {
        String prefix = "HTTP/1.0 200 OK\r\nX: ";
        String exact = prefix + "中".repeat(16_384 - prefix.length());
        byte[] wire = (exact + "\r\n\r\nbody").getBytes(StandardCharsets.UTF_8);
        assertEquals("body", BoundedCoreResponse.readControllerBody(new ByteArrayInputStream(wire), wire.length, 200, 299));

        byte[] tooLong = (exact + "中\r\n\r\nbody").getBytes(StandardCharsets.UTF_8);
        assertEquals("bad response headers", assertThrows(IOException.class, () ->
                BoundedCoreResponse.readControllerBody(new ByteArrayInputStream(tooLong), tooLong.length, 200, 299)).getMessage());
    }

    @Test
    public void controllerKeepsStatusAndWholeResponseByteCeiling() throws IOException {
        byte[] noBody = "HTTP/1.0 204 No Content\r\n\r\n".getBytes(StandardCharsets.UTF_8);
        assertEquals("", BoundedCoreResponse.readControllerBody(new ByteArrayInputStream(noBody), noBody.length, 200, 299));
        assertEquals("HTTP 204", assertThrows(IOException.class, () ->
                BoundedCoreResponse.readControllerBody(new ByteArrayInputStream(noBody), noBody.length, 200, 200)).getMessage());
        assertEquals("Local response too large", assertThrows(IllegalStateException.class, () ->
                BoundedCoreResponse.readControllerBody(new ByteArrayInputStream(noBody), noBody.length - 1, 200, 299)).getMessage());
    }

    private static InputStream malformedThenFails(IOException failure) {
        return new InputStream() {
            private boolean emitted;

            @Override public int read() {
                throw new AssertionError("Only bounded chunk reads are used");
            }

            @Override public int read(byte[] bytes, int offset, int length) throws IOException {
                if (emitted) throw failure;
                emitted = true;
                bytes[offset] = (byte) 0xc2;
                return 1;
            }

            @Override public void close() {
                throw new AssertionError("The caller owns the stream");
            }
        };
    }
}
