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
import java.io.DataInputStream;
import java.io.File;
import java.io.FileReader;
import java.nio.file.Files;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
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

// Test-only APK. Only this app's two synthetic prefixes enter the VPN.
public final class VpnProbe extends Activity {
    private static final String TAG = "WeaveTunTest";
    private static final int WAIT = 8000;
    private static final int SIZE = 262295;
    private static native long open(byte[] rules);
    private static native int step(long handle, int fd);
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
                    try (ParcelFileDescriptor device = new Builder()
                        .setSession("WeaveLab").addAllowedApplication(getPackageName())
                        .setMtu(1500).setBlocking(false)
                        .addAddress("198.18.0.1", 16).addRoute("198.18.0.0", 16)
                        .addAddress("fdfe:dcba:9876:1::1", 112).addRoute("fdfe:dcba:9876:1::", 112)
                        .establish()) {
                        require(device != null, "VPN not established");
                        AtomicInteger approved = new AtomicInteger();
                        DnsTls.protection(fd -> {
                            if (!protect(fd)) return false;
                            approved.incrementAndGet();
                            return true;
                        }, this::protect);
                        try {
                            test(device.getFd(), waitForAdapter());
                        } finally {
                            DnsTls.protection(null, null);
                        }
                        Log.i(TAG, "TUN_PROTECTED sockets=" + approved.get());
                        require(approved.get() == 6, "TCP, UDP and DNS protection");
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
        DatagramPacket reply = new DatagramPacket(new byte[8192], 8192);
        socket.receive(reply);
        return Arrays.copyOf(reply.getData(), reply.getLength());
    }

    private static void traffic(Network net, boolean v6, int tcp, int udp) throws IOException {
        InetAddress dns = InetAddress.getByName(v6 ? "fdfe:dcba:9876:1::2" : "198.18.0.2");
        byte[] q = {1,2,1,0,0,1,0,0,0,0,0,0,4,'i','t','e','m',4,'t','e','s','t',0,0,1,0,1};
        if (v6) q[24] = 28;
        byte[] response;
        try (DatagramSocket socket = new DatagramSocket()) {
            net.bindSocket(socket);
            socket.setSoTimeout(WAIT);
            socket.connect(dns, 53);
            response = exchange(socket, q);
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
            for (int n : new int[]{1, 128, 1451, 1024, 17, 4096, 6153}) {
                byte[] data = new byte[n];
                for (int i = 0; i < n; ++i) data[i] = (byte)(i % 251);
                require(Arrays.equals(exchange(socket, data), data), "UDP content");
            }
        }
        try (Socket socket = connect(net, mapped, tcp)) {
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
        Log.i(TAG, "TUN_TRAFFIC v" + (v6 ? 6 : 4) + " tcp_bytes=" + SIZE + " udp=7 max_udp=6153 half_close=ok");
    }

    private static void test(int fd, Network net) throws Exception {
        ExecutorService tasks = Executors.newFixedThreadPool(4);
        InetAddress local = InetAddress.getByName("127.0.0.1");
        try (DatagramSocket dns = new DatagramSocket(0, local);
             ServerSocket tcp = new ServerSocket(0, 8, local);
             DatagramSocket udp = new DatagramSocket(0, local)) {
            dns.setSoTimeout(WAIT);
            tcp.setSoTimeout(WAIT);
            udp.setSoTimeout(WAIT);
            Future<?> resolve = tasks.submit(() -> {
                for (int i = 0; i < 2; i++) {
                    DatagramPacket query = new DatagramPacket(new byte[512], 512);
                    dns.receive(query);
                    require(query.getLength() == 27 && query.getData()[24] == 1, "A question");
                    byte[] answer = Arrays.copyOf(query.getData(), 43);
                    answer[2] = (byte)129;
                    answer[3] = (byte)128;
                    answer[7] = 1;
                    byte[] rr = {(byte)192,12,0,1,0,1,0,0,0,60,0,4,127,0,0,1};
                    System.arraycopy(rr, 0, answer, 27, rr.length);
                    dns.send(new DatagramPacket(answer, answer.length, query.getSocketAddress()));
                }
                return null;
            });
            Future<?> datagrams = tasks.submit(() -> {
                for (int i = 0; i < 14; ++i) {
                    DatagramPacket packet = new DatagramPacket(new byte[8192], 8192);
                    udp.receive(packet);
                    udp.send(packet);
                }
                return null;
            });
            Future<?> streams = tasks.submit(() -> {
                for (int i = 0; i < 2; ++i) {
                    try (Socket socket = tcp.accept()) {
                        socket.setSoTimeout(WAIT);
                        InputStream in = socket.getInputStream();
                        OutputStream out = socket.getOutputStream();
                        byte[] data = new byte[32768];
                        int n;
                        while ((n = in.read(data)) != -1) out.write(data, 0, n);
                        out.write(99);
                    }
                }
                return null;
            });
            String rules = "DNS,127.0.0.1:" + dns.getLocalPort() + ",A\nDNS-REAL,+.real.test\nDOMAIN,item.test,DIRECT\nMATCH,REJECT";
            long handle = open(rules.getBytes(StandardCharsets.US_ASCII));
            require(handle != 0, "engine open");
            AtomicBoolean stop = new AtomicBoolean();
            Future<?> pump = tasks.submit(() -> {
                while (!stop.get()) {
                    int status = step(handle, fd);
                    require(status == 0, "VPN step " + status);
                }
            });
            long[] stats;
            try {
                traffic(net, false, tcp.getLocalPort(), udp.getLocalPort());
                traffic(net, true, tcp.getLocalPort(), udp.getLocalPort());
                resolve.get();
                datagrams.get();
                streams.get();
                Thread.sleep(150);
            } finally {
                stop.set(true);
                try { pump.get(); }
                finally {
                    stats = finish(handle);
                    Log.i(TAG, "TUN_STATS " + Arrays.toString(stats));
                }
            }
            long[] expected = {0, 0, 0, 0, 2L * SIZE + 116, 2L * SIZE + 2, 14, 14, 0, 8};
            require(Arrays.equals(Arrays.copyOf(stats, expected.length), expected), "counts");
        } finally {
            tasks.shutdownNow();
        }
    }
}
