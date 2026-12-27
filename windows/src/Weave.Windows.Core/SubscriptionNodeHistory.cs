using System.Runtime.CompilerServices;

namespace Weave.Windows.Core;

// Node IDs are stable inside a subscription, not across providers. Keep the
// exact published catalog revision as the identity. A replacement may contain
// unchanged names/IDs but different servers; it starts with unknown history.
internal sealed class SubscriptionNodeHistory(int capacity = 12)
{
    private readonly ConditionalWeakTable<SubscriptionRecord, NodeHistory> _history = new();
    internal NodeHistory For(SubscriptionRecord record) =>
        _history.GetValue(record, _ => new NodeHistory(capacity));

    internal void Forget(SubscriptionRecord record) => _history.Remove(record);
}

// Connect and Stop publish/retire under the existing connection gate. Readers
// never consult the mutable UI collection and an equal-value old endpoint is
// not the current one. No configuration or controller/wire changes.
internal sealed class NodeProbeSession
{
    private sealed record Snapshot(ConnectionEndpoint Endpoint, HashSet<SubscriptionRecord> Profiles);
    private Snapshot? _snapshot;

    internal void Publish(ConnectionEndpoint endpoint, IEnumerable<SubscriptionRecord> supplied)
    {
        var profiles = new HashSet<SubscriptionRecord>(ReferenceEqualityComparer.Instance);
        foreach (var group in supplied.GroupBy(profile => profile.Id, StringComparer.Ordinal))
        {
            if (group.Count() != 1) continue;
            var record = group.Single();
            if (record.Id.Length > 0 && record.Nodes.Count > 0 &&
                endpoint.ProviderNodeCounts.TryGetValue("provider-" + record.Id, out int count) &&
                count == record.Nodes.Count)
                profiles.Add(record);
        }
        Volatile.Write(ref _snapshot, new Snapshot(endpoint, profiles));
    }

    internal void Retire() => Volatile.Write(ref _snapshot, null);

    internal bool Includes(ConnectionEndpoint expected, SubscriptionRecord record)
    {
        var snapshot = Volatile.Read(ref _snapshot);
        return snapshot is not null && ReferenceEquals(expected, snapshot.Endpoint) &&
            snapshot.Profiles.Contains(record) && ReferenceEquals(snapshot, Volatile.Read(ref _snapshot));
    }

    // The UI captures one network revision for the whole run. Even when the
    // endpoint instance is unchanged and its UI notification has not run, no
    // new read may start with that old revision or publish an old result.
    internal Task<int?> ReadForRevisionAsync(ConnectionEndpoint expected, SubscriptionRecord record, long expectedRevision,
        Func<long> revision, Func<bool> live, Func<CancellationToken, Task<int?>> read, CancellationToken token) =>
        ReadAsync(expected, record, () => revision() == expectedRevision && live() && revision() == expectedRevision, read, token);

    // Check twice around the existing probe. Never send for an unbound profile;
    // never return late evidence from a retired/replaced endpoint. The caller
    // separately binds the live UI record and network revision at publication.
    internal async Task<int?> ReadAsync(ConnectionEndpoint expected, SubscriptionRecord record,
        Func<bool> live, Func<CancellationToken, Task<int?>> read, CancellationToken token)
    {
        token.ThrowIfCancellationRequested();
        var snapshot = Volatile.Read(ref _snapshot);
        bool current() => snapshot is not null && ReferenceEquals(expected, snapshot.Endpoint) &&
            snapshot.Profiles.Contains(record) && live() && ReferenceEquals(snapshot, Volatile.Read(ref _snapshot));
        if (!current()) throw new IOException(L.T("当前连接已失效，请重新连接"));
        var result = await read(token).ConfigureAwait(false);
        token.ThrowIfCancellationRequested();
        if (!current()) throw new IOException(L.T("当前连接已失效，请重新连接"));
        return result;
    }
}
