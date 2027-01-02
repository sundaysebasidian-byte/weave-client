using System;
using System.IO;
using System.Net.Sockets;
using System.Runtime.InteropServices;
using System.Text;

public static class WeaveProbe
{
    [DllImport("weave_lab", CallingConvention = CallingConvention.Cdecl)]
    private static extern int weave_lab_apply(byte[] data, UIntPtr length);

    [DllImport("weave_lab", CallingConvention = CallingConvention.Cdecl)]
    private static extern int weave_lab_stop();

    private static int Apply(string text)
    {
        var bytes = Encoding.UTF8.GetBytes(text);
        return weave_lab_apply(bytes, (UIntPtr)bytes.Length);
    }

    public static void Run()
    {
        int port = Apply("MATCH,REJECT");
        if (port <= 0 || Apply("DST-PORT," + port + ",DIRECT\nMATCH,REJECT") != port) throw new Exception("configuration");
        using (var socket = new TcpClient("127.0.0.1", port))
        {
            socket.ReceiveTimeout = 5000;
            var data = Encoding.ASCII.GetBytes("CONNECT 127.0.0.1:" + port + " HTTP/1.1\r\n\r\n");
            var stream = socket.GetStream();
            var lines = new StreamReader(stream, Encoding.ASCII);
            stream.Write(data, 0, data.Length);
            if (lines.ReadLine() != "HTTP/1.1 200 Connection Established" || lines.ReadLine() != "")
                throw new Exception("tunnel setup");
            if (Apply("MATCH,REJECT") != port || Apply("MATCH,unknown") != -1)
                throw new Exception("reload");
            stream.Write(data, 0, data.Length);
            socket.Client.Shutdown(SocketShutdown.Send);
            if (lines.ReadLine() != "HTTP/1.1 403 Forbidden" || lines.ReadLine() != "" || lines.ReadLine() != null)
                throw new Exception("tunnel reply");
        }
        if (weave_lab_stop() != 0) throw new Exception("stop failed");
        Console.WriteLine("BRIDGE C# OK");
    }
}
