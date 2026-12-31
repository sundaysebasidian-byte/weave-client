namespace Weave.Windows.Core.Tests;

public class StrandGeometryTests
{
    private static double Distance(StrandPoint a, StrandPoint b) => Math.Sqrt(Math.Pow(a.X - b.X, 2) + Math.Pow(a.Y - b.Y, 2));

    [Theory]
    [InlineData(500, 180)]
    [InlineData(996, 340)]
    [InlineData(2400, 600)]
    public void OutlineStaysInsideThePageAndRoundOnAnyWindow(double width, double height)
    {
        foreach (var tension in new[] { 0, 0.5, 1 })
        {
            var outline = new StrandGeometry(width, height, tension).Outline(0, 1);
            Assert.All(outline, p => Assert.True(p.X >= 0 && p.X <= width && p.Y >= 0 && p.Y <= height));
        }
        // Neighbouring points inside the loop are close enough that it never shows as a polygon.
        var tied = new StrandGeometry(width, height, 1);
        var loop = tied.Outline(0.5 - tied.LoopWindow / 2, 0.5 + tied.LoopWindow / 2);
        for (var i = 1; i < loop.Length / 2; i++) Assert.True(Distance(loop[i - 1], loop[i]) < 4);
    }

    [Fact]
    public void OnlyATiedThreadCrossesItself()
    {
        Assert.Null(new StrandGeometry(996, 340, 0).Crossing());
        var tied = new StrandGeometry(996, 340, 1);
        var second = Assert.IsType<double>(tied.Crossing());
        var first = 1 - second;
        Assert.True(first < 0.5 && second > 0.5);
        Assert.True(Distance(tied.At(first), tied.At(second)) < 2);
    }

    [Fact]
    public void WritingRevealsTheThreadFromTheLeft()
    {
        double Right(double reveal) => new StrandGeometry(996, 340, 0, reveal).Outline(0, 1).Max(p => p.X);
        Assert.True(Right(0.2) < Right(0.6) && Right(0.6) < Right(1));
        Assert.Empty(new StrandGeometry(996, 340, 0, 0.3).Outline(0.5, 0.9));
    }

    [Fact]
    public void CompanionsGatherIntoTheThreadAtTheLoop()
    {
        var tied = new StrandGeometry(996, 340, 1);
        var (before, after) = tied.Companion(-1, 0);
        Assert.True(Distance(before[^1], tied.At(0.5 - tied.LoopWindow / 2)) < 0.01);
        Assert.True(Distance(after[0], tied.At(0.5 + tied.LoopWindow / 2)) < 0.01);
        Assert.True(Distance(before[0], tied.At(0)) > 5);
    }
}
