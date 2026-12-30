using static Weave.Windows.Core.WindowsNetworkScenePolicy;

namespace Weave.Windows.Core.Tests;

public sealed class WindowsNetworkScenePreviewTests
{
    private static readonly TimeSpan TestLimit = TimeSpan.FromSeconds(5);
    private static ConnectionEndpoint Endpoint() => new(1234, false, new Dictionary<string, int>());
    private static long? Wifi(Connection.Intake intake, CancellationToken ct) =>
        intake.Sample(() => new(Transport.Wifi, true, WifiTrust.NoTrustedMatch), ct);

    [Fact]
    public async Task ReturnsOnlyKnownLocalProposalAndInvalidatesOlderNetworkRevision()
    {
        var manager = new WindowsNetworkScenePreview();
        var endpoint = Endpoint();
        var backend = new object();
        var baseline = new WindowsNetworkOptions { DnsProfile = DnsProfile.Privacy, ChinaDirect = true };
        manager.Commit(endpoint, backend, baseline);
        var read = Assert.IsType<WindowsNetworkScenePreview.Read>(manager.StartRead(endpoint, backend, 2,
            DnsProfile.AdBlock, false, Wifi, default));
        var advice = Assert.IsType<WindowsNetworkScenePreview.Advice>(await read.Completion.WaitAsync(TestLimit));
        Assert.Equal(WindowsNetworkScenePreview.Category.MeteredWifi, advice.Network);
        Assert.Equal(new Applied(DnsProfile.Privacy, true), advice.Current);
        Assert.Equal(new Applied(DnsProfile.AdBlock, false), advice.Suggested);
        Assert.Equal(DnsProfile.Privacy, baseline.DnsProfile);
        Assert.True(baseline.ChinaDirect);
        Assert.False(manager.IsCurrent(read.Request, endpoint, backend, 3));
        manager.InvalidateOlderThan(3);
        Assert.True(read.Request.Lifetime.IsCancellationRequested);
        Assert.Null(manager.StartRead(endpoint, backend, 2, null, null, Wifi, default));
        Assert.Null(manager.StartRead(Endpoint(), backend, 3, null, null, Wifi, default));
    }

    [Fact]
    public async Task StopFencesPausedGetterAndDoesNotWaitForNativeReadOrUiCallback()
    {
        var manager = new WindowsNetworkScenePreview();
        var old = Endpoint(); var oldBackend = new object();
        manager.Commit(old, oldBackend, new WindowsNetworkOptions());
        using var release = new ManualResetEventSlim();
        using var releaseCallback = new ManualResetEventSlim();
        var started = new TaskCompletionSource<bool>(TaskCreationOptions.RunContinuationsAsynchronously);
        int getters = 0;
        // Same public sample boundary and ordering as WindowsNetworkSceneProfileReader.ReadFacts;
        // no OS call. Existing linked Windows reader probe separately compiles that reader.
        long? Blocked(Connection.Intake intake, CancellationToken rawOwner) => intake.Sample(() =>
        {
            Interlocked.Increment(ref getters);
            started.TrySetResult(true);
            if (!release.Wait(TestLimit)) throw new TimeoutException("Fixture did not release the synthetic getter.");
            if (intake.Owner.Lifetime.IsCancellationRequested || rawOwner.IsCancellationRequested) return default;
            Interlocked.Increment(ref getters);
            return new(Transport.Wifi, true, WifiTrust.NoTrustedMatch);
        }, rawOwner);
        var reading = Assert.IsType<WindowsNetworkScenePreview.Read>(manager.StartRead(old, oldBackend, 1,
            DnsProfile.AdBlock, null, Blocked, default));
        using var blockedCallback = reading.Request.Lifetime.Register(() => releaseCallback.Wait(TestLimit));
        WindowsNetworkScenePreview.Read fresh;
        var next = Endpoint(); var nextBackend = new object();
        try
        {
            await started.Task.WaitAsync(TestLimit);
            await Task.Run(() => manager.Retire(oldBackend)).WaitAsync(TestLimit);
            Assert.True(reading.Request.Lifetime.IsCancellationRequested);
            Assert.False(reading.Completion.IsCompleted);
            Assert.False(manager.IsCurrent(reading.Request, old, oldBackend, 1));
            manager.Commit(next, nextBackend, new WindowsNetworkOptions());
            Assert.Null(manager.StartRead(next, nextBackend, 2, null, null, Wifi, default));
            release.Set();
            // The raw retirement fence must stop the second getter even if callbacks
            // are still awaiting release and the linked token hasn't been delivered.
            Assert.Null(await reading.Completion.WaitAsync(TestLimit));
            Assert.Equal(1, Volatile.Read(ref getters));
            fresh = Assert.IsType<WindowsNetworkScenePreview.Read>(manager.StartRead(next, nextBackend, 2,
                null, null, Wifi, default));
        }
        finally { release.Set(); releaseCallback.Set(); }
        manager.Retire(oldBackend);
        Assert.NotNull(await fresh.Completion.WaitAsync(TestLimit));
        Assert.True(manager.IsCurrent(fresh.Request, next, nextBackend, 2));
    }

