using System.Net;
using System.Text.Json;
namespace Weave.Windows.Core.Tests;

public sealed class ActiveAppTrafficTests
{
    [Theory]
    [InlineData("studio.exe"," Studio ",true)]
    [InlineData("studio.exe","DIRECT",false)]
    [InlineData("studio.exe","",true)]
    [InlineData(null,"unIDENTified",true)]
    [InlineData(null,".exe",false)]
    [InlineData("程序.exe","程序",true)]
    public void AppFilterOnlyMatchesTheDisplayedName(string? name,string query,bool match)
    {
        Assert.Equal(match,new ActiveAppBytes(name,2,513,1026).MatchesInspectorFilter(query,"Unidentified apps"));
    }

    private const string Proxy = "weave-fixture::Test node";
    private sealed class Payload(object body) : HttpMessageHandler
    {
        protected override Task<HttpResponseMessage> SendAsync(HttpRequestMessage request, CancellationToken token) =>
            Task.FromResult(new HttpResponseMessage(HttpStatusCode.OK){Content = new StringContent(JsonSerializer.Serialize(body))});
    }
    private static object Row(string? name, string[] chain, long? d = 3, long? u = 4) =>
        new { id = Guid.NewGuid(), metadata = new { host = "example.com", process = name, processPath = "C:/private/application.exe" },
            chains = chain, download = d, upload = u };
    private static MihomoController Controller(object[] rows) => new(new RuntimeBundle { Directory = "", ConfigPath = "", MixedPort = 1,
        ControllerPort = 2, ProxyTrafficLeaves = new HashSet<string>([Proxy], StringComparer.Ordinal) }, new Payload(new {connections = rows, downloadTotal = 4400, uploadTotal = 2200}));

    [Fact]
    public async Task RealLeafNotGroupNameDecidesClassificationAndSamplesNeverAccumulate()
    {
        using var controller = Controller([Row("Editor.exe",[Proxy,"DEFAULT"]), Row("editor.EXE",[Proxy]),
            Row(null,[Proxy],1,1), Row("C:/private/tool.exe",[Proxy],2,1), Row("Editor.exe",["DIRECT",Proxy]),
            Row("Editor.exe",["other",Proxy]), Row("Editor.exe",[]), Row("Editor.exe",[Proxy],null,1)]);
        var lean = await controller.ListConnectionsAsync(default);
        Assert.Null(lean.Apps);
        var observed = await controller.ListConnectionsAsync(default,true);
        var other = await controller.ListConnectionsAsync(default,true);
        var a = Assert.IsType<ActiveAppTraffic>(observed.Apps);
        Assert.Equal(1,a.Direct); Assert.Equal(3,a.Unclassified);
        Assert.Equal((9m,10m),a.ObservedBytes()); // Includes unidentified apps, not Direct/unclassified or kernel totals.
        Assert.Collection(a.ProxyApps,x=>Assert.Equal(new ActiveAppBytes("Editor.exe",2,6,8),x),x=>Assert.Equal(new ActiveAppBytes(null,2,3,2),x));
        Assert.True(BrokerClient.IsValidConnectionSnapshot(observed)); Assert.Equal(a.ProxyApps,other.Apps!.ProxyApps);
        var wire = JsonSerializer.Serialize(a); Assert.DoesNotContain("private",wire); Assert.DoesNotContain(Proxy,wire);
        Assert.DoesNotContain("example.com",wire); Assert.DoesNotContain("Apps",JsonSerializer.Serialize(observed.ForRequest(new(1,true))));
        Assert.DoesNotContain("Totals",JsonSerializer.Serialize(observed.ForRequest(new(2,null,true))));
    }

    [Fact]
    public async Task CapsCoverageAtVisibleRowsAndDoesNotAllocateVanishedUsage()
    {
        using var limited = Controller(Enumerable.Range(0,102).Select(x=>Row("sample.exe",[Proxy])).ToArray());
        var s = await limited.ListConnectionsAsync(default,true); Assert.Equal(102,s.Total); Assert.Equal(100,s.Rows.Length);
        Assert.Equal(new ActiveAppBytes("sample.exe",100,300,400),Assert.Single(s.Apps!.ProxyApps));
        using var closed = Controller([]); var none = await closed.ListConnectionsAsync(default,true);
        Assert.Empty(none.Apps!.ProxyApps); Assert.Equal(4400,none.Totals!.Download); Assert.Equal(0,none.Total);
        using var huge = Controller([Row("x.exe",[Proxy],long.MaxValue,1),Row("x.exe",[Proxy],1,0)]);
        Assert.Null((await huge.ListConnectionsAsync(default,true)).Apps);
    }

    [Theory]
    [InlineData("edge.exe",true)]
    [InlineData("工具 (64-bit).exe",true)]
    [InlineData("C:\\Users\\private.exe",false)]
    [InlineData("weird/path.exe",false)]
    [InlineData("evil\u202Etxt.exe",false)]
    [InlineData("site?token=private.exe",false)]
    [InlineData(" app.exe",false)]
    [InlineData(".exe",false)]
    [InlineData(null,false)]
    public void OnlySafeBasenamesCrossInspectionBoundary(string? value,bool valid) =>
        Assert.Equal(valid, ActiveAppTraffic.IsSafeName(value));

    [Fact]
    public void ObservedTotalsStayExactAboveInt64AndAbsentFlowsAreNotBackfilled()
    {
        var max = long.MaxValue;
        var empty = new ActiveAppTraffic([], 2, 3);
        Assert.Equal((0m,0m),empty.ObservedBytes());
        var sample = new ActiveAppTraffic([new("a.exe",1,max,max),new(null,1,max,2)],1,1);
        Assert.True(sample.IsValid(4));
        Assert.Equal((2m*max,(decimal)max+2),sample.ObservedBytes());
        Assert.DoesNotContain("ObservedBytes",JsonSerializer.Serialize(sample));
    }

    [Fact]
    public void MalformedOrContradictoryServiceReportsAreRejected()
    {
        Assert.False(new ActiveAppTraffic([new("a/b.exe",1,1,0)],0,0).IsValid(1));
        Assert.False(new ActiveAppTraffic([new("a.exe",1,0,0),new("A.EXE",1,0,0)],0,0).IsValid(2));
        Assert.False(new ActiveAppTraffic([new(null,1,0,0)],0,1).IsValid(1));
        Assert.False(new ActiveAppTraffic([new(null,1,-1,0)],0,0).IsValid(1));
        Assert.True(new ActiveAppTraffic([],0,0).IsValid(0));
    }
}
