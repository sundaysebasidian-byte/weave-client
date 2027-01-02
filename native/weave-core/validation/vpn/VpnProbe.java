package io.weave.lab;

import android.app.Activity;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.Intent;
import android.net.ConnectivityManager;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.net.VpnService;
import android.os.Bundle;
import android.os.ParcelFileDescriptor;
import android.util.Log;
import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.File;
import java.io.FileReader;
import java.nio.file.Files;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

// Test-only APK. Only this app's synthetic prefixes enter the VPN.
public final class VpnProbe extends Activity {
    private static final String TAG = "WeaveTunTest";
    private static final int WAIT = 8000;
    private static final int SIZE = 262295;
    private static final int PAUSE = 70;
    private static final int DOMAINS = 33;
    private static native long open(byte[] rules, int fd, int mtu, int lossPort);
    private static native int step(long handle);
    private static native long[] finish(long handle);

    private static native int runBench(int fd, String lib, String files, long network, int mtu);

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (VpnService.prepare(this) != null) {
            Log.e(TAG, "TUN_FAILED missing emulator VPN approval");
            return;
        }
        startService(new Intent(this, Tunnel.class));
    }

    public static final class Tunnel extends VpnService {
        private Network waitForAdapter() throws InterruptedException {
            ConnectivityManager manager = getSystemService(ConnectivityManager.class);
            ArrayBlockingQueue<Network> ready = new ArrayBlockingQueue<>(1);
            NetworkRequest request = new NetworkRequest.Builder()
                .removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                .addTransportType(NetworkCapabilities.TRANSPORT_VPN).build();
            ConnectivityManager.NetworkCallback callback = new ConnectivityManager.NetworkCallback() {
                @Override public void onLinkPropertiesChanged(Network network, LinkProperties link) {
                    if (link.getRoutes().size() >= 2 && link.getLinkAddresses().size() >= 2) {
                        Log.i(TAG, "TUN_READY routes=" + link.getRoutes().size());
                        ready.offer(network);
                    }
                }
            };
            manager.registerNetworkCallback(request, callback);
            try {
                Network net = ready.poll(WAIT, TimeUnit.MILLISECONDS);
                require(net != null, "VPN routes not ready");
                return net;
            } finally {
                manager.unregisterNetworkCallback(callback);
            }
        }

        private void compare(String lib) throws Exception {
            // Match MihomoTunDefaults.MTU from the Android app.
            final int mtu = 9000;
            System.loadLibrary("driver");
            try (InputStream template = getAssets().open("tun-template")) {
                Files.copy(template, new File(getFilesDir(), "tun-template").toPath());
            }
            try (ParcelFileDescriptor device = new Builder()
                .setSession("WeaveBench").addAllowedApplication(getPackageName())
                .setMtu(mtu).setBlocking(false)
                .addAddress("198.18.0.1", 30).addRoute("192.0.2.7", 32)
                .addAddress("fdfe:dcba:9876:1::1", 112).addRoute("2001:db8:4::7", 128)
                .establish()) {
                require(device != null, "VPN not established");
                int result = runBench(device.getFd(), lib, getFilesDir().getPath(), waitForAdapter().getNetworkHandle(), mtu);
                File log = new File(getFilesDir(), "result.log");
                if (log.isFile()) {
                    try (BufferedReader in = new BufferedReader(new FileReader(log))) {
                        String line;
                        while ((line = in.readLine()) != null) Log.i(TAG, line);
                    }
                }
                require(result == 0, "benchmark driver status " + result);
            }
        }

        @Override public int onStartCommand(Intent intent, int flags, int startId) {
            NotificationManager manager = getSystemService(NotificationManager.class);
            manager.createNotificationChannel(new NotificationChannel("test", "Test", NotificationManager.IMPORTANCE_LOW));
            startForeground(1, new Notification.Builder(this, "test").setContentTitle("Weave adapter test")
                .setSmallIcon(android.R.drawable.stat_sys_warning).build());
            new Thread(() -> {
                try {
                    String lib = getApplicationInfo().nativeLibraryDir;
                    if (new File(lib, "libdriver.so").isFile()) {
                        compare(lib);
                        Log.i(TAG, "TUN_DEVICE_OK Android comparison VpnService");
                        return;
                    }
                    System.loadLibrary("weave_lab");
                    System.loadLibrary("probe");
                    int port, seconds, mtu;
                    try (BufferedReader in = new BufferedReader(new InputStreamReader(getAssets().open("tls-port"), StandardCharsets.US_ASCII));
                         InputStream root = getAssets().open("lab.der")) {
                        port = Integer.parseInt(in.readLine());
                        seconds = Integer.parseInt(in.readLine());
                        mtu = Integer.parseInt(in.readLine());
                        DnsTls.testRoot(root);
                    }
                    try (ParcelFileDescriptor device = new Builder()
                        .setSession("WeaveLab").addAllowedApplication(getPackageName())
                        .setMtu(mtu).setBlocking(false)
                        .addAddress("172.19.0.1", 30).addRoute("172.19.0.2", 32).addRoute("198.18.0.0", 16)
                        .addAddress("fdfe:dcba:9876::1", 126).addRoute("fdfe:dcba:9876::2", 128)
                        .addRoute("fdfe:dcba:9876:1::", 112)
                        .establish()) {
                        require(device != null, "VPN not established");
                        AtomicInteger approved = new AtomicInteger();
                        AtomicInteger secure = new AtomicInteger();
                        DnsTls.protection(fd -> {
                            if (!protect(fd)) return false;
                            approved.incrementAndGet();
                            return true;
                        }, socket -> {
                            require(socket.isBound() && !socket.isConnected(), "TLS protection phase");
                            if (!protect(socket)) {
                                Log.e(TAG, "TUN_PROTECTION_REFUSED TLS");
                                return false;
                            }
                            secure.incrementAndGet();
                            return true;
                        });
                        try {
                            Network network = waitForAdapter();
                            Log.i(TAG, "TUN_PROVIDER host-loopback");
                            test(device.getFd(), network, "10.0.2.2", port, port, seconds, mtu);
                            require(secure.get() == 2, "expected one protected socket per encrypted upstream");
                            if (seconds == 0) {
                                require(approved.get() == 6, "TCP, UDP and DNS protection");
                                Log.i(TAG, "TUN_PROVIDER device-loopback");
                                try (LocalDns peer = new LocalDns(getAssets(), DOMAINS)) {
                                    test(device.getFd(), network, "127.0.0.1", peer.dotPort(), peer.dohPort(), seconds, mtu);
                                    peer.verify();
                                }
                            }
                        } finally {
                            DnsTls.protection(null, null);
                            Log.i(TAG, "TUN_PROTECTED sockets=" + approved.get() + " tls=" + secure.get());
                        }
                        if (seconds == 0) {
                            require(approved.get() == 12 && secure.get() == 4, "on-device socket protection");
                        } else {
                            require(approved.get() >= 9 + seconds, "live socket protection");
                            Log.i(TAG, "DEVICE_LOAD_OK platform=Android seconds=" + seconds
                                + " authenticated=2 messages=" + 4 * seconds);
                        }
                    }
                    Log.i(TAG, "TUN_DEVICE_OK Android ipv4 ipv6 dns tcp udp VpnService");
                } catch (Throwable failure) {
                    Log.e(TAG, "TUN_FAILED", failure);
                } finally {
                    stopSelf();
                }
            }, "vpn-test").start();
            return START_NOT_STICKY;
        }
    }

    private static void require(boolean ok, String reason) {
        if (!ok) throw new AssertionError(reason);
    }

    private static Socket connect(Network net, InetAddress host, int port) throws IOException {
        Socket socket = net.getSocketFactory().createSocket();
        socket.connect(new InetSocketAddress(host, port), WAIT);
        socket.setSoTimeout(WAIT);
        return socket;
    }

    private static byte[] exchange(DatagramSocket socket, byte[] data) throws IOException {
        socket.send(new DatagramPacket(data, data.length));
        DatagramPacket reply = new DatagramPacket(new byte[16384], 16384);
        socket.receive(reply);
        return Arrays.copyOf(reply.getData(), reply.getLength());
    }

    private static byte[] reverseQuestion(byte[] q, byte[] ip) {
        ByteArrayOutputStream ptr = new ByteArrayOutputStream();
        ptr.write(q, 0, 12);
        for (int i = ip.length - 1; i >= 0; i--) {
            int value = ip[i] & 255;
            if (ip.length == 4) {
                byte[] part = Integer.toString(value).getBytes(StandardCharsets.US_ASCII);
                ptr.write(part.length);
                ptr.write(part, 0, part.length);
            } else {
                ptr.write(1);
                ptr.write(Character.forDigit(value & 15, 16));
                ptr.write(1);
                ptr.write(Character.forDigit(value >>> 4, 16));
            }
        }
        byte[] end = (ip.length == 4 ? "\7in-addr\4arpa" : "\3ip6\4arpa").getBytes(StandardCharsets.US_ASCII);
        ptr.write(end, 0, end.length);
        ptr.write(new byte[]{0,0,12,0,1}, 0, 5);
        return ptr.toByteArray();
    }

    private static InetAddress traffic(Network net, boolean v6, int tcp, int udp, int mtu, byte[] burst) throws IOException {
        InetAddress dns = InetAddress.getByName(v6 ? "fdfe:dcba:9876::2" : "172.19.0.2");
        byte[] q = {1,2,1,0,0,1,0,0,0,0,0,0,4,'i','t','e','m',4,'t','e','s','t',0,0,1,0,1};
        if (v6) q[24] = 28;
        byte[] response;
        try (DatagramSocket socket = new DatagramSocket()) {
            net.bindSocket(socket);
            socket.setSoTimeout(WAIT);
            socket.connect(dns, 53);
            response = exchange(socket, q);
            byte[] ptr = reverseQuestion(q, Arrays.copyOfRange(response, response.length - (v6 ? 16 : 4), response.length));
            checkAnswer(ptr, exchange(socket, ptr), Arrays.copyOfRange(q, 12, q.length - 4));
            Log.i(TAG, "TUN_PTR v" + (v6 ? 6 : 4) + " ok");
            byte[] real = q.clone();
            real[13] = 'r';
            real[14] = 'e';
            real[15] = 'a';
            real[16] = 'l';
            real[24] = 1;
            byte[] actual = exchange(socket, real);
            require(actual.length == 43 && Arrays.equals(Arrays.copyOfRange(actual, 39, 43),
                new byte[]{127,0,0,1}), "real DNS");
            Log.i(TAG, "TUN_DNS_REAL v" + (v6 ? 6 : 4));
        }
        require(response.length == q.length + (v6 ? 28 : 16) && response[7] == 1, "virtual DNS");
        InetAddress mapped = InetAddress.getByAddress(Arrays.copyOfRange(response,
            response.length - (v6 ? 16 : 4), response.length));
        Log.i(TAG, "TUN_DNS " + mapped.getHostAddress());
        try (Socket socket = connect(net, dns, 53)) {
            DataOutputStream out = new DataOutputStream(socket.getOutputStream());
            DataInputStream in = new DataInputStream(socket.getInputStream());
            for (int i = 0; i < 2; ++i) { out.writeShort(q.length); out.write(q); }
            for (int i = 0; i < 2; ++i) {
                byte[] reply = new byte[in.readUnsignedShort()];
                in.readFully(reply);
                require(Arrays.equals(reply, response), "TCP DNS");
            }
            socket.shutdownOutput();
            require(in.read() == -1, "DNS EOF");
        }
        try (DatagramSocket socket = new DatagramSocket()) {
            net.bindSocket(socket);
            socket.setSoTimeout(WAIT);
            socket.connect(mapped, udp);
            for (int n : new int[]{1, 128, 1451, 1024, 17, 4096, 12345}) {
                byte[] data = new byte[n];
                for (int i = 0; i < n; ++i) data[i] = (byte)(i % 251);
                require(Arrays.equals(exchange(socket, data), data), "UDP content");
            }
        }
        try (Socket socket = connect(net, mapped, tcp)) {
            if (burst.length != 0) {
                byte[] recovered = new byte[burst.length];
                long start = System.nanoTime();
                socket.getOutputStream().write(42);
                new DataInputStream(socket.getInputStream()).readFully(recovered);
                long micros = (System.nanoTime() - start) / 1000;
                require(Arrays.equals(recovered, burst), "loss recovery content");
                Log.i(TAG, "TUN_LOSS ip=" + (v6 ? 6 : 4) + " bytes=" + burst.length + " total_us=" + micros + " verified=1");
                require(micros < 900000, "TCP repair waited for the retransmit timer");
            }
            byte[] payload = new byte[SIZE];
            for (int i = 0; i < SIZE; ++i) payload[i] = (byte)(i % 251);
            socket.getOutputStream().write(payload);
            socket.shutdownOutput();
            DataInputStream in = new DataInputStream(socket.getInputStream());
            byte[] reply = new byte[SIZE];
            in.readFully(reply);
            require(Arrays.equals(payload, reply), "TCP content");
            require(in.read() == 99 && in.read() == -1, "TCP half close");
        }
        Log.i(TAG, "TUN_TRAFFIC v" + (v6 ? 6 : 4) + " tcp_bytes=" + SIZE + " mtu=" + mtu + " udp=7 max_udp=12345 half_close=ok");
        return mapped;
    }

    private static void checkAnswer(byte[] q, byte[] reply, byte[] address) {
        int base = q.length;
        require(reply.length == base + 12 + address.length && reply[0] == q[0] && reply[1] == q[1]
            && (reply[3] & 15) == 0 && reply[7] == 1 && reply[base + 3] == q[base - 3]
            && Arrays.equals(Arrays.copyOfRange(reply, 12, base), Arrays.copyOfRange(q, 12, base))
            && Arrays.equals(Arrays.copyOfRange(reply, base + 12, reply.length), address),
            "TLS answer length=" + reply.length + " rcode=" + (reply[3] & 15));
    }

    private static DatagramSocket datagram(Network net, InetAddress host, int port) throws IOException {
        DatagramSocket socket = new DatagramSocket();
        net.bindSocket(socket);
        socket.setSoTimeout(WAIT);
        socket.connect(host, port);
        return socket;
    }

    private static final class Encrypted implements AutoCloseable {
        final boolean http;
        final DatagramSocket udp;
        final Socket tcp;
        final DataInputStream in;
        final OutputStream out;
        long sent;

        Encrypted(Network net, boolean http) throws IOException {
            this.http = http;
            InetAddress gateway = InetAddress.getByName(http ? "172.19.0.2" : "fdfe:dcba:9876::2");
            udp = datagram(net, gateway, 53);
            tcp = connect(net, gateway, 53);
            tcp.setTcpNoDelay(true);
            out = tcp.getOutputStream();
            in = new DataInputStream(tcp.getInputStream());
        }

        long query(int i) throws IOException {
            byte[] q = {1,(byte)i,1,0,0,1,0,0,0,0,0,0,4,'n',(byte)('a'+i/676),
                (byte)('a'+i/26%26),(byte)('a'+i%26),3,'d','o',(byte)(http ? 'h' : 't'),
                4,'t','e','s','t',0,0,1,0,1};
            long start = System.nanoTime();
            checkAnswer(q, exchange(udp, q), new byte[]{127,0,0,1});
            long elapsed = (System.nanoTime() - start) / 1000;
            // Request the other family through the other downstream transport.
            q[0] = 2;
            q[q.length-3] = 28;
            byte[] frame = new byte[q.length+2];
            frame[1] = (byte)q.length;
            System.arraycopy(q, 0, frame, 2, q.length);
            out.write(frame);
            sent += frame.length;
            byte[] response = new byte[in.readUnsignedShort()];
            in.readFully(response);
            byte[] v6 = new byte[16];
            v6[15] = 1;
            checkAnswer(q, response, v6);
            return elapsed;
        }

        void latency() throws IOException {
            long[] times = new long[DOMAINS];
            for (int i = 0; i < DOMAINS; i++) times[i] = query(i);
            Arrays.sort(times, 1, DOMAINS);
            Log.i(TAG, "TUN_ENCRYPTED " + (http ? "DoH" : "DoT") + " domains=" + DOMAINS
                + " first_us=" + times[0] + " warm_p50_us=" + times[16] + " warm_p95_us=" + times[31]);
        }

        void finishQueries() throws IOException {
            tcp.shutdownOutput();
            require(in.read() == -1, "encrypted TCP DNS EOF");
        }

        public void close() throws IOException {
            udp.close();
            tcp.close();
        }
    }

    private static void echo(Socket peer) throws IOException {
        try (Socket socket = peer) {
            socket.setSoTimeout(WAIT);
            InputStream in = socket.getInputStream();
            OutputStream out = socket.getOutputStream();
            byte[] data = new byte[32768];
            int n;
            while ((n = in.read(data)) != -1) out.write(data, 0, n);
            out.write(99);
        }
    }

    private static void streamRound(Socket socket, byte[] data, boolean finish) throws IOException {
        socket.getOutputStream().write(data);
        if (finish) socket.shutdownOutput();
        byte[] reply = new byte[data.length];
        DataInputStream in = new DataInputStream(socket.getInputStream());
        in.readFully(reply);
        require(Arrays.equals(data, reply), "live TCP content");
        if (finish) require(in.read() == 99 && in.read() == -1, "live TCP EOF");
    }

    private static String usage() throws IOException {
        try (BufferedReader reader = new BufferedReader(new FileReader("/proc/self/status"))) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.startsWith("VmRSS:")) return "rss_kib=" + line.trim().split("\\s+")[1]
                    + " fds=" + new File("/proc/self/fd").list().length;
            }
        }
        throw new IOException("missing process memory sample");
    }

    private static Socket paused(Network net, InetAddress address, int port, byte[] payload) throws IOException {
        Socket socket = net.getSocketFactory().createSocket();
        socket.setReceiveBufferSize(4096);
        socket.setSoTimeout(WAIT);
        socket.connect(new InetSocketAddress(address, port), WAIT);
        socket.getOutputStream().write(payload);
        socket.shutdownOutput();
        return socket;
    }

    private static void resume(Socket socket, byte[] payload) throws IOException {
        DataInputStream in = new DataInputStream(socket.getInputStream());
        byte[] data = new byte[payload.length];
        in.readFully(data);
        require(Arrays.equals(payload, data), "paused TCP payload");
        require(in.read() == 99 && in.read() == -1, "paused TCP close");
        socket.close();
    }

    private static void live(Network net, int seconds, InetAddress v4, InetAddress v6,
                             int tcp, int udp, Encrypted dot, Encrypted doh) throws Exception {
        byte[] data = new byte[6279];
        for (int i = 0; i < data.length; ++i) data[i] = (byte)(i % 251);
        byte[] slow = new byte[seconds >= PAUSE ? SIZE : 0];
        for (int i = 0; i < slow.length; ++i) slow[i] = (byte)(i % 251);
        try (Socket firstReader = seconds >= PAUSE ? paused(net, v4, tcp, slow) : null;
             Socket secondReader = seconds >= PAUSE ? paused(net, v6, tcp, slow) : null;
             Socket persistent = connect(net, v4, tcp);
             DatagramSocket a = datagram(net, v4, udp);
             DatagramSocket b = datagram(net, v6, udp)) {
            long origin = System.nanoTime();
            long[] samples = new long[120];
            int n = 0;
            for (int i = 0; i < seconds; i++) {
                samples[n++] = dot.query(i);
                samples[n++] = doh.query(i);
                data[0] = (byte)i;
                data[1] = (byte)(i >> 8);
                byte[] small = Arrays.copyOf(data, 1280);
                byte[] large = Arrays.copyOf(data, 12345);
                byte[] first = (i & 1) == 0 ? small : large;
                byte[] second = (i & 1) == 0 ? large : small;
                require(Arrays.equals(first, exchange(a, first)), "live UDP v4");
                require(Arrays.equals(second, exchange(b, second)), "live UDP v6");
                streamRound(persistent, data, false);
                try (Socket socket = connect(net, v6, tcp)) {
                    streamRound(socket, data, true);
                }
                int done = i + 1;
                if (done == 1 || done % 60 == 0 || done == seconds) {
                    Arrays.sort(samples, 0, n);
                    Log.i(TAG, "DEVICE_TICK seconds=" + done + " " + usage() + " tcp=" + done * 2
                        + " udp=" + done * 2 + " dns=" + done * 4 + " miss_p50_us=" + samples[(n-1)/2]
                        + " miss_p95_us=" + samples[(95*n-1)/100] + " miss_max_us=" + samples[n-1]);
                    n = 0;
                }
                TimeUnit.NANOSECONDS.sleep(origin + TimeUnit.SECONDS.toNanos(done) - System.nanoTime());
                if (done == PAUSE) {
                    resume(firstReader, slow);
                    resume(secondReader, slow);
                    Log.i(TAG, "TUN_RESUMED ip=dual seconds=" + done + " bytes=" + 2*SIZE + " verified=1");
                }
            }
            persistent.shutdownOutput();
            InputStream tail = persistent.getInputStream();
            require(tail.read() == 99 && tail.read() == -1, "live persistent EOF");
            long ms = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - origin);
            require(ms >= seconds * 1000L, "short device run");
            Log.i(TAG, "DEVICE_LOAD_ELAPSED millis=" + ms);
        }
    }

    private static void test(int fd, Network net, String host, int dotPort, int dohPort, int seconds, int mtu) throws Exception {
        byte[] burst = new byte[mtu == 1500 ? 13000 : 0];
        for (int i = 0; i < burst.length; i++) burst[i] = (byte)(i % 251);
        ExecutorService tasks = Executors.newFixedThreadPool(seconds >= PAUSE ? 7 : 5);
        InetAddress local = InetAddress.getByName("127.0.0.1");
        try (DatagramSocket dns = new DatagramSocket(0, local);
             ServerSocket tcp = new ServerSocket(0, 8, local);
             DatagramSocket udp = new DatagramSocket(0, local)) {
            dns.setSoTimeout(seconds == 0 ? WAIT : 75000);
            tcp.setSoTimeout(WAIT);
            udp.setSoTimeout(WAIT);
            Future<?> resolve = tasks.submit(() -> {
                int total = 0;
                for (;;) {
                    DatagramPacket query = new DatagramPacket(new byte[512], 512);
                    dns.receive(query);
                    if (query.getLength() == 1 && query.getSocketAddress().equals(udp.getLocalSocketAddress())) break;
                    total++;
                    require(query.getLength() == 27 && query.getData()[24] == 1, "A question");
                    byte[] answer = Arrays.copyOf(query.getData(), 43);
                    answer[2] = (byte)129;
                    answer[3] = (byte)128;
                    answer[7] = 1;
                    byte[] rr = {(byte)192,12,0,1,0,1,0,0,0,60,0,4,127,0,0,1};
                    System.arraycopy(rr, 0, answer, 27, rr.length);
                    dns.send(new DatagramPacket(answer, answer.length, query.getSocketAddress()));
                }
                require(seconds == 0 ? total == 2 : total >= 2, "plain DNS query count");
                Log.i(TAG, "TUN_PLAIN_DNS requests=" + total);
                return null;
            });
            Future<?> datagrams = tasks.submit(() -> {
                for (int i = 0; i < 14 + seconds * 2; ++i) {
                    DatagramPacket packet = new DatagramPacket(new byte[16384], 16384);
                    udp.receive(packet);
                    udp.send(packet);
                }
                return null;
            });
            Future<?> streams = tasks.submit(() -> {
                for (int i = 0; i < 2; i++) {
                    Socket client = tcp.accept();
                    if (burst.length > 0) {
                        require(client.getInputStream().read() == 42, "missing loss-test request");
                        client.getOutputStream().write(burst);
                    }
                    echo(client);
                }
                if (seconds > 0) {
                    Future<?>[] readers = new Future<?>[seconds >= PAUSE ? 2 : 0];
                    for (int i = 0; i < readers.length; ++i) {
                        Socket connection = tcp.accept();
                        readers[i] = tasks.submit(() -> { echo(connection); return null; });
                    }
                    Socket first = tcp.accept();
                    Future<?> persistent = tasks.submit(() -> { echo(first); return null; });
                    for (int i = 0; i < seconds; i++) echo(tcp.accept());
                    persistent.get();
                    for (Future<?> reader : readers) reader.get();
                }
                return null;
            });
            String rules = "DNS,127.0.0.1:" + dns.getLocalPort() + ",A\nDNS-REAL,+.real.test"
                + "\nDNS-REAL,+.doh.test\nDNS-REAL,+.dot.test"
                + "\nDNS-POLICY,+.doh.test," + host + ":" + dohPort + ",DUAL,DOH,resolver.test,/dns-query"
                + "\nDNS-POLICY,+.dot.test," + host + ":" + dotPort + ",DUAL,DOT,resolver.test"
                + "\nDOMAIN,item.test,DIRECT\nMATCH,REJECT";
            long handle = open(rules.getBytes(StandardCharsets.US_ASCII), fd, mtu, burst.length > 0 ? tcp.getLocalPort() : 0);
            require(handle != 0, "engine open");
            AtomicBoolean stop = new AtomicBoolean();
            int[] windows = new int[2];
            Future<?> pump = tasks.submit(() -> {
                while (!stop.get()) {
                    int status = step(handle);
                    require(status >= 0, "VPN step " + status);
                    windows[0] += status & 255;
                    windows[1] += status >> 8;
                }
            });
            long[] stats;
            long tcpDns;
            try {
                InetAddress v4 = traffic(net, false, tcp.getLocalPort(), udp.getLocalPort(), mtu, burst);
                InetAddress v6 = traffic(net, true, tcp.getLocalPort(), udp.getLocalPort(), mtu, burst);
                try (Encrypted dot = new Encrypted(net, false); Encrypted doh = new Encrypted(net, true)) {
                    if (seconds == 0) {
                        dot.latency();
                        doh.latency();
                    } else {
                        live(net, seconds, v4, v6, tcp.getLocalPort(), udp.getLocalPort(), dot, doh);
                    }
                    dot.finishQueries();
                    doh.finishQueries();
                    tcpDns = dot.sent + doh.sent;
                }
                datagrams.get();
                streams.get();
                udp.send(new DatagramPacket(new byte[1], 1, dns.getLocalSocketAddress()));
                resolve.get();
                Thread.sleep(150);
            } finally {
                stop.set(true);
                try { pump.get(); }
                finally {
                    stats = finish(handle);
                    Log.i(TAG, "TUN_STATS " + Arrays.toString(stats));
                }
            }
            int paused = seconds >= PAUSE ? 2 : 0;
            if (paused != 0) {
                Log.i(TAG, "TUN_PAUSED zero_window=" + Arrays.toString(windows));
                require(windows[0] >= 5 && windows[1] >= 5, "missing zero window probes");
            }
            long sent = (2L + paused) * SIZE + 2L * 6279 * seconds;
            if (burst.length > 0) {
                require(stats[11] >= 6, "three retransmits per family");
                for (int i = 0; i < 2; i++) {
                    Log.i(TAG, "TUN_UPLOAD_LOSS ip=" + (4 + 2*i) + " verified=" + SIZE + " sacks=" + stats[16 + i]);
                    require(stats[16 + i] > 0, "no selective acknowledgments on reordered upload");
                }
            }
            int packets = 14 + seconds * 2;
            int queries = 10 + 4 * (seconds == 0 ? DOMAINS : seconds);
            long[] expected = {0, 0, 0, 0, sent + 116 + tcpDns + (burst.length > 0 ? 2 : 0), sent + 2 * burst.length + 2 + paused + (seconds > 0 ? seconds + 1 : 0),
                packets, packets, 0, queries};
            require(Arrays.equals(Arrays.copyOf(stats, expected.length), expected), "counts");
        } finally {
            tasks.shutdownNow();
        }
    }
}
