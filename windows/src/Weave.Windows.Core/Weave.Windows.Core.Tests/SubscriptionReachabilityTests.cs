using System.Net;
using System.Net.Sockets;
using System.Net.Security;
using System.Security.Authentication;
using System.Security.Cryptography;
using System.Security.Cryptography.X509Certificates;
using System.Text;

namespace Weave.Windows.Core.Tests;

public sealed class SubscriptionReachabilityTests
{
    private const string Nodes = "proxies:\n  - {name: A, type: ss, server: a.example.com, port: 443, cipher: aes-128-gcm, password: x}\n";

    private static IPAddress[] Addresses(params string[] values) => values.Select(IPAddress.Parse).ToArray();

    [Theory]
    [InlineData("198.18.0.4")]
    [InlineData("198.19.255.1")]
    [InlineData("::ffff:198.18.0.4")]
    public void StandInAddressesAreAcceptedForANameOnly(string address)
    {
        Assert.NotNull(PublicSubscriptionAddress.Connectable(Addresses(address), named: true));
        Assert.Null(PublicSubscriptionAddress.Connectable(Addresses(address), named: false));
    }

    [Theory]
    [InlineData("192.168.1.2")]
    [InlineData("127.0.0.1")]
    [InlineData("198.20.0.1", "10.0.0.1")]
    [InlineData("fd00::1")]
    public void InsideAddressesStayRefused(params string[] addresses) =>
        Assert.Null(PublicSubscriptionAddress.Connectable(Addresses(addresses), named: true));

    [Fact]
    public void AStandInAnswerDropsItsUniqueLocalCompanionButNothingElse()
    {
        var usable = PublicSubscriptionAddress.Connectable(Addresses("198.18.0.9", "fc00::9"), named: true);
        Assert.Equal(Addresses("198.18.0.9"), usable);
        Assert.Null(PublicSubscriptionAddress.Connectable(Addresses("198.18.0.9", "192.168.0.9"), named: true));
    }

    [Theory]
    [InlineData("http://sub.example.com/s?token=1", "https://sub.example.com/s?token=1")]
    [InlineData("http://sub.example.com?token=1", "https://sub.example.com?token=1")]
    [InlineData("http://user:pass@proxy.example.com:8080", "http://user:pass@proxy.example.com:8080")]
    [InlineData("http://proxy.example.com:8080", "http://proxy.example.com:8080")]
    [InlineData("http://proxy.example.com", "http://proxy.example.com")]
    public void APlainSubscriptionAddressIsUpgradedAndANodeIsNot(string pasted, string expected) =>
        Assert.Equal(expected, SubscriptionLink.Upgraded(pasted));

    [Fact]
    public void ALabelWithSpacesAfterTheAddressIsItsName()
    {
        var link = SubscriptionLink.Read("https://sub.example.com/s?token=1#My Airport");
        Assert.Equal("https://sub.example.com/s?token=1", link!.Address);
        Assert.Equal("My Airport", link.Name);
    }

    [Theory]
    [InlineData("https://a.wallesspku.space/s?token=1", "https://a.wallesspku.space/s?token=1&cluster=false")]
    [InlineData("https://walless.top/s", "https://walless.top/s?cluster=false")]
    [InlineData("https://walless.top/s?cluster=true", "https://walless.top/s?cluster=true")]
    [InlineData("https://walless.top/s?client=cfa&provider=false", "https://walless.top/s?cluster=false")]
    [InlineData("https://other.example/s?token=1", "https://other.example/s?token=1")]
    public void OnlyWallessHostsAreAskedForTheFullList(string address, string expected) =>
        Assert.Equal(expected, SubscriptionLink.Adapted(address));

    private const string Collections = """
        proxy-providers:
          good: {type: http, url: good.yaml}
          gone: {type: http, url: "https://fixture.invalid/gone"}
          disk: {type: file, path: ./mine.yaml}
        """;

    private static SubscriptionImporter Importer() => new(new HttpClient(new Fake(request =>
        request.RequestUri!.AbsolutePath switch
        {
            "/dir/main" => Collections,
            "/dir/good.yaml" => Nodes,
            _ => null,
        })));

