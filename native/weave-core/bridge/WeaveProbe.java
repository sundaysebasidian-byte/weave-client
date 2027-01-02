import io.weave.lab.DnsTls;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.Socket;
import java.nio.charset.StandardCharsets;

public final class WeaveProbe {
    static native int apply(byte[] bytes);
    static native int stop();
    static native int probeTls(int port);

    static int policy(String text) { return apply(text.getBytes(StandardCharsets.UTF_8)); }

    public static void main(String[] args) throws Exception {
        System.load(args[0]);
        System.load(args[1]);
        if (args.length == 4) {
            DnsTls.testRoot(args[3]);
            if (probeTls(Integer.parseInt(args[2])) != 0) throw new AssertionError();
            return;
        }
        int port = policy("MATCH,REJECT");
        if (port <= 0 || policy("DST-PORT," + port + ",DIRECT\nMATCH,REJECT") != port) throw new AssertionError();
        try (Socket socket = new Socket("127.0.0.1", port)) {
            socket.setSoTimeout(5000);
            byte[] request = ("CONNECT 127.0.0.1:" + port + " HTTP/1.1\r\n\r\n").getBytes(StandardCharsets.US_ASCII);
            BufferedReader lines = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.US_ASCII));
            socket.getOutputStream().write(request);
            if (!"HTTP/1.1 200 Connection Established".equals(lines.readLine()) || !"".equals(lines.readLine())) throw new AssertionError();
            if (policy("MATCH,REJECT") != port || policy("MATCH,unknown") != -1) throw new AssertionError();
            socket.getOutputStream().write(request);
            socket.shutdownOutput();
            if (!"HTTP/1.1 403 Forbidden".equals(lines.readLine()) || !"".equals(lines.readLine()) || lines.readLine() != null)
                throw new AssertionError();
        }
        if (stop() != 0) throw new AssertionError();
        System.out.println("BRIDGE Java JNI OK");
    }
}
