using System.Net;
using System.Net.Sockets;

namespace Weave.Windows.Core.Tests;

public sealed class BrokerClientTests
{
    [Fact]
    public async Task CancelledRequestsStillExpireAndReleaseTheLease()
    {
        await using var pair = await Pair.CreateAsync(TimeSpan.FromSeconds(1));
        using var cancellation = new CancellationTokenSource();
        var queries = Enumerable.Range(0, 3).Select(_ => pair.Client.CheckReadyAsync(cancellation.Token)).ToArray();
        for (var i = 0; i < 3; i++) await pair.ReadAsync();
        cancellation.Cancel();
        foreach (var query in queries) await Assert.ThrowsAnyAsync<OperationCanceledException>(() => query);
        var queued = pair.Client.CheckReadyAsync(pair.Token);
        var failure = await Record.ExceptionAsync(() => queued.WaitAsync(TimeSpan.FromSeconds(3)));
        Assert.True(failure is IOException or OperationCanceledException, failure?.ToString());
        Assert.Null(await BrokerWire.ReadAsync<BrokerRequest>(pair.Server.GetStream(), pair.Token));
    }

    [Fact]
    public async Task ConcurrentRepliesAreMatchedByIdAndQueryFailuresDoNotCloseTheLease()
    {
        await using var pair = await Pair.CreateAsync();
        var ready = pair.Client.CheckReadyAsync(pair.Token);
        var traffic = pair.Client.ReadTrafficAsync(pair.Token);
        var dns = pair.Client.ResolveHostAsync("example.com", pair.Token);
        var requests = new[] { await pair.ReadAsync(), await pair.ReadAsync(), await pair.ReadAsync() };
        foreach (var request in requests.Reverse())
            await pair.ReplyAsync(request switch
            {
                BrokerStatus => new(request.Id, Ready: true),
                BrokerTraffic => new(request.Id, Down: 42, Up: 17),
                _ => new(request.Id, Error: "query-failed"),
            });
        Assert.True(await ready);
        Assert.Equal((42L, 17L), await traffic);
        Assert.Equal("query-failed", (await Assert.ThrowsAsync<BrokerRequestException>(() => dns)).Code);
        var next = pair.Client.ResolveHostAsync("example.com", pair.Token);
        var resolve = Assert.IsType<BrokerResolve>(await pair.ReadAsync());
        await pair.ReplyAsync(new(resolve.Id, Addresses: ["1.1.1.1", "2606:4700:4700::1111"]));
        Assert.Equal(2, (await next).Length);
    }

    [Theory]
    [InlineData(null, CoreReadinessStage.Unknown)]
    [InlineData("readiness-stage-v1:MixedProxy", CoreReadinessStage.MixedProxy)]
    [InlineData("readiness-stage-v1:private.example", CoreReadinessStage.Unknown)]
    public async Task TimeoutReplyCarriesOnlyClosedOptionalReadinessStage(string? capability, CoreReadinessStage expected)
    {
        await using var pair = await Pair.CreateAsync();
        var query = pair.Client.CheckReadyAsync(pair.Token);
        var request = await pair.ReadAsync();
        await pair.ReplyAsync(new(request.Id, Error: "timeout", Addresses: capability is null ? null : [capability]));
        var error = await Assert.ThrowsAsync<BrokerRequestException>(() => query);
        Assert.Equal("timeout", error.Code);
        Assert.Equal(expected, error.ReadinessStage);
        var follow = pair.Client.CheckReadyAsync(pair.Token);
        await pair.ReplyAsync(new((await pair.ReadAsync()).Id, Ready: true));
        Assert.True(await follow);
    }

    [Fact]
    public async Task CancelledProbeIsDrainedWithoutDisconnectingOtherRequests()
    {
        await using var pair = await Pair.CreateAsync();
        using var cancellation = new CancellationTokenSource();
        var probe = pair.Client.ProbeNodeAsync("fixture", cancellation.Token);
        var request = await pair.ReadAsync();
        cancellation.Cancel();
        await Assert.ThrowsAnyAsync<OperationCanceledException>(() => probe);
        var ready = pair.Client.CheckReadyAsync(pair.Token);
        var status = await pair.ReadAsync();
        await pair.ReplyAsync(new(status.Id, Ready: true));
        await pair.ReplyAsync(new(request.Id, Delay: 19));
        Assert.True(await ready);
        var next = pair.Client.CheckReadyAsync(pair.Token);
        await pair.ReplyAsync(new((await pair.ReadAsync()).Id, Ready: true));
        Assert.True(await next);
    }

