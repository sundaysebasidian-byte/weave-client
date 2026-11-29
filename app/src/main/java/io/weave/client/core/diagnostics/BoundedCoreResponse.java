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

    static byte[] readBytes(InputStream input, int limit) throws IOException {
        Reply reply = read(input, limit);
        return reply.bytes.length == reply.length ? reply.bytes : Arrays.copyOf(reply.bytes, reply.length);
    }

    private static Reply read(InputStream input, int limit) throws IOException {
        if (limit < 0) throw new IllegalArgumentException("Negative response limit");
        byte[] buffer = new byte[Math.min(8192, limit)];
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
                int capacity = size <= limit / 2 ? size * 2 : limit;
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
