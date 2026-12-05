using System.Net;
using System.Net.Sockets;

namespace Weave.Windows.Core;

/// <summary>Mihomo's mixed SOCKS/HTTP listener binds both TCP and UDP on the same IPv4 loopback port.</summary>
internal static class LocalMixedPort
{
    // Start outside the default Windows client ephemeral range (49152–65535).
    // A TCP port-0 bind may return sequential candidates in the same contiguous
    // UDP-excluded block. A permuted, non-duplicating search avoids that trap.
    private const int MinUserPort = 16384;
    private const int UserPortCount = 32768;

    internal static int Select(int firstCandidate = 0)
    {
        var start = Random.Shared.Next(UserPortCount);
        var stride = Random.Shared.Next(1, UserPortCount) | 1;
        foreach (var candidate in Candidates(firstCandidate, start, stride))
        {
            try
            {
                using var tcp = Bind(SocketType.Stream, ProtocolType.Tcp, candidate);
                using var udp = Bind(SocketType.Dgram, ProtocolType.Udp, candidate);
                return candidate;
            }
            catch (SocketException ex) when (Unavailable(ex)) { }
        }
        throw new IOException(L.T("本地端口被占用"));
    }

    internal static IEnumerable<int> Candidates(int firstCandidate, int start, int stride)
    {
        if (firstCandidate > 0) yield return firstCandidate;
        for (var attempt = 0; attempt < 32; attempt++)
        {
            var port = MinUserPort + ((start + attempt * (stride | 1)) & (UserPortCount - 1));
            if (port != firstCandidate) yield return port;
        }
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