    [Fact]
    public async Task StopHasAReservedSlotAndConcurrentStopsWaitForTheSameAcknowledgement()
    {
        await using var pair = await Pair.CreateAsync();
        var pending = Enumerable.Range(0, 3).Select(_ => pair.Client.ReadTrafficAsync(pair.Token)).ToArray();
        for (var i = 0; i < 3; i++) Assert.IsType<BrokerTraffic>(await pair.ReadAsync());
        using var queuedCancellation = new CancellationTokenSource();
        var queued = pair.Client.CheckReadyAsync(queuedCancellation.Token);
        Assert.False(queued.IsCompleted);
        queuedCancellation.Cancel();
        await Assert.ThrowsAnyAsync<OperationCanceledException>(() => queued);
        var stop = pair.Client.StopAsync(pair.Token);
        var alsoStop = pair.Client.StopAsync(pair.Token);
        var request = Assert.IsType<BrokerStop>(await pair.ReadAsync());
        Assert.False(stop.IsCompleted);
        Assert.False(alsoStop.IsCompleted);
        await pair.ReplyAsync(new(request.Id, Ready: false));
        await Task.WhenAll(stop, alsoStop);
        foreach (var query in pending) await Assert.ThrowsAsync<IOException>(() => query);
        Assert.Null(await BrokerWire.ReadAsync<BrokerRequest>(pair.Server.GetStream(), pair.Token));
    }

    [Theory]
    [InlineData(false)]
    [InlineData(true)]
    public async Task UnknownResponseOrPeerEofFailsPendingWorkAndNotifiesExactlyOnce(bool eof)
    {
        await using var pair = await Pair.CreateAsync();
        var ended = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        var events = 0;
        pair.Client.Exited += (_, _) => { Interlocked.Increment(ref events); ended.TrySetResult(); };
        var query = pair.Client.CheckReadyAsync(pair.Token);
        var request = await pair.ReadAsync();
        if (eof) pair.Server.Dispose();
        else await pair.ReplyAsync(new(request.Id + 100, Error: "secret-must-not-be-echoed"));
        var error = await Assert.ThrowsAsync<IOException>(() => query);
        await ended.Task.WaitAsync(pair.Token);
        await pair.Client.DisposeAsync();
        Assert.Equal(1, events);
        Assert.DoesNotContain("secret", error.Message);
        Assert.False(pair.Client.IsReady);
    }

    [Fact]
    public async Task MalformedDnsResponseClosesConnectionWithoutReturningPartialAddresses()
    {
        await using var pair = await Pair.CreateAsync();
        var dns = pair.Client.ResolveHostAsync("example.com", pair.Token);
        var request = await pair.ReadAsync();
        await pair.ReplyAsync(new(request.Id, Addresses: ["1.1.1.1", "not-an-ip"]));
        await Assert.ThrowsAsync<InvalidDataException>(() => dns);
        Assert.Null(await BrokerWire.ReadAsync<BrokerRequest>(pair.Server.GetStream(), pair.Token));
    }

    [Fact]
    public async Task CancellingStartRevokesTheConnectionInsteadOfLeavingTheCoreStarting()
    {
        await using var pair = await Pair.CreateAsync();
        using var cancellation = new CancellationTokenSource();
        var start = pair.Client.StartAsync(Profile(), cancellation.Token);
        Assert.IsType<BrokerStart>(await pair.ReadAsync());
        cancellation.Cancel();
        await Assert.ThrowsAnyAsync<OperationCanceledException>(() => start);
        Assert.Null(await BrokerWire.ReadAsync<BrokerRequest>(pair.Server.GetStream(), pair.Token));
        Assert.False(pair.Client.IsReady);
    }

