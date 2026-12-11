package io.weave.client.subscription;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.IOException;
import java.util.Arrays;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;

/** Decodes exactly the populated bytes without copying the complete subscription again. */
final class LocalSubscriptionBuffer extends ByteArrayOutputStream {
    LocalSubscriptionBuffer(int initialBytes) {
        super(initialBytes);
    }

    /** Read directly into the owned buffer. Only grow after an actual next byte, never past limit.
     * Null means an excess byte was present. The caller retains ownership of the stream. */
    static LocalSubscriptionBuffer readBounded(InputStream input, int limit, Runnable checkActive) throws IOException {
        LocalSubscriptionBuffer output = new LocalSubscriptionBuffer(Math.min(4096, limit));
        while (true) {
            checkActive.run();
            if (output.count < output.buf.length) {
                int n = input.read(output.buf, output.count, Math.min(8192, output.buf.length - output.count));
                if (n < 0) return output;
                if (n > 0) {
                    output.count += n;
                    continue;
                }
                checkActive.run();
            }
            int next = input.read();
            if (next < 0) return output;
            if (output.count == limit) return null;
            if (output.count == output.buf.length) {
                int additional = Math.min(limit - output.count, Math.max(output.count, 32 * 1024 - output.count));
                output.buf = Arrays.copyOf(output.buf, output.count + additional);
            }
            output.buf[output.count++] = (byte) next;
        }
    }

    synchronized String decodeUtf8() throws CharacterCodingException {
        return decodeUtf8(0);
    }

    /** Skip just the leading BOM of local files before decoding, not a second full String copy. */
    synchronized String decodeLocalUtf8() throws CharacterCodingException {
        int start = count >= 3 && buf[0] == (byte) 0xef && buf[1] == (byte) 0xbb && buf[2] == (byte) 0xbf ? 3 : 0;
        return decodeUtf8(start);
    }

    private String decodeUtf8(int start) throws CharacterCodingException {
        // ASCII exports and Base64 envelopes need no decoder or payload-sized char buffer.
        for (int i = start; i < count; i++) {
            if (buf[i] < 0) return decodeMultibyte(start);
        }
        return new String(buf, start, count - start, StandardCharsets.US_ASCII);
    }

    private String decodeMultibyte(int start) throws CharacterCodingException {
        return StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(buf, start, count - start))
                .toString();
    }
}
