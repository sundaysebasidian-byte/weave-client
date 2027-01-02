package io.weave.lab;

import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.ConnectException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NoRouteToHostException;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.security.KeyStore;
import java.security.cert.CertificateFactory;
import java.util.Collections;
import java.util.function.IntPredicate;
import java.util.function.Predicate;
import java.util.concurrent.TimeUnit;
import javax.net.ssl.SNIHostName;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManagerFactory;

public final class DnsTls {
    // One owner per authenticated stream, even when the Rust worker changes.
    private final SSLSocket socket;
    private final byte[] buffer = new byte[2048];

    private DnsTls(SSLSocket socket) {
        this.socket = socket;
    }

    private static SSLSocketFactory factory = (SSLSocketFactory) SSLSocketFactory.getDefault();

    private static volatile IntPredicate protectFd;
    private static volatile Predicate<Socket> protectTls;

    // Install before opening the tunnel and clear after its workers exit.
    static void protection(IntPredicate fds, Predicate<Socket> tls) {
        protectFd = fds;
        protectTls = tls;
    }

    static boolean protect(int fd) {
        IntPredicate check = protectFd;
        return check != null && check.test(fd);
    }

    // Only the isolated fixtures change this provider. System trust is untouched.
    public static void testRoot(String path) throws Exception {
        try (FileInputStream in = new FileInputStream(path)) {
            testRoot(in);
        }
    }

    static void testRoot(InputStream in) throws Exception {
        KeyStore roots = KeyStore.getInstance(KeyStore.getDefaultType());
        roots.load(null, null);
        roots.setCertificateEntry("fixture", CertificateFactory.getInstance("X.509").generateCertificate(in));
        TrustManagerFactory trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        trust.init(roots);
        SSLContext context = SSLContext.getInstance("TLS");
        context.init(null, trust.getTrustManagers(), null);
        factory = context.getSocketFactory();
    }

    private static int remaining(long deadline) throws SocketTimeoutException {
        long left = deadline - System.nanoTime();
        if (left <= 0) throw new SocketTimeoutException();
        return (int) Math.max(1, TimeUnit.NANOSECONDS.toMillis(left));
    }

    public static DnsTls open(String ip, int port, String host, byte[] request, int timeout) throws IOException {
        long start = System.nanoTime();
        long deadline = start + TimeUnit.MILLISECONDS.toNanos(timeout);
        Socket raw = new Socket();
        try {
            Predicate<Socket> check = protectTls;
            if (check != null) {
                // A new Android Socket can still lack a native descriptor.
                raw.bind(null);
                if (!check.test(raw)) throw new IOException("TLS socket protection failed");
            }
            raw.setTcpNoDelay(true);
            long ready = System.nanoTime();
            try {
                raw.connect(new InetSocketAddress(InetAddress.getByName(ip), port), remaining(deadline));
            } catch (ConnectException | NoRouteToHostException unreachable) {
                raw.close();
                // JNI distinguishes this pre-TLS refusal from a thrown exception.
                return null;
            }
            long connected = System.nanoTime();
            SSLSocket tls = (SSLSocket) factory.createSocket(raw, host, port, true);
            SSLParameters params = tls.getSSLParameters();
            // Rust sends only a validated DNS name or a canonical IP literal.
            boolean literal = host.indexOf(':') >= 0 || host.chars().allMatch(c -> c == '.' || (c >= '0' && c <= '9'));
            params.setServerNames(literal ? Collections.emptyList() : Collections.singletonList(new SNIHostName(host)));
            params.setEndpointIdentificationAlgorithm("HTTPS");
            tls.setSSLParameters(params);
            tls.setSoTimeout(remaining(deadline));
            long wrapped = System.nanoTime();
            tls.startHandshake();
            long authenticated = System.nanoTime();
            tls.getOutputStream().write(request);
            long sent = System.nanoTime();
            if (check != null || sent - start >= TimeUnit.MILLISECONDS.toNanos(100)) {
                String label = check == null ? "TLS_SLOW_OPEN" : "TUN_HANDSHAKE";
                System.out.println(label + " prepare_us=" + (ready - start)/1000
                    + " connect_us=" + (connected - ready)/1000 + " wrap_us=" + (wrapped - connected)/1000
                    + " handshake_us=" + (authenticated - wrapped)/1000
                    + " write_us=" + (sent - authenticated)/1000);
            }
            return new DnsTls(tls);
        } catch (IOException | RuntimeException error) {
            if (protectTls != null) System.out.println("TUN_HANDSHAKE failed=" + error.getClass().getSimpleName());
            raw.close();
            throw error;
        }
    }

    public int read(int length, int timeout) throws IOException {
        socket.setSoTimeout(timeout);
        return Math.max(0, socket.getInputStream().read(buffer, 0, Math.min(length, buffer.length)));
    }

    public void write(byte[] data, int length) throws IOException {
        socket.getOutputStream().write(data, 0, length);
    }

    public void close() throws IOException {
        socket.close();
    }
}
