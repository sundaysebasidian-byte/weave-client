package io.weave.client.subscription;

import java.util.Objects;
import java.nio.charset.StandardCharsets;

final class Probe {
    public static void main(String[] args) {
        boolean enabled = args[0].equals("enabled");
        expect(decode("5Lit5paH"), enabled ? "中文" : null);
        expect(decode("8J+YgA=="), enabled ? "😀" : null);
        expect(decode("4KC-"), enabled ? "࠾" : null);
        expect(decode("T Q=\n="), enabled ? "M" : null);
        expect(decode("TQ="), enabled ? "M" : null);
        expect(decode("AA=="), enabled ? "\u0000" : null);
        expect(decode(""), enabled ? "" : null);
        for (String invalid : new String[]{"TQ===", "/w==", "7aCA"}) {
            expect(decode(invalid), null);
        }
    }

    private static String decode(String raw) {
        return NativeSubscriptionEnvelope.tryDecode(raw.getBytes(StandardCharsets.UTF_8));
    }

    private static void expect(String actual, String expected) {
        if (!Objects.equals(actual, expected)) {
            throw new AssertionError(String.format("expected %s, found %s", expected, actual));
        }
    }
}
