using Xunit.Abstractions;
using Weave.Windows.Core;

namespace Weave.Windows.Core.Tests;

public sealed class TrafficPresentationPerformanceTests(ITestOutputHelper output)
{
    [Fact]
    public void ScratchFrameExactlyMatchesOriginalAcrossRingWrapCapacityAndViewportChanges()
    {
        var random = new Random(240521);
        var frame = new TrafficChartFrame();
        foreach (int capacity in new[] { 0, 1, 60, 3, 120, 2, 17, 60 })
        {
            var series = new TrafficSeries(capacity);
            for (int step = 0; step < 350; step++)
            {
                if (step % 83 == 0) series.Clear();
                else if (capacity > 0)
                    series.Add(step % 19 == 0 ? long.MaxValue : random.NextInt64(-100, 30_000_000),
                        random.NextInt64(-100, 1_000_000), step % 13 == 0 ? 0 : 2.0);
                double w = 20 + random.NextDouble() * 1400, h = 29 + random.NextDouble() * 300;
                var down = ChartMath.Layout(series.NormalizedDown(), capacity, w, h, 16, 12);
                var up = ChartMath.Layout(series.NormalizedUp(), capacity, w, h, 16, 12);
                frame.Update(series, w, h, 16, 12);
                Assert.True(frame.Down.SequenceEqual(down));
                Assert.True(frame.Up.SequenceEqual(up));
                Assert.True(frame.DownCurves.SequenceEqual(ChartMath.Smooth(down)));
                Assert.True(frame.UpCurves.SequenceEqual(ChartMath.Smooth(up)));
            }
        }
    }

    [Fact]
    public void FilledChartFrameNoContinualManagedGeometryAllocation()
    {
        var frame = new TrafficChartFrame();
        var series = new TrafficSeries(60);
        for (int i=0;i<60;i++) series.Add(i * 1333, i * 57);
        double oldSum=0,newSum=0;
        for (int i=0;i<20;i++)
        {
            var d=ChartMath.Layout(series.NormalizedDown(),60,700,180,16,12);
            GC.KeepAlive(ChartMath.Smooth(d));
            frame.Update(series,700,180,16,12);
        }
        long before=GC.GetAllocatedBytesForCurrentThread();
        for (int i=0;i<2000;i++)
        {
            series.Add(i * 1333, i * 57);
            var d=ChartMath.Layout(series.NormalizedDown(),60,700,180,16,12);
            var u=ChartMath.Layout(series.NormalizedUp(),60,700,180,16,12);
            oldSum+=ChartMath.Smooth(d)[^1].End.Y + ChartMath.Smooth(u)[^1].End.Y;
        }
        long old=GC.GetAllocatedBytesForCurrentThread()-before;
        series.Clear(); for (int i=0;i<60;i++) series.Add(i * 1333, i * 57);
        before=GC.GetAllocatedBytesForCurrentThread();
        for(int i=0;i<2000;i++)
        {
            series.Add(i*1333,i*57);frame.Update(series,700,180,16,12);
            newSum+=frame.DownCurves[^1].End.Y+frame.UpCurves[^1].End.Y;
        }
        long @new=GC.GetAllocatedBytesForCurrentThread()-before;
        Assert.Equal(oldSum,newSum);Assert.True(old>0);Assert.True(@new<old/10);
        output.WriteLine($"CHART_FRAME_2000 oldAllocated={old} newAllocated={@new} exactSum={oldSum:R}");
    }

    [Fact]
    public void CachedFormattingMatchesOriginalAcrossUnknownZeroChangesAndCeilings()
    {
        var cache=new TrafficLabelCache();
        long?[] values=[null,0,0,1,-1,1023,1024,1048576,1L<<40,long.MaxValue,null,0];
        foreach(var down in values) foreach(var up in values)
        {
            Assert.Equal(down is long d ? RateFormat.Parts(d) : ("—",""),cache.Down(down));
            Assert.Equal(up is long u ? RateFormat.Parts(u) : ("—",""),cache.Up(up));
            Assert.Equal(down is long n ? RateFormat.Total(n) : ("—",""),cache.Total(down));
            var pair=down is long a && up is long b?new EngineTrafficTotals(a,b):null;
            Assert.Equal(RateFormat.ExactTotalBytes(pair),cache.Exact(pair));
            Assert.Equal(RateFormat.ExactTotalBytes(pair),cache.Exact(pair is null?null:new(pair.Download,pair.Upload)));
        }
    }

    [Fact]
    public void IdleAndRepeatedTrafficLabelsAvoidRepeatedFormattingAllocations()
    {
        var cache=new TrafficLabelCache();
        var rows=Enumerable.Range(0,4000).Select(i=>(Down:(long?)(i/100*1024),Up:(long?)0,
            Total:(long?)(i/100*1048576),Pair:new EngineTrafficTotals(i/100*1048576,0))).ToArray();
        int oldSum=0,newSum=0;
        _=cache.Down(rows[0].Down);_=cache.Up(rows[0].Up);_=cache.Total(rows[0].Total);_=cache.Exact(rows[0].Pair);
        long before=GC.GetAllocatedBytesForCurrentThread();
        foreach(var r in rows)
        {
            oldSum+=RateFormat.Parts(r.Down!.Value).Value.Length+RateFormat.Parts(r.Up!.Value).Value.Length+
                RateFormat.Total(r.Total!.Value).Value.Length+RateFormat.ExactTotalBytes(r.Pair)!.Length;
        }
        long old=GC.GetAllocatedBytesForCurrentThread()-before;
        before=GC.GetAllocatedBytesForCurrentThread();
        foreach(var r in rows)
            newSum+=cache.Down(r.Down).Value.Length+cache.Up(r.Up).Value.Length+cache.Total(r.Total).Value.Length+cache.Exact(r.Pair)!.Length;
        long @new=GC.GetAllocatedBytesForCurrentThread()-before;
        Assert.Equal(oldSum,newSum);Assert.True(old>0);Assert.True(@new<old/10);
        output.WriteLine($"TRAFFIC_LABEL_4000 oldAllocated={old} newAllocated={@new} exactLength={oldSum}");
    }
}
