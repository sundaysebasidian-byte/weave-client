using System.Text;
using Weave.Windows.Core;
using Xunit;

namespace Weave.Windows.Core.Tests;

public sealed class ScheduledSubscriptionReviewTests
{
    private static readonly SubscriptionCheckOptions On = new(6, true);
    private static readonly TimeSpan Due = TimeSpan.FromHours(6);
    private static readonly DateTimeOffset Stamp = new(2026, 12, 29, 0, 0, 0, TimeSpan.Zero);
    private static SubscriptionRecord Row(string id = "a", string source = "https://example.test/profile", string payload = "old") =>
        new() { Id = id, Name = "Original", Source = source, Payload = payload, ProviderYaml = payload,
            Nodes = [new() { Id = "node", Name = "Name", RawName = "Raw", Protocol = "ss" }] };
    private static ScheduledSubscriptionReviews Begin(params SubscriptionRecord[] rows)
    {
        var state = new ScheduledSubscriptionReviews();
        state.Configure(On, rows, TimeSpan.Zero);
        return state;
    }
    private static ScheduledCheckTicket Ticket(ScheduledSubscriptionReviews state, TimeSpan? now = null) =>
        state.TryBegin(now ?? Due, true, SubscriptionCheckNetwork.Unmetered)!;

    [Fact] public void OffAndRestartWaitFullIntervalWithoutSending()
    {
        var state = new ScheduledSubscriptionReviews(); var row = Row();
        state.Synchronize([row], TimeSpan.Zero);
        Assert.Null(Ticket(state)); Assert.Equal(Timeout.InfiniteTimeSpan, state.Delay(Due));
        state.Configure(On, [row], Due);
        Assert.Equal(Due, state.Delay(Due));
        Assert.Null(Ticket(state, Due + Due - TimeSpan.FromTicks(1)));
        Assert.NotNull(Ticket(state, Due + Due));
    }

    [Fact] public void NetworkCostAndIdleAreFailClosed()
    {
        var state = Begin(Row());
        Assert.Null(state.TryBegin(Due, false, SubscriptionCheckNetwork.Unmetered));
        Assert.Null(state.TryBegin(Due, true, SubscriptionCheckNetwork.Unknown));
        Assert.Null(state.TryBegin(Due, true, SubscriptionCheckNetwork.Metered));
        state.Configure(new(6, false), [Row()], TimeSpan.Zero);
        Assert.Null(state.TryBegin(Due, true, SubscriptionCheckNetwork.Unknown));
        Assert.NotNull(state.TryBegin(Due, true, SubscriptionCheckNetwork.Metered));
    }

    [Fact] public void LocalAndAmbiguousSourcesDoNotArmTimer()
    {
        var state = Begin(Row("same"), Row("same"), Row("local", "file:///example"));
        Assert.Equal(Timeout.InfiniteTimeSpan, state.Delay(Due));
        Assert.Null(Ticket(state));
    }

    [Fact] public void ANewRemoteRecordGetsOwnFullInterval()
    {
        var row = Row(); var state = Begin();
        Assert.Equal(Timeout.InfiniteTimeSpan, state.Delay(TimeSpan.Zero));
        state.Synchronize([row], Due);
        Assert.Equal(Due, state.Delay(Due)); Assert.Null(Ticket(state));
        Assert.Same(row, Ticket(state, Due + Due).Subject.Record);
    }

