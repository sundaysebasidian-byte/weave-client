package io.weave.client.ui.update;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.Test;
import static org.junit.Assert.*;

public class NextApkAbiTest {
    private static byte[] elf(int machine) {
        byte[] header = new byte[64];
        header[0] = 127; header[1] = 'E'; header[2] = 'L'; header[3] = 'F';
        header[4] = 2; header[5] = 1; header[6] = 1;
        header[16] = 3; header[18] = (byte) machine; header[20] = 1; header[52] = 64;
        return header;
    }
    private static Map<String, byte[]> pair(String abi) {
        int machine = abi.equals(NextRelease.ARM64) ? 183 : 62;
        Map<String, byte[]> entries = new LinkedHashMap<>();
        entries.put("lib/" + abi + "/libbridge.so", elf(machine));
        entries.put("lib/" + abi + "/libclash.so", elf(machine));
        entries.put("lib/" + abi + "/libandroidx.graphics.path.so", elf(machine));
        entries.put("classes.dex", "fixture".getBytes(StandardCharsets.US_ASCII));
        return entries;
    }
    private static File archive(Map<String, byte[]> files) throws IOException {
        File apk = Files.createTempFile("abi-shape-", ".apk").toFile();
        try (ZipOutputStream stream = new ZipOutputStream(Files.newOutputStream(apk.toPath()))) {
            for (Map.Entry<String, byte[]> f : files.entrySet()) {
                stream.putNextEntry(new ZipEntry(f.getKey())); stream.write(f.getValue()); stream.closeEntry();
            }
        }
        return apk;
    }
    private static void expect(String expected, Map<String, byte[]> files) throws IOException {
        File apk = archive(files);
        try { assertEquals(expected, NextApkAbi.archiveAbi(apk)); }
        finally { assertTrue(apk.delete()); }
    }

    @Test public void bothNativeSplitsUseActualArchiveNotHardwareOrder() throws Exception {
        for (String abi : new String[]{NextRelease.ARM64, NextRelease.X86_64}) {
            File apk = archive(pair(abi));
            try {
                assertEquals(abi, NextApkAbi.archiveAbi(apk));
                assertEquals(abi, NextApkAbi.installedAbi(apk, new String[]{NextRelease.ARM64, NextRelease.X86_64}));
                assertEquals(abi, NextApkAbi.installedAbi(apk, new String[]{NextRelease.X86_64, NextRelease.ARM64}));
                assertNull(NextApkAbi.installedAbi(apk, new String[]{abi.equals(NextRelease.ARM64) ? NextRelease.X86_64 : NextRelease.ARM64}));
                assertNull(NextApkAbi.installedAbi(apk, new String[0]));
            } finally { assertTrue(apk.delete()); }
        }
    }
    @Test public void duplicateNativeZipEntryIsNotOfficial() throws Exception {
        Map<String, byte[]> files = pair(NextRelease.X86_64);
        String alternate = "lib/x86_64/libbridge2.so";
        String duplicate = "lib/x86_64/libbridges.so";
        files.put(alternate, elf(62)); files.put(duplicate, elf(62));
        File apk = archive(files);
        try {
            byte[] bytes = Files.readAllBytes(apk.toPath());
            byte[] from = alternate.getBytes(StandardCharsets.US_ASCII), to = duplicate.getBytes(StandardCharsets.US_ASCII);
            assertEquals(from.length, to.length);
            int changed = 0;
            for (int i = 0; i <= bytes.length - from.length; i++) {
                boolean same = true;
                for (int j = 0; j < from.length; j++) if (bytes[i+j] != from[j]) { same = false; break; }
                if (same) { System.arraycopy(to,0,bytes,i,to.length); changed++; i += from.length - 1; }
            }
            assertEquals(2,changed); // local header and central-directory name only
            Files.write(apk.toPath(),bytes);
            assertNull(NextApkAbi.archiveAbi(apk));
        } finally { assertTrue(apk.delete()); }
    }

    @Test public void missingMixedWrongAndUnknownLibrariesAreNotOfficial() throws Exception {
        Map<String, byte[]> files = pair(NextRelease.X86_64);
        files.remove("lib/x86_64/libbridge.so"); expect(null, files);
        files = pair(NextRelease.X86_64);
        files.remove("lib/x86_64/libclash.so"); expect(null, files);
        files = pair(NextRelease.X86_64);
        files.putAll(pair(NextRelease.ARM64)); expect(null, files);
        files = pair(NextRelease.X86_64);
        files.put("lib/x86/libother.so", elf(62)); expect(null, files);
        files = pair(NextRelease.X86_64);
        files.put("lib/x86_64/../libother.so", elf(62)); expect(null, files);
        files = pair(NextRelease.X86_64);
        files.put("Lib/x86_64/libother.so", elf(62)); expect(null, files);
        files = pair(NextRelease.X86_64);
        files.put("lib/x86_64/libbridge.so", elf(183)); expect(null, files);
        files = pair(NextRelease.ARM64);
        files.put("lib/arm64-v8a/libclash.so", elf(62)); expect(null, files);
        files = pair(NextRelease.X86_64);
        files.put("lib/x86_64/libbridge.so", new byte[12]); expect(null, files);
        files = pair(NextRelease.X86_64);
        byte[] bad = elf(62); bad[4] = 1;
        files.put("lib/x86_64/libbridge.so", bad); expect(null, files);
    }
}
