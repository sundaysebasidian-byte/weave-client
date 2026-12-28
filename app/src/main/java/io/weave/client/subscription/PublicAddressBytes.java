package io.weave.client.subscription;

import java.net.Inet6Address;
import java.net.InetAddress;

/** Literal byte equivalent of PublicSubscriptionAddress's original predicates. */
final class PublicAddressBytes {
    private PublicAddressBytes() {}

    static boolean isPublic(InetAddress address) {
        byte[] bytes = address.getAddress();
        return isPublicBytes(bytes, address instanceof Inet6Address && ((Inet6Address) address).getScopeId() != 0);
    }

    static boolean isPublicBytes(byte[] bytes, boolean scoped) {
        if (bytes.length == 4) return ipv4(bytes, 0);
        if (bytes.length != 16 || scoped) return false;
        boolean mapped = zeros(bytes, 0, 10) && u(bytes[10]) == 255 && u(bytes[11]) == 255;
        boolean nat64 = bytes[0] == 0 && u(bytes[1]) == 100 && u(bytes[2]) == 255 && u(bytes[3]) == 155
                && zeros(bytes, 4, 12);
        if (mapped || nat64) return ipv4(bytes, 12);
        int a = u(bytes[0]), b = u(bytes[1]), c = u(bytes[2]), d = u(bytes[3]);
        if ((a & 0xe0) != 0x20) return false;
        if (a == 0x20 && b == 2) return false;
        if (a == 0x20 && b == 1 && (c < 2 || (c == 0x0d && d == 0xb8))) return false;
        return !(a == 0x3f && b == 0xff && (c & 0xf0) == 0);
    }

    private static boolean zeros(byte[] bytes, int from, int until) {
        for (int i = from; i < until; i++) if (bytes[i] != 0) return false;
        return true;
    }

    private static int u(byte b) { return b & 255; }

    private static boolean ipv4(byte[] bytes, int offset) {
        int a = u(bytes[offset]), b = u(bytes[offset + 1]), c = u(bytes[offset + 2]);
        return !(a == 0 || a == 10 || a == 127 || a >= 224
                || (a == 100 && b >= 64 && b <= 127) || (a == 169 && b == 254)
                || (a == 172 && b >= 16 && b <= 31)
                || (a == 192 && (b == 168 || (b == 0 && (c == 0 || c == 2)) || (b == 88 && c == 99)))
                || (a == 198 && ((b == 18 || b == 19) || (b == 51 && c == 100)))
                || (a == 203 && b == 0 && c == 113));
    }
}
