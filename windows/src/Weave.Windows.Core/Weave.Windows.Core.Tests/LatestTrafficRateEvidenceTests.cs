namespace Weave.Windows.Core.Tests;

public sealed class LatestTrafficRateEvidenceTests
{
    private static ConnectionEndpoint Endpoint(int port = 30101) => new(port, false, new Dictionary<string, int>());
    private sealed record Presentation(string Download, string DownloadUnit, string Upload, string UploadUnit,
        bool ChartActive, int History, long? Total);

    // The production sampler is real in its dedicated test below. This pure
    // fixture mirrors only the exact dashboard's snapshot/generation gate,
    // evidence/series application and rate/active-chart projection. No WinUI.
    private sealed class Fixture
    {
        internal readonly SessionTrafficEvidence Evidence = new();
        internal readonly TrafficSeries History = new(8);
        internal ConnectionEndpoint? Active { get; private set; }
        internal int Generation { get; private set; }
        internal bool Visible { get; set; } = true;
        internal int Paints { get; private set; }

        internal void Activate(ConnectionEndpoint? endpoint)
        {
            Active = endpoint;
            if (Evidence.Activate(endpoint)) History.Clear();
        }
        internal void NewSamplerGeneration() => Generation++;
        internal void SuspendSampler()
        {
            NewSamplerGeneration();
            if (Active is { } endpoint) Evidence.SuspendRates(endpoint);
        }
        internal bool Apply(ConnectionEndpoint endpoint, int generation, ConnectionSample sample)
        {
            if (generation != Generation || !ReferenceEquals(endpoint, Active) || !ReferenceEquals(endpoint, Evidence.Endpoint))
                return false;
            if(!Evidence.ObserveSample(endpoint,sample))return false;
            if(Evidence.CurrentRates is { } rates)History.Add(rates.Down,rates.Up,2);
            if (Visible) Paints++;
            return true;
        }
        internal Presentation Paint()
        {
            var current = Active is { } endpoint && ReferenceEquals(endpoint, Evidence.Endpoint);
            var latest=current && History.Count>0 ? Evidence.CurrentRates : null;
            var (down, du) = latest is { } rate ? RateFormat.Parts(rate.Down) : ("—", "");
            var (up, uu) = latest is { } upload ? RateFormat.Parts(upload.Up) : ("—", "");
            return new(down,du,up,uu,latest.HasValue,History.Count,current?Evidence.Total:null);
        }
        internal void Fatal(ConnectionEndpoint endpoint)
        {
            History.Clear();
            Evidence.ObserveSample(endpoint,new(false,0,0));
        }
    }

    [Theory]
    [InlineData(true,-1L,-1L)]
    [InlineData(true,-1L,123L)]
    [InlineData(true,123L,-1L)]
    [InlineData(false,0L,0L)]
    [InlineData(false,1024L,4096L)]
    public void FailedFrameClearsCurrentRatesButRetainsHistory(bool ready,long down,long up)
    {
        var endpoint=Endpoint();var f=new Fixture();f.Activate(endpoint);
        f.Apply(endpoint,0,new(true,2L<<20,512L<<10,new(1000,2000)));
        Assert.Equal(new Presentation("2.0","MB/s","512","KB/s",true,1,3000),f.Paint());
        Assert.True(f.Apply(endpoint,0,new(ready,down,up,new(2000,3000))));
        Assert.Equal(new Presentation("—","","—","",false,1,null),f.Paint());
        Assert.Equal(2L<<20,f.History.LastDown);
        Assert.Equal(512L<<10,f.History.LastUp);
        f.Apply(endpoint,0,new(true,256L<<10,0,new(3000,4000)));
        Assert.Equal(new Presentation("256","KB/s","0.0","KB/s",true,2,7000),f.Paint());
    }

