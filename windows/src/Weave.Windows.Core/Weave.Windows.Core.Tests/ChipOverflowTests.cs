namespace Weave.Windows.Core.Tests;

public sealed class ChipOverflowTests
{
    private static readonly double[] Widths = [60, 70, 70, 80, 80, 60];

    [Theory]
    [InlineData(420, 0, 6)] // everything fits exactly, no trailing chip needed
    [InlineData(419, 0, 4)] // 60+70+70+80 plus the 60 wide trailing chip
    [InlineData(339, 0, 3)]
    [InlineData(100, 0, 1)] // the "all" chip never disappears
    [InlineData(0, 0, 1)]
    [InlineData(340, 3, 4)] // the selection is among the visible chips
    [InlineData(340, 4, 3)] // the hidden selection's own label is wider than "more"
    public void ChipsThatDoNotFitMoveBehindTheTrailingChip(double available, int selected, int visible) =>
        Assert.Equal(visible, ChipOverflow.Fit(Widths, available, selected, index => index < 0 ? 60 : 100));

    [Fact]
    public void AnyWidthKeepsTheRowInsideItsSpaceOnceTwoChipsFit()
    {
        for (var available = 160; available < 500; available++)
            for (var selected = 0; selected < Widths.Length; selected++)
            {
                double More(int index) => index < 0 ? 60 : 100;
                var visible = ChipOverflow.Fit(Widths, available, selected, More);
                var used = Widths.Take(visible).Sum() + (visible == Widths.Length ? 0 : More(selected < visible ? -1 : selected));
                Assert.True(used <= available, $"{available}/{selected}: {visible} chips use {used}");
            }
    }
}
