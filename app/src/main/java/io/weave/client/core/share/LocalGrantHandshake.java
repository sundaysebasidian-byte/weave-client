package io.weave.client.core.share;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/** Verifies only RFC 1929 authentication; never issues a proxy command or requests a destination. */
final class LocalGrantHandshake {
    interface OwnerCheck { boolean isOurListener(); }

    static boolean verify(InputStream in, OutputStream out, OwnerCheck owner,
                          String username, String password) throws IOException {
        // Don't even send the greeting until the already-connected reverse tuple belongs to Weave.
        if (!owner.isOurListener()) return false;
        out.write(new byte[] {5, 1, 2});
        out.flush();
        if (in.read() != 5 || in.read() != 2) return false;
        byte[] u = username.getBytes(StandardCharsets.US_ASCII);
        byte[] p = password.getBytes(StandardCharsets.US_ASCII);
        try {
            if (u.length == 0 || u.length > 255 || p.length == 0 || p.length > 255) return false;
            out.write(1); out.write(u.length); out.write(u);
            out.write(p.length); out.write(p); out.flush();
            return in.read() == 1 && in.read() == 0;
        } finally {
            Arrays.fill(p, (byte) 0);
            Arrays.fill(u, (byte) 0);
        }
    }
    private LocalGrantHandshake() {}
}
