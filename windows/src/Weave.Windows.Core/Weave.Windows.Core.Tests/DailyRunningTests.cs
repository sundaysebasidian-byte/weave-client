namespace Weave.Windows.Core.Tests;

public sealed class DailyRunningTests
{
    private sealed class Clock : TimeProvider
    {
        internal DateTimeOffset Now = new(2027, 1, 1, 8, 0, 0, TimeSpan.Zero);
        public override DateTimeOffset GetUtcNow() => Now;
        public override long GetTimestamp() => Now.Ticks;
        public override long TimestampFrequency => TimeSpan.TicksPerSecond;
    }

    [Fact]
    public void RetriesWaitLongerAndEndUntilAConnectionLasted()
    {
        var clock = new Clock();
        var retry = new ConnectionRetry(clock);
        Assert.Equal([2, 5, 15, 30, 60], Enumerable.Range(0, 5).Select(_ => (int)retry.Next()!.Value.TotalSeconds));
        Assert.Null(retry.Next());

        // Dying right after each start is still the same failure.
        retry.Connected();
        clock.Now += TimeSpan.FromMinutes(1);
        Assert.Null(retry.Next());

        retry.Connected();
        clock.Now += TimeSpan.FromMinutes(5);
        Assert.Equal(TimeSpan.FromSeconds(2), retry.Next());
        retry.Reset();
        Assert.Equal(TimeSpan.FromSeconds(2), retry.Next());
    }

    [Fact]
    public void OnlyPassingFailuresAreRetried()
    {
        Assert.True(ConnectionRetry.Helps(new IOException(), false));
        Assert.True(ConnectionRetry.Helps(new TimeoutException(), false));
        Assert.True(ConnectionRetry.Helps(new OperationCanceledException(), true));
        Assert.False(ConnectionRetry.Helps(new OperationCanceledException(), false));
        Assert.False(ConnectionRetry.Helps(new InvalidDataException(), false));
        Assert.False(ConnectionRetry.Helps(new FileNotFoundException(), false));
        Assert.False(ConnectionRetry.Helps(new InvalidOperationException(), false));
    }

    [Fact]
    public void ATimedDisconnectIsDueAfterSleepToo()
    {
        var clock = new Clock();
        var timer = new TimedDisconnect(clock);
        Assert.False(timer.Due);
        Assert.Equal(Timeout.InfiniteTimeSpan, timer.NextLook);
        timer.Set(30);
        Assert.Equal(TimeSpan.FromMinutes(1), timer.NextLook);
        clock.Now += TimeSpan.FromSeconds(29 * 60 + 45);
        Assert.False(timer.Due);
        Assert.Equal(TimeSpan.FromSeconds(15), timer.NextLook);
        clock.Now += TimeSpan.FromHours(9);
        Assert.True(timer.Due);
        timer.Clear();
        Assert.False(timer.Due);
    }

    [Fact]
    public void TheSignInEntryFollowsAnUpdateButNotAnotherCopy()
    {
        const string old = @"C:\Program Files\Weave\releases\a\Weave.Windows.exe", current = @"C:\Program Files\Weave\releases\b\Weave.Windows.exe";
        var command = SignInStart.Command(old);
        Assert.Equal($"\"{old}\" --background", command);
        Assert.Equal(old, SignInStart.Executable(command));
        Assert.Null(SignInStart.Executable("notepad.exe"));
        Assert.True(SignInStart.Outdated(command, current, _ => true));
        Assert.False(SignInStart.Outdated(SignInStart.Command(current), current.ToUpperInvariant(), _ => true));
        Assert.False(SignInStart.Outdated(command, @"D:\build\x64\Weave.Windows.exe", _ => true));
        Assert.True(SignInStart.Outdated(command, @"D:\build\x64\Weave.Windows.exe", _ => false));
        Assert.False(SignInStart.Outdated(null, current, _ => false));
        Assert.True(SignInStart.Approved(null));
        Assert.True(SignInStart.Approved([2, 0, 0, 0]));
        Assert.False(SignInStart.Approved([3, 0, 0, 0]));
    }