    [Fact]
    public async Task SuccessfulStartBecomesNotReadyWhenTheServiceExitsWhileIdle()
    {
        await using var pair = await Pair.CreateAsync();
        var start = pair.Client.StartAsync(Profile(), pair.Token);
        var request = await pair.ReadAsync();
        await pair.ReplyAsync(new(request.Id, Runtime: new(12345, false, new Dictionary<string, int>()), Ready: true));
        Assert.Equal(12345, (await start).MixedPort);
        Assert.True(pair.Client.IsReady);
        var ended = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        pair.Client.Exited += (_, _) => ended.TrySetResult();
        pair.Server.Dispose();
        await ended.Task.WaitAsync(pair.Token);
        Assert.False(pair.Client.IsReady);
    }

    [Fact]
    public async Task OlderServiceDeclinesInspectionWithoutLosingItsExistingTunnel()
    {
        await using var pair = await Pair.CreateAsync();
        var start = pair.Client.StartAsync(Profile(), pair.Token);
        var request = await pair.ReadAsync();
        await pair.ReplyAsync(new(request.Id, Runtime: new(8123, false, new Dictionary<string, int>()), Ready: true));
        await start;
        var listing = pair.Client.ListConnectionsAsync(pair.Token);
        var capability = Assert.IsType<BrokerStatus>(await pair.ReadAsync());
        await pair.ReplyAsync(new(capability.Id, Ready: true));
        await Assert.ThrowsAsync<IOException>(() => listing);
        Assert.True(pair.Client.IsReady);
        var ping = pair.Client.CheckReadyAsync(pair.Token);
        var next = Assert.IsType<BrokerStatus>(await pair.ReadAsync());
        await pair.ReplyAsync(new(next.Id, Ready: true));
        Assert.True(await ping);
    }

    [Fact]
    public async Task CompatibleServiceReceivesOnlyTypedListAndSingleIdOperations()
    {
        await using var pair = await Pair.CreateAsync();
        var listing = pair.Client.ListConnectionsAsync(pair.Token);
        var status = Assert.IsType<BrokerStatus>(await pair.ReadAsync());
        await pair.ReplyAsync(new(status.Id, Ready: true, Addresses: ["connection-inspector-v1"]));
        var list = Assert.IsType<BrokerConnections>(await pair.ReadAsync());
        Assert.Null(list.IncludeTotals);
        var id = Guid.NewGuid();
        await pair.ReplyAsync(new(list.Id, Connections: new(1, [new(id,"example.com","TCP","Match",10,20)])));
        Assert.Equal(id, Assert.Single((await listing).Rows).Id);
        var close = pair.Client.CloseConnectionAsync(id, pair.Token);
        var stop = Assert.IsType<BrokerCloseConnection>(await pair.ReadAsync());
        Assert.Equal(id, stop.ConnectionId);
        await pair.ReplyAsync(new(stop.Id, Ready: true));
        await close;
    }

    [Fact]
    public async Task NewServiceNegotiatesBothZeroAndNonzeroEngineCounters()
    {
        await using var pair = await Pair.CreateAsync();
        var listing = pair.Client.ListConnectionsAsync(pair.Token);
        var status = Assert.IsType<BrokerStatus>(await pair.ReadAsync());
        await pair.ReplyAsync(new(status.Id, Ready: true, Addresses: ["connection-inspector-v1", "engine-byte-totals-v1"]));
        var req = Assert.IsType<BrokerConnections>(await pair.ReadAsync());
        Assert.True(req.IncludeTotals);
        await pair.ReplyAsync(new(req.Id, Connections: new(0, [], new(0, 451))));
        Assert.Equal(new EngineTrafficTotals(0, 451), (await listing).Totals);
    }

    [Theory]
    [InlineData(null, "TCP", "Match")]
    [InlineData("example.com", null, "Match")]
    [InlineData("example.com", "TCP", null)]
    [InlineData("example.com", "FTP", "Match")]
    public void MalformedConnectionLabelsAreInvalidEvenBeforeSerializing(string? host, string? network, string? rule)
    {
        Assert.False(BrokerClient.IsValidConnectionSnapshot(new(1, [new(Guid.NewGuid(), host!, network!, rule!, 0, 0)])));
    }

