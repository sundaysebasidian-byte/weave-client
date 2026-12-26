namespace Weave.Windows.Core;

internal enum LiveConnectionOrder { Default, Total, Download, Upload }

internal static class LiveConnectionOrdering
{
    // The existing inspected snapshot is bounded to 100 rows. Never fetch or
    // promote other connections here. Stable ties keep original snapshot order.
    internal static (LiveConnection Model, TView View)[] Order<TView>(
        IReadOnlyList<(LiveConnection Model, TView View)> source, LiveConnectionOrder order)
    {
        static decimal? Key(LiveConnection row, LiveConnectionOrder order) => order switch
        {
            LiveConnectionOrder.Download => row.MeasuredDownload,
            LiveConnectionOrder.Upload => row.MeasuredUpload,
            LiveConnectionOrder.Total => row.MeasuredDownload is long down && row.MeasuredUpload is long up
                ? (decimal)down + up : null,
            _ => null,
        };
        return order == LiveConnectionOrder.Default ? source.ToArray()
            : source.OrderByDescending(entry => Key(entry.Model, order)).ToArray();
    }
}
