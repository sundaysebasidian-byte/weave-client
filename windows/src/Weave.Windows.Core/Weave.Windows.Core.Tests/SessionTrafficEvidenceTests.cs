using System.Net;
using System.Text;
using System.Text.Encodings.Web;
using System.Text.Json;
using System.Text.Json.Serialization;

namespace Weave.Windows.Core.Tests;

public sealed class SessionTrafficEvidenceTests
{
    [Theory]
    [InlineData("{\"down\":12,\"up\":34,\"downTotal\":0,\"upTotal\":0}", 0L, 0L)]
    [InlineData("{\"up\":34,\"down\":12,\"upTotal\":123,\"downTotal\":456}", 456L, 123L)]
    [InlineData("{\"down\":12,\"up\":34,\"downTotal\":9223372036854775807,\"upTotal\":1}", long.MaxValue, 1L)]
    [InlineData("{\"down\":12,\"up\":34}", null, null)]
    [InlineData("{\"down\":12,\"up\":34,\"downTotal\":0}", null, null)]
    [InlineData("{\"down\":12,\"up\":34,\"downTotal\":0,\"upTotal\":-1}", null, null)]
    [InlineData("{\"down\":12,\"up\":34,\"downTotal\":\"1\",\"upTotal\":2}", null, null)]
    [InlineData("{\"down\":12,\"up\":34,\"downTotal\":1.5,\"upTotal\":2}", null, null)]
    [InlineData("{\"down\":12,\"up\":34,\"downTotal\":9223372036854775808,\"upTotal\":1}", null, null)]
    [InlineData("{\"down\":12,\"up\":34,\"downTotal\":999,\"downTotal\":1,\"upTotal\":2}", null, null)]
    public async Task SameTrafficResponseCarriesOnlyACompleteValidCounterPair(string json, long? download, long? upload)
    {
        using var handler = new ReplyHandler(json + "\n{\"down\":999,\"up\":999}");
        using var controller = new MihomoController(new RuntimeBundle
        {
            Directory = "", ConfigPath = "", MixedPort = 1, ControllerPort = 2, ControllerSecret = "fixture"
        }, handler);
        var frame = await controller.ReadTrafficFrameAsync(CancellationToken.None);
        Assert.Equal((12L, 34L), (frame.Down, frame.Up));
        Assert.Equal(download.HasValue ? new EngineTrafficTotals(download.Value, upload!.Value) : null, frame.Totals);
        Assert.Equal(1, handler.Requests);
    }

    [Fact]
    public async Task OldRateMethodKeepsItsTypedContractAndSingleRequest()
    {
        using var handler = new ReplyHandler("{\"down\":12,\"up\":34,\"downTotal\":56,\"upTotal\":78}\n");
        using var controller = new MihomoController(new RuntimeBundle
        {
            Directory = "", ConfigPath = "", MixedPort = 1, ControllerPort = 2, ControllerSecret = "fixture"
        }, handler);
        Assert.Equal((12L, 34L), await controller.ReadTrafficAsync(CancellationToken.None));
        Assert.Equal(1, handler.Requests);
    }

    [Fact]
    public void SparseAndHiddenIntervalsUseReportedCumulativeInsteadOfIntegratedRates()
    {
        var endpoint = Endpoint();
        var evidence = new SessionTrafficEvidence();
        Assert.True(evidence.Activate(endpoint));
        Assert.Null(evidence.Total);
        evidence.Observe(endpoint, new(0, 0));
        Assert.Equal<long?>(0L, evidence.Total);
        var old = new TrafficSeries();
        old.Add(1L << 20, 0, 10); // one sampled-second burst incorrectly weights ten seconds
        evidence.Observe(endpoint, new(1L << 20, 0));
        Assert.Equal(10L << 20, old.TotalDown);
        Assert.Equal<long?>(1L << 20, evidence.Total);

        // Bytes between observed rate frames and while sampling is paused still
        // appear in the next engine cumulative pair, even with a zero rate.
        old.Add(0, 0, 10);
        evidence.Observe(endpoint, new(2L << 20, 123));
        Assert.Equal<long?>((2L << 20) + 123, evidence.Total);
        Assert.Equal(10L << 20, old.TotalDown);
    }

