using System;
using System.IO;
using System.Net;
using System.Net.Security;
using System.Net.Sockets;
using System.Security.Authentication;
using System.Security.Cryptography;
using System.Security.Cryptography.X509Certificates;
using System.Threading;
using System.Threading.Tasks;

// Standalone owned loopback TLS lifecycle fixture. No library, proxy,
// system trust mutation, persistent key, or product configuration.
public static class TransportTlsFixture
{
    private static readonly byte[] Ping = { 1, 2, 3, 4, 5, 6, 7, 8 };
    private static readonly byte[] Pong = { 8, 7, 6, 5, 4, 3, 2, 1 };

    private static void Require(bool ok, string label)
    {
        if (!ok) throw new InvalidOperationException(label);
    }

    private static X509Certificate2 Root(RSA key, string name, DateTimeOffset now)
    {
        var req = new CertificateRequest("CN=" + name, key, HashAlgorithmName.SHA256,
            RSASignaturePadding.Pkcs1);
        req.CertificateExtensions.Add(new X509BasicConstraintsExtension(true, false, 0, true));
        req.CertificateExtensions.Add(new X509KeyUsageExtension(
            X509KeyUsageFlags.KeyCertSign | X509KeyUsageFlags.CrlSign, true));
        req.CertificateExtensions.Add(new X509SubjectKeyIdentifierExtension(req.PublicKey, false));
        return req.CreateSelfSigned(now.AddDays(-5), now.AddDays(5));
    }

    private static X509Certificate2 Leaf(RSA key, X509Certificate2 root, DateTimeOffset now,
        bool expired)
    {
        var req = new CertificateRequest("CN=fixture.test", key, HashAlgorithmName.SHA256,
            RSASignaturePadding.Pkcs1);
        req.CertificateExtensions.Add(new X509BasicConstraintsExtension(false, false, 0, true));
        req.CertificateExtensions.Add(new X509KeyUsageExtension(X509KeyUsageFlags.DigitalSignature, true));
        var eku = new OidCollection();
        eku.Add(new Oid("1.3.6.1.5.5.7.3.1"));
        req.CertificateExtensions.Add(new X509EnhancedKeyUsageExtension(eku, true));
        var san = new SubjectAlternativeNameBuilder();
        san.AddDnsName("fixture.test");
        san.AddIpAddress(IPAddress.Loopback);
        req.CertificateExtensions.Add(san.Build());
        var serial = RandomNumberGenerator.GetBytes(16);
        serial[0] &= 0x7f;
        serial[15] |= 1;
        using var cert = req.Create(root, now.AddDays(-2),
            expired ? now.AddDays(-1) : now.AddDays(1), serial);
        return cert.CopyWithPrivateKey(key);
    }

    private static SslClientAuthenticationOptions Options(string name, X509Certificate2 root)
    {
        var chain = new X509ChainPolicy {
            TrustMode = X509ChainTrustMode.CustomRootTrust,
            RevocationMode = X509RevocationMode.NoCheck, // synthetic CA only
            DisableCertificateDownloads = true,
            VerificationFlags = X509VerificationFlags.NoFlag
        };
        chain.CustomTrustStore.Add(root);
        return new SslClientAuthenticationOptions {
            TargetHost = name,
            EnabledSslProtocols = SslProtocols.Tls12 | SslProtocols.Tls13,
            CertificateChainPolicy = chain
        };
    }

    private static async Task Exact(SslStream stream, byte[] expected, CancellationToken token)
    {
        byte[] actual = new byte[expected.Length];
        await stream.ReadExactlyAsync(actual.AsMemory(), token);
        Require(actual.AsSpan().SequenceEqual(expected), "payload mismatch");
    }

    private static async Task<int> Server(TcpListener listener, X509Certificate2 leaf,
        bool exchange, CancellationToken token)
    {
        using var client = await listener.AcceptTcpClientAsync(token);
        using var tls = new SslStream(client.GetStream(), false);
        try
        {
            await tls.AuthenticateAsServerAsync(new SslServerAuthenticationOptions {
                ServerCertificate = leaf,
                EnabledSslProtocols = SslProtocols.Tls12 | SslProtocols.Tls13
            }, token);
            if (exchange)
            {
                await Exact(tls, Ping, token);
                await tls.WriteAsync(Pong.AsMemory(), token);
                byte[] terminal = new byte[1];
                Require(await tls.ReadAsync(terminal.AsMemory(), token) == 0, "missing orderly EOF");
                return Ping.Length;
            }
            byte[] one = new byte[1];
            return await tls.ReadAsync(one.AsMemory(), token);
        }
        catch (AuthenticationException) when (!exchange) { return 0; }
        catch (IOException) when (!exchange) { return 0; }
    }

