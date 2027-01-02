package io.weave.lab;

import android.content.res.AssetManager;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.cert.Certificate;
import java.security.cert.CertificateFactory;
import java.security.spec.PKCS8EncodedKeySpec;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;

// The client and server both run inside the disposable AVD. The two tests
// use the exact same temporary certificate as the external loopback fixture.
final class LocalDns implements AutoCloseable {
    private final ServerSocket dot;
    private final ServerSocket doh;
    private final ExecutorService workers = Executors.newFixedThreadPool(2);
    private final Future<Boolean> first;
    private final Future<Boolean> second;

    LocalDns(AssetManager assets, int domains) throws Exception {
        KeyStore identity = KeyStore.getInstance(KeyStore.getDefaultType());
        identity.load(null, null);
        char[] pass = new char[0];
        try (InputStream leaf = assets.open("peer.der"); InputStream key = assets.open("peer.pk8")) {
            Certificate certificate = CertificateFactory.getInstance("X.509").generateCertificate(leaf);
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            byte[] block = new byte[2048];
            int n;
            while ((n = key.read(block)) >= 0) bytes.write(block, 0, n);
            PrivateKey local = KeyFactory.getInstance("RSA").generatePrivate(new PKCS8EncodedKeySpec(bytes.toByteArray()));
            identity.setKeyEntry("test", local, pass, new Certificate[]{certificate});
        }
        KeyManagerFactory keys = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        keys.init(identity, pass);
        SSLContext context = SSLContext.getInstance("TLS");
        context.init(keys.getKeyManagers(), null, null);
        InetAddress addr = InetAddress.getByName("127.0.0.1");
        dot = context.getServerSocketFactory().createServerSocket(0, 1, addr);
        doh = context.getServerSocketFactory().createServerSocket(0, 1, addr);
        first = workers.submit(() -> serve(dot, domains));
        second = workers.submit(() -> serve(doh, domains));
    }

    int dotPort() { return dot.getLocalPort(); }
    int dohPort() { return doh.getLocalPort(); }

    void verify() throws Exception {
        boolean a = first.get(8, TimeUnit.SECONDS);
        boolean b = second.get(8, TimeUnit.SECONDS);
        if (a || !b) throw new AssertionError("expected one DoH and one DoT connection");
    }

    private int postLength(DataInputStream in) throws IOException {
        StringBuilder header = new StringBuilder("PO");
        while (header.length() < 2048) {
            header.append((char)in.readUnsignedByte());
            int n = header.length();
            if (n >= 4 && header.substring(n-4).equals("\r\n\r\n")) {
                String[] lines = header.toString().split("\r\n");
                if (!lines[0].equals("POST /dns-query HTTP/1.1") ||
                    !lines[1].equals("Host: resolver.test:" + dohPort())) throw new IOException("DoH route");
                for (String line : lines) {
                    if (line.startsWith("Content-Length: ")) return Integer.parseInt(line.substring(16));
                }
                break;
            }
        }
        throw new IOException("bad DoH request");
    }

    private boolean serve(ServerSocket listener, int domains) throws IOException {
        listener.setSoTimeout(8000);
        try (Socket tls = listener.accept()) {
            tls.setSoTimeout(8000);
            tls.setTcpNoDelay(true);
            DataInputStream in = new DataInputStream(tls.getInputStream());
            DataOutputStream out = new DataOutputStream(tls.getOutputStream());
            boolean http = false;
            for (int i = 0; i < 2 * domains; ++i) {
                int value = in.readUnsignedShort();
                if (i == 0) http = value == 0x504f;
                if (http != (value == 0x504f)) throw new IOException("protocol changed");
                int length = http ? postLength(in) : value;
                if (length < 17 || length > 512) throw new IOException("question size");
                byte[] q = new byte[length];
                in.readFully(q);
                int kind = q[length-3];
                if (kind != (i % 2 == 0 ? 1 : 28) || q[20] != (http ? 'h' : 't'))
                    throw new IOException("split DNS policy");
                q[2] = (byte)129;
                q[3] = (byte)128;
                q[7] = 1;
                byte[] ip = new byte[kind == 1 ? 4 : 16];
                if (kind == 1) ip[0] = 127;
                ip[ip.length-1] = 1;
                ByteArrayOutputStream buffer = new ByteArrayOutputStream();
                DataOutputStream frame = new DataOutputStream(buffer);
                int size = q.length+12+ip.length;
                if (http) {
                    frame.write(("HTTP/1.1 200 OK\r\nContent-Type: application/dns-message\r\nContent-Length: "
                        + size + "\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
                } else frame.writeShort(size);
                frame.write(q);
                frame.writeShort(0xc00c);
                frame.writeShort(kind);
                frame.writeShort(1);
                frame.writeInt(120);
                frame.writeShort(ip.length);
                frame.write(ip);
                out.write(buffer.toByteArray());
            }
            return http;
        } catch (IOException error) {
            android.util.Log.e("WeaveTunTest", "Local TLS server", error);
            throw error;
        }
    }

    public void close() throws IOException {
        dot.close();
        doh.close();
        workers.shutdownNow();
    }
}
