using System;
using System.IO;
using System.Net;
using System.Net.Security;
using System.Net.Sockets;
using System.Security.Authentication;
using System.Security.Cryptography.X509Certificates;
using System.Threading;
using System.Threading.Tasks;

// Standalone QA-only: observe orderly and ragged EOF using public host APIs.
public static class TransportTlsClosureFixture
{
    private static readonly byte[] Ping = { 1, 2, 3, 4, 5, 6, 7, 8 };
    private static readonly byte[] Pong = { 8, 7, 6, 5, 4, 3, 2, 1 };
    private static void Require(bool ok, string label)
    {
        if (!ok) throw new InvalidOperationException(label);
    }
    public static void Run(int port, string rootFile, string mode)
    {
        RunAsync(port, rootFile, mode).GetAwaiter().GetResult();
    }
    private static async Task RunAsync(int port, string rootFile, string mode)
    {
        Require(mode == "orderly" || mode == "ragged" || mode == "half-close", "unknown case");
        using var root = X509Certificate2.CreateFromPem(File.ReadAllText(rootFile));
        using var client = new TcpClient(AddressFamily.InterNetwork);
        using var budget = new CancellationTokenSource(TimeSpan.FromSeconds(8));
        var token = budget.Token;
        // ShutdownAsync has no token. This owns the underlying socket, and
        // aborts it at the fixture deadline; the shutdown task itself is awaited.
        using var abort = token.Register(client.Dispose);
        string stage = "connect";
        try
        {
            await client.ConnectAsync(IPAddress.Loopback, port, token);
            using var tls = new SslStream(client.GetStream(), false);
            var options = TransportTlsFixture.Options("fixture.test", root);
            options.EnabledSslProtocols = SslProtocols.Tls13;
            stage = "authenticate";
            await tls.AuthenticateAsClientAsync(options, token);
            Require(tls.IsAuthenticated && tls.IsEncrypted && tls.IsSigned &&
                tls.SslProtocol == SslProtocols.Tls13, "not protected TLS1.3");
            Console.WriteLine("TLS_CLOSURE_PROTOCOL " + tls.SslProtocol);
            stage = "write";
            await tls.WriteAsync(Ping.AsMemory(), token);
            if (mode == "half-close")
            {
                stage = "write-half-close";
                await tls.ShutdownAsync();
                token.ThrowIfCancellationRequested();
                Require(!tls.CanWrite, "write still enabled");
            }
            stage = "read";
            var actual = new byte[Pong.Length];
            await tls.ReadExactlyAsync(actual.AsMemory(), token);
            Require(actual.AsSpan().SequenceEqual(Pong), "payload mismatch");
            stage = "read-terminal";
            int terminal = -1;
            bool ioError = false;
            try { terminal = await tls.ReadAsync(new byte[1].AsMemory(), token); }
            catch (IOException) when (mode == "ragged" && !token.IsCancellationRequested)
            { ioError = true; }
            Require(!token.IsCancellationRequested && (terminal == 0 || (mode == "ragged" && ioError)),
                "unexpected final read");
            Console.WriteLine("TLS_CLOSURE_OBSERVED mode=" + mode + " bytes=8 eof=" +
                (terminal == 0) + " ioError=" + ioError);
            if (mode == "orderly")
            {
                stage = "reply-close-notify";
                await tls.ShutdownAsync();
                token.ThrowIfCancellationRequested();
            }
            // The ragged case never labels this observation authenticated EOF.
            Console.WriteLine("TLS_CLOSURE_CLIENT_GREEN mode=" + mode);
        }
        catch (Exception error)
        {
            Console.WriteLine("TLS_CLOSURE_CASE_FAIL mode=" + mode + " stage=" + stage +
                " type=" + error.GetType().Name);
            throw;
        }
    }
}