    [Fact]
    public async Task ExistingRealSamplerPublishesGoodFailureSentinelAndRecoveryWithoutOtherRequests()
    {
        // Actually executed ConnectionSampling.RunAsync and its worker Updated
        // event, driven by closed synthetic callbacks, not a live controller.
        using var done=new CancellationTokenSource(TimeSpan.FromSeconds(3));
        var ep=Endpoint();var f=new Fixture();f.Activate(ep);
        var observed=new List<Presentation>(); var samples=new List<ConnectionSample>(); int reads=0;
        var sampler=ConnectionSampling.WithTrafficFrames(_=>Task.FromResult(true),_=>Task.FromResult(
            Interlocked.Increment(ref reads) switch {
                1 => new TrafficRateFrame(2048,1024,new(100,200)),
                2 => new TrafficRateFrame(-1,-1),
                3 => new TrafficRateFrame(0,0),
                _ => throw new InvalidOperationException("Unexpected extra read")}));
        sampler.Updated+=(_,sample)=>{
            samples.Add(sample); f.Apply(ep,0,sample); observed.Add(f.Paint());
            if(observed.Count==3)done.Cancel();
        };
        var run=sampler.RunAsync(done.Token,TimeSpan.FromMilliseconds(100));
        await Assert.ThrowsAnyAsync<OperationCanceledException>(()=>run);
        Assert.Equal(3,reads);Assert.Equal(new ConnectionSample(true,-1,-1),samples[1]);
        Assert.Equal(new Presentation("2.0","KB/s","1.0","KB/s",true,1,300),observed[0]);
        Assert.Equal(new Presentation("—","","—","",false,1,null),observed[1]);
        Assert.Equal(new Presentation("0.0","KB/s","0.0","KB/s",true,2,null),observed[2]);
    }

    [Fact]
    public void ValidRatesWithMissingTotalsOrResetRemainMeasuredIncludingZero()
    {
        var ep=Endpoint();var f=new Fixture();f.Activate(ep);
        f.Apply(ep,0,new(true,2048,1024,new(100,200)));
        f.Apply(ep,0,new(true,4096,0));
        Assert.Equal(new Presentation("4.0","KB/s","0.0","KB/s",true,2,null),f.Paint());
        f.Apply(ep,0,new(true,0,0,new(101,201)));
        Assert.Equal(new Presentation("0.0","KB/s","0.0","KB/s",true,3,302),f.Paint());
        f.Apply(ep,0,new(true,8192,3072,new(90,300))); // first counter decreased
        Assert.Equal(new Presentation("8.0","KB/s","3.0","KB/s",true,4,null),f.Paint());
        f.Apply(ep,0,new(true,0,0,new(999,999)));
        Assert.Equal(new Presentation("0.0","KB/s","0.0","KB/s",true,5,null),f.Paint());
    }

    [Fact]
    public void HiddenPageConsumesFailedEvidenceWithoutPaintingAndRevealsLatestState()
    {
        var ep=Endpoint();var f=new Fixture();f.Activate(ep);
        f.Apply(ep,0,new(true,2048,1024,new(1,2)));int before=f.Paints;
        f.Visible=false;
        f.Apply(ep,0,new(true,-1,-1));
        Assert.Equal(before,f.Paints);
        f.Visible=true;
        Assert.Equal(new Presentation("—","","—","",false,1,null),f.Paint());
        f.Apply(ep,0,new(true,1024,0,new(2,3)));
        Assert.Equal(new Presentation("1.0","KB/s","0.0","KB/s",true,2,5),f.Paint());
    }

    [Fact]
    public void MinimizedSamplerGenerationChangeDoesNotManufactureFailureOrAcceptObsoleteCallback()
    {
        var ep=Endpoint();var f=new Fixture();f.Activate(ep);
        f.Apply(ep,0,new(true,2048,1024,new(10,20)));var prior=f.Paint();
        // Adaptive restart is not suspension; only actual suspension retires
        // current rates. The cumulative pair and actual history are retained,
        // rather than manufacturing a failed observation or measured zero.
        f.NewSamplerGeneration();
        Assert.Equal(prior,f.Paint());
        f.Visible=false;f.SuspendSampler();
        Assert.False(f.Apply(ep,1,new(true,-1,-1)));
        var suspended=new Presentation("—","","—","",false,1,30);
        Assert.Equal(suspended,f.Paint());
        f.Visible=true;
        Assert.Equal(suspended,f.Paint());
        f.Apply(ep,2,new(true,-1,-1));
        Assert.Equal(new Presentation("—","","—","",false,1,null),f.Paint());
        f.Apply(ep,2,new(true,0,0,new(11,21)));
        Assert.Equal(new Presentation("0.0","KB/s","0.0","KB/s",true,2,32),f.Paint());
    }

