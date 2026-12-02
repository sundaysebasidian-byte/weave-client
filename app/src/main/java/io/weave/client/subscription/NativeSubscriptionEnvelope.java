package io.weave.client.subscription;

import java.nio.charset.StandardCharsets;

final class NativeSubscriptionEnvelope {
    private NativeSubscriptionEnvelope() {}

    static native byte[] decode(byte[] ascii);

    private static class Loader {
        static final boolean AVAILABLE = load();

        private static boolean load() {
            try {
                System.loadLibrary("bridge");
                return true;
            } catch (LinkageError unavailable) {
                return false;
            }
        }
    }

    static String tryDecode(byte[] input) {
        if (!Loader.AVAILABLE) return null;
        try {
            byte[] decoded = decode(input);
            return decoded == null ? null : new String(decoded, StandardCharsets.UTF_8);
        } catch (UnsatisfiedLinkError unavailable) {
            return null;
        }
    }
}
