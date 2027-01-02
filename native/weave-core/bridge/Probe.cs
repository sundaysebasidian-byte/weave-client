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
        if (port <= 0 || Apply("MATCH,unknown") != -1) throw new Exception("configuration");
        using (var socket = new TcpClient("127.0.0.1", port))
        {
            socket.ReceiveTimeout = 5000;
            var data = Encoding.ASCII.GetBytes("CONNECT 127.0.0.1:1 HTTP/1.1\r\n\r\n");
            var stream = socket.GetStream();
            stream.Write(data, 0, data.Length);
            if (!new StreamReader(stream).ReadLine().StartsWith("HTTP/1.1 403 "))
                throw new Exception("unexpected status");
        }
        if (Apply("DST-PORT,1,REJECT\nMATCH,DIRECT") != port || weave_lab_stop() != 0)
            throw new Exception("reload or stop failed");
        Console.WriteLine("BRIDGE C# OK");
    }
}
