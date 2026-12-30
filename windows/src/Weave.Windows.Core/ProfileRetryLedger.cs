namespace Weave.Windows.Core;

// Only genuine completed per-source failures are retained, for this process.
// New refresh/edit invalidates old offers; cancellation never creates a result.
// All calls are owned by the UI thread; no persistent state or network.
internal sealed class ProfileRetryLedger
{
    private readonly Dictionary<string, ProfileRetryAttempt> _failed = new(StringComparer.Ordinal);
    private object _generation = new();
    private bool _blocked;

    internal bool HasRecordedFailures => !_blocked && _failed.Count > 0;

    internal void BeginOperation() => _generation = new();

    internal void Retire(SubscriptionRecord record)
    {
        if (_failed.TryGetValue(record.Id, out var prior) && prior.Owns(record))
            _failed.Remove(record.Id);
    }

    internal void RecordReported(SubscriptionRecord attempted, SubscriptionRecord subject, ProfileRefreshResult outcome)
    {
        Retire(attempted);
        // A failure is meaningful only for the exact previously submitted
        // HTTPS object, never a post-save replacement or another draft URL.
        if (!_blocked && ReferenceEquals(attempted, subject) && ProfileRefresh.CanRefresh(subject) &&
            ProfileFailedRetry.IsRetryable(outcome))
            _failed[subject.Id] = new(subject, outcome);
    }

    internal void BlockUntilReopen()
    {
        if (_blocked) return;
        _blocked = true;
        _failed.Clear();
        BeginOperation();
    }

    private void Prune(IReadOnlyList<SubscriptionRecord> current)
    {
        if (_failed.Count == 0) return;
        var eligible = current.GroupBy(row => row.Id, StringComparer.Ordinal)
            .Where(group => group.Count() == 1)
            .ToDictionary(group => group.Key, group => group.Single(), StringComparer.Ordinal);
        foreach (var pair in _failed.ToArray())
            if (!eligible.TryGetValue(pair.Key, out var row) || !pair.Value.Owns(row) || !ProfileRefresh.CanRefresh(row))
                _failed.Remove(pair.Key);
    }

    internal ProfileFailedRetry Capture(IReadOnlyList<SubscriptionRecord> current, bool ready, bool running)
    {
        Prune(current);
        return ProfileFailedRetry.Capture(_generation, current, _failed.Values,
            ready && !_blocked && _failed.Count > 0, running);
    }

    internal SubscriptionRecord[] Resolve(ProfileFailedRetry offered, IReadOnlyList<SubscriptionRecord> current,
        bool ready, bool running)
    {
        Prune(current);
        return offered.RemainingTargets(_generation, current, _failed.Values,
            ready && !_blocked && _failed.Count > 0, running);
    }
}

// This is a LOCAL read/preflight failure, not a remote/network result. The
// caller must not use the old in-memory URL when the current vault is unknown.
internal sealed class ProfileRetrySourceUnverified : InvalidOperationException
{
    internal const string MessageKey = "无法核对当前本地订阅，或订阅已变化。本次尚未请求该订阅。请重新打开 Weave 后再试。";
    internal ProfileRetrySourceUnverified() : base(L.T(MessageKey)) { }
}
