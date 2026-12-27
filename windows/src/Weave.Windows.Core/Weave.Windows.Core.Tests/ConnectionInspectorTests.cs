using System.Net;
using System.Text;
using System.Text.Json;

namespace Weave.Windows.Core.Tests;

public sealed class ConnectionInspectorTests
{
    private static RuntimeBundle Bundle() => new() { Directory = "", ConfigPath = "", MixedPort = 1, ControllerPort = 2, ControllerSecret = "test-secret" };
    private sealed class Handler(Func<HttpRequestMessage,HttpResponseMessage> send) : HttpMessageHandler
    {
        protected override Task<HttpResponseMessage> SendAsync(HttpRequestMessage req,CancellationToken token)
        {
            Assert.Equal("127.0.0.1", req.RequestUri!.Host);
            Assert.Equal("Bearer test-secret", req.Headers.Authorization!.ToString());
            return Task.FromResult(send(req));
        }
    }
    private static object Row(Guid id, string host = "example.com") => new {id,metadata = new {
        host,network="tcp",destinationIP="192.0.2.4",sourceIP="10.0.0.3",processPath="C:/Users/Private/agent.exe" },
        rule="DomainSuffix",download=234,upload=12,rulePayload="private-suffix" };
    private static HttpResponseMessage Listing(IEnumerable<object> entries) => new(HttpStatusCode.OK) {
        Content = new StringContent(JsonSerializer.Serialize(new {connections=entries})) };

    [Fact]
    public async Task ListingOmitsPrivateMetadataAndRestrictsActionsToThisSnapshot()
    {
        Guid a=Guid.NewGuid(),b=Guid.NewGuid();
        var calls=new List<string>(); var count=0;
        using var c=new MihomoController(Bundle(),new Handler(req =>
        {
            calls.Add(req.Method+" "+req.RequestUri!.AbsolutePath);
            return req.Method == HttpMethod.Delete ? new(HttpStatusCode.NoContent) :
                Listing(count++ == 0 ? [Row(a)] : [Row(b,"https://example.com/user?token=secret")]);
        }));
        await Assert.ThrowsAsync<InvalidDataException>(()=>c.CloseConnectionAsync(a,default));
        var first=await c.ListConnectionsAsync(default);
        Assert.Equal(new LiveConnection(a,"example.com","TCP","DomainSuffix",234,12,3),Assert.Single(first.Rows));
        var wire=JsonSerializer.Serialize(first); Assert.DoesNotContain("10.0.0.3",wire); Assert.DoesNotContain("Private",wire); Assert.DoesNotContain("private-suffix",wire);
        Assert.Equal("192.0.2.4",Assert.Single((await c.ListConnectionsAsync(default)).Rows).Host);
        await Assert.ThrowsAsync<InvalidDataException>(()=>c.CloseConnectionAsync(a,default));
        await c.CloseConnectionAsync(b,default);
        await Assert.ThrowsAsync<InvalidDataException>(()=>c.CloseConnectionAsync(b,default));
        Assert.Equal(["GET /connections","GET /connections",$"DELETE /connections/{b:D}"], calls);
    }

    [Fact]
    public async Task SnapshotBoundsVisibleRowsAndNeverClosesHiddenSessions()
    {
        var ids=Enumerable.Range(0,101).Select(_=>Guid.NewGuid()).ToArray();
        using var c=new MihomoController(Bundle(),new Handler(_=>Listing(ids.Select(id=>Row(id)))));
        var snapshot=await c.ListConnectionsAsync(default);
        Assert.Equal(101,snapshot.Total);Assert.Equal(100,snapshot.Rows.Length);
        await Assert.ThrowsAsync<InvalidDataException>(()=>c.CloseConnectionAsync(ids[^1],default));
    }

    [Fact]
    public async Task ClosedConnectionsStillHaveRealEngineByteTotals()
    {
        using var c = new MihomoController(Bundle(), new Handler(_ => new(HttpStatusCode.OK)
        {
            Content = new StringContent("""{"connections":null,"downloadTotal":123456789,"uploadTotal":67890}"""),
        }));
        var snapshot = await c.ListConnectionsAsync(default);
        Assert.Empty(snapshot.Rows);
        Assert.Equal(new EngineTrafficTotals(123456789, 67890), snapshot.Totals);
    }