    [Fact]
    public async Task AFirstImportKeepsWhatItCouldReadAndSaysWhatItLeftOut()
    {
        using var importer = Importer();
        var record = await importer.ImportUrlAsync("x", "https://fixture.invalid/dir/main", allowMissing: true);
        Assert.Single(record.Nodes);
        Assert.Contains(record.Skipped, item => item is { Name: "gone", Reason: SkipReason.Unreachable });
        Assert.Contains(record.Skipped, item => item is { Name: "disk", Reason: SkipReason.Option });
    }

    [Fact]
    public async Task AnUpdateNeverReplacesASubscriptionWithHalfOfIt()
    {
        using var importer = Importer();
        await Assert.ThrowsAsync<SubscriptionHttpFailureException>(() => importer.ImportUrlAsync("x", "https://fixture.invalid/dir/main"));
    }

    [Fact]
    public async Task APastedConfigurationDownloadsItsOwnCollections()
    {
        using var importer = Importer();
        var record = await importer.ImportTextAsync("x", "clipboard:x",
            "proxy-providers:\n  good: {type: http, url: \"https://fixture.invalid/dir/good.yaml\"}\n");
        Assert.Single(record.Nodes);
    }

    [Theory]
    [InlineData("192.168.0.1")]
    [InlineData("127.0.0.1")]
    [InlineData("fd00::1")]
    [InlineData("93.184.216.34", "10.0.0.1")]
    public async Task ARefusedDestinationNeverReachesTheProxy(params string[] answer)
    {
        using var proxy = Listening();
        var looked = 0;
        // A second lookup would say something else; a refusal must not get that far.
        using var importer = new SubscriptionImporter(
            resolveHost: (_, _) => Task.FromResult(Addresses(looked++ == 0 ? answer : ["93.184.216.34"])),
            systemProxy: _ => Through(proxy));
        await Assert.ThrowsAnyAsync<HttpRequestException>(() => importer.ImportUrlAsync("x", "https://inside.example.com/sub"));
        Assert.Equal(1, looked);
        Assert.False(proxy.Pending());
    }

    [Fact]
    public async Task AnAddressThatTurnsInwardAfterAFailureStaysAwayFromTheProxy()
    {
        using var proxy = Listening();
        using var importer = new SubscriptionImporter(Failing(), (_, _) => Task.FromResult(Addresses("10.0.0.1")), _ => Through(proxy));
        await Assert.ThrowsAsync<HttpRequestException>(() => importer.ImportUrlAsync("x", "https://blocked.example.com/sub"));
        Assert.False(proxy.Pending());
    }

    [Theory]
    [InlineData(null)] // DNS does not resolve
    [InlineData("")]
    [InlineData("198.18.0.7")] // existing direct TUN stand-in is not a public proxy target
    [InlineData("198.18.0.7,fc00::9")]
    [InlineData("93.184.216.34,fd00::1")]
    [InlineData("::ffff:127.0.0.1")]
    [InlineData("192.0.2.1")]
    public async Task AnUnverifiedAnswerNeverReachesTheProxy(string? answer)
    {
        using var proxy = Listening();
        using var importer = new SubscriptionImporter(Failing(),
            (_, _) => answer is null ? Task.FromException<IPAddress[]>(new SocketException((int)SocketError.HostNotFound))
                : Task.FromResult(answer.Length == 0 ? Array.Empty<IPAddress>() : Addresses(answer.Split(','))),
            _ => Through(proxy));
        await Assert.ThrowsAnyAsync<HttpRequestException>(() => importer.ImportUrlAsync("x", "https://blocked.example.com/sub"));
        Assert.False(proxy.Pending());
    }

    [Fact]
    public async Task AResolverTimeoutNeverReachesTheProxy()
    {
        using var proxy = Listening();
        using var importer = new SubscriptionImporter(Failing(),
            (_, _) => Task.FromCanceled<IPAddress[]>(new CancellationToken(canceled: true)), _ => Through(proxy));
        await Assert.ThrowsAnyAsync<HttpRequestException>(() => importer.ImportUrlAsync("x", "https://blocked.example.com/sub"));
        Assert.False(proxy.Pending());
    }