    private static async Task Case(string label, X509Certificate2 root, X509Certificate2 leaf,
        string name, bool trust, bool cancelCase)
    {
        Console.WriteLine("TLS_HOST_CASE_BEGIN " + label);
        using var budget = new CancellationTokenSource(TimeSpan.FromSeconds(8));
        var token = budget.Token;
        using var listener = new TcpListener(IPAddress.Loopback, 0);
        listener.Start(1);
        var server = Server(listener, leaf, trust && !cancelCase, token);
        string stage = "connect";
        try
        {
            using (var client = new TcpClient(AddressFamily.InterNetwork))
            {
                await client.ConnectAsync(IPAddress.Loopback, ((IPEndPoint)listener.LocalEndpoint).Port, token);
                using var tls = new SslStream(client.GetStream(), false);
                stage = "authenticate";
                bool authenticated = false;
                try
                {
                    await tls.AuthenticateAsClientAsync(Options(name, root), token);
                    authenticated = true;
                }
                catch (AuthenticationException) when (!trust) { }
                Require(authenticated == trust, "trust decision mismatch");
                Console.WriteLine("TLS_HOST_DECISION " + label + " authenticated=" + authenticated);
                if (authenticated)
                {
                    Require(tls.IsAuthenticated && tls.IsEncrypted && tls.IsSigned, "not protected");
                    if (cancelCase)
                    {
                        stage = "cancel-read";
                        using var operation = CancellationTokenSource.CreateLinkedTokenSource(token);
                        byte[] pending = new byte[8];
                        var read = tls.ReadAsync(pending.AsMemory(), operation.Token).AsTask();
                        Require(!read.IsCompleted, "read did not pend");
                        operation.CancelAfter(TimeSpan.FromMilliseconds(75));
                        bool canceled = false;
                        try { await read; }
                        catch (OperationCanceledException) when (!token.IsCancellationRequested) { canceled = true; }
                        Require(canceled && read.IsCompleted, "operation did not retire");
                    }
                    else
                    {
                        // Exactly one outstanding operation per direction, disjoint buffers.
                        stage = "exchange";
                        var read = Exact(tls, Pong, token);
                        var write = tls.WriteAsync(Ping.AsMemory(), token).AsTask();
                        await Task.WhenAll(read, write);
                        stage = "shutdown";
                        await tls.ShutdownAsync().WaitAsync(token);
                    }
                }
            } // One owner disposes the stream after all started operations drain.
            stage = "server-drain";
            Require(await server.WaitAsync(token) == (trust && !cancelCase ? Ping.Length : 0),
                "unexpected application bytes");
            Require(!listener.Pending(), "unexpected second connection");
            Console.WriteLine("TLS_HOST_CASE_PASS " + label);
        }
        catch (Exception error)
        {
            Console.WriteLine("TLS_HOST_CASE_FAIL " + label + " stage=" + stage + " type=" + error.GetType().Name);
            // Observe the server task even when client authentication fails.
            // No user data, private key, or remote hostname is printed.
            try { await server.WaitAsync(token); }
            catch (Exception peer) { Console.WriteLine("TLS_HOST_PEER_FAIL " + label + " type=" + peer.GetType().Name + " detail=" + peer.Message); }
            throw;
        }
    }

    public static void Run()
    {
        RunAsync().GetAwaiter().GetResult();
    }

    private static void CheckFixtureChain(X509Certificate2 requestedRoot, X509Certificate2 leaf,
        bool expected)
    {
        Require(leaf.HasPrivateKey, "fixture leaf has no private key");
        using var chain = new X509Chain();
        chain.ChainPolicy.TrustMode = X509ChainTrustMode.CustomRootTrust;
        chain.ChainPolicy.CustomTrustStore.Add(requestedRoot);
        chain.ChainPolicy.RevocationMode = X509RevocationMode.NoCheck;
        chain.ChainPolicy.DisableCertificateDownloads = true;
        Require(chain.Build(leaf) == expected, "fixture chain preflight mismatch");
    }

    private static async Task RunAsync()
    {
        var now = DateTimeOffset.UtcNow;
        using var rootKey = RSA.Create(2048);
        using var otherKey = RSA.Create(2048);
        using var leafKey = RSA.Create(2048);
        using var root = Root(rootKey, "Synthetic TLS Fixture Root", now);
        using var other = Root(otherKey, "Other Synthetic Root", now);
        using var leaf = Leaf(leafKey, root, now, false);
        using var expired = Leaf(leafKey, root, now, true);
        CheckFixtureChain(root, leaf, true);
        CheckFixtureChain(other, leaf, false);
        CheckFixtureChain(root, expired, false);
        Console.WriteLine("TLS_HOST_CHAIN_PREFLIGHT_GREEN");
        await Case("dns", root, leaf, "fixture.test", true, false);
        await Case("ip", root, leaf, "127.0.0.1", true, false);
        await Case("wrong-name", root, leaf, "wrong.test", false, false);
        await Case("untrusted", other, leaf, "fixture.test", false, false);
        await Case("expired", root, expired, "fixture.test", false, false);
        await Case("cancel-read", root, leaf, "fixture.test", true, true);
        Console.WriteLine("WEAVE_STANDARD_TLS_HOST_GREEN cases=6 dns-ip-trust wrong-name untrusted expired cancel-drain orderly-eof no-fallback");
    }
}
