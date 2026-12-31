using System.Net;
using System.Net.Security;
using System.Net.Sockets;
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
        Assert.False(proxy.Pending());
    }

    [Theory]
    [InlineData(null)]
    [InlineData("10.0.0.1")]
    [InlineData("198.18.0.7")]
    public async Task AfterAConnectionFailureTheProxyStillNeedsAPublicAddress(string? answer)
    {
        using var proxy = Listening();
        using var importer = new SubscriptionImporter(Failing(),
            (_, _) => answer is null ? Task.FromException<IPAddress[]>(new SocketException((int)SocketError.HostNotFound))
                : Task.FromResult(Addresses(answer)),
            _ => Through(proxy));
        await Assert.ThrowsAsync<HttpRequestException>(() => importer.ImportUrlAsync("x", "https://blocked.example.com/sub"));
        Assert.False(proxy.Pending());
    }

    [Fact]
    public async Task AnUnreachablePublicHostIsTunnelledByItsCheckedAddressUnderItsOwnName()
    {
        using var proxy = Listening();
        var seen = Task.Run(async () =>
        {
            using var client = await proxy.AcceptTcpClientAsync();
            var stream = client.GetStream();
            var request = new StringBuilder();
            var next = new byte[1];
            while (!request.ToString().EndsWith("\r\n\r\n", StringComparison.Ordinal) && await stream.ReadAsync(next) == 1)
                request.Append((char)next[0]);
            await stream.WriteAsync("HTTP/1.1 200 Connection established\r\n\r\n"u8.ToArray());
            var name = "";
            using var tls = new SslStream(stream);
            try
            {
                await tls.AuthenticateAsServerAsync((_, hello, _, _) =>
                {
                    name = hello.ServerName;
                    throw new IOException("Only the name is wanted.");
                }, null);
            }
            catch (IOException) { }
            return (Line: request.ToString().Split("\r\n")[0], Name: name);
        });
        using var importer = new SubscriptionImporter(Failing(), (_, _) => Task.FromResult(Addresses("93.184.216.34")), _ => Through(proxy));
        // The stand-in proxy has no certificate, so the direct failure is what the user hears about.
        var error = await Assert.ThrowsAsync<HttpRequestException>(() => importer.ImportUrlAsync("x", "https://blocked.example.com/sub"));
        Assert.Equal("unreachable", error.Message);
        var (line, name) = await seen.WaitAsync(TimeSpan.FromSeconds(10));
        Assert.Equal("CONNECT 93.184.216.34:443 HTTP/1.1", line);
        Assert.Equal("blocked.example.com", name);
    }

    private static TcpListener Listening()
    {
        var listener = new TcpListener(IPAddress.Loopback, 0);
        listener.Start();
        return listener;
    }

    private static WebProxy Through(TcpListener proxy) => new($"http://127.0.0.1:{((IPEndPoint)proxy.LocalEndpoint).Port}");

    private static HttpClient Failing() => new(new Fake(_ => throw new HttpRequestException("unreachable")));

    private sealed class Fake(Func<HttpRequestMessage, string?> body) : HttpMessageHandler
    {
        protected override Task<HttpResponseMessage> SendAsync(HttpRequestMessage request, CancellationToken cancellationToken) =>
            Task.FromResult(body(request) is { } text
                ? new HttpResponseMessage(HttpStatusCode.OK) { Content = new StringContent(text) }
                : new HttpResponseMessage(HttpStatusCode.NotFound));
    }
}