    [Fact]
    public async Task AnOversizedAnswerNeverReachesTheProxy()
    {
        using var proxy = Listening();
        using var importer = new SubscriptionImporter(Failing(),
            (_, _) => Task.FromResult(Enumerable.Repeat(IPAddress.Parse("93.184.216.34"), 33).ToArray()),
            _ => Through(proxy));
        await Assert.ThrowsAnyAsync<HttpRequestException>(() => importer.ImportUrlAsync("x", "https://blocked.example.com/sub"));
        Assert.False(proxy.Pending());
    }

    [Theory]
    [InlineData("https://blocked.example.com/a%2Fb?fixture=a%2Bb%3D", "93.184.216.34", "blocked.example.com")]
    [InlineData("https://blocked.example.com:8443/a%2Fb?fixture=a%2Bb%3D", "2606:4700::1111", "blocked.example.com:8443")]
    [InlineData("https://例子.example/a%2Fb?fixture=a%2Bb%3D", "93.184.216.34", "xn--fsqu00a.example")]
    public void PinnedRequestPreservesLogicalHostAndEscapedPayload(string original, string target, string expectedHost)
    {
        using var request = new HttpRequestMessage(HttpMethod.Get, original);
        request.Headers.TryAddWithoutValidation("X-Fixture", "dummy");
        request.Headers.Host = "not-the-origin.invalid"; // never trust an injected header over the logical origin
        using var pinned = SubscriptionImporter.PinnedProxyRequest(request, IPAddress.Parse(target));
        Assert.Equal(IPAddress.Parse(target), IPAddress.Parse(pinned.RequestUri!.IdnHost.Trim('[', ']')));
        Assert.Equal(request.RequestUri!.Port, pinned.RequestUri.Port);
        Assert.Equal(request.RequestUri.PathAndQuery, pinned.RequestUri.PathAndQuery);
        Assert.Equal(expectedHost, pinned.Headers.Host);
        Assert.Equal("dummy", Assert.Single(pinned.Headers.GetValues("X-Fixture")));
        Assert.Equal(new Uri(original), request.RequestUri);
    }

    [Theory]
    [InlineData("127.0.0.1")]
    [InlineData("198.18.0.4")]
    public void PinnedRequestRejectsNonPublicLiteral(string target)
    {
        using var request = new HttpRequestMessage(HttpMethod.Get, "https://blocked.example.com/sub");
        Assert.ThrowsAny<HttpRequestException>(() => SubscriptionImporter.PinnedProxyRequest(request, IPAddress.Parse(target)));
    }

    [Theory]
    [InlineData("https://127.0.0.1/sub")]
    [InlineData("https://198.18.0.4/sub")]
    public async Task NonPublicLiteralNeverReachesTheProxy(string source)
    {
        using var proxy = Listening();
        using var importer = new SubscriptionImporter(systemProxy: _ => Through(proxy));
        await Assert.ThrowsAnyAsync<HttpRequestException>(() => importer.ImportUrlAsync("x", source));
        Assert.False(proxy.Pending());
    }

    [Theory]
    [InlineData("93.184.216.34", 443, "CONNECT 93.184.216.34:443 HTTP/1.1")]
    [InlineData("::ffff:93.184.216.34", 8443, "CONNECT 93.184.216.34:8443 HTTP/1.1")]
    [InlineData("2606:4700::1111", 443, "CONNECT [2606:4700::1111]:443 HTTP/1.1")]
    public async Task AVerifiedPublicHostUsesOnlyTheCheckedLiteral(string answer, int port, string expected)
    {
        using var proxy = Listening();
        using var stop = new CancellationTokenSource(TimeSpan.FromSeconds(15));
        var asked = Task.Run(async () =>
        {
            using var client = await proxy.AcceptTcpClientAsync(stop.Token);
            var line = await ReadConnectAsync(client.GetStream(), stop.Token);
            await client.GetStream().WriteAsync("HTTP/1.1 502 Bad Gateway\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"u8.ToArray(), stop.Token);
            return line;
        });
        using var importer = new SubscriptionImporter(Failing(), (_, _) => Task.FromResult(Addresses(answer)), _ => Through(proxy));
        var error = await Assert.ThrowsAnyAsync<HttpRequestException>(() =>
            importer.ImportUrlAsync("x", $"https://blocked.example.com:{port}/sub", stop.Token));
        Assert.Equal("unreachable", error.Message);
        Assert.Equal(expected, await asked.WaitAsync(stop.Token));
    }

