namespace Weave.Windows.Core;

// Ephemeral outcome for a completed report only. No URL, provider contents,
// exception text, persistent serialization or display copy in this receipt.
internal sealed class ProfileRetryAttempt
{
    private readonly WeakReference<SubscriptionRecord> _record;
    internal string Id { get; }
    internal ProfileRefreshResult Outcome { get; }

    internal ProfileRetryAttempt(SubscriptionRecord record, ProfileRefreshResult outcome)
    {
        Id = record.Id;
        Outcome = outcome;
        _record = new(record);
    }

    internal bool Owns(SubscriptionRecord current) =>
        _record.TryGetTarget(out var original) && ReferenceEquals(original, current) &&
        string.Equals(Id, current.Id, StringComparison.Ordinal);
}

// Capture the exact offered rows when the failure notice is rendered, not on
// click. The UI owner must replace its opaque generation at each new operation.
// A delayed callback cannot gain newer failures or a replacement source with the
// same ID. Weak references do not keep a removed credential-bearing record alive.
internal sealed class ProfileFailedRetry
{
    private readonly object _generation;
    private readonly Dictionary<string, WeakReference<SubscriptionRecord>> _offered;

    private ProfileFailedRetry(object generation, SubscriptionRecord[] eligible)
    {
        _generation = generation;
        _offered = eligible.ToDictionary(record => record.Id,
            record => new WeakReference<SubscriptionRecord>(record), StringComparer.Ordinal);
    }

    internal int OfferedCount => _offered.Count;

    internal static ProfileFailedRetry Capture(object generation,
        IReadOnlyList<SubscriptionRecord> current,
        IEnumerable<ProfileRetryAttempt> completed,
        bool libraryReady, bool running)
    {
        ArgumentNullException.ThrowIfNull(generation);
        SubscriptionRecord[] offered = libraryReady && !running ? Select(current, completed, null) : [];
        return new(generation, offered);
    }

    internal SubscriptionRecord[] RemainingTargets(object currentGeneration,
        IReadOnlyList<SubscriptionRecord> current,
        IEnumerable<ProfileRetryAttempt> latestCompleted,
        bool libraryReady, bool running)
    {
        if (!libraryReady || running || _offered.Count == 0 ||
            !ReferenceEquals(currentGeneration, _generation)) return [];
        return Select(current, latestCompleted, _offered);
    }

    private static SubscriptionRecord[] Select(IReadOnlyList<SubscriptionRecord> current,
        IEnumerable<ProfileRetryAttempt> latestCompleted,
        Dictionary<string, WeakReference<SubscriptionRecord>>? originallyOffered)
    {
        var latest = new Dictionary<string, ProfileRetryAttempt>(StringComparer.Ordinal);
        foreach (var attempt in latestCompleted) latest[attempt.Id] = attempt;
        // Vaults reject duplicate IDs. Refuse ambiguous IDs rather than deciding
        // which duplicate receives a network fetch if a non-vault caller supplies them.
        var duplicates = current.GroupBy(record => record.Id, StringComparer.Ordinal)
            .Where(group => group.Skip(1).Any()).Select(group => group.Key)
            .ToHashSet(StringComparer.Ordinal);
        var result = new List<SubscriptionRecord>();
        foreach (var record in current)
        {
            if (duplicates.Contains(record.Id) || !ProfileRefresh.CanRefresh(record) ||
                !latest.TryGetValue(record.Id, out var receipt) || !receipt.Owns(record) ||
                !IsRetryable(receipt.Outcome)) continue;
            if (originallyOffered is not null &&
                (!originallyOffered.TryGetValue(record.Id, out var offered) ||
                 !offered.TryGetTarget(out var original) || !ReferenceEquals(original, record))) continue;
            result.Add(record);
        }
        return result.ToArray();
    }

    internal static bool IsRetryable(ProfileRefreshResult outcome) =>
        outcome is ProfileRefreshResult.Offline or ProfileRefreshResult.TimedOut or ProfileRefreshResult.InvalidProfile or ProfileRefreshResult.RemoteHttpFailure;
}
