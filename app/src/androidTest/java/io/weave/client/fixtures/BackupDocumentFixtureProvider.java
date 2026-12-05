package io.weave.client.fixtures;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.os.Binder;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.ParcelFileDescriptor;
import android.os.Process;
import android.os.ProxyFileDescriptorCallback;
import android.os.storage.StorageManager;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.util.Objects;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/** Supplies one synthetic document from the test APK's standalone provider process. */
public final class BackupDocumentFixtureProvider extends ContentProvider {
    public static final String ACCEPTANCE = "io.weave.client.next.acceptance";
    public static final String AUTHORITY = ACCEPTANCE + ".test.backup-fixture";
    public static final Uri document = Uri.parse("content://" + AUTHORITY + "/synthetic");

    private static final class Fixture {
        final byte[] bytes;
        final CountDownLatch permitsOpen;
        final AtomicInteger opened = new AtomicInteger();
        final AtomicInteger read = new AtomicInteger();
        final AtomicInteger closed = new AtomicInteger();

        Fixture(byte[] bytes, boolean holdOpen) {
            this.bytes = bytes;
            permitsOpen = new CountDownLatch(holdOpen ? 1 : 0);
        }
    }

    private volatile Fixture fixture;
    private Handler callbacks;

    @Override public boolean onCreate() { return true; }

    private synchronized Handler callbacks() {
        if (callbacks == null) {
            HandlerThread thread = new HandlerThread("synthetic-backup-fd");
            thread.start();
            callbacks = new Handler(thread.getLooper());
        }
        return callbacks;
    }

    private void authorized() {
        Context app = Objects.requireNonNull(getContext());
        if (!(ACCEPTANCE + ".test").equals(app.getPackageName()) ||
                !ACCEPTANCE.equals(getCallingPackage()) ||
                app.getPackageManager().checkSignatures(Binder.getCallingUid(), Process.myUid())
                        != PackageManager.SIGNATURE_MATCH) {
            throw new SecurityException("Acceptance fixture only");
        }
    }

    @Override public synchronized Bundle call(String method, String arg, Bundle extras) {
        authorized();
        switch (method) {
            case "prepare": {
                if (fixture != null) throw new IllegalStateException("Fixture already prepared");
                Bundle values = Objects.requireNonNull(extras);
                byte[] bytes = Objects.requireNonNull(values.getByteArray("bytes"));
                if (bytes.length < 1 || bytes.length > 256 * 1024) {
                    throw new IllegalArgumentException("Invalid fixture size");
                }
                fixture = new Fixture(bytes, values.getBoolean("holdOpen"));
                return Bundle.EMPTY;
            }
            case "release":
                Objects.requireNonNull(fixture).permitsOpen.countDown();
                return Bundle.EMPTY;
            case "status": {
                Fixture entry = Objects.requireNonNull(fixture);
                Bundle status = new Bundle();
                status.putInt("opened", entry.opened.get());
                status.putInt("read", entry.read.get());
                status.putInt("closed", entry.closed.get());
                return status;
            }
            case "retire":
                if (fixture != null) fixture.permitsOpen.countDown();
                fixture = null;
                return Bundle.EMPTY;
            default:
                throw new UnsupportedOperationException();
        }
    }

    @Override public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        authorized();
        if (!document.equals(uri) || !"r".equals(mode)) {
            throw new FileNotFoundException("Unsupported fixture document");
        }
        Fixture entry = fixture;
        if (entry == null) throw new FileNotFoundException("No test document prepared");
        if (entry.opened.incrementAndGet() != 1) {
            throw new FileNotFoundException("Fixture may only be opened once");
        }
        try {
            if (!entry.permitsOpen.await(20, TimeUnit.SECONDS)) {
                throw new FileNotFoundException("Fixture gate timed out");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            FileNotFoundException failure = new FileNotFoundException("Fixture gate interrupted");
            failure.initCause(e);
            throw failure;
        }
        StorageManager storage = Objects.requireNonNull(
                Objects.requireNonNull(getContext()).getSystemService(StorageManager.class));
        try {
            return storage.openProxyFileDescriptor(ParcelFileDescriptor.MODE_READ_ONLY,
                    new ProxyFileDescriptorCallback() {
                        @Override public long onGetSize() { return entry.bytes.length; }

                        @Override public int onRead(long offset, int size, byte[] data) {
                            entry.read.incrementAndGet();
                            if (offset >= entry.bytes.length) return 0;
                            int start = (int) offset;
                            int count = Math.min(size, entry.bytes.length - start);
                            System.arraycopy(entry.bytes, start, data, 0, count);
                            return count;
                        }

                        @Override public void onRelease() { entry.closed.incrementAndGet(); }
                    }, callbacks());
        } catch (IOException e) {
            FileNotFoundException failure = new FileNotFoundException("Could not open fixture descriptor");
            failure.initCause(e);
            throw failure;
        }
    }

    @Override public String getType(Uri uri) {
        authorized();
        return document.equals(uri) ? "application/octet-stream" : null;
    }

    @Override public Cursor query(Uri uri, String[] projection, String selection,
            String[] selectionArgs, String sortOrder) { throw new UnsupportedOperationException(); }

    @Override public Uri insert(Uri uri, ContentValues values) { throw new UnsupportedOperationException(); }

    @Override public int update(Uri uri, ContentValues values, String selection,
            String[] selectionArgs) { throw new UnsupportedOperationException(); }

    @Override public int delete(Uri uri, String selection, String[] selectionArgs) {
        throw new UnsupportedOperationException();
    }
}
