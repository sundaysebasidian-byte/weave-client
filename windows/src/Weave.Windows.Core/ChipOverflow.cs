namespace Weave.Windows.Core;

/// <summary>How many leading filter chips fit a row when the rest move behind a "more" chip.</summary>
internal static class ChipOverflow
{
    /// <param name="moreWidth">Width of the trailing chip; it is given the selected index while that chip shows a hidden selection, otherwise -1.</param>
    internal static int Fit(IReadOnlyList<double> widths, double available, int selected, Func<int, double> moreWidth)
    {
        if (widths.Sum() <= available) return widths.Count;
        var visible = Leading(available - moreWidth(-1));
        // The label of a hidden selection replaces "more" and can be wider, which only ever hides further chips.
        return selected < visible ? visible : Math.Min(visible, Leading(available - moreWidth(selected)));

        int Leading(double room)
        {
            var count = 0;
            foreach (var width in widths)
            {
                room -= width;
                if (room < 0) break;
                count++;
            }
            return Math.Clamp(count, 1, widths.Count - 1);
        }
    }
}
