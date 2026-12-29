package io.weave.client.ui.update;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/** Single-ABI identity from the actual installed or verified APK, never the device preference order. */
final class NextApkAbi {
    private NextApkAbi() {}

    static String installedAbi(File apk, String[] supportedAbis) {
        String abi = archiveAbi(apk);
        if (abi == null || supportedAbis == null) return null;
        for (String supported : supportedAbis) if (abi.equals(supported)) return abi;
        return null;
    }

    static String archiveAbi(File apk) {
        String abi = null;
        boolean bridge = false, core = false;
        Set<String> seen = new HashSet<>();
        try (ZipFile zip = new ZipFile(apk)) {
            Enumeration<? extends ZipEntry> entries = zip.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                String name = entry.getName();
                if (entry.isDirectory()) continue;
                if (name.regionMatches(true, 0, "lib/", 0, 4) && !name.startsWith("lib/")) return null;
                if (!name.startsWith("lib/")) continue;
                String[] parts = name.split("/", -1);
                if (parts.length != 3 || !NextRelease.supportedAbi(parts[1]) ||
                    !parts[2].matches("lib[A-Za-z0-9_.+-]+\\.so") || !seen.add(name)) return null;
                if (abi == null) abi = parts[1];
                else if (!abi.equals(parts[1])) return null;
                try (InputStream input = zip.getInputStream(entry)) {
                    byte[] header = new byte[64];
                    int offset = 0;
                    while (offset < header.length) {
                        int count = input.read(header, offset, header.length - offset);
                        if (count <= 0) return null;
                        offset += count;
                    }
                    // Android arm64-v8a / x86_64 are both little-endian ELF64 shared objects.
                    int machine = NextRelease.ARM64.equals(abi) ? 183 : 62;
                    if ((header[0] & 255) != 127 || header[1] != 'E' || header[2] != 'L' ||
                        header[3] != 'F' || header[4] != 2 || header[5] != 1 || header[6] != 1 ||
                        u16(header, 16) != 3 || u16(header, 18) != machine ||
                        u16(header, 20) != 1 || u16(header, 22) != 0 ||
                        u16(header, 52) != 64) return null;
                }
                if ("libbridge.so".equals(parts[2])) bridge = true;
                if ("libclash.so".equals(parts[2])) core = true;
            }
            return bridge && core ? abi : null;
        } catch (IOException invalid) {
            return null;
        }
    }

    private static int u16(byte[] bytes, int offset) {
        return (bytes[offset] & 255) | ((bytes[offset + 1] & 255) << 8);
    }
}
