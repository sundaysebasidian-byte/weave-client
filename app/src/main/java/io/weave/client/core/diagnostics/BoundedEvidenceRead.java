package io.weave.client.core.diagnostics;

import java.io.EOFException;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.charset.Charset;

/** Read from the open AtomicFile generation, not a path that a writer can replace. */
final class BoundedEvidenceRead {
    private BoundedEvidenceRead() {}

    static String text(FileInputStream input, int limit, Charset charset) throws IOException {
        long length = input.getChannel().size();
        if (length > limit) return null;
        byte[] bytes = new byte[(int) length];
        int offset = 0;
        while (offset < bytes.length) {
            int count = input.read(bytes, offset, bytes.length - offset);
            if (count < 0) throw new EOFException("Local evidence changed during read");
            offset += count;
        }
        // A concurrent in-place modification is not a valid prefix to publish or rewrite.
        if (input.read() != -1) throw new IOException("Local evidence changed during read");
        return new String(bytes, charset);
    }
}