    [Fact] public void OnlyOneFetchOrReviewAndNoSecondFetchForPending()
    {
        var row = Row(); var state = Begin(row);
        var request = Ticket(state); Assert.NotNull(request);
        Assert.Null(Ticket(state));
        var parsed = Row(payload: "new");
        Assert.True(state.Complete(request, ScheduledCheckOutcome.ReviewReady, parsed, Due, Stamp));
        Assert.Equal(1, state.PendingCount); Assert.Equal(Stamp, state.OldestReviewAt);
        Assert.Equal(Timeout.InfiniteTimeSpan, state.Delay(Due + Due));
        Assert.Null(Ticket(state, Due + Due));
        var review = state.TakeNextReview([row], Due)!;
        Assert.Same(parsed, review.Candidate.Record); Assert.True(state.Owns(review));
        Assert.Null(Ticket(state, Due + Due)); Assert.Null(state.TakeNextReview([row], Due));
        state.FinishReview(review); Assert.False(state.Owns(review));
        Assert.Equal(0, state.PendingCount); Assert.Null(Ticket(state));
        Assert.NotNull(Ticket(state, Due + Due)); Assert.Equal("old", row.Payload);
    }

    [Fact] public void SameIdReplacementRetiresInflightAndCachedResponse()
    {
        var old = Row(); var replacement = Row(); var state = Begin(old);
        var ticket = Ticket(state);
        state.Synchronize([replacement], Due);
        Assert.True(state.Running);
        Assert.False(state.Complete(ticket, ScheduledCheckOutcome.ReviewReady, Row(payload:"new"), Due, Stamp));
        Assert.Equal(0, state.PendingCount); Assert.Null(state.LastCheckedAt);
        var newer = Ticket(state, Due + Due); Assert.Same(replacement, newer.Subject.Record);
        Assert.True(state.Complete(newer, ScheduledCheckOutcome.ReviewReady, Row(payload:"new"), Due + Due, Stamp));
        state.Synchronize([old], Due + Due);
        Assert.Equal(0, state.PendingCount); Assert.Null(state.TakeNextReview([old], Due + Due));
    }

    [Fact] public void RenameOrCandidateMutationInvalidatesExactReview()
    {
        var row = Row(); var state = Begin(row); var request = Ticket(state);
        var parsed = Row(payload:"new");
        state.Complete(request, ScheduledCheckOutcome.ReviewReady, parsed, Due, Stamp);
        var review = state.TakeNextReview([row], Due)!;
        parsed.Nodes.Add(new() { Id="foreign", Name="Other", Protocol="vmess" });
        Assert.False(state.Owns(review)); state.FinishReview(review);
        var later = Ticket(state, Due + Due);
        state.Complete(later, ScheduledCheckOutcome.ReviewReady, Row(payload:"new"), Due + Due, Stamp);
        row.Name = "Renamed";
        state.Synchronize([row], Due + Due);
        Assert.Equal(0, state.PendingCount); Assert.Null(state.TakeNextReview([row], Due + Due));
    }

    [Fact] public void OptOutInvalidatesGenerationAndLeavesNoCachedData()
    {
        var row = Row(); var state = Begin(row);
        var ticket = Ticket(state);
        state.Configure(SubscriptionCheckOptions.Off, [row], Due);
        Assert.False(state.Complete(ticket, ScheduledCheckOutcome.ReviewReady, Row(payload:"new"), Due, Stamp));
        Assert.Equal(0, state.PendingCount); Assert.False(state.Running);
        Assert.Equal(Timeout.InfiniteTimeSpan, state.Delay(Due));
    }

    [Fact] public void CanceledOrStaleOutcomeDoesNotFabricateLastCheck()
    {
        var row = Row(); var state = Begin(row);
        Assert.True(state.Complete(Ticket(state), ScheduledCheckOutcome.Cancelled, null, Due, Stamp));
        Assert.Null(state.LastCheckedAt); Assert.Null(state.LastOutcome);
        Assert.True(state.Complete(Ticket(state, Due + Due), ScheduledCheckOutcome.Failed, null, Due + Due, Stamp));
        Assert.Equal(ScheduledCheckOutcome.Failed, state.LastOutcome);
        Assert.Equal(Stamp, state.LastCheckedAt);
        Assert.True(state.Complete(Ticket(state, Due * 3), ScheduledCheckOutcome.ReviewReady,
            Row(source:"https://different.test",payload:"new"), Due * 3, Stamp.AddHours(6)));
        Assert.Equal(Stamp, state.LastCheckedAt); Assert.Equal(0, state.PendingCount);
    }

