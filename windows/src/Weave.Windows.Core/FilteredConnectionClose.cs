namespace Weave.Windows.Core;

// The inspector lists a bounded snapshot, not every controller connection.
// This intent owns only the exact displayed subset, never a global close.
internal sealed class FilteredConnectionClose
{
    internal const int Limit = 8;
    private readonly ConnectionSnapshot _snapshot;
    private readonly string _term;
    private readonly LiveConnectionProtocol _protocol;
    private readonly Guid[] _ids;
    private FilteredConnectionClose(ConnectionSnapshot snapshot, string term, LiveConnectionProtocol protocol, Guid[] ids)
    {
        _snapshot = snapshot; _term = term; _protocol = protocol; _ids = ids;
    }
    internal int Count => _ids.Length;
    internal static bool HasFilter(string query, LiveConnectionProtocol protocol) =>
        Enum.IsDefined(protocol) && (query.Trim().Length != 0 || protocol != LiveConnectionProtocol.All);

    internal static FilteredConnectionClose? TryCreate(ConnectionSnapshot snapshot, string query,
        LiveConnectionProtocol protocol, IReadOnlyList<Guid> visible)
    {
        var term = query.Trim();
        if (!HasFilter(term, protocol) || visible.Count is < 1 or > Limit ||
            snapshot.Rows.Length > MihomoController.ConnectionRows || snapshot.Total < snapshot.Rows.Length)
            return null;
        var ids = visible.ToArray();
        if (ids.Contains(Guid.Empty) || ids.Distinct().Count() != ids.Length ||
            snapshot.Rows.Select(row => row.Id).Distinct().Count() != snapshot.Rows.Length)
            return null;
        var matches = snapshot.Rows.Where(row => row.MatchesInspectorFilter(term) && row.MatchesInspectorProtocol(protocol))
            .Select(row => row.Id).ToHashSet();
        if (!matches.SetEquals(ids)) return null;
        return new(snapshot, term, protocol, ids);
    }

    internal bool Matches(ConnectionSnapshot snapshot, string query, LiveConnectionProtocol protocol,
        IReadOnlyList<Guid> visible) =>
        ReferenceEquals(_snapshot, snapshot) && string.Equals(_term, query.Trim(), StringComparison.Ordinal) &&
        _protocol == protocol && _ids.SequenceEqual(visible) &&
        TryCreate(snapshot, query, protocol, visible) is not null;

    internal readonly record struct Receipt(int Acknowledged, int Requested)
    {
        internal bool Complete => Acknowledged == Requested;
    }
    // Each dispatch still passes the model's exact owner/revision guard and
    // controller's listed-ID authorization. A missing connection is already
    // absent, so count acknowledged requests, not observed closed sockets.
    internal async Task<Receipt> RunAsync(Func<bool> hasOwner, Func<Guid, CancellationToken, Task> close,
        CancellationToken token)
    {
        using var deadline = CancellationTokenSource.CreateLinkedTokenSource(token);
        deadline.CancelAfter(TimeSpan.FromSeconds(12));
        var count = 0;
        try
        {
            foreach (var id in _ids)
            {
                if (deadline.IsCancellationRequested || !hasOwner()) break;
                deadline.Token.ThrowIfCancellationRequested();
                await close(id, deadline.Token);
                count++;
            }
        }
        catch (Exception error) when (error is IOException or InvalidDataException or InvalidOperationException or HttpRequestException or
            OperationCanceledException or System.Text.Json.JsonException or System.Runtime.InteropServices.COMException)
        { /* Never retry or dispatch the rest after an unacknowledged action. */ }
        return new(count, Count);
    }
}
