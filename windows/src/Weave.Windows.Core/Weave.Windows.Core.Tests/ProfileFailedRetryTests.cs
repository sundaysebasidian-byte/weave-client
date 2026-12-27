namespace Weave.Windows.Core.Tests;

public sealed class ProfileFailedRetryTests
{
    private static SubscriptionRecord Record(string id, string source = "https://test.fixture.invalid/profile") =>
        new() { Id = id, Name = "Fixture " + id, Source = source, Payload = "synthetic", ProviderYaml = "synthetic" };

    private static ProfileRetryAttempt Outcome(SubscriptionRecord row, ProfileRefreshResult outcome = ProfileRefreshResult.Offline) =>
        new(row, outcome);

    [Fact]
    public void OnlyKnownRemoteFailuresAreOfferedInLibraryOrder()
    {
        var timeout = Record("timeout");
        var declined = Record("declined");
        var local = Record("local", "file:///fixture.txt");
        var invalid = Record("invalid");
        var success = Record("success");
        var offline = Record("offline");
        var unchanged = Record("unchanged");
        SubscriptionRecord[] rows = [timeout, declined, local, invalid, success, offline, unchanged];
        ProfileRetryAttempt[] receipts = [
            Outcome(offline), Outcome(success, ProfileRefreshResult.Updated), Outcome(local),
            Outcome(declined, ProfileRefreshResult.Declined), Outcome(invalid, ProfileRefreshResult.InvalidProfile),
            Outcome(timeout, ProfileRefreshResult.TimedOut), Outcome(unchanged, ProfileRefreshResult.Unchanged)];
        object epoch = new();
        var offer = ProfileFailedRetry.Capture(epoch, rows, receipts, true, false);
        Assert.Equal(3, offer.OfferedCount);
        Assert.Equal(new[] { timeout, invalid, offline }, offer.RemainingTargets(epoch, rows, receipts, true, false));
    }

    [Fact]
    public void OldOfferIntersectsLatestCompletedFailuresAndNeverAddsNewOnes()
    {
        var a = Record("a"); var b = Record("b"); var c = Record("c"); var d = Record("d");
        SubscriptionRecord[] rows = [a,b,c,d];
        object epoch = new();
        ProfileRetryAttempt[] prior = [Outcome(a), Outcome(b), Outcome(c)];
        var offer = ProfileFailedRetry.Capture(epoch, rows, prior, true, false);
        ProfileRetryAttempt[] latest = [..prior, Outcome(a, ProfileRefreshResult.Updated),
            Outcome(c, ProfileRefreshResult.Declined), Outcome(d)];
        Assert.Equal(new[] { b }, offer.RemainingTargets(epoch, rows, latest, true, false));
        Assert.Empty(offer.RemainingTargets(epoch, rows,
            [..latest, Outcome(b, ProfileRefreshResult.Unchanged)], true, false));
    }

    [Fact]
    public void RemovedReplacedSameIdAndAmbiguousRecordsCannotBeRetried()
    {
        var removed = Record("removed"); var local = Record("local"); var replaced = Record("replaced");
        var survivor = Record("survivor"); var duplicate = Record("duplicate");
        SubscriptionRecord[] original = [removed,local,replaced,survivor,duplicate];
        object epoch = new();
        var first = original.Select(record => Outcome(record)).ToArray();
        var offer = ProfileFailedRetry.Capture(epoch, original, first, true, false);
        var localReplacement = Record("local", "file:///fixture.txt");
        var remoteReplacement = Record("replaced", "https://new.fixture.invalid/profile");
        // Even the same source/ID new object cannot gain old confirmation.
        var duplicateAgain = Record("duplicate");
        var replacementOfRemoved = Record("removed");
        SubscriptionRecord[] current = [localReplacement,remoteReplacement,survivor,duplicate,duplicateAgain,replacementOfRemoved];
        ProfileRetryAttempt[] latest = [..first, Outcome(localReplacement), Outcome(remoteReplacement), Outcome(replacementOfRemoved)];
        Assert.Equal(new[] { survivor }, offer.RemainingTargets(epoch, current, latest, true, false));
    }