    [Theory]
    [InlineData(false,false)]
    [InlineData(false,true)]
    [InlineData(true,false)]
    [InlineData(true,true)]
    public async Task AppViewRequiresExplicitRequestAndCompatibleService(bool offered,bool requested)
    {
        await using var pair=await Pair.CreateAsync();
        var listing=pair.Client.ListConnectionsAsync(pair.Token,requested);
        var status=Assert.IsType<BrokerStatus>(await pair.ReadAsync());
        await pair.ReplyAsync(new(status.Id,Ready:true,Addresses:offered?["connection-inspector-v1","active-app-bytes-v1"]:["connection-inspector-v1"]));
        var request=Assert.IsType<BrokerConnections>(await pair.ReadAsync());
        Assert.Equal<bool?>(offered && requested?true:null,request.IncludeApps);
        Assert.Null(request.IncludeTotals);
        await pair.ReplyAsync(new(request.Id,Connections:new(0,[],null,offered && requested?new([],0,0):null)));
        Assert.Equal(offered && requested,(await listing).Apps is not null);
    }

    [Theory]
    [InlineData(false, false, true)]
    [InlineData(true, true, true)]
    [InlineData(true, false, false)]
    [InlineData(false, true, false)]
    public async Task RowCounterQualityRequiresCapabilityAndAbsenceForLegacy(bool offered, bool responseMask, bool valid)
    {
        await using var pair = await Pair.CreateAsync();
        var listing = pair.Client.ListConnectionsAsync(pair.Token);
        var status = Assert.IsType<BrokerStatus>(await pair.ReadAsync());
        await pair.ReplyAsync(new(status.Id, Ready:true, Addresses:offered
            ? ["connection-inspector-v1","connection-row-counters-v1"] : ["connection-inspector-v1"]));
        var req = Assert.IsType<BrokerConnections>(await pair.ReadAsync());
        Assert.Equal<bool?>(offered ? true : null, req.IncludeRowCounterQuality);
        var id = Guid.NewGuid();
        await pair.ReplyAsync(new(req.Id, Connections:new(1, [new(id,"fixture.invalid","TCP","Match",0,12,responseMask ? (byte?)3 : null)])));
        if (!valid) { await Assert.ThrowsAsync<InvalidDataException>(() => listing); return; }
        var row = Assert.Single((await listing).Rows);
        Assert.Equal<long?>(offered ? 0 : null, row.MeasuredDownload);
        Assert.Equal<long?>(12,row.MeasuredUpload);
    }


    [Theory]
    [InlineData(false)]
    [InlineData(true)]
    public async Task SameTrafficRequestNegotiatesTotalsOnlyFromSuccessfulStart(bool offered)
    {
        await using var pair = await Pair.CreateAsync();
        var start = pair.Client.StartAsync(Profile(), pair.Token);
        var startRequest = Assert.IsType<BrokerStart>(await pair.ReadAsync());
        await pair.ReplyAsync(new(startRequest.Id, Runtime: new(8123, false, new Dictionary<string, int>()),
            Ready: true, Addresses: offered ? ["traffic-totals-v1"] : null));
        await start;

        var read = pair.Client.ReadTrafficFrameAsync(pair.Token);
        var query = Assert.IsType<BrokerTraffic>(await pair.ReadAsync()); // no extra BrokerStatus
        Assert.Equal<bool?>(offered ? true : null, query.IncludeTotals);
        var totals = offered ? new EngineTrafficTotals(0, 451) : null;
        await pair.ReplyAsync(new(query.Id, Down: 12, Up: 34, TrafficTotals: totals));
        Assert.Equal(new TrafficRateFrame(12, 34, totals), await read);
        Assert.True(pair.Client.IsReady);

        var legacy = pair.Client.ReadTrafficAsync(pair.Token);
        var oldQuery = Assert.IsType<BrokerTraffic>(await pair.ReadAsync());
        Assert.Null(oldQuery.IncludeTotals);
        await pair.ReplyAsync(new(oldQuery.Id, Down: 56, Up: 78));
        Assert.Equal((56L, 78L), await legacy);
    }

