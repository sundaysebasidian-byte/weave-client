namespace Weave.Windows.Core;

public enum ProfileRefreshResult { Updated, Unchanged, Declined, LocalFile, Offline, TimedOut, InvalidProfile, RemoteHttpFailure }

public static class ProfileRefresh
{
    // Compare the normalized payload, not just node labels: a changed server address or
    // credential must still pass through review even when the visible names do not change.
    public static bool SameContents(SubscriptionRecord previous, SubscriptionRecord next) =>
        previous.Name == next.Name && previous.Source == next.Source && previous.ProviderYaml == next.ProviderYaml &&
        previous.Payload == next.Payload && SameOptions(previous, next) && previous.Nodes.Select(n => (n.Id, n.Name, n.RawName, n.Protocol, n.Index))
            .SequenceEqual(next.Nodes.Select(n => (n.Id,n.Name,n.RawName,n.Protocol,n.Index)));

    internal static bool SameOptions(SubscriptionRecord left, SubscriptionRecord right) =>
        (left.Options ?? new()) == (right.Options ?? new());

    // UI awaits each user's review in turn. A bad remote source does not cancel the
    // remaining selection; local writes, user cancellation and unexpected errors still stop.
    public static bool CanRefresh(SubscriptionRecord record) => record.Source.StartsWith("https://", StringComparison.OrdinalIgnoreCase);

    public static async Task RunBatchAsync(IReadOnlyList<SubscriptionRecord> selected,
        Func<SubscriptionRecord, CancellationToken, Task<ProfileRefreshResult>> refresh,
        Action<SubscriptionRecord, ProfileRefreshResult> report, CancellationToken token)
    {
        foreach (var record in selected)
        {
            token.ThrowIfCancellationRequested();
            ProfileRefreshResult result;
            if (!CanRefresh(record))
                result = ProfileRefreshResult.LocalFile;
            else
            {
                try { result = await refresh(record, token); }
                catch (OperationCanceledException) when (!token.IsCancellationRequested) { result = ProfileRefreshResult.TimedOut; }
                catch (SubscriptionHttpFailureException) { result = ProfileRefreshResult.RemoteHttpFailure; }
                catch (HttpRequestException) { result = ProfileRefreshResult.Offline; }
                catch (InvalidDataException) { result = ProfileRefreshResult.InvalidProfile; }
            }
            token.ThrowIfCancellationRequested();
            report(record, result);
        }
    }
}
