package io.weave.client.core.share;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;

/** Opaque receipt for one generated listener entry. It cannot authenticate to the listener. */
public final class ConfiguredGrant {
    public static String receipt(String address, String user, String password) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            // These app-generated fields cannot contain NUL; include the address to prevent reuse.
            for (String value : new String[]{address, user, password}) {
                digest.update(value.getBytes(StandardCharsets.UTF_8));
                digest.update((byte) 0);
            }
            return Base64.getUrlEncoder().withoutPadding().encodeToString(digest.digest());
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }
    private ConfiguredGrant() {}
}
