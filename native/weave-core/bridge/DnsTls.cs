using System;
using System.Net;
using System.Net.Security;
using System.Net.Sockets;
using System.Runtime.InteropServices;
using System.Security.Authentication;
using System.Security.Cryptography.X509Certificates;
using System.Threading;

// Keep the instance alive through weave_lab_stop. Each stream has exactly one owner.
public sealed class DnsTls
{
    [UnmanagedFunctionPointer(CallingConvention.Cdecl)]
    private delegate IntPtr Start(IntPtr ip, ushort port, IntPtr name, IntPtr bytes, int length, int timeout);
    [UnmanagedFunctionPointer(CallingConvention.Cdecl)]
    private delegate int Receive(IntPtr handle, IntPtr bytes, int length, int timeout);
    [UnmanagedFunctionPointer(CallingConvention.Cdecl)]
    private delegate void End(IntPtr handle);
    [UnmanagedFunctionPointer(CallingConvention.Cdecl)]
    private delegate int Send(IntPtr handle, IntPtr data, int length, int timeout);

    [StructLayout(LayoutKind.Sequential)]
    public struct Callbacks
    {
        public IntPtr Open, Read, Close, Write;
    }

    [DllImport("weave_lab", CallingConvention = CallingConvention.Cdecl)]
    private static extern int weave_lab_probe_tls_v2(ushort port, ref Callbacks callbacks);

    [DllImport("weave_lab", CallingConvention = CallingConvention.Cdecl)]
    private static extern IntPtr weave_lab_tls_unreachable_v1();

    private readonly Start start;
    private readonly Receive receive = Read;
    private readonly End end = Close;
    private readonly Send send = Write;
    private readonly X509Certificate2 testRoot;

    public DnsTls() : this(null) {}
    private DnsTls(X509Certificate2 root)
    {
        testRoot = root;
        start = Open;
    }

    public Callbacks Table()
    {
        return new Callbacks {
            Open = Marshal.GetFunctionPointerForDelegate(start),
            Read = Marshal.GetFunctionPointerForDelegate(receive),
            Close = Marshal.GetFunctionPointerForDelegate(end),
            Write = Marshal.GetFunctionPointerForDelegate(send)
        };
    }

    private sealed class Session
    {
        public readonly SslStream Tls;
        public readonly byte[] Buffer = new byte[2048];

        public Session(SslStream stream) { Tls = stream; }

        public void Send(IntPtr source, int length, CancellationToken token)
        {
            // Only unusually long paired HTTP requests need a larger buffer.
            byte[] data = length <= Buffer.Length ? Buffer : new byte[length];
            Marshal.Copy(source, data, 0, length);
            Tls.WriteAsync(data, 0, length, token).GetAwaiter().GetResult();
        }
    }

    private IntPtr Open(IntPtr ip, ushort port, IntPtr name, IntPtr bytes, int length, int timeout)
    {
        var address = IPAddress.Parse(Marshal.PtrToStringAnsi(ip));
        var client = new TcpClient(address.AddressFamily);
        SslStream stream = null;
        try
        {
            using var budget = new CancellationTokenSource(timeout);
            client.NoDelay = true;
            try
            {
                // A refused TCP connection can outlast the DNS budget on
                // Windows. Reserve time for TLS and an answer or another IP.
                using var dial = new CancellationTokenSource(Math.Max(1, timeout / 2));
                client.ConnectAsync(address, port, dial.Token).AsTask().GetAwaiter().GetResult();
            }
            catch (OperationCanceledException) when (!budget.IsCancellationRequested)
            {
                client.Dispose();
                return weave_lab_tls_unreachable_v1();
            }
            catch (SocketException error) when (error.SocketErrorCode is
                SocketError.ConnectionRefused or SocketError.HostUnreachable or SocketError.NetworkUnreachable)
            {
                client.Dispose();
                return weave_lab_tls_unreachable_v1();
            }
            stream = new SslStream(client.GetStream(), false);
            var options = new SslClientAuthenticationOptions {
                TargetHost = Marshal.PtrToStringAnsi(name),
                EnabledSslProtocols = SslProtocols.Tls12 | SslProtocols.Tls13
            };
            if (testRoot != null)
            {
                var policy = new X509ChainPolicy {
                    TrustMode = X509ChainTrustMode.CustomRootTrust,
                    RevocationMode = X509RevocationMode.NoCheck,
                    DisableCertificateDownloads = true
                };
                policy.CustomTrustStore.Add(testRoot);
                options.CertificateChainPolicy = policy;
            }
            stream.AuthenticateAsClientAsync(options, budget.Token).GetAwaiter().GetResult();
            var session = new Session(stream);
            session.Send(bytes, length, budget.Token);
            return GCHandle.ToIntPtr(GCHandle.Alloc(session));
        }
        catch (Exception)
        {
            // Managed exceptions cannot leave a reverse P/Invoke callback.
            stream?.Dispose();
            client.Dispose();
            return IntPtr.Zero;
        }
    }

    private static int Read(IntPtr handle, IntPtr bytes, int length, int timeout)
    {
        var session = (Session)GCHandle.FromIntPtr(handle).Target;
        byte[] buffer = session.Buffer;
        try
        {
            using var budget = new CancellationTokenSource(timeout);
            int n = session.Tls.ReadAsync(buffer, 0, Math.Min(length, buffer.Length), budget.Token).GetAwaiter().GetResult();
            Marshal.Copy(buffer, 0, bytes, n);
            return n;
        }
        catch (Exception) { return -1; }
    }

    private static int Write(IntPtr handle, IntPtr data, int length, int timeout)
    {
        var session = (Session)GCHandle.FromIntPtr(handle).Target;
        try
        {
            using var budget = new CancellationTokenSource(timeout);
            session.Send(data, length, budget.Token);
            return 0;
        }
        catch (Exception) { return -1; }
    }

    private static void Close(IntPtr handle)
    {
        var owner = GCHandle.FromIntPtr(handle);
        try { ((Session)owner.Target).Tls.Dispose(); }
        finally { owner.Free(); }
    }

    public static void Test(ushort port, string ca)
    {
        using var root = X509CertificateLoader.LoadCertificateFromFile(ca);
        var provider = new DnsTls(root);
        var callbacks = provider.Table();
        if (weave_lab_probe_tls_v2(port, ref callbacks) != 0) throw new Exception("DNS TLS");
        GC.KeepAlive(provider);
    }
}
