using Xunit;

namespace Weave.Windows.Core.Tests;

public sealed class LatencyTrendScaleTests
{
    [Fact]
    public void NullLossDoesNotBecomeAnObservedZero()
    {
        Assert.Equal((125d, 75d), LatencyTrendScale.Range(new int?[] { null, 125, null, 200 }));
        Assert.Equal((0d, 1d), LatencyTrendScale.Range(new int?[] { null, null }));
        Assert.Equal((0d, 1d), LatencyTrendScale.Range(Array.Empty<int?>()));
    }

    [Fact]
    public void RangeIsStableForEqualAndExtremeActualDelays()
    {
        Assert.Equal((70d, 1d), LatencyTrendScale.Range(new int?[] { 70, null, 70 }));
        Assert.Equal(((double)int.MinValue, (double)uint.MaxValue),
            LatencyTrendScale.Range(new int?[] { int.MinValue, null, int.MaxValue }));
    }
}
