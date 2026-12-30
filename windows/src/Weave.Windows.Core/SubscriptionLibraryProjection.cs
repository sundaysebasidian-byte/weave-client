using System.ComponentModel;
using System.Runtime.InteropServices;

namespace Weave.Windows.Core;

internal enum LibrarySourceFilter { All, Remote, Local }
internal enum LibraryOrder { Original, Expiry, Remaining, Updated, Nodes }

// A session-only view: never clone/reorder/store profiles or make a request.
// Only accepted observations on the current record participate in quota sorting.
internal static class SubscriptionLibraryProjection
{
    internal static bool IsQuotaOrder(LibraryOrder order) => order is LibraryOrder.Expiry or LibraryOrder.Remaining;

    internal static IEnumerable<SubscriptionRecord> Project(IEnumerable<SubscriptionRecord> records,
        SubscriptionNameSearch query, LibrarySourceFilter source, LibraryOrder order)
    {
        if (!Enum.IsDefined(source) || !Enum.IsDefined(order)) throw new ArgumentOutOfRangeException();
        if (source == LibrarySourceFilter.All && query.IsEmpty && order == LibraryOrder.Original) return records;
        var visible = records.Where(row => query.Matches(row.Name) &&
            (source == LibrarySourceFilter.All || ProfileRefresh.CanRefresh(row) == (source == LibrarySourceFilter.Remote)));
        // LINQ's stable ordering preserves the actual library order for ties, including unknown values.
        return (order switch
        {
            LibraryOrder.Expiry => visible.OrderBy(row => row.ProviderUsage?.Observation?.ExpiresAtUtc,
                NullsLast<DateTimeOffset>()),
            LibraryOrder.Remaining => visible.OrderBy(row => row.ProviderUsage?.Observation?.RemainingBytes,
                NullsLast<ulong>()),
            LibraryOrder.Updated => visible.OrderByDescending(row => row.UpdatedAt),
            LibraryOrder.Nodes => visible.OrderByDescending(row => row.Nodes.Count),
            _ => visible
        }).ToArray();
    }

    private static IComparer<T?> NullsLast<T>() where T : struct, IComparable<T> =>
        Comparer<T?>.Create((a, b) => a.HasValue
            ? b.HasValue ? a.Value.CompareTo(b.Value) : -1
            : b.HasValue ? 1 : 0);
}

// UI-owned subscriptions for active quota order only. Quota captions can change
// on an accepted no-content-change refresh without replacing the live record.
// Coalesce those notifications, never run a projection inside a durable commit.
internal sealed class SubscriptionQuotaSortObserver(Func<Action, bool> enqueue, Action reproject) : IDisposable
{
    private readonly HashSet<SubscriptionRecord> _watched = new(ReferenceEqualityComparer.Instance);
    private bool _scheduled, _disposed;

    internal void Reconcile(IEnumerable<SubscriptionRecord> visible, bool active)
    {
        if (_disposed) return;
        var wanted = new HashSet<SubscriptionRecord>(ReferenceEqualityComparer.Instance);
        if (active)
            foreach (var row in visible)
                if (ProfileRefresh.CanRefresh(row)) wanted.Add(row);
        foreach (var row in _watched.Where(row => !wanted.Contains(row)).ToArray())
        {
            row.PropertyChanged -= Changed;
            _watched.Remove(row);
        }
        foreach (var row in wanted)
            if (_watched.Add(row)) row.PropertyChanged += Changed;
    }

    private void Changed(object? sender, PropertyChangedEventArgs args)
    {
        if (_disposed || _scheduled || args.PropertyName != nameof(SubscriptionRecord.ProviderUsageCaption) ||
            sender is not SubscriptionRecord row || !_watched.Contains(row)) return;
        _scheduled = true;
        try { if (!enqueue(Flush)) _scheduled = false; }
        catch (Exception error) when (error is InvalidOperationException or COMException) { _scheduled = false; }
    }

    private void Flush()
    {
        _scheduled = false;
        if (_disposed || _watched.Count == 0) return;
        // Always evaluate the current projection, not the row/order captured
        // when this work was scheduled. Closing or leaving quota order retires it.
        try { reproject(); }
        catch (Exception error) when (error is InvalidOperationException or COMException) { }
    }

    public void Dispose()
    {
        if (_disposed) return;
        _disposed = true;
        foreach (var row in _watched) row.PropertyChanged -= Changed;
        _watched.Clear();
    }
}