    [Theory]
    [InlineData("{}")]
    [InlineData("""{"downloadTotal":0}""")]
    [InlineData("""{"downloadTotal":12,"uploadTotal":-1}""")]
    [InlineData("""{"downloadTotal":"2","uploadTotal":1}""")]
    [InlineData("""{"downloadTotal":2,"uploadTotal":9223372036854775808}""")]
    public async Task MissingOrInvalidCountersDoNotInventZeroOrDiscardRows(string raw)
    {
        var id = Guid.NewGuid();
        var body = new Dictionary<string, object> { ["connections"] = new[] { Row(id) } };
        using var json = JsonDocument.Parse(raw);
        foreach (var value in json.RootElement.EnumerateObject()) body.Add(value.Name, value.Value);
        using var c = new MihomoController(Bundle(), new Handler(_ => new(HttpStatusCode.OK)
        { Content = new StringContent(JsonSerializer.Serialize(body)) }));
        var s = await c.ListConnectionsAsync(default);
        Assert.Null(s.Totals); Assert.Equal(id, Assert.Single(s.Rows).Id);
    }

    [Fact]
    public void V1EnvelopeOmitsUnnegotiatedTotalsBothWays()
    {
        var snapshot = new ConnectionSnapshot(0, [], new(42, 0));
        var old = new BrokerConnections(1);
        Assert.DoesNotContain("IncludeTotals", JsonSerializer.Serialize(old));
        Assert.DoesNotContain("Totals", JsonSerializer.Serialize(snapshot.ForRequest(old)));
        var requested = new BrokerConnections(2, true);
        Assert.Equal(snapshot, snapshot.ForRequest(requested));
        Assert.False(BrokerClient.IsValidConnectionSnapshot(snapshot with { Totals = new(-1, 0) }));
    }

    [Fact]
    public async Task ExpiredConnectionIsAnIdempotentCloseAndDoesNotStopCore()
    {
        var id=Guid.NewGuid();
        using var c=new MihomoController(Bundle(),new Handler(req=>req.Method==HttpMethod.Get ? Listing([Row(id)]) : new(HttpStatusCode.NotFound)));
        await c.ListConnectionsAsync(default);await c.CloseConnectionAsync(id,default);
        await Assert.ThrowsAsync<InvalidDataException>(()=>c.CloseConnectionAsync(id,default));
    }

    [Fact]
    public async Task FailedRefreshInvalidatesDisplayedClosureTargets()
    {
        var id = Guid.NewGuid(); var requests = 0;
        using var c = new MihomoController(Bundle(), new Handler(_ => ++requests == 1
            ? Listing([Row(id)]) : new(HttpStatusCode.ServiceUnavailable)));
        await c.ListConnectionsAsync(default);
        await Assert.ThrowsAsync<HttpRequestException>(() => c.ListConnectionsAsync(default));
        await Assert.ThrowsAsync<InvalidDataException>(() => c.CloseConnectionAsync(id, default));
        Assert.Equal(2, requests);
    }

    [Fact]
    public async Task OneDisplayedTargetCanBeClosedOnlyOnceEvenWhenTheFirstRequestFails()
    {
        var id = Guid.NewGuid(); var deletes = 0;
        using var c = new MihomoController(Bundle(), new Handler(req => {
            if (req.Method == HttpMethod.Get) return Listing([Row(id)]);
            Interlocked.Increment(ref deletes);
            return new(HttpStatusCode.ServiceUnavailable);
        }));
        await c.ListConnectionsAsync(default);
        await Assert.ThrowsAsync<HttpRequestException>(() => c.CloseConnectionAsync(id, default));
        await Assert.ThrowsAsync<InvalidDataException>(() => c.CloseConnectionAsync(id, default));
        Assert.Equal(1, deletes);
        await c.ListConnectionsAsync(default);
        await Assert.ThrowsAsync<HttpRequestException>(() => c.CloseConnectionAsync(id, default));
        Assert.Equal(2, deletes);
    }

    [Fact]
    public async Task CompatibleBrokerFramesRemainReadableByOlderClientsAndServices()
    {
        using var wire=new MemoryStream();
        await BrokerWire.WriteAsync(wire,new BrokerReply(8,Ready:true),default);
        Assert.DoesNotContain("connections",Encoding.UTF8.GetString(wire.ToArray()));
        wire.SetLength(0);
        var id=Guid.NewGuid();await BrokerWire.WriteAsync<BrokerRequest>(wire,new BrokerCloseConnection(3,id),default);
        wire.Position=0;
        Assert.Equal(new BrokerCloseConnection(3,id),await BrokerWire.ReadAsync<BrokerRequest>(wire,default));
    }
}