    [Theory]
    [InlineData(false, 1L, 2L)]
    [InlineData(true, -1L, 2L)]
    [InlineData(true, 1L, -2L)]
    public async Task UnsolicitedOrInvalidTrafficTotalsAreRejected(bool offered, long down, long up)
    {
        await using var pair = await Pair.CreateAsync();
        var start = pair.Client.StartAsync(Profile(), pair.Token);
        var startRequest = Assert.IsType<BrokerStart>(await pair.ReadAsync());
        await pair.ReplyAsync(new(startRequest.Id, Runtime: new(8123, false, new Dictionary<string, int>()),
            Ready: true, Addresses: offered ? ["traffic-totals-v1"] : null));
        await start;
        var read = pair.Client.ReadTrafficFrameAsync(pair.Token);
        var query = Assert.IsType<BrokerTraffic>(await pair.ReadAsync());
        Assert.Equal<bool?>(offered ? true : null, query.IncludeTotals);
        await pair.ReplyAsync(new(query.Id, Down: 12, Up: 34, TrafficTotals: new(down, up)));
        await Assert.ThrowsAsync<InvalidDataException>(() => read);
    }

    [Fact]
    public async Task NegotiatedTrafficCanHonestlyOmitUnavailableCumulativePair()
    {
        await using var pair = await Pair.CreateAsync();
        var start = pair.Client.StartAsync(Profile(), pair.Token);
        var startRequest = Assert.IsType<BrokerStart>(await pair.ReadAsync());
        await pair.ReplyAsync(new(startRequest.Id, Runtime: new(8123, false, new Dictionary<string, int>()),
            Ready: true, Addresses: ["traffic-totals-v1"]));
        await start;
        var read = pair.Client.ReadTrafficFrameAsync(pair.Token);
        var query = Assert.IsType<BrokerTraffic>(await pair.ReadAsync());
        Assert.True(query.IncludeTotals);
        await pair.ReplyAsync(new(query.Id, Down: 12, Up: 34));
        Assert.Equal(new TrafficRateFrame(12, 34), await read);
        Assert.True(pair.Client.IsReady);
    }

    [Fact]
    public async Task LegacyTrafficWireOmitsBothNewFieldNames()
    {
        using var request = new MemoryStream();
        await BrokerWire.WriteAsync<BrokerRequest>(request, new BrokerTraffic(1), CancellationToken.None);
        Assert.DoesNotContain("includeTotals", System.Text.Encoding.UTF8.GetString(request.ToArray().AsSpan(8)));
        using var reply = new MemoryStream();
        await BrokerWire.WriteAsync(reply, new BrokerReply(1, Down: 12, Up: 34), CancellationToken.None);
        Assert.DoesNotContain("trafficTotals", System.Text.Encoding.UTF8.GetString(reply.ToArray().AsSpan(8)));
    }

    [Theory]
    [InlineData(null)]
    [InlineData("default-auto-member-v1")]
    public async Task DefaultAutomaticMemberNegotiatesBeforeOneFixedReadOperation(string? capability)
    {
        await using var pair = await Pair.CreateAsync();
        var start = pair.Client.StartAsync(Profile(), pair.Token);
        var request = Assert.IsType<BrokerStart>(await pair.ReadAsync());
        await pair.ReplyAsync(new(request.Id, Runtime: new(32001, false, new Dictionary<string, int>()), Ready: true,
            Addresses: capability is null ? null : [capability]));
        await start;
        var read = pair.Client.ReadDefaultAutomaticMemberAsync(pair.Token);
        if (capability is null)
        {
            Assert.Null(await read);
            // Prove no unknown operation reached the legacy peer.
            var status = pair.Client.CheckReadyAsync(pair.Token);
            var statusRequest = Assert.IsType<BrokerStatus>(await pair.ReadAsync());
            await pair.ReplyAsync(new(statusRequest.Id, Ready:true));
            Assert.True(await status);
            return;
        }
        var query = Assert.IsType<BrokerDefaultAutomaticMember>(await pair.ReadAsync());
        await pair.ReplyAsync(new(query.Id, Addresses:["id-b"]));
        Assert.Equal("id-b", await read);
    }

