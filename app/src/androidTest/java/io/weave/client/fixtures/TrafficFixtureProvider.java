package io.weave.client.fixtures;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.os.Binder;
import android.os.Bundle;
import android.os.Process;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;

/**
 * Opens one synthetic connection as the test APK's own UID. Only the app under test may ask for it.
 * Java, because this process has no Kotlin runtime.
 */
public final class TrafficFixtureProvider extends ContentProvider {
    @Override public boolean onCreate() { return true; }

    @Override public Bundle call(String method, String address, Bundle extras) {
        PackageManager manager = getContext().getPackageManager();
        if (manager.checkSignatures(Binder.getCallingUid(), Process.myUid()) != PackageManager.SIGNATURE_MATCH) {
            throw new SecurityException("Only the app under test");
        }
        int received = 0;
        try (Socket client = new Socket()) {
            client.setSoTimeout(60_000);
            client.connect(new InetSocketAddress(address, 443), 60_000);
            client.getOutputStream().write((method + "\n").getBytes(StandardCharsets.US_ASCII));
            InputStream input = client.getInputStream();
            byte[] buffer = new byte[16_384];
            for (int read = input.read(buffer); read >= 0; read = input.read(buffer)) received += read;
        } catch (IOException refused) {
            // A refused or closed connection reports what arrived before it.
        }
        Bundle result = new Bundle();
        result.putInt("received", received);
        return result;
    }

    @Override public Cursor query(Uri uri, String[] projection, String selection, String[] args, String sort) { return null; }
    @Override public String getType(Uri uri) { return null; }
    @Override public Uri insert(Uri uri, ContentValues values) { return null; }
    @Override public int delete(Uri uri, String selection, String[] args) { return 0; }
    @Override public int update(Uri uri, ContentValues values, String selection, String[] args) { return 0; }
}