    private static SubscriptionRecord Record(int count, string source = "https://sub.example/a") => new()
    {
        Id = "p", Name = "p", Source = source, Payload = "",
        ProviderYaml = "proxies:\n" + string.Concat(Enumerable.Range(0, count).Select(i => $"  - {{name: n{i}, type: ss, server: a.example, port: 1, cipher: aes-128-gcm, password: x}}\n")),
        Nodes = Enumerable.Range(0, count).Select(i => new ProxyNode { Id = "id" + i, Name = "n" + i, RawName = "n" + i, Protocol = "ss" }).ToList(),
    };

    [Theory]
    [InlineData(10, 9, null, true)]
    [InlineData(10, 9, "id9", false)]
    [InlineData(10, 9, "id8", true)]
    [InlineData(10, 5, null, true)]
    [InlineData(10, 4, null, false)]
    [InlineData(10, 40, null, true)]
    [InlineData(10, 41, null, false)]
    [InlineData(4, 1, null, true)]
    public void OnlyHarmlessUpdatesApplyThemselves(int before, int after, string? exit, bool expected)
    {
        var diff = ProfileReviewDiff.Compare(ProfileReviewInput.Capture(Record(before)), ProfileReviewInput.Capture(Record(after)), default);
        Assert.Equal(expected, diff.AppliesByItself(diff.Impact([], "p", exit, null, null)));
        Assert.Equal(expected, diff.AppliesByItself(diff.Impact(exit is null ? [] :
            [new WindowsAppRoute { ProcessName = "a.exe", DisplayName = "a", Target = RouteTarget.Fixed("p", exit) }], null, null, null, null)));
    }

    [Theory]
    [InlineData("{\"schema\":1,\"hours\":6,\"unmeteredOnly\":true}", false)]
    [InlineData("{\"schema\":2,\"hours\":6,\"unmeteredOnly\":true,\"applySafe\":true}", true)]
    public void AnEarlierChoiceStillReviewsEverything(string stored, bool applySafe)
    {
        var path = Path.Combine(Path.GetTempPath(), Guid.NewGuid().ToString("N"));
        try
        {
            File.WriteAllText(path, stored);
            var store = new SubscriptionCheckSettingsStore(path, new Plain());
            Assert.Equal(new SubscriptionCheckOptions(6, true, applySafe), store.Read());
            store.Write(store.Read());
            Assert.Equal(new SubscriptionCheckOptions(6, true, applySafe), store.Read());
        }
        finally { File.Delete(path); }
    }

    private sealed class Plain : ISecretProtector
    {
        public byte[] Protect(byte[] plaintext) => plaintext.ToArray();
        public byte[] Unprotect(byte[] encrypted) => encrypted.ToArray();
    }

    [Fact]
    public void AnUpdateFromAnotherAddressIsReviewed()
    {
        var diff = ProfileReviewDiff.Compare(ProfileReviewInput.Capture(Record(3)), ProfileReviewInput.Capture(Record(3, "https://other.example/a")), default);
        Assert.False(diff.AppliesByItself(diff.Impact([], null, null, null, null)));
    }

    [Fact]
    public void AFreshCandidateIsTakenAndCanStillWaitForReview()
    {
        var record = Record(2);
        var reviews = new ScheduledSubscriptionReviews();
        reviews.Configure(new(6, true, true), [record], TimeSpan.Zero);
        var ticket = reviews.TryBegin(TimeSpan.FromHours(6), true, SubscriptionCheckNetwork.Unmetered)!;
        Assert.True(reviews.Complete(ticket, ScheduledCheckOutcome.ReviewReady, Record(3), TimeSpan.FromHours(6), DateTimeOffset.UnixEpoch));
        var prepared = reviews.TakeFresh(ticket);
        Assert.NotNull(prepared);
        Assert.Null(reviews.TakeFresh(ticket));
        Assert.True(reviews.Owns(prepared));
        reviews.KeepForReview(prepared);
        Assert.Equal(1, reviews.PendingCount);
        Assert.Same(prepared, reviews.TakeNextReview([record], TimeSpan.FromHours(7)));
    }
}
