using System.Net;
using System.Net.Sockets;

namespace Weave.Windows.Core;

/// <summary>Mihomo's mixed SOCKS/HTTP listener binds both TCP and UDP on the same IPv4 loopback port.</summary>
internal static class LocalMixedPort
{
    internal static int Select(int firstCandidate = 0)
    {
        for (var attempt = 0; attempt < 32; attempt++)
        {
            try
            {
                using var tcp = Bind(SocketType.Stream, ProtocolType.Tcp, attempt == 0 ? firstCandidate : 0);
                var port = ((IPEndPoint)tcp.LocalEndPoint!).Port;
                using var udp = Bind(SocketType.Dgram, ProtocolType.Udp, port);
                return port;
            }
            catch (SocketException ex) when (Unavailable(ex)) { }
        }
        throw new IOException(L.T("本地端口被占用"));
    }

    // Validation and setup may take time. Recheck the same two endpoints directly
    // before launching the child, without changing the port authenticated in its config.
    internal static void EnsureAvailable(int port)
    {
        try
        {
            using var tcp = Bind(SocketType.Stream, ProtocolType.Tcp, port);
            using var udp = Bind(SocketType.Dgram, ProtocolType.Udp, port);
        }
        catch (SocketException ex) when (Unavailable(ex))
        { throw new IOException(L.T("本地端口被占用"), ex); }
    }

    private static Socket Bind(SocketType kind, ProtocolType protocol, int port)
    {
        var socket = new Socket(AddressFamily.InterNetwork, kind, protocol);
        try
        {
            socket.ExclusiveAddressUse = true;
            socket.Bind(new IPEndPoint(IPAddress.Loopback, port));
            return socket;
        }
        catch { socket.Dispose(); throw; }
    }

    private static bool Unavailable(SocketException ex) =>
        ex.SocketErrorCode is SocketError.AddressAlreadyInUse or SocketError.AccessDenied;
}
