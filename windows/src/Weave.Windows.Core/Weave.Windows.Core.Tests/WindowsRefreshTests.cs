using System.Net;
using System.Text;
using Xunit.Abstractions;

namespace Weave.Windows.Core.Tests;

public sealed class WindowsRefreshTests(ITestOutputHelper output)
{
    const string Node = "{name: edge, type: http, server: example.com, port: 80}";
    const string Inline = "\nproxy-providers:\n  saved:\n    type: inline\n    payload: [" + Node + "]";

    [Fact]
    public void LocalImportCanUseSelfContainedProviderAndPreservesItsNodes()
    {
        using var importer = new SubscriptionImporter();
        var record = importer.ImportText("saved", "clipboard:", "proxies: []" + Inline);
        Assert.Equal("edge", Assert.Single(record.Nodes).RawName);
        Assert.DoesNotContain("proxy-providers", record.ProviderYaml);
    }

    [Theory]
    [InlineData("proxies: bad")]
    [InlineData("proxy-providers: []")]
    [InlineData("proxy-providers: {remote: {type: http, url: 'https://example.com/sub'}}")]
    [InlineData("proxy-providers: {partial: {type: inline, filter: foo, payload: []}}")]
    public void InvalidProviderDoesNotPartiallyOverwriteImportedNodes(string malformed)
    {
        using var importer = new SubscriptionImporter();
        var config = malformed.StartsWith("proxies:") ? malformed + Inline : "proxies: [" + Node + "]\n" + malformed;
        Assert.Throws<InvalidDataException>(() => importer.ImportText("bad", "clipboard:", config));
    }

    [Theory]
    [InlineData("network,UDP,reject", "NETWORK,udp,REJECT")]
    [InlineData("DOMAIN-KEYWORD,devbox,proxy", "DOMAIN-KEYWORD,devbox,DEFAULT")]
    [InlineData("src-port,00053,DIRECT", "SRC-PORT,53,DIRECT")]
    [InlineData("dst-port,0080-00443,PROXY", "DST-PORT,80-443,DEFAULT")]
    [InlineData("dst-port,65535,DIRECT", "DST-PORT,65535,DIRECT")]
    [InlineData("ip-cidr,10.0.0.0/8,direct,no-resolve", "IP-CIDR,10.0.0.0/8,DIRECT,no-resolve")]
    public void RulesPasteAndRoundTripThroughServiceProfile(string source, string expected)
    {
        var rules = DomainRoute.Parse("# profile\r\n\r\n" + source);
        var profile = BrokerProfile.FromLocal([], [], null, null, new() { EnableTun = true, DomainRules = rules });
        Assert.Equal(expected, Assert.Single(DomainRoute.Parse(profile.Settings.DomainRules)).Compile());
    }

    [Theory]
    [InlineData("DST-PORT,0,DIRECT")]
    [InlineData("SRC-PORT,81-80,DIRECT")]
    [InlineData("SRC-PORT,65536,PROXY")]
    [InlineData("NETWORK,t ls,REJECT")]
    [InlineData("DOMAIN-KEYWORD,*foo,PROXY")]
    [InlineData("DOMAIN,test.local,PROXY,no-resolve")]
    public void InvalidRulesNamePhysicalLineWithoutEchoingDestination(string rule)
    {
        var ex = Assert.Throws<InvalidDataException>(() => DomainRoute.Parse(" # first\n\n" + rule));
        Assert.Contains("3", ex.Message);
        Assert.DoesNotContain(rule, ex.Message);
    }

    private sealed class Handler(Func<HttpRequestMessage, HttpResponseMessage> reply) : HttpMessageHandler
    {
        protected override Task<HttpResponseMessage> SendAsync(HttpRequestMessage request, CancellationToken token) =>
            Task.FromResult(reply(request));
    }

    private static RuntimeBundle Bundle() => new() { Directory = "", ConfigPath = "", MixedPort = 1, ControllerPort = 2, ControllerSecret = "test" };

    private sealed class Chunked(byte[] bytes, int chunk) : MemoryStream(bytes)
    {
        public int ReadCalls;
        public override ValueTask<int> ReadAsync(Memory<byte> buffer, CancellationToken token = default)
        {
            ReadCalls++;
            return base.ReadAsync(buffer[..Math.Min(buffer.Length, chunk)], token);
        }
    }

    [Theory]
    [InlineData(4)]
    [InlineData(4096)]
    public async Task TrafficReadsOnlyFirstFrameEvenWhenFramesShareAChunk(int chunk)
    {
        var frame = "{\"up\":12,\"down\":36}\n";
        using var stream = new Chunked(Encoding.UTF8.GetBytes(frame + "not another frame\n"), chunk);
        using var c = new MihomoController(Bundle(), new Handler(_ => new(HttpStatusCode.OK) { Content = new StreamContent(stream) }));
        Assert.Equal((36L, 12L), await c.ReadTrafficAsync(default));
        Assert.Equal((frame.Length + chunk - 1) / chunk, stream.ReadCalls);
    }