    [Fact]
    public void SuspensionRetainsCompleteCountersAndResetLatchButRejectsAnotherEndpoint()
    {
        var endpoint=Endpoint();var distinct=endpoint with { };var evidence=new SessionTrafficEvidence();
        evidence.Activate(endpoint);
        Assert.True(evidence.ObserveSample(endpoint,new(true,1024,2048,new(19,23))));
        Assert.False(evidence.SuspendRates(distinct));
        Assert.Equal((1024L,2048L),evidence.CurrentRates);
        Assert.True(evidence.SuspendRates(endpoint));
        Assert.True(evidence.SuspendRates(endpoint));
        Assert.Null(evidence.CurrentRates);
        Assert.Equal(new EngineTrafficTotals(19,23),evidence.Current);
        Assert.True(evidence.ObserveSample(endpoint,new(true,512,0,new(18,24))));
        Assert.Null(evidence.Current); // a decrease is still a true reset
        Assert.Equal((512L,0L),evidence.CurrentRates);
        Assert.True(evidence.SuspendRates(endpoint));
        Assert.True(evidence.ObserveSample(endpoint,new(true,0,0,new(99,99))));
        Assert.Null(evidence.Current);
        Assert.Equal((0L,0L),evidence.CurrentRates);
        evidence.Activate(distinct);
        Assert.True(evidence.ObserveSample(distinct,new(true,256,128,new(1,2))));
        Assert.False(evidence.SuspendRates(endpoint));
        Assert.Equal((256L,128L),evidence.CurrentRates);
        Assert.Equal(3L,evidence.Total);
    }

    [Fact]
    public void EqualValuedNewEndpointRejectsLateSamplesAndClearsRateAndHistory()
    {
        var ep=Endpoint();var next=ep with{ };Assert.Equal(ep,next);Assert.NotSame(ep,next);
        var f=new Fixture();f.Activate(ep);
        f.Apply(ep,0,new(true,1024,2048,new(10,20)));
        f.Activate(next);
        Assert.Equal(new Presentation("—","","—","",false,0,null),f.Paint());
        Assert.False(f.Apply(ep,0,new(true,999,999,new(999,999))));
        Assert.Equal(new Presentation("—","","—","",false,0,null),f.Paint());
        f.Apply(next,0,new(true,4096,0));
        Assert.Equal(new Presentation("4.0","KB/s","0.0","KB/s",true,1,null),f.Paint());
        Assert.False(f.Apply(ep,0,new(true,-1,-1)));
        Assert.Equal(new Presentation("4.0","KB/s","0.0","KB/s",true,1,null),f.Paint());
        f.Activate(null);
        Assert.Equal(new Presentation("—","","—","",false,0,null),f.Paint());
    }

    [Fact]
    public void ExplicitPreviewSeedAndFatalCleanupDoNotInventRateOrZero()
    {
        var preview=Endpoint(0);var f=new Fixture();f.Activate(preview);
        f.Apply(preview,0,new(true,1024,2048,new(123,456)));
        Assert.Equal(new Presentation("1.0","KB/s","2.0","KB/s",true,1,579),f.Paint());
        f.Fatal(preview);
        Assert.Equal(new Presentation("—","","—","",false,0,null),f.Paint());
        f.Apply(preview,0,new(true,0,0,new(124,456)));
        Assert.Equal(new Presentation("0.0","KB/s","0.0","KB/s",true,1,580),f.Paint());
    }
}
