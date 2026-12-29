package io.weave.client.transfer;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

/** Loads an encrypted backup without a geometrically growing contiguous buffer. */
public final class BackupFileReader {
    private static final int FIRST_CHUNK_SIZE = 4 * 1024;
    private static final int CHUNK_SIZE = 64 * 1024;
    private static final Supplier<RuntimeException> BACKUP_LIMIT_ERROR = () -> new IllegalStateException("备份文件过大");

    private BackupFileReader() {}

    public static byte[] read(InputStream input, int limit) throws IOException {
        return read(input, limit, () -> {});
    }

    /** Owns an already-opened selected document through close and the final owner check.
     * A provider may block or cancel the caller while reading or closing. Do not hand
     * bytes to the expensive decoder after that cancellation. Active IO errors retain
     * their original identity; the owner's own cancellation still takes precedence.
     */
    public static byte[] readOwned(InputStream input, int limit, Runnable checkActive) throws IOException {
        return readOwned(input, limit, checkActive, BACKUP_LIMIT_ERROR);
    }

    /** The same bounded owned read for a caller which supplies its own size-limit diagnostic. */
    public static byte[] readOwned(InputStream input, int limit, Runnable checkActive,
            Supplier<? extends RuntimeException> limitError) throws IOException {
        byte[] result;
        try (InputStream owned = input) {
            checkActive.run();
            result = read(owned, limit, checkActive, limitError);
        } catch (IOException unavailable) {
            checkActive.run();
            throw unavailable;
        }
        checkActive.run();
        return result;
    }

    public static byte[] read(InputStream input, int limit, Runnable checkActive) throws IOException {
        return read(input, limit, checkActive, BACKUP_LIMIT_ERROR);
    }

    private static byte[] read(InputStream input, int limit, Runnable checkActive,
            Supplier<? extends RuntimeException> limitError) throws IOException {
        List<byte[]> chunks = new ArrayList<>();
        int size = 0;
        int first = -1;
        while (size < limit) {
            // Small settings backups should not reserve an entire 64 KiB read buffer.
            int capacity = Math.min(CHUNK_SIZE, Math.max(FIRST_CHUNK_SIZE, size));
            byte[] chunk = new byte[Math.min(capacity, limit - size)];
            int used = 0;
            if (first >= 0) chunk[used++] = (byte) first;
            while (used < chunk.length) {
                checkActive.run();
                int count = input.read(chunk, used, chunk.length - used);
                if (count < 0) break;
                if (count == 0) {
                    checkActive.run();
                    int next = input.read();
                    if (next < 0) break;
                    chunk[used++] = (byte) next;
                } else {
                    used += count;
                }
            }
            if (used == 0) break;
            chunks.add(chunk);
            size += used;
            if (used < chunk.length) break;
            // Do not allocate the next 64 KiB block merely to discover EOF.
            if (size < limit) {
                checkActive.run();
                first = input.read();
                if (first < 0) break;
            }
        }
        checkActive.run();
        if (size == limit) {
            int extra = input.read();
            checkActive.run(); // The final provider read can block until after cancellation.
            if (extra != -1) throw limitError.get();
        }
        if (chunks.size() == 1 && chunks.get(0).length == size) return chunks.get(0);
        byte[] result = new byte[size];
        int offset = 0;
        for (byte[] chunk : chunks) {
            checkActive.run();
            int count = Math.min(chunk.length, size - offset);
            System.arraycopy(chunk, 0, result, offset, count);
            offset += count;
        }
        return result;
    }
}
