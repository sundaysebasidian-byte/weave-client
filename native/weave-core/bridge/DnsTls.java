package io.weave.lab;

import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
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

    public static SSLSocket open(String ip, int port, String host, byte[] request, int timeout) throws IOException {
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
            raw.connect(new InetSocketAddress(InetAddress.getByName(ip), port), remaining(deadline));
            long connected = System.nanoTime();
            SSLSocket tls = (SSLSocket) factory.createSocket(raw, host, port, true);
            SSLParameters params = tls.getSSLParameters();
            params.setServerNames(Collections.singletonList(new SNIHostName(host)));
            params.setEndpointIdentificationAlgorithm("HTTPS");
            tls.setSSLParameters(params);
            tls.setSoTimeout(remaining(deadline));
            long wrapped = System.nanoTime();
            tls.startHandshake();
            long authenticated = System.nanoTime();
            tls.getOutputStream().write(request);
            if (check != null) {
                System.out.println("TUN_HANDSHAKE prepare_us=" + (ready - start)/1000
                    + " connect_us=" + (connected - ready)/1000 + " wrap_us=" + (wrapped - connected)/1000
                    + " handshake_us=" + (authenticated - wrapped)/1000
                    + " write_us=" + (System.nanoTime() - authenticated)/1000);
            }
            return tls;
        } catch (IOException | RuntimeException error) {
            if (protectTls != null) System.out.println("TUN_HANDSHAKE failed=" + error.getClass().getSimpleName());
            raw.close();
            throw error;
        }
    }

    public static int read(SSLSocket tls, byte[] buffer, int timeout) throws IOException {
        tls.setSoTimeout(timeout);
        return Math.max(0, tls.getInputStream().read(buffer));
    }

    public static void write(SSLSocket tls, byte[] data) throws IOException {
        tls.getOutputStream().write(data);
    }

    public static void close(SSLSocket tls) throws IOException {
        tls.close();
    }
}
