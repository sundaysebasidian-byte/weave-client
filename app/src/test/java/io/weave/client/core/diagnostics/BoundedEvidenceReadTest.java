package io.weave.client.core.diagnostics;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.EOFException;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

import static org.junit.Assert.*;

public final class BoundedEvidenceReadTest {
    @Rule public final TemporaryFolder folder = new TemporaryFolder();

    @Test public void emptyExactUtf8AndOverLimitUseByteLength() throws Exception {
        Path path = folder.newFile().toPath();
        assertEquals("", read(path, 0));
        Files.writeString(path, "流量");
        assertEquals("流量", read(path, 6));
        assertNull(read(path, 5));
    }

    @Test public void readsOpenedGenerationDespiteConcurrentReplacement() throws Exception {
        Path path = Files.writeString(folder.newFile().toPath(), "old");
        Path next = Files.writeString(folder.newFile().toPath(), "replacement");
        try (FileInputStream input = new FileInputStream(path.toFile())) {
            Files.move(next, path, StandardCopyOption.REPLACE_EXISTING);
            assertEquals("old", BoundedEvidenceRead.text(input, 3, StandardCharsets.US_ASCII));
        }
        assertNull(read(path, 3));
    }

    @Test public void doesNotReadAnyOversizedBytes() throws Exception {
        Path path = Files.writeString(folder.newFile().toPath(), "1234");
        try (FileInputStream input = new FileInputStream(path.toFile())) {
            assertNull(BoundedEvidenceRead.text(input, 3, StandardCharsets.UTF_8));
            assertEquals(0, input.getChannel().position());
        }
    }

    @Test public void growthAndTruncationAreNotReportedAsACompleteRecord() throws Exception {
        for (boolean grow : new boolean[]{true, false}) {
            Path path = Files.writeString(folder.newFile().toPath(), "record");
            try (FileInputStream input = new FileInputStream(path.toFile()) {
                @Override public int read(byte[] bytes, int offset, int length) throws IOException {
                    Files.writeString(path, grow ? "record-plus" : "");
                    return super.read(bytes, offset, length);
                }
            }) {
                IOException failure = assertThrows(IOException.class,
                        () -> BoundedEvidenceRead.text(input, 12, StandardCharsets.UTF_8));
                assertEquals(!grow, failure instanceof EOFException);
            }
        }
    }

    private String read(Path path, int limit) throws IOException {
        try (FileInputStream input = new FileInputStream(path.toFile())) {
            return BoundedEvidenceRead.text(input, limit, StandardCharsets.UTF_8);
        }
    }
}