    [Fact]
    public void MissingObservationIsUnknownButRetainsMonotonicResetEvidence()
    {
        var endpoint = Endpoint();
        var evidence = new SessionTrafficEvidence();
        evidence.Activate(endpoint);
        evidence.Observe(endpoint, new(12, 8));
        evidence.Observe(endpoint, null);
        Assert.Null(evidence.Current);
        evidence.Observe(endpoint, new(-1, 9));
        Assert.Null(evidence.Total);
        evidence.Observe(endpoint, new(13, 9));
        Assert.Equal<long?>(22L, evidence.Total);
        evidence.Observe(endpoint, null);
        evidence.Observe(endpoint, new(10, 10));
        Assert.Null(evidence.Total);
        evidence.Observe(endpoint, new(100, 100));
        Assert.Null(evidence.Total);
    }

    [Fact]
    public void IdenticalValueButNewEndpointResetsAndRejectsLatePriorFrames()
    {
        var oldEndpoint = Endpoint();
        var newEndpoint = oldEndpoint with { };
        Assert.Equal(oldEndpoint, newEndpoint);
        Assert.NotSame(oldEndpoint, newEndpoint);
        var evidence = new SessionTrafficEvidence();
        evidence.Activate(oldEndpoint);
        evidence.Observe(oldEndpoint, new(300, 40));
        Assert.False(evidence.Activate(oldEndpoint));
        Assert.Equal<long?>(340L, evidence.Total);
        Assert.True(evidence.Activate(newEndpoint));
        Assert.Null(evidence.Total);
        Assert.False(evidence.Observe(oldEndpoint, new(999, 999)));
        Assert.Null(evidence.Total);
        Assert.True(evidence.Observe(newEndpoint, new(0, 0)));
        Assert.Equal<long?>(0L, evidence.Total);
        Assert.True(evidence.Activate(null));
        Assert.False(evidence.Observe(newEndpoint, new(123, 456)));
        Assert.Null(evidence.Total);
    }

    [Fact]
    public void ValidMaximumPairSaturatesRatherThanWrappingToZero()
    {
        var endpoint = Endpoint();
        var evidence = new SessionTrafficEvidence();
        evidence.Activate(endpoint);
        evidence.Observe(endpoint, new(long.MaxValue - 1, 0));
        Assert.Equal<long?>(long.MaxValue - 1, evidence.Total);
        evidence.Observe(endpoint, new(long.MaxValue - 1, 2));
        Assert.Equal<long?>(long.MaxValue, evidence.Total);
        evidence.Observe(endpoint, new(long.MaxValue, long.MaxValue));
        Assert.Equal<long?>(long.MaxValue, evidence.Total);
    }

    [Fact]
    public async Task ExistingSamplingCyclePublishesRatesAndTotalsTogetherAndCancels()
    {
        using var cancellation = new CancellationTokenSource(TimeSpan.FromSeconds(3));
        int reads = 0, updates = 0;
        var sampling = ConnectionSampling.WithTrafficFrames(_ => Task.FromResult(true), _ =>
        {
            Interlocked.Increment(ref reads);
            return Task.FromResult(new TrafficRateFrame(12, 34, new(100, 200)));
        });
        sampling.Updated += (_, sample) =>
        {
            Assert.Equal(new ConnectionSample(true, 12, 34, new(100, 200)), sample);
            Interlocked.Increment(ref updates);
            cancellation.Cancel();
        };
        await Assert.ThrowsAnyAsync<OperationCanceledException>(() => sampling.RunAsync(cancellation.Token));
        Assert.Equal(1, reads);
        Assert.Equal(1, updates);
    }

    [Fact]
    public async Task DisconnectedFrameDoesNotPollAndHasNoObservedTotals()
    {
        using var cancellation = new CancellationTokenSource(TimeSpan.FromSeconds(3));
        var sampling = ConnectionSampling.WithTrafficFrames(_ => Task.FromResult(false),
            _ => throw new InvalidOperationException("No disconnected traffic request."));
        sampling.Updated += (_, sample) =>
        {
            Assert.Equal(new ConnectionSample(false, 0, 0), sample);
            cancellation.Cancel();
        };
        await Assert.ThrowsAnyAsync<OperationCanceledException>(() => sampling.RunAsync(cancellation.Token));
    }