    [Theory]
    [InlineData("extra-values")]
    [InlineData("invalid-id")]
    [InlineData("missing")]
    [InlineData("unrelated-field")]
    public async Task DefaultAutomaticMemberRejectsMalformedBrokerReply(string defect)
    {
        await using var pair = await Pair.CreateAsync();
        var start = pair.Client.StartAsync(Profile(), pair.Token);
        var request = await pair.ReadAsync();
        await pair.ReplyAsync(new(request.Id, Runtime:new(32001,false,new Dictionary<string,int>()), Ready:true,
            Addresses:[BrokerSession.DefaultAutomaticMemberCapability]));
        await start;
        var read = pair.Client.ReadDefaultAutomaticMemberAsync(pair.Token);
        var query = Assert.IsType<BrokerDefaultAutomaticMember>(await pair.ReadAsync());
        await pair.ReplyAsync(defect switch
        {
            "extra-values" => new(query.Id, Addresses:["id-a","id-b"]),
            "invalid-id" => new(query.Id, Addresses:["https://fixture.invalid"]),
            "missing" => new(query.Id),
            _ => new(query.Id, Addresses:["id-b"], Ready:true)
        });
        await Assert.ThrowsAsync<InvalidDataException>(() => read);
    }

    [Fact]
    public async Task DefaultAutomaticMemberCancelledReadDrainsAndKeepsOtherRequestsAlive()
    {
        await using var pair = await Pair.CreateAsync();
        var start = pair.Client.StartAsync(Profile(),pair.Token);
        var request = await pair.ReadAsync();
        await pair.ReplyAsync(new(request.Id, Runtime:new(32001,false,new Dictionary<string,int>()), Ready:true,
            Addresses:[BrokerSession.DefaultAutomaticMemberCapability]));
        await start;
        using var retire = new CancellationTokenSource();
        var read = pair.Client.ReadDefaultAutomaticMemberAsync(retire.Token);
        var query = Assert.IsType<BrokerDefaultAutomaticMember>(await pair.ReadAsync());
        retire.Cancel();
        await Assert.ThrowsAnyAsync<OperationCanceledException>(() => read);
        var next = pair.Client.CheckReadyAsync(pair.Token);
        var status = Assert.IsType<BrokerStatus>(await pair.ReadAsync());
        await pair.ReplyAsync(new(status.Id, Ready:true));
        await pair.ReplyAsync(new(query.Id, Addresses:["id-b"]));
        Assert.True(await next);
        Assert.True(pair.Client.IsReady);
    }

    [Fact]
    public async Task AutomaticMemberCancellationDuringHeaderWriteDoesNotAbortTheHealthyLease()
    {
        await using var pair = await Pair.CreateAsync(gateWrites:true);
        var start = pair.Client.StartAsync(Profile(),pair.Token);
        var request = await pair.ReadAsync();
        await pair.ReplyAsync(new(request.Id, Runtime:new(32001,false,new Dictionary<string,int>()), Ready:true,
            Addresses:[BrokerSession.DefaultAutomaticMemberCapability]));
        await start;
        var gate = pair.Gate!;
        gate.Arm();
        using var retire = new CancellationTokenSource();
        var read = pair.Client.ReadDefaultAutomaticMemberAsync(retire.Token);
        await gate.HeaderWritten.Task.WaitAsync(pair.Token);
        retire.Cancel(); gate.Release.TrySetResult();
        var query = Assert.IsType<BrokerDefaultAutomaticMember>(await pair.ReadAsync());
        await pair.ReplyAsync(new(query.Id, Addresses:["id-b"]));
        await Assert.ThrowsAnyAsync<OperationCanceledException>(() => read);
        Assert.True(pair.Client.IsReady);
        var next = pair.Client.CheckReadyAsync(pair.Token);
        await pair.ReplyAsync(new((await pair.ReadAsync()).Id, Ready:true));
        Assert.True(await next);
    }