    [Fact]
    public void RunningUnreadOrNewGenerationBlocksOldOffersAndEmptyNeverMeansAll()
    {
        var a = Record("a"); var b = Record("b");
        SubscriptionRecord[] rows = [a,b];
        ProfileRetryAttempt[] receipts = [Outcome(a), Outcome(b)];
        object epoch = new();
        var offer = ProfileFailedRetry.Capture(epoch, rows, receipts, true, false);
        Assert.Empty(offer.RemainingTargets(new object(), rows, receipts, true, false));
        Assert.Empty(offer.RemainingTargets(epoch, rows, receipts, false, false));
        Assert.Empty(offer.RemainingTargets(epoch, rows, receipts, true, true));
        Assert.Empty(ProfileFailedRetry.Capture(epoch, rows, [], true, false).RemainingTargets(epoch, rows, receipts, true, false));
        Assert.Empty(ProfileFailedRetry.Capture(epoch, rows, receipts, false, false).RemainingTargets(epoch, rows, receipts, true, false));
        Assert.Empty(ProfileFailedRetry.Capture(epoch, rows, receipts, true, true).RemainingTargets(epoch, rows, receipts, true, false));
    }

    [Fact]
    public async Task CancellationNeverManufacturesAFailureForAnUnreportedAttempt()
    {
        var done = Record("done"); var cancelled = Record("cancelled"); var untouched = Record("untouched");
        SubscriptionRecord[] rows = [done,cancelled,untouched];
        var latest = new List<ProfileRetryAttempt>(); var attempted = new List<SubscriptionRecord>();
        using var cts = new CancellationTokenSource();
        await Assert.ThrowsAnyAsync<OperationCanceledException>(() => ProfileRefresh.RunBatchAsync(rows,
            (record,token) =>
            {
                attempted.Add(record);
                if (ReferenceEquals(record,done)) throw new HttpRequestException("fixture");
                cts.Cancel();
                token.ThrowIfCancellationRequested();
                return Task.FromResult(ProfileRefreshResult.Unchanged);
            }, (record,outcome) => latest.Add(Outcome(record,outcome)), cts.Token));
        Assert.Equal(new[] { done, cancelled }, attempted.ToArray());
        object epoch = new();
        var offer = ProfileFailedRetry.Capture(epoch, rows, latest, true, false);
        Assert.Equal(new[] { done }, offer.RemainingTargets(epoch, rows, latest, true, false));
    }

    [Fact]
    public async Task RetirePriorOutcomeBeforeAttemptWhenPostWriteCancellationPreventsReport()
    {
        var committed = Record("committed"); var unprocessed = Record("unprocessed");
        SubscriptionRecord[] rows = [committed,unprocessed];
        var latest = new List<ProfileRetryAttempt> { Outcome(committed), Outcome(unprocessed) };
        var calls = new List<SubscriptionRecord>(); using var cts = new CancellationTokenSource();
        // Demonstrates the proposed caller ownership contract: remove a prior
        // receipt before starting a refresh, and add only actual Report callbacks.
        await Assert.ThrowsAnyAsync<OperationCanceledException>(() => ProfileRefresh.RunBatchAsync(rows,
            (record,_) =>
            {
                latest.RemoveAll(receipt => receipt.Id == record.Id);
                calls.Add(record); cts.Cancel();
                return Task.FromResult(ProfileRefreshResult.Updated); // simulated successful write followed by cancellation
            }, (record,outcome) => latest.Add(Outcome(record,outcome)), cts.Token));
        Assert.Equal(new[] { committed }, calls.ToArray());
        object epoch = new();
        var offer = ProfileFailedRetry.Capture(epoch, rows, latest, true, false);
        Assert.Equal(new[] { unprocessed }, offer.RemainingTargets(epoch, rows, latest, true, false));
    }

    [Fact]
    public void InPlaceNameChangeDoesNotCopyCredentialsOrRetargetImmutableSource()
    {
        var a = Record("a");
        object epoch = new();
        ProfileRetryAttempt[] receipts = [Outcome(a)];
        var offer = ProfileFailedRetry.Capture(epoch, [a], receipts, true, false);
        a.Name = "New display label";
        Assert.Same(a, Assert.Single(offer.RemainingTargets(epoch, [a], receipts, true, false)));
        // This receipt has no record source/name or raw exception display; callers
        // obtain the current safe display label from the existing library row.
        Assert.DoesNotContain("fixture.invalid", receipts[0].ToString()!);
        Assert.DoesNotContain("New display label", receipts[0].ToString()!);
    }
}