    [Fact]
    public async Task StrictLegacyRawTrafficShapesAcceptOnlyNegotiatedCompatibleFields()
    {
        // The v1 legacy reader intentionally has no cumulative-traffic specific fields.
        // Same strict options and prior reply shape, no actual service/startup invoked.
        var legacyOptions = new JsonSerializerOptions
        {
            PropertyNamingPolicy = JsonNamingPolicy.CamelCase,
            Encoder = JavaScriptEncoder.UnsafeRelaxedJsonEscaping,
            MaxDepth = 32,
            UnmappedMemberHandling = JsonUnmappedMemberHandling.Disallow,
            AllowDuplicateProperties = false,
            RespectRequiredConstructorParameters = true,
            RespectNullableAnnotations = true,
            Converters = { new JsonStringEnumConverter(allowIntegerValues: false) },
        };
        using var oldQuery = new MemoryStream();
        await BrokerWire.WriteAsync<BrokerRequest>(oldQuery, new BrokerTraffic(1), CancellationToken.None);
        var query = JsonSerializer.Deserialize<LegacyTrafficQuery>(oldQuery.ToArray()[8..], legacyOptions);
        Assert.Equal(new LegacyTrafficQuery("traffic", 1), query);

        using var requested = new MemoryStream();
        await BrokerWire.WriteAsync<BrokerRequest>(requested, new BrokerTraffic(2, true), CancellationToken.None);
        Assert.Throws<JsonException>(() => JsonSerializer.Deserialize<LegacyTrafficQuery>(requested.ToArray()[8..], legacyOptions));

        using var startup = new MemoryStream();
        await BrokerWire.WriteAsync(startup, new BrokerReply(3, Runtime: new(12345, false, new Dictionary<string, int>()),
            Addresses: ["traffic-totals-v1"], Ready: true), CancellationToken.None);
        var start = JsonSerializer.Deserialize<LegacyTrafficReply>(startup.ToArray()[8..], legacyOptions);
        Assert.Equal("traffic-totals-v1", Assert.Single(start!.Addresses!));
        Assert.True(start.Ready);

        using var oldReply = new MemoryStream();
        await BrokerWire.WriteAsync(oldReply, new BrokerReply(4, Down: 12, Up: 34), CancellationToken.None);
        var rate = JsonSerializer.Deserialize<LegacyTrafficReply>(oldReply.ToArray()[8..], legacyOptions);
        Assert.Equal<long?>(12L, rate!.Down);
        Assert.Equal<long?>(34L, rate.Up);

        using var negotiated = new MemoryStream();
        await BrokerWire.WriteAsync(negotiated, new BrokerReply(5, Down: 12, Up: 34, TrafficTotals: new(56, 78)), CancellationToken.None);
        Assert.Throws<JsonException>(() => JsonSerializer.Deserialize<LegacyTrafficReply>(negotiated.ToArray()[8..], legacyOptions));
    }

    private sealed record LegacyTrafficQuery(string Operation, long Id);
    private sealed record LegacyTrafficReply(long Id, string? Error = null, BrokerRuntimeInfo? Runtime = null,
        string[]? Addresses = null, int? Delay = null, long? Down = null, long? Up = null, bool? Ready = null,
        ConnectionSnapshot? Connections = null);

    private static ConnectionEndpoint Endpoint() => new(12345, false, new Dictionary<string, int>());

    private sealed class ReplyHandler(string json) : HttpMessageHandler
    {
        public int Requests { get; private set; }
        protected override Task<HttpResponseMessage> SendAsync(HttpRequestMessage request, CancellationToken token)
        {
            Assert.Equal("/traffic", request.RequestUri?.AbsolutePath);
            token.ThrowIfCancellationRequested();
            Requests++;
            return Task.FromResult(new HttpResponseMessage(HttpStatusCode.OK)
            { Content = new StringContent(json, Encoding.UTF8, "application/json") });
        }
    }
}
