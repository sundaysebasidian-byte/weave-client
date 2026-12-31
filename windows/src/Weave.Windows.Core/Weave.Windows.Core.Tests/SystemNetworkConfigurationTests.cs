using System.Net;
using System.Net.Http.Headers;
using System.Net.Sockets;
using System.Text;
using System.Text.Json;

namespace Weave.Windows.Core.Tests;

public sealed class SystemNetworkConfigurationTests
{
    private const string Payload = "proxies:\n- {name: 'HK`01', type: http, server: 192.0.2.1, port: 8443}\n- {name: 01, type: http, server: 192.0.2.2, port: 8443}\n- {name: True, type: http, server: 192.0.2.3, port: 8443}\n";

    private static (string Yaml, RuntimeBundle Bundle, SubscriptionRecord Profile) Build(string folder, string rules = "", int node = 0)
    {
        using var importer = new SubscriptionImporter();
        var profile = importer.ImportText("fixture", "inline://fixture", Payload);
        var bundle = new MihomoConfigBuilder().Build([profile], [], profile.Id, profile.Nodes[node].Id,
            new() { EnableTun = false, DomainRules = DomainRoute.Parse(rules) }, folder);
        return (File.ReadAllText(bundle.ConfigPath), bundle, profile);
    }

    private static string NewFolder() => Path.Combine(Path.GetTempPath(), "weave-system-" + Guid.NewGuid().ToString("N"));

    [Fact]
    public async Task WindowsConnectivityNamesAndLocalRangesStayOffTheProxy()
    {
        var folder = NewFolder();
        try
        {
            var (yaml, _, _) = Build(folder);
            var filter = yaml[yaml.IndexOf("fake-ip-filter:", StringComparison.Ordinal)..yaml.IndexOf("  nameserver:", StringComparison.Ordinal)];
            Assert.Contains("'+.msftconnecttest.com'", filter);
            Assert.Contains("'+.msftncsi.com'", filter);
            foreach (var rule in new[] { "IP-CIDR,127.0.0.0/8", "IP-CIDR,169.254.0.0/16", "IP-CIDR,224.0.0.0/4", "IP-CIDR6,::1/128", "IP-CIDR6,fe80::/10", "IP-CIDR6,ff00::/8" })
                Assert.Contains($"  - {rule},DIRECT,no-resolve", yaml);
        }
        finally { await NativeSessionCleanup.DeleteAsync(folder); }
    }

    // Mihomo splits filters at backticks and reads an unquoted 01 as the number 1; both left the chosen node unreachable.
    [Theory]
    [InlineData(0, "HK`01")]
    [InlineData(1, "01")]
    [InlineData(2, "True")]
    public async Task AnUnusualNodeNameStillSelectsExactlyThatNode(int node, string name)
    {
        if (Environment.GetEnvironmentVariable("WEAVE_TEST_CORE") is not { Length: > 0 } executable) return;
        var folder = NewFolder();
        try
        {
            var (_, bundle, profile) = Build(folder, node: node);
            await using var core = new MihomoProcess(executable);
            await core.StartAsync(bundle);
            using var client = new HttpClient(new SocketsHttpHandler { UseProxy = false }) { Timeout = TimeSpan.FromSeconds(5) };
            client.DefaultRequestHeaders.Authorization = new AuthenticationHeaderValue("Bearer", bundle.ControllerSecret);
            using var group = JsonDocument.Parse(await client.GetStringAsync(
                $"http://127.0.0.1:{bundle.ControllerPort}/proxies/node-{profile.Id}-{profile.Nodes[node].Id}"));
            Assert.Equal([MihomoConfigBuilder.NodePrefix(profile.Id) + name],
                group.RootElement.GetProperty("all").EnumerateArray().Select(item => item.GetString()!));
            await core.StopAsync();
        }
        finally { await NativeSessionCleanup.DeleteAsync(folder); }
    }

    // An app that resolved the name itself only gives the core an address, so without sniffing its domain rule never matches.
    [Theory]
    [InlineData("blocked.example", false)]
    [InlineData("allowed.example", true)]
    public async Task ADomainRuleAppliesToAConnectionThatOnlyNamedAnAddress(string host, bool answered)
    {
        if (Environment.GetEnvironmentVariable("WEAVE_TEST_CORE") is not { Length: > 0 } executable) return;
        using var server = ListenOnASniffedPort();
        var port = ((IPEndPoint)server.LocalEndpoint).Port;
        using var deadline = new CancellationTokenSource(TimeSpan.FromSeconds(20));
        var folder = NewFolder();
        try
        {
            var (_, bundle, _) = Build(folder, "DOMAIN,blocked.example,REJECT");
            await using var core = new MihomoProcess(executable);
            await core.StartAsync(bundle, deadline.Token);
            var serving = ServeOnceAsync(server, deadline.Token);
            using var client = new TcpClient();
            await client.ConnectAsync(IPAddress.Loopback, bundle.MixedPort, deadline.Token);
            var stream = client.GetStream();
            await stream.WriteAsync(Encoding.ASCII.GetBytes($"CONNECT 127.0.0.1:{port} HTTP/1.1\r\nHost: 127.0.0.1:{port}\r\n\r\n"), deadline.Token);
            var buffer = new byte[1024];
            Assert.Contains("200", Encoding.ASCII.GetString(buffer, 0, await stream.ReadAsync(buffer, deadline.Token)));
            await stream.WriteAsync(Encoding.ASCII.GetBytes($"GET / HTTP/1.1\r\nHost: {host}\r\nConnection: close\r\n\r\n"), deadline.Token);
            var reply = "";
            try { reply = Encoding.ASCII.GetString(buffer, 0, await stream.ReadAsync(buffer, deadline.Token)); }
            catch (IOException) { } // a rejected connection may be reset instead of closed
            Assert.Equal(answered, reply.Contains("204", StringComparison.Ordinal));
            await core.StopAsync();
            server.Stop();
            try { await serving; } catch (Exception error) when (error is SocketException or ObjectDisposedException or IOException or OperationCanceledException) { }
        }
        finally { await NativeSessionCleanup.DeleteAsync(folder); }
    }

    private static TcpListener ListenOnASniffedPort()
    {
        for (var port = 8201; port < 8800; port++)
        {
            var listener = new TcpListener(IPAddress.Loopback, port);
            try { listener.Start(); return listener; }
            catch (SocketException) { listener.Dispose(); }
        }
        throw new InvalidOperationException("No free test port");
    }

    private static async Task ServeOnceAsync(TcpListener listener, CancellationToken token)
    {
        using var client = await listener.AcceptTcpClientAsync(token);
        var stream = client.GetStream();
        var buffer = new byte[1024];
        if (await stream.ReadAsync(buffer, token) > 0)
            await stream.WriteAsync("HTTP/1.1 204 No Content\r\nConnection: close\r\n\r\n"u8.ToArray(), token);
    }
}
