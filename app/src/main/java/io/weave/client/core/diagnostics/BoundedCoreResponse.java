package io.weave.client.core.diagnostics;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/** Buffers non-streaming controller replies up to the caller's byte limit. */
final class BoundedCoreResponse {
    private BoundedCoreResponse() {}

    static String readUtf8(InputStream input, int limit) throws IOException {
        Reply reply = read(input, limit);
        return new String(reply.bytes, 0, reply.length, StandardCharsets.UTF_8);
    }

    static String readControllerBody(InputStream input, int limit, int successMin, int successMax) throws IOException {
        Reply reply = read(input, limit);
        final int maxHeaderChars = 16 * 1024;
        // Delimiters are ASCII. Preserve the old decoded-character limit without
        // decoding and copying the full JSON document just to find its boundary.
        int scanEnd = Math.min(reply.length - 4, maxHeaderChars * 4);
        int statusEnd = -1;
        int separator = -1;
        for (int i = 0; i <= scanEnd; i++) {
            if (reply.bytes[i] != '\r' || reply.bytes[i + 1] != '\n') continue;
            if (statusEnd < 0) statusEnd = i;
            if (reply.bytes[i + 2] == '\r' && reply.bytes[i + 3] == '\n') {
                separator = i;
                break;
            }
        }
        if (separator < 0 || (separator > maxHeaderChars &&
                new String(reply.bytes, 0, separator, StandardCharsets.UTF_8).length() > maxHeaderChars)) {
            throw new IOException("bad response headers");
        }
        int status = BoundedLogLineReader.httpStatus(new String(reply.bytes, 0, statusEnd, StandardCharsets.UTF_8));
        if (status < successMin || status > successMax) throw new IOException("HTTP " + status);
        int start = separator + 4;
        return new String(reply.bytes, start, reply.length - start, StandardCharsets.UTF_8);
    }

    static byte[] readBytes(InputStream input, int limit) throws IOException {
        Reply reply = read(input, limit);
        return reply.bytes.length == reply.length ? reply.bytes : Arrays.copyOf(reply.bytes, reply.length);
    }

    private static Reply read(InputStream input, int limit) throws IOException {
        if (limit < 0) throw new IllegalArgumentException("Negative response limit");
        // Common controller status/counter replies fit a small initial buffer.
        // On overflow, resume the previous 8 KiB capacity and growth policy.
        int initialCapacity = Math.min(8192, limit);
        byte[] buffer = new byte[Math.min(256, initialCapacity)];
        int size = 0;
        byte[] probe = null;
        while (true) {
            if (size < buffer.length) {
                int count = input.read(buffer, size, buffer.length - size);
                if (count < 0) return new Reply(buffer, size);
                if (count > 0) {
                    size += count;
                    continue;
                }
            }

            int next;
            if (size < buffer.length) {
                // Recover from a zero-length bulk read on a stream that can still return a byte.
                next = input.read();
            } else {
                // Probe EOF before growing, including when the user-supplied limit was reached.
                if (probe == null) probe = new byte[1];
                int count = input.read(probe, 0, 1);
                next = count == 0 ? input.read() : count < 0 ? -1 : probe[0] & 0xff;
            }
            if (next < 0) return new Reply(buffer, size);
            if (size == limit) throw new IllegalStateException("Local response too large");
            if (size == buffer.length) {
                int capacity = size < initialCapacity ? initialCapacity : size <= limit / 2 ? size * 2 : limit;
                buffer = Arrays.copyOf(buffer, capacity);
            }
            buffer[size++] = (byte) next;
        }
    }

    private static final class Reply {
        final byte[] bytes;
        final int length;

        Reply(byte[] bytes, int length) {
            this.bytes = bytes;
            this.length = length;
        }
    }
}
