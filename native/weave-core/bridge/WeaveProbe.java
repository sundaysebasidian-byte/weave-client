import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.Socket;
import java.nio.charset.StandardCharsets;

public final class WeaveProbe {
    static native int apply(byte[] bytes);
    static native int stop();

    static int policy(String text) { return apply(text.getBytes(StandardCharsets.UTF_8)); }

    public static void main(String[] args) throws Exception {
        System.load(args[0]);
        System.load(args[1]);
        int port = policy("MATCH,REJECT");
        if (port <= 0 || policy("MATCH,unknown") != -1) throw new AssertionError();
        try (Socket socket = new Socket("127.0.0.1", port)) {
            socket.setSoTimeout(5000);
            socket.getOutputStream().write("CONNECT 127.0.0.1:1 HTTP/1.1\r\n\r\n".getBytes(StandardCharsets.US_ASCII));
            String status = new BufferedReader(new InputStreamReader(socket.getInputStream())).readLine();
            if (!status.startsWith("HTTP/1.1 403 ")) throw new AssertionError(status);
        }
        if (policy("DST-PORT,1,REJECT\nMATCH,DIRECT") != port || stop() != 0) throw new AssertionError();
        System.out.println("BRIDGE Java JNI OK");
    }
}