    [Fact]
    public async Task ViewTimeoutAndCancelDetachWithoutAdmittingAnotherReader()
    {
        var manager = new WindowsNetworkScenePreview();
        var endpoint = Endpoint(); var backend = new object();
        manager.Commit(endpoint, backend, new WindowsNetworkOptions());
        using var view = new CancellationTokenSource();
        using var release = new ManualResetEventSlim();
        var started = new TaskCompletionSource<bool>(TaskCreationOptions.RunContinuationsAsynchronously);
        int getters = 0;
        long? Blocked(Connection.Intake intake, CancellationToken rawOwner) => intake.Sample(() =>
        {
            Interlocked.Increment(ref getters);
            started.TrySetResult(true);
            if (!release.Wait(TestLimit)) throw new TimeoutException("Fixture did not release the synthetic getter.");
            if (intake.Owner.Lifetime.IsCancellationRequested || rawOwner.IsCancellationRequested) return default;
            Interlocked.Increment(ref getters);
            return new(Transport.Wifi, true, WifiTrust.NoTrustedMatch);
        }, rawOwner);
        var read = Assert.IsType<WindowsNetworkScenePreview.Read>(manager.StartRead(endpoint, backend, 1,
            null, null, Blocked, view.Token));
        try
        {
            await started.Task.WaitAsync(TestLimit);
            await Assert.ThrowsAsync<TimeoutException>(async () => { await read.Completion.WaitAsync(TimeSpan.Zero); });
            using var wait = CancellationTokenSource.CreateLinkedTokenSource(view.Token, read.Request.Lifetime);
            var detached = read.Completion.WaitAsync(TestLimit, wait.Token);
            view.Cancel();
            await Assert.ThrowsAnyAsync<OperationCanceledException>(async () => { await detached; });
            Assert.False(manager.IsCurrent(read.Request, endpoint, backend, 1));
            Assert.False(read.Completion.IsCompleted);
            Assert.Null(manager.StartRead(endpoint, backend, 1, null, null, Wifi, default));
        }
        finally { release.Set(); }
        Assert.Null(await read.Completion.WaitAsync(TestLimit));
        Assert.Equal(1, Volatile.Read(ref getters));
        var retry = Assert.IsType<WindowsNetworkScenePreview.Read>(manager.StartRead(endpoint, backend, 1,
            null, null, Wifi, default));
        Assert.NotNull(await retry.Completion.WaitAsync(TestLimit));
    }

    [Fact]
    public async Task UnsupportedTrustedOrCancelledResultIsNotAdviceAndDirectOverrideIsRuleOnly()
    {
        var manager = new WindowsNetworkScenePreview();
        var endpoint = Endpoint(); var backend = new object();
        manager.Commit(endpoint, backend, new WindowsNetworkOptions { RoutingMode = RoutingMode.Global, ChinaDirect = true });
        var unknown = Assert.IsType<WindowsNetworkScenePreview.Read>(manager.StartRead(endpoint, backend, 3, DnsProfile.AdBlock,
            false, (i, ct) => i.Sample(() => default, ct), default));
        Assert.Null(await unknown.Completion.WaitAsync(TestLimit));
        var trusted = Assert.IsType<WindowsNetworkScenePreview.Read>(manager.StartRead(endpoint, backend, 3, DnsProfile.AdBlock,
            false, (i, ct) => i.Sample(() => new(Transport.Wifi, false, WifiTrust.VerifiedSameWifi), ct), default));
        Assert.Null(await trusted.Completion.WaitAsync(TestLimit));
        using var cancel = new CancellationTokenSource();
        cancel.Cancel();
        Assert.Null(manager.StartRead(endpoint, backend, 3, DnsProfile.AdBlock, false,
            (_, _) => throw new InvalidDataException(), cancel.Token));
        var read = Assert.IsType<WindowsNetworkScenePreview.Read>(manager.StartRead(endpoint, backend, 3, null, false, Wifi, default));
        var valid = Assert.IsType<WindowsNetworkScenePreview.Advice>(await read.Completion.WaitAsync(TestLimit));
        Assert.False(valid.RuleMode);
        Assert.True(valid.Suggested.ChinaDirect);
        Assert.Equal(valid.Current, valid.Suggested);
        manager.InvalidateOlderThan(2);
        Assert.True(manager.IsCurrent(read.Request, endpoint, backend, 3)); // An older queued notification cannot clear a newer result.
    }
}
