namespace Weave.Windows.Core.Tests;

public sealed class ObservedAppShareTests
{
    [Fact]
    public void ZeroTotalIsUndefinedWhileMeasuredZeroBytesAndConnectionCountsRemainAvailable()
    {
        var sample = new ActiveAppTraffic([new("one.exe", 1, 0, 0), new(null, 2, 0, 0)], 1, 1);
        Assert.True(sample.IsValid(5));
        var (down, up) = sample.ObservedBytes();
        Assert.Equal(0m, down);
        Assert.Equal(0m, up);
        Assert.Equal(3, sample.ProxyApps.Sum(group => group.Connections));
        Assert.All(sample.ProxyApps, group => Assert.Null(group.ObservedSharePercent(down + up)));
    }

    [Fact]
    public void AZeroByteGroupInANonzeroSnapshotHasALegitimateZeroPercentShare()
    {
        var sample = new ActiveAppTraffic([new("one.exe", 1, 0, 0), new("two.exe", 1, 12, 8)], 0, 0);
        Assert.True(sample.IsValid(2));
        var (down, up) = sample.ObservedBytes();
        Assert.Equal<double?>(0, sample.ProxyApps[0].ObservedSharePercent(down + up));
        Assert.Equal<double?>(100, sample.ProxyApps[1].ObservedSharePercent(down + up));
    }

    [Fact]
    public void PositiveMeasuredSharesAreUnchanged()
    {
        var sample = new ActiveAppTraffic([new("one.exe", 1, 10, 0), new("two.exe", 1, 0, 30)], 0, 0);
        Assert.True(sample.IsValid(2));
        var (down, up) = sample.ObservedBytes();
        Assert.Equal<double?>(25, sample.ProxyApps[0].ObservedSharePercent(down + up));
        Assert.Equal<double?>(75, sample.ProxyApps[1].ObservedSharePercent(down + up));
    }

    [Fact]
    public void ShareUsesDecimalWhenLifetimeCountersSumBeyondInt64()
    {
        var sample = new ActiveAppTraffic([new("one.exe", 1, long.MaxValue, long.MaxValue),
                                           new("two.exe", 1, long.MaxValue, long.MaxValue)], 0, 0);
        Assert.True(sample.IsValid(2));
        var (down, up) = sample.ObservedBytes();
        Assert.True(down + up > long.MaxValue);
        Assert.All(sample.ProxyApps, group => Assert.Equal<double?>(50, group.ObservedSharePercent(down + up)));
    }
}