public sealed class SessionEventJournalTests
{
    [Fact]
    public void NeverRecordsUnknownTextAndKeepsOnlyRecentTransitions()
    {
        var journal = new SessionEventJournal();
        journal.Record("error at private.example?token=sensitive");
        Assert.Empty(journal.Latest());
        for (var i=0;i<100;i++) { journal.Record("正在核验网络");journal.Record("未连接");journal.Record("未连接"); }
        var snapshot=journal.Latest();
        Assert.Equal(64,snapshot.Count);Assert.Equal("未连接",snapshot[0].MessageKey);
        Assert.Equal(32,snapshot.Count(x=>x.MessageKey=="未连接"));
        journal.Clear();Assert.Empty(journal.Latest());Assert.Equal(64,snapshot.Count);
        journal.Record("未连接");Assert.Single(journal.Latest());
    }
}

[Collection("Native data path")]
public class NativeConnectionInspectorTests(Xunit.Abstractions.ITestOutputHelper output)
{
    [Fact]
    public async Task CloseOneRealLocalConnectionDoesNotDropTheSiblingOrStopMihomo()
    {
        var core = Environment.GetEnvironmentVariable("WEAVE_TEST_CORE");
        if (string.IsNullOrEmpty(core)) return;
        using var stop = new CancellationTokenSource(TimeSpan.FromSeconds(18));
        var token = stop.Token;
        using var upstream = new System.Net.Sockets.TcpListener(IPAddress.Loopback,0);
        upstream.Start();
        var port = ((IPEndPoint)upstream.LocalEndpoint).Port;
        var folder = Path.Combine(Path.GetTempPath(), $"weave-list-test-{Guid.NewGuid():N}");
        var coreLog = new System.Collections.Concurrent.ConcurrentQueue<string>();
        try
        {
            var bundle = new MihomoConfigBuilder().Build([], [], null, null, new() { RoutingMode=RoutingMode.Direct, EnableTun=false, Ipv6Enabled=false },folder);
            output.WriteLine($"Fixture local ports: mixed={bundle.MixedPort}, controller={bundle.ControllerPort}, tunnel={bundle.ReadinessListenPort}, upstream={port}");
            await using var process = new MihomoProcess(core) { TestLogObserver = line => {
                coreLog.Enqueue(line.Length > 1024 ? line[..1024] : line);
                while (coreLog.Count > 24) coreLog.TryDequeue(out _);
            } };
            await process.StartAsync(bundle, token);
            async Task<System.Net.Sockets.TcpClient> OpenAsync()
            {
                var proxy = new System.Net.Sockets.TcpClient();
                try
                {
                    await proxy.ConnectAsync(IPAddress.Loopback,bundle.MixedPort,token);
                    using var header = new MemoryStream();
                    var stream=proxy.GetStream();
                    await stream.WriteAsync(Encoding.ASCII.GetBytes($"CONNECT 127.0.0.1:{port} HTTP/1.1\r\nHost: 127.0.0.1:{port}\r\n\r\n"),token);
                    var bytes=new byte[256];
                    while (!Encoding.ASCII.GetString(header.ToArray()).EndsWith("\r\n\r\n",StringComparison.Ordinal))
                    {
                        var n=await stream.ReadAsync(bytes,token);
                        if(n==0 || header.Length+n>4096) throw new IOException("Bad loopback CONNECT response");
                        header.Write(bytes,0,n);
                    }
                    Assert.StartsWith("HTTP/1.1 200",Encoding.ASCII.GetString(header.ToArray()));
                    return proxy;
                }
                catch { proxy.Dispose(); throw; }
            }
            async Task<ConnectionSnapshot> Until(Func<ConnectionSnapshot,bool> when)
            {
                while (true)
                {
                    var snapshot=await process.ListConnectionsAsync(token);
                    if(when(snapshot)) return snapshot;
                    await Task.Delay(35,token);
                }
            }
            // The readiness challenge may appear briefly in /connections. Capture its
            // IDs before opening either peer; select by set difference, not list order.
            var starting = await process.ListConnectionsAsync(token);
            var counters = Assert.IsType<EngineTrafficTotals>(starting.Totals);
            // Same existing real pinned Mihomo /traffic stream, no new core or route.
            // Use its own complete baseline rather than assuming readiness traffic is zero.
            var trafficBefore = await process.ReadTrafficFrameAsync(token);
            var frameBaseline = Assert.IsType<EngineTrafficTotals>(trafficBefore.Totals);
            Assert.True(frameBaseline.Download >= 0 && frameBaseline.Upload >= 0);
            var baseline = starting.Rows.Select(row=>row.Id).ToHashSet();
            using var a=await OpenAsync();
            // The core dials lazily after the first byte on a CONNECT stream.
            await a.GetStream().WriteAsync("A"u8.ToArray(),token);
            using var srvA=await upstream.AcceptTcpClientAsync(token);
            bool FirstPeer(LiveConnection row) => row.Network=="TCP" && !baseline.Contains(row.Id);
            var initial=await Until(x=>x.Rows.Any(FirstPeer));
            var selected=Assert.Single(initial.Rows, FirstPeer).Id;
            using var b=await OpenAsync();
            await b.GetStream().WriteAsync("B"u8.ToArray(),token);
            using var srvB=await upstream.AcceptTcpClientAsync(token);
            var paired=await Until(x=>x.Rows.Any(row=>FirstPeer(row) && row.Id!=selected));
            var sibling=Assert.Single(paired.Rows, row=>FirstPeer(row) && row.Id!=selected).Id;
            await process.CloseConnectionAsync(selected,token);
            var state=await Until(x=>x.Rows.All(row=>row.Id!=selected));
            Assert.Contains(state.Rows,row=>row.Id==sibling);
            try
            {
                // A native reset or orderly EOF both prove that this exact peer closed.
                var bytesLeft=await a.GetStream().ReadAsync(new byte[1],token);
                Assert.Equal(0,bytesLeft);
            }
            catch (IOException e) when (e.InnerException is System.Net.Sockets.SocketException se &&
                se.SocketErrorCode is System.Net.Sockets.SocketError.ConnectionReset or
                    System.Net.Sockets.SocketError.ConnectionAborted) { }
            await srvB.GetStream().WriteAsync("Z"u8.ToArray(),token);
            var response=new byte[1];await b.GetStream().ReadExactlyAsync(response,token);
            Assert.Equal((byte)'Z',response[0]);Assert.True(process.IsReady);
            // Real app payload, checked on both ends. Totals must survive removing all our live rows.
            var sent = Encoding.ASCII.GetBytes(new string('u', 3072));
            var returned = Encoding.ASCII.GetBytes(new string('d', 6144));
            await b.GetStream().WriteAsync(sent, token);
            var readSent = new byte[sent.Length + 1]; // Includes the lazy-dial 'B' above.
            await srvB.GetStream().ReadExactlyAsync(readSent, token);
            Assert.Equal(sent, readSent[1..]);
            await srvB.GetStream().WriteAsync(returned, token);
            var readReturned = new byte[returned.Length];
            await b.GetStream().ReadExactlyAsync(readReturned, token);
            Assert.Equal(returned, readReturned);
            await process.CloseConnectionAsync(sibling, token);
            var afterClose = await Until(x => x.Rows.All(row => !FirstPeer(row)) &&
                x.Totals is { } t && t.Upload - counters.Upload >= sent.Length && t.Download - counters.Download >= returned.Length);
            output.WriteLine($"Pinned loopback controller: before down={counters.Download}, up={counters.Upload}; after both peers closed down={afterClose.Totals!.Download}, up={afterClose.Totals.Upload}, active rows={afterClose.Total}.");
            var trafficAfter = await process.ReadTrafficFrameAsync(token);
            var frameFinal = Assert.IsType<EngineTrafficTotals>(trafficAfter.Totals);
            Assert.True(frameFinal.Download >= frameBaseline.Download && frameFinal.Upload >= frameBaseline.Upload);
            Assert.True(frameFinal.Download - frameBaseline.Download >= returned.Length);
            Assert.True(frameFinal.Upload - frameBaseline.Upload >= sent.Length);
            output.WriteLine($"PINNED_TRAFFIC_FRAME_LOCAL beforeDown={frameBaseline.Download} beforeUp={frameBaseline.Upload} afterDown={frameFinal.Download} afterUp={frameFinal.Upload} verifiedBodyDown={returned.Length} verifiedBodyUp={sent.Length}");
        }
        catch
        {
            // Generated local fixture only; no imported profile, machine settings or user secrets.
            output.WriteLine("Synthetic fixture core diagnostics:\n" + string.Join("\n", coreLog));
            throw;
        }
        finally { await NativeSessionCleanup.DeleteAsync(folder); }
    }
}