    [Fact]
    public async Task PinnedTunnelUsesOriginalSniAndDoesNotSendHttpOnAnUntrustedCertificate()
    {
        using var proxy = Listening();
        using var stop = new CancellationTokenSource(TimeSpan.FromSeconds(15));
        using var key = RSA.Create(2048);
        var signing = new CertificateRequest("CN=wrong.invalid", key, HashAlgorithmName.SHA256, RSASignaturePadding.Pkcs1);
        using var certificate = signing.CreateSelfSigned(DateTimeOffset.UtcNow.AddMinutes(-1), DateTimeOffset.UtcNow.AddDays(1));
        var seen = Task.Run(async () =>
        {
            using var client = await proxy.AcceptTcpClientAsync(stop.Token);
            var stream = client.GetStream();
            var line = await ReadConnectAsync(stream, stop.Token);
            await stream.WriteAsync("HTTP/1.1 200 Connection established\r\n\r\n"u8.ToArray(), stop.Token);
            var name = "";
            var bytes = 0;
            using var tls = new SslStream(stream);
            try
            {
                await tls.AuthenticateAsServerAsync((_, hello, _, _) =>
                {
                    name = hello.ServerName;
                    return ValueTask.FromResult(new SslServerAuthenticationOptions { ServerCertificate = certificate });
                }, null, stop.Token);
                bytes = await tls.ReadAsync(new byte[4096], stop.Token);
            }
            catch (AuthenticationException) { }
            catch (IOException) { }
            return (Line: line, Name: name, Bytes: bytes);
        });
        using var importer = new SubscriptionImporter(Failing(), (_, _) => Task.FromResult(Addresses("93.184.216.34")), _ => Through(proxy));
        var error = await Assert.ThrowsAnyAsync<HttpRequestException>(() =>
            importer.ImportUrlAsync("x", "https://blocked.example.com/sub", stop.Token));
        Assert.Equal(HttpRequestError.SecureConnectionError, error.HttpRequestError);
        var observed = await seen.WaitAsync(stop.Token);
        Assert.Equal("CONNECT 93.184.216.34:443 HTTP/1.1", observed.Line);
        Assert.Equal("blocked.example.com", observed.Name);
        Assert.Equal(0, observed.Bytes);
    }

    [Theory]
    [InlineData("HTTP/1.1 200 Connection established\r\nX-Incomplete: yes")]
    [InlineData("HTTP/1.1 2000 Wrong status\r\n\r\n")]
    public async Task AnIncompleteOrInvalidTunnelNeverStartsTls(string response)
    {
        using var proxy = Listening();
        using var stop = new CancellationTokenSource(TimeSpan.FromSeconds(15));
        var seen = Task.Run(async () =>
        {
            using var client = await proxy.AcceptTcpClientAsync(stop.Token);
            var stream = client.GetStream();
            var line = await ReadConnectAsync(stream, stop.Token);
            await stream.WriteAsync(Encoding.ASCII.GetBytes(response), stop.Token);
            client.Client.Shutdown(SocketShutdown.Send);
            var bytes = 0;
            try { bytes = await stream.ReadAsync(new byte[256], stop.Token); }
            catch (IOException) { } // A reset before any readable TLS data is another valid denial.
            return (Line: line, Bytes: bytes);
        });
        using var importer = new SubscriptionImporter(Failing(), (_, _) => Task.FromResult(Addresses("93.184.216.34")), _ => Through(proxy));
        await Assert.ThrowsAnyAsync<HttpRequestException>(() => importer.ImportUrlAsync("x", "https://blocked.example.com/sub", stop.Token));
        var observed = await seen.WaitAsync(stop.Token);
        Assert.Equal("CONNECT 93.184.216.34:443 HTTP/1.1", observed.Line);
        Assert.Equal(0, observed.Bytes);
    }