    [Theory]
    [InlineData("""{"down":-1,"up":100}""")]
    [InlineData("""{"down":0,"up":-1}""")]
    [InlineData("""{"down":0,"up":"1"}""")]
    [InlineData("""{"down":0}""")]
    [InlineData("""{"down":9223372036854775808,"up":0}""")]
    [InlineData("""[0,1]""")]
    public async Task InvalidCountersNeverAppearAsValidTraffic(string frame)
    {
        using var c = new MihomoController(Bundle(), new Handler(_ => new(HttpStatusCode.OK) { Content = new StringContent(frame + "\n") }));
        await Assert.ThrowsAsync<IOException>(() => c.ReadTrafficAsync(default));
    }

    [Fact]
    public async Task DnsFamilyMismatchDoesNotBecomeUsableAddress()
    {
        using var c = new MihomoController(Bundle(), new Handler(req =>
        {
            var type = req.RequestUri!.Query.Contains("type=AAAA") ? 28 : 1;
            return new(HttpStatusCode.OK) { Content = new StringContent($$"""{"Status":0,"Answer":[{"type":{{type}},"data":"8.8.8.8"},{"type":{{type}},"data":"::1"}]}""") };
        }));
        var ips = await c.ResolveHostAsync("example.com", default);
        Assert.Equal(2, ips.Length);
        using var wrong = new MihomoController(Bundle(), new Handler(req => new(HttpStatusCode.OK) {
            Content = new StringContent(req.RequestUri!.Query.Contains("type=AAAA") ?
                """{"Status":0,"Answer":[{"type":28,"data":"8.8.8.8"}]}""" :
                """{"Status":0,"Answer":[{"type":1,"data":"::1"}]}""") }));
        await Assert.ThrowsAsync<HttpRequestException>(() => wrong.ResolveHostAsync("example.com", default));
    }

    [Fact]
    public async Task PortalWithNormal200PageDoesNotPassGenerate204()
    {
        using var client = new HttpClient(new Handler(_ => new(HttpStatusCode.OK) { Content = new StringContent("Sign in") }));
        Assert.False(await ConnectionHealth.AnyReachableAsync(client, ["https://example.com/generate_204"], default));
    }

    [Fact]
    public void PreserveSavedNodeIdsAcrossACompleteReorderWithoutQuadraticScanning()
    {
        const int count = 6000;
        SubscriptionRecord Create(bool reverse) => new() { Id = reverse ? "new" : "prior", Name = "test", Source = "local",
            Payload = "", ProviderYaml = "", Nodes = Enumerable.Range(0,count).Select(i => reverse ? count-1-i : i)
                .Select((n,i) => new ProxyNode { Id = reverse ? $"new{n}" : $"saved{n}", RawName = $"node{n}", Name = $"node{n}", Protocol = "http", Index=i }).ToList() };
        var old = Create(false); var incoming = Create(true);
        var timer = System.Diagnostics.Stopwatch.StartNew();
        var expected = incoming.Nodes.Select(r => old.Nodes.First(o => o.RawName == r.RawName && o.Protocol == r.Protocol).Id).ToArray();
        double pre = timer.Elapsed.TotalMilliseconds;
        timer.Restart();
        var result = SubscriptionReconciliation.PreserveNodeIds(old, incoming);
        double post = timer.Elapsed.TotalMilliseconds;
        output.WriteLine($"Reconcile {count} reversed nodes: scan {pre:F2} ms; index {post:F2} ms.");
        Assert.Equal(old.Id, result.Id);
        Assert.Equal(expected, result.Nodes.Select(n => n.Id));
        Assert.Equal(incoming.Nodes.Select(n => n.Index), result.Nodes.Select(n => n.Index));
    }
}

public sealed class AdaptiveChartTests
{
    [Fact]
    public void TooltipAgeAndValuesSurviveWraparoundAndPollFrequencyChanges()
    {
        var series = new TrafficSeries(3);
        series.Add(10,1,2); series.Add(20,2,2); series.Add(30,3,10); series.Add(40,4,2);
        Assert.Equal(new double[]{12,2,0}, Enumerable.Range(0,3).Select(series.SecondsAgo));
        Assert.Equal(new long[]{20,30,40}, Enumerable.Range(0,3).Select(series.DownAt));
        Assert.Equal(new long[]{2,3,4}, Enumerable.Range(0,3).Select(series.UpAt));
        series.Clear(); series.Add(5,4,10);
        Assert.Equal(0,series.SecondsAgo(0));Assert.Equal(5,series.LastDown);
    }
}
