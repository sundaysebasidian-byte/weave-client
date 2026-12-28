package io.weave.client.transfer;

import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Random;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;

public final class BackupFileReaderTest {
    @Test public void stopsReadingCancelledOpenBeforeNextBlock() throws Exception {
        byte[] data = new byte[3 * 64 * 1024];
        ByteArrayInputStream input = new ByteArrayInputStream(data);
        java.util.concurrent.CancellationException cancelled = new java.util.concurrent.CancellationException();
        assertSame(cancelled, assertThrows(java.util.concurrent.CancellationException.class,
                () -> BackupFileReader.read(input, data.length, () -> {
                    if (input.available() < data.length) throw cancelled;
                })));
        org.junit.Assert.assertTrue(input.available() >= 2 * 64 * 1024);
        org.junit.Assert.assertTrue(input.available() < data.length);
    }

    @Test public void checksCancellationDuringFinalAssembly() {
        byte[] data = new byte[128 * 1024];
        ByteArrayInputStream input = new ByteArrayInputStream(data);
        java.util.concurrent.CancellationException cancelled = new java.util.concurrent.CancellationException();
        int[] postReadChecks = {0};
        assertSame(cancelled, assertThrows(java.util.concurrent.CancellationException.class,
                () -> BackupFileReader.read(input, data.length, () -> {
                    if (input.available() == 0 && ++postReadChecks[0] == 3) throw cancelled;
                })));
    }

    @Test public void emptyAndExactLimit() throws IOException {
        assertArrayEquals(new byte[0], BackupFileReader.read(new ByteArrayInputStream(new byte[0]), 0));
        byte[] exact = new byte[128 * 1024 + 1];
        new Random(73).nextBytes(exact);
        assertArrayEquals(exact, BackupFileReader.read(new ByteArrayInputStream(exact), exact.length));
    }

    @Test public void shortReadsRetainEveryByte() throws IOException {
        byte[] data = new byte[128 * 1024 + 23];
        new Random(74).nextBytes(data);
        ByteArrayInputStream stream = new ByteArrayInputStream(data) {
            @Override public int available() { return 0; }
            @Override public int read(byte[] buffer, int offset, int count) {
                return super.read(buffer, offset, Math.min(23, count));
            }
        };
        assertArrayEquals(data, BackupFileReader.read(stream, data.length + 20));
    }

    @Test public void zeroBulkReadsStillConsumeBytesAndEnforceTheLimit() throws IOException {
        byte[] data = new byte[] { 9, 1, 42 };
        assertArrayEquals(data, BackupFileReader.read(singleByteOnly(data), data.length));
        assertThrows(IllegalStateException.class,
                () -> BackupFileReader.read(singleByteOnly(data), data.length - 1));
    }

    @Test public void exactChunkChecksEofWithoutAllocatingAnotherBulkBuffer() throws IOException {
        byte[] data = new byte[4096];
        new Random(19).nextBytes(data);
        InputStream stream = new ByteArrayInputStream(data) {
            @Override public int read(byte[] buffer, int off, int len) {
                if (available() == 0) throw new AssertionError("allocated a spare block after EOF");
                return super.read(buffer, off, len);
            }
        };
        assertArrayEquals(data, BackupFileReader.read(stream, 20000));
    }

    @Test public void chunkBoundaryPreservesLookaheadAndCallerStreamOwnership() throws IOException {
        byte[] data = new byte[4097];
        data[4096] = (byte) 0xff;
        InputStream stream = new ByteArrayInputStream(data) {
            @Override public void close() { throw new AssertionError("caller owns the stream"); }
        };
        assertArrayEquals(data, BackupFileReader.read(stream, 4097));
    }

    @Test public void chunkBoundaryFailurePropagatesUnchanged() {
        IOException error = new IOException("provider interrupted");
        InputStream stream = new InputStream() {
            @Override public int read() throws IOException { throw error; }
            @Override public int read(byte[] buf, int off, int len) { return len; }
        };
        assertSame(error, assertThrows(IOException.class, () -> BackupFileReader.read(stream, 9000)));
    }

    private static InputStream singleByteOnly(byte[] data) {
        return new ByteArrayInputStream(data) {
            private int attempts;

            @Override public int read(byte[] buffer, int offset, int count) {
                if (++attempts > data.length + 1) throw new AssertionError("No read progress");
                return 0;
            }
        };
    }

    @Test public void midstreamReadFailurePropagatesUnchanged() {
        IOException failure = new IOException("local provider closed the stream");
        InputStream stream = new InputStream() {
            private boolean firstRead = true;
            @Override public int read() throws IOException { throw failure; }
            @Override public int read(byte[] buffer, int offset, int count) throws IOException {
                if (!firstRead) throw failure;
                firstRead = false;
                buffer[offset] = 42;
                return 1;
            }
        };
        assertSame(failure, assertThrows(IOException.class, () -> BackupFileReader.read(stream, 10)));
    }

    @Test public void oneByteOverLimitStillRejected() {
        byte[] data = new byte[128 * 1024 + 1];
        assertThrows(IllegalStateException.class, () ->
            BackupFileReader.read(new ByteArrayInputStream(data), data.length - 1));
    }

    @Test public void ownedSubscriptionReadStopsCancelledCloseBeforeDecoder() throws IOException {
        var cancelled = new java.util.concurrent.CancellationException("fixture owner");
        int[] closes = {0};
        boolean[] ownerCancelled = {false};
        byte[] data = {1, 2, 3};
        var input = new ByteArrayInputStream(data) {
            @Override public void close() { closes[0]++; ownerCancelled[0] = true; }
        };
        assertSame(cancelled, assertThrows(java.util.concurrent.CancellationException.class, () ->
                BackupFileReader.readOwned(input, data.length, () -> {
                    if (ownerCancelled[0]) throw cancelled;
                })));
        assertEquals(1, closes[0]);
    }

    @Test public void ownedSubscriptionReadClosesOnceAndPreservesActiveIoFailure() throws IOException {
        IOException failure = new IOException("synthetic provider");
        int[] closes = {0};
        InputStream input = new InputStream() {
            @Override public int read() throws IOException { throw failure; }
            @Override public int read(byte[] buffer, int offset, int count) throws IOException { throw failure; }
            @Override public void close() { closes[0]++; }
        };
        assertSame(failure, assertThrows(IOException.class,
                () -> BackupFileReader.readOwned(input, 20, () -> {})));
        assertEquals(1, closes[0]);
    }

}