    // Real owned loopback transport: after writing the first eight-byte frame
    // header, pause that WriteAsync before returning. Cancelling the caller at
    // this exact point used to abort the connection instead of finishing a frame.
    private sealed class GatedWriteStream(Stream inner) : Stream
    {
        public TaskCompletionSource HeaderWritten { get; } = new(TaskCreationOptions.RunContinuationsAsynchronously);
        public TaskCompletionSource Release { get; } = new(TaskCreationOptions.RunContinuationsAsynchronously);
        private int _armed;
        public void Arm() => Interlocked.Exchange(ref _armed, 1);
        public override bool CanRead => inner.CanRead;
        public override bool CanWrite => inner.CanWrite;
        public override bool CanSeek => false;
        public override long Length => throw new NotSupportedException();
        public override long Position { get => throw new NotSupportedException(); set => throw new NotSupportedException(); }
        public override int Read(byte[] buffer, int offset, int count) => inner.Read(buffer,offset,count);
        public override ValueTask<int> ReadAsync(Memory<byte> buffer, CancellationToken token = default) => inner.ReadAsync(buffer,token);
        public override void Write(byte[] buffer, int offset, int count) => inner.Write(buffer,offset,count);
        public override async ValueTask WriteAsync(ReadOnlyMemory<byte> buffer, CancellationToken token = default)
        {
            await inner.WriteAsync(buffer,token);
            if (Interlocked.Exchange(ref _armed,0)==1)
            {
                Assert.Equal(8,buffer.Length);
                HeaderWritten.TrySetResult();
                await Release.Task.WaitAsync(token);
                token.ThrowIfCancellationRequested();
            }
        }
        public override void Flush() => inner.Flush();
        public override Task FlushAsync(CancellationToken token) => inner.FlushAsync(token);
        public override long Seek(long offset,SeekOrigin origin) => throw new NotSupportedException();
        public override void SetLength(long value) => throw new NotSupportedException();
        protected override void Dispose(bool disposing) { if (disposing) inner.Dispose(); base.Dispose(disposing); }
    }

    [Fact]
    public async Task NodeProbeCancellationDuringHeaderWriteKeepsHealthyConnection()
    {
        await using var pair=await Pair.CreateAsync(gateWrites:true);
        var start=pair.Client.StartAsync(Profile(),pair.Token);
        var req=await pair.ReadAsync();
        await pair.ReplyAsync(new(req.Id,Runtime:new(32001,false,new Dictionary<string,int>()),Ready:true));
        await start;
        var gate=pair.Gate!;gate.Arm();
        using var cancellation=new CancellationTokenSource();
        var probe=pair.Client.ProbeNodeAsync("fixture",cancellation.Token);
        await gate.HeaderWritten.Task.WaitAsync(pair.Token);
        cancellation.Cancel();gate.Release.TrySetResult();
        var query=Assert.IsType<BrokerProbe>(await pair.ReadAsync());
        await pair.ReplyAsync(new(query.Id,Delay:21));
        await Assert.ThrowsAnyAsync<OperationCanceledException>(()=>probe);
        Assert.True(pair.Client.IsReady);
        var status=pair.Client.CheckReadyAsync(pair.Token);
        await pair.ReplyAsync(new((await pair.ReadAsync()).Id,Ready:true));
        Assert.True(await status);
    }

    private static BrokerProfile Profile() => new([], [], null, null,
        new(RoutingMode.Direct, false, false, false, DnsProfile.Privacy, null, "", null, null));

    private sealed class Pair(TcpClient socket, TcpClient server, TimeSpan? responseTimeout, GatedWriteStream? gate) : IAsyncDisposable
    {
        private readonly CancellationTokenSource _timeout = new(TimeSpan.FromSeconds(15));
        public CancellationToken Token => _timeout.Token;
        public BrokerClient Client { get; } = new((Stream?)gate ?? socket.GetStream(), responseTimeout);
        public GatedWriteStream? Gate => gate;
        public TcpClient Server { get; } = server;
        public async Task<BrokerRequest> ReadAsync() => Assert.IsAssignableFrom<BrokerRequest>(
            await BrokerWire.ReadAsync<BrokerRequest>(Server.GetStream(), Token));
        public Task ReplyAsync(BrokerReply reply) => BrokerWire.WriteAsync(Server.GetStream(), reply, Token);
        public static async Task<Pair> CreateAsync(TimeSpan? responseTimeout = null, bool gateWrites = false)
        {
            using var listener = new TcpListener(IPAddress.Loopback, 0);
            listener.Start();
            var accept = listener.AcceptTcpClientAsync();
            var client = new TcpClient();
            await client.ConnectAsync(IPAddress.Loopback, ((IPEndPoint)listener.LocalEndpoint).Port);
            return new(client, await accept, responseTimeout, gateWrites ? new GatedWriteStream(client.GetStream()) : null);
        }
        public async ValueTask DisposeAsync()
        {
            await Client.DisposeAsync().AsTask().WaitAsync(TimeSpan.FromSeconds(5));
            socket.Dispose();
            Server.Dispose();
            _timeout.Dispose();
        }
    }
}
