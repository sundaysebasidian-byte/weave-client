using System.Net;
using System.Text.Json;

namespace Weave.Windows.Core.Tests;

public sealed class LiveConnectionCounterQualityTests
{
    private static LiveConnection Row(string host, long down, long up, byte? mask = null)
        => new(Guid.NewGuid(), host, "TCP", "Match", down, up, mask);

    [Fact]
    public void KnownZeroAndUnknownRemainDifferentOnCurrentAndLegacyRows()
    {
        var current = Row("measured", 0, 0, 3);
        Assert.Equal(0, current.MeasuredDownload);
        Assert.Equal(0, current.MeasuredUpload);
        var partial = Row("partial", 0, 0, 1);
        Assert.Equal(0, partial.MeasuredDownload);
        Assert.Null(partial.MeasuredUpload);
        var legacy = Row("legacy", 0, 12);
        Assert.Null(legacy.MeasuredDownload);
        Assert.Equal(12, legacy.MeasuredUpload);
    }

    [Theory]
    [InlineData(0, 0, 0, true)]
    [InlineData(0, 0, 3, true)]
    [InlineData(12, 0, 1, true)]
    [InlineData(0, 12, 2, true)]
    [InlineData(12, 0, 0, false)]
    [InlineData(0, 12, 1, false)]
    [InlineData(12, 0, 2, false)]
    [InlineData(0, 0, 4, false)]
    [InlineData(-1, 0, 1, false)]
    public void MaskMustBeConsistentWithSanitizedCounters(long down, long up, byte mask, bool valid)
    {
        Assert.Equal(valid, BrokerClient.IsValidConnectionSnapshot(new(1, [Row("one", down, up, mask)])));
    }

    [Fact]
    public void DuplicateConnectionIdentifiersCannotMakeSelectedCloseAmbiguous()
    {
        var row = Row("one", 0, 0, 3);
        Assert.False(BrokerClient.IsValidConnectionSnapshot(new(2, [row, row with { Host = "two" }])));
    }

    [Fact]
    public void SortIsStableBoundedAndDoesNotInventTotalsFromPartialCounters()
    {
        var unknown = Row("unknown", 0, 0, 0);
        var partial = Row("partial", long.MaxValue, 0, 1);
        var firstTie = Row("tie-one", 5, 5, 3);
        var secondTie = Row("tie-two", 0, 10, 3);
        var largest = Row("largest", long.MaxValue, long.MaxValue, 3);
        var zero = Row("zero", 0, 0, 3);
        var source = new[] { unknown, partial, firstTie, secondTie, largest, zero }.Select(x => (Model:x, View:new object())).ToArray();
        string[] Names(LiveConnectionOrder order) => LiveConnectionOrdering.Order(source, order).Select(r => r.Model.Host).ToArray();
        Assert.Equal(new[] { "unknown", "partial", "tie-one", "tie-two", "largest", "zero" }, Names(LiveConnectionOrder.Default));
        Assert.Equal(new[] { "largest", "tie-one", "tie-two", "zero", "unknown", "partial" }, Names(LiveConnectionOrder.Total));
        Assert.Equal(new[] { "partial", "largest", "tie-one", "tie-two", "zero", "unknown" }, Names(LiveConnectionOrder.Download));
        Assert.Equal(new[] { "largest", "tie-two", "tie-one", "zero", "unknown", "partial" }, Names(LiveConnectionOrder.Upload));
        foreach (var order in Enum.GetValues<LiveConnectionOrder>())
        {
            var result = LiveConnectionOrdering.Order(source, order);
            Assert.Equal(source.Length, result.Length);
            foreach (var entry in result) Assert.Same(source.Single(r => r.Model.Id == entry.Model.Id).View, entry.View);
        }
    }

    [Fact]
    public void OldRequestStripsQualityFieldsButNewRequestPreservesActualZeroBits()
    {
        var row = Row("one", 0, 0, 1);
        var sample = new ConnectionSnapshot(1, [row]);
        var legacy = sample.ForRequest(new(1));
        Assert.DoesNotContain("CounterMask", JsonSerializer.Serialize(legacy));
        Assert.Null(Assert.Single(legacy.Rows).CounterMask);
        Assert.Null(Assert.Single(legacy.Rows).MeasuredDownload);
        var current = sample.ForRequest(new(2, IncludeRowCounterQuality:true));
        Assert.Equal((byte)1, Assert.Single(current.Rows).CounterMask);
        Assert.Equal(0, Assert.Single(current.Rows).MeasuredDownload);
        Assert.Null(Assert.Single(current.Rows).MeasuredUpload);
        Assert.DoesNotContain("IncludeRowCounterQuality", JsonSerializer.Serialize(new BrokerConnections(1)));
    }

    [Fact]
    public async Task StrictControllerParserDistinguishesZeroNegativeMissingStringAndOverflow()
    {
        var rows = new[] { (Down:"0",Up:"17", Mask:(byte)3, DownValue:0L, UpValue:17L), (Down:"-1",Up:"null",Mask:(byte)0,DownValue:0L,UpValue:0L),
            (Down:"\"4\"",Up:"9223372036854775808",Mask:(byte)0,DownValue:0L,UpValue:0L),
            (Down:"missing",Up:"0",Mask:(byte)2,DownValue:0L,UpValue:0L) };
        var entries = rows.Select((r,i) => "{\"id\":\""+Guid.NewGuid().ToString("D")+"\",\"metadata\":{\"host\":\"fixture"+i+".invalid\",\"network\":\"tcp\"},\"rule\":\"Match\""+
            (r.Down=="missing"?"":",\"download\":"+r.Down)+",\"upload\":"+r.Up+"}");
        var json = "{\"connections\":["+string.Join(",",entries)+"]}";
        using var controller = new MihomoController(new RuntimeBundle { Directory="", ConfigPath="", MixedPort=1, ControllerPort=2, ControllerSecret="fixture" }, new Handler(json));
        var snapshot = await controller.ListConnectionsAsync(default);
        Assert.Equal(rows.Length, snapshot.Rows.Length);
        for(int i=0;i<rows.Length;i++)
        {
            Assert.Equal(rows[i].Mask,snapshot.Rows[i].CounterMask);
            Assert.Equal(rows[i].DownValue,snapshot.Rows[i].Download);
            Assert.Equal(rows[i].UpValue,snapshot.Rows[i].Upload);
        }
    }
    private sealed class Handler(string json) : HttpMessageHandler
    {
        protected override Task<HttpResponseMessage> SendAsync(HttpRequestMessage request, CancellationToken token)
        {
            Assert.Equal("127.0.0.1", request.RequestUri!.Host);
            return Task.FromResult(new HttpResponseMessage(HttpStatusCode.OK) { Content = new StringContent(json) });
        }
    }
}
