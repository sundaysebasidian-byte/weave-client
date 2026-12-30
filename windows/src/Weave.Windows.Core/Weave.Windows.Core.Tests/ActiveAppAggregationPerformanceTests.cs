using System.Text.Json;
using Xunit.Abstractions;
using Weave.Windows.Core;
namespace Weave.Windows.Core.Tests;
public sealed class ActiveAppAggregationPerformanceTests(ITestOutputHelper output)
{
    private readonly record struct Input(JsonElement Row, JsonElement Meta, long? Down,long? Up);
    private static readonly HashSet<string> Leaves=new(StringComparer.Ordinal){"proxyA","proxyB"};
    private static Input Make(string? leaf,string? process,long? down,long? up)
    {
        var row=JsonSerializer.SerializeToElement(new {chains=leaf is null?Array.Empty<string>():new[]{leaf},
            metadata=new {process}});
        return new(row,row.GetProperty("metadata"),down,up);
    }
    private static ActiveAppTraffic? Original(Input[] rows)
    {
        var sample=new OldActiveAppSample(Leaves);
        foreach(var x in rows) sample.Add(x.Row,x.Meta,x.Down,x.Up);
        return sample.Finish();
    }
    private static ActiveAppTraffic? Current(Input[] rows)
    {
        var sample=new ActiveAppSample(Leaves);
        foreach(var x in rows) sample.Add(x.Row,x.Meta,x.Down,x.Up);
        return sample.Finish();
    }
    private static void Exact(ActiveAppTraffic? old,ActiveAppTraffic? @new)
    {
        if(old is null){Assert.Null(@new);return;}
        Assert.NotNull(@new);Assert.Equal(old.Direct,@new.Direct);Assert.Equal(old.Unclassified,@new.Unclassified);
        Assert.Equal(old.ProxyApps,@new.ProxyApps);
        Assert.Equal(old.ObservedBytes(),@new.ObservedBytes());
    }
    [Fact]
    public void GroupingByteExactOldSemanticsAcrossCasingUnknownDirectOverflowAndTies()
    {
        var random=new Random(18421);
        string?[] names=[null,"a.exe","A.EXE","b.exe","B.EXE","cmd.exe","a/b.exe","bad\u202E.exe","bad.EXE ","app-3.exe","α.exe"];
        string?[] leaves=[null,"DIRECT","proxyA","proxyB","unknown"];
        long?[] counters=[null,0,1,42,long.MaxValue-1,long.MaxValue];
        for(int t=0;t<400;t++)
        {
            var rows=Enumerable.Range(0,random.Next(101)).Select(_=>Make(leaves[random.Next(leaves.Length)],names[random.Next(names.Length)],
                t%4==0?counters[random.Next(counters.Length)]:random.NextInt64(200_000_000),
                t%4==0?counters[random.Next(counters.Length)]:random.NextInt64(200_000_000))).ToArray();
            Exact(Original(rows),Current(rows));
        }
        Exact(Original([Make("proxyA","a.exe",long.MaxValue,1),Make("proxyA","A.EXE",1,0)]),
              Current([Make("proxyA","a.exe",long.MaxValue,1),Make("proxyA","A.EXE",1,0)]));
        Exact(Original([Make("proxyA",null,0,0),Make("proxyA","b.exe",0,0),Make("proxyB","a.exe",0,0)]),
              Current([Make("proxyA",null,0,0),Make("proxyA","b.exe",0,0),Make("proxyB","a.exe",0,0)]));
    }
    [Theory]
    [InlineData(1)]
    [InlineData(4)]
    [InlineData(100)]
    public void MeasuredAllocationOfOwnedOneHundredRowSnapshot(int groups)
    {
        var rows=Enumerable.Range(0,100).Select(i=>Make("proxyA",$"app-{i%groups}.exe",i*1234,2)).ToArray();
        Exact(Original(rows),Current(rows));for(int j=0;j<30;j++){_=Original(rows);_=Current(rows);}
        long before=GC.GetAllocatedBytesForCurrentThread();int a=0,b=0;
        for(int j=0;j<500;j++)a+=Original(rows)!.ProxyApps.Length;
        long old=GC.GetAllocatedBytesForCurrentThread()-before;
        before=GC.GetAllocatedBytesForCurrentThread();for(int j=0;j<500;j++)b+=Current(rows)!.ProxyApps.Length;
        long @new=GC.GetAllocatedBytesForCurrentThread()-before;
        Assert.Equal(a,b);Assert.True(@new<old);
        output.WriteLine($"APP_AGGREGATE_500 groups={groups} oldAllocated={old} newAllocated={@new} exactGroups={a}");
    }
}

// The old exact source, with only its type name changed for the closed comparator.
internal sealed class OldActiveAppSample(IReadOnlySet<string> sessionProxyLeaves)
{
    private readonly Dictionary<string, ActiveAppBytes> _proxy = new(StringComparer.OrdinalIgnoreCase);
    private int _direct, _unknown;
    private bool _overflow;
    internal void Add(JsonElement row, JsonElement meta, long? down, long? up)
    {
        // Mihomo v1.19.30 constant.Chain.Last() = chain[0], the concrete outbound,
        // not the group display name. Only trust actual provider/chain leaves from this session.
        var leaf = row.TryGetProperty("chains", out var chain) && chain.ValueKind == JsonValueKind.Array &&
            chain.GetArrayLength() > 0 && chain[0].ValueKind == JsonValueKind.String ? chain[0].GetString() : null;
        if (leaf == "DIRECT") { ++_direct; return; }
        if (leaf is null || !sessionProxyLeaves.Contains(leaf) || down is null || up is null) { ++_unknown; return; }
        var process = meta.TryGetProperty("process", out var p) && p.ValueKind == JsonValueKind.String ? p.GetString() : null;
        string key = ActiveAppTraffic.IsSafeName(process) ? process! : "";
        if (!_proxy.TryGetValue(key, out var old)) old = new(key.Length == 0 ? null : key, 0, 0, 0);
        if (old.Download > long.MaxValue - down.Value || old.Upload > long.MaxValue - up.Value) { _overflow = true; return; }
        _proxy[key] = old with { Connections = old.Connections + 1, Download = old.Download + down.Value, Upload = old.Upload + up.Value };
    }
    internal ActiveAppTraffic? Finish() => _overflow ? null : new(_proxy.Values
        .OrderByDescending(x => (decimal)x.Download + x.Upload)
        .ThenBy(x => x.Name, StringComparer.OrdinalIgnoreCase).ToArray(), _direct, _unknown);
}