    [Fact] public void BoundedQueuePausesAndOversizedCandidateIsNeverRetained()
    {
        var rows = Enumerable.Range(1, 7).Select(i=>Row(i.ToString())).ToArray();
        var state = Begin(rows);
        for (int i=0;i<4;i++)
        {
            var ticket=Ticket(state);
            Assert.NotNull(ticket);
            Assert.True(state.Complete(ticket,ScheduledCheckOutcome.ReviewReady, Row(payload:"new"),Due,Stamp));
        }
        Assert.Equal(4,state.PendingCount); Assert.Null(Ticket(state));
        Assert.Equal(Timeout.InfiniteTimeSpan,state.Delay(Due));
        state.FinishReview(state.TakeNextReview(rows,Due)!);
        var next=Ticket(state); Assert.NotNull(next);
        Assert.True(state.Complete(next,ScheduledCheckOutcome.ReviewReady,Row(payload:new string('x', 3*1024*1024)),Due,Stamp));
        Assert.Equal(3,state.PendingCount); Assert.Equal(ScheduledCheckOutcome.TooLarge,state.LastOutcome);
    }

    private sealed class Protector : ISecretProtector
    {
        internal bool Fail;
        public byte[] Protect(byte[] input) => Fail ? throw new IOException("test fail") : input.Select(x=>(byte)(x^0xA5)).ToArray();
        public byte[] Unprotect(byte[] input) => input.Select(x=>(byte)(x^0xA5)).ToArray();
    }

    [Fact] public void SettingsMissingIsOffAndFailedWritePreservesExistingBytes()
    {
        var dir=Path.Combine(Path.GetTempPath(),"weave-schedule-unit-"+Guid.NewGuid().ToString("N"));
        Directory.CreateDirectory(dir);
        try
        {
            var path=Path.Combine(dir,"settings.bin"); var protector=new Protector();var store=new SubscriptionCheckSettingsStore(path,protector);
            Assert.Equal(SubscriptionCheckOptions.Off,store.Read()); Assert.False(File.Exists(path));
            store.Write(On); var old=File.ReadAllBytes(path); Assert.Equal(On,store.Read());
            Assert.False(Encoding.UTF8.GetString(old).Contains("unmeteredOnly",StringComparison.Ordinal));
            protector.Fail=true; Assert.Throws<IOException>(()=>store.Write(new(24,false)));
            Assert.True(old.SequenceEqual(File.ReadAllBytes(path))); Assert.Equal(On,store.Read());
        }
        finally {Directory.Delete(dir,true);}
    }

    [Fact] public void SettingsRejectUnknownDuplicateSchemaIncorrectTypesAndIntervals()
    {
        var dir=Path.Combine(Path.GetTempPath(),"weave-schedule-unit-"+Guid.NewGuid().ToString("N"));
        Directory.CreateDirectory(dir);
        try
        {
            var path=Path.Combine(dir,"settings.bin");var protector=new Protector();var store=new SubscriptionCheckSettingsStore(path,protector);
            foreach (var raw in new[]{"{\"schema\":2,\"hours\":6,\"unmeteredOnly\":true}",
                "{\"schema\":1,\"hours\":7,\"unmeteredOnly\":true}",
                "{\"schema\":1,\"hours\":6,\"hours\":6}",
                "{\"schema\":1,\"hours\":6,\"unmeteredOnly\":\"true\"}",
                "{\"schema\":1,\"hours\":6,\"unmeteredOnly\":true,\"extra\":1}"})
            {
                File.WriteAllBytes(path,protector.Protect(Encoding.UTF8.GetBytes(raw)));
                Assert.Throws<InvalidDataException>(()=>store.Read());
            }
            Assert.Throws<ArgumentOutOfRangeException>(()=>store.Write(new(1,true)));
        }
        finally {Directory.Delete(dir,true);}
    }
}