    [Theory]
    [InlineData(HttpRequestError.SecureConnectionError)]
    [InlineData(HttpRequestError.InvalidResponse)]
    [InlineData(HttpRequestError.ConfigurationLimitExceeded)]
    [InlineData(HttpRequestError.HttpProtocolError)]
    [InlineData(HttpRequestError.Unknown)]
    public async Task APolicyOrProtocolFailureIsNotRetriedThroughTheProxy(HttpRequestError kind)
    {
        using var proxy = Listening();
        using var importer = new SubscriptionImporter(Failing(kind), (_, _) => Task.FromResult(Addresses("93.184.216.34")), _ => Through(proxy));
        var error = await Assert.ThrowsAnyAsync<HttpRequestException>(() => importer.ImportUrlAsync("x", "https://blocked.example.com/sub"));
        Assert.Equal(kind, error.HttpRequestError);
        Assert.False(proxy.Pending());
    }

    [Fact]
    public async Task AProxySelectedToBypassTheHostIsNotUsed()
    {
        using var proxy = Listening();
        var configured = Through(proxy);
        configured.BypassList = ["^https://blocked\\.example\\.com"];
        using var importer = new SubscriptionImporter(Failing(), (_, _) => Task.FromResult(Addresses("93.184.216.34")), _ => configured);
        await Assert.ThrowsAnyAsync<HttpRequestException>(() => importer.ImportUrlAsync("x", "https://blocked.example.com/sub"));
        Assert.True(configured.IsBypassed(new Uri("https://blocked.example.com/sub")));
        Assert.False(proxy.Pending());
    }

    private static async Task<string?> ReadConnectAsync(Stream stream, CancellationToken token)
    {
        // Real local listener, never reaches any of the public literals.
        using var reader = new StreamReader(stream, Encoding.ASCII, leaveOpen: true);
        var line = await reader.ReadLineAsync(token);
        while (!string.IsNullOrEmpty(await reader.ReadLineAsync(token))) { }
        return line;
    }

    [Fact]
    public async Task ARedirectIsCheckedAgainBeforeItGoesToTheProxy()
    {
        using var proxy = Listening();
        using var importer = new SubscriptionImporter(new HttpClient(new Redirecting("https://inside.example.com/sub")),
            (host, _) => Task.FromResult(Addresses(host == "inside.example.com" ? "10.0.0.1" : "93.184.216.34")), _ => Through(proxy));
        await Assert.ThrowsAsync<HttpRequestException>(() => importer.ImportUrlAsync("x", "https://public.example.com/sub"));
        Assert.False(proxy.Pending());
    }

    // The first host redirects; the address it names cannot be reached.
    private sealed class Redirecting(string target) : HttpMessageHandler
    {
        protected override Task<HttpResponseMessage> SendAsync(HttpRequestMessage request, CancellationToken cancellationToken) =>
            request.RequestUri!.AbsoluteUri == target ? throw new HttpRequestException(HttpRequestError.ConnectionError, "unreachable")
                : Task.FromResult(new HttpResponseMessage(HttpStatusCode.Found) { Headers = { Location = new Uri(target) } });
    }

    private static TcpListener Listening()
    {
        var listener = new TcpListener(IPAddress.Loopback, 0);
        listener.Start();
        return listener;
    }

    private static WebProxy Through(TcpListener proxy) => new($"http://127.0.0.1:{((IPEndPoint)proxy.LocalEndpoint).Port}");

    private static HttpClient Failing(HttpRequestError kind = HttpRequestError.ConnectionError) =>
        new(new Fake(_ => throw new HttpRequestException(kind, "unreachable")));

    private sealed class Fake(Func<HttpRequestMessage, string?> body) : HttpMessageHandler
    {
        protected override Task<HttpResponseMessage> SendAsync(HttpRequestMessage request, CancellationToken cancellationToken) =>
            Task.FromResult(body(request) is { } text
                ? new HttpResponseMessage(HttpStatusCode.OK) { Content = new StringContent(text) }
                : new HttpResponseMessage(HttpStatusCode.NotFound));
    }
}
