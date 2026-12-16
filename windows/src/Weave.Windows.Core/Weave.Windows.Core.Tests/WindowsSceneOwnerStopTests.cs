using static Weave.Windows.Core.WindowsNetworkScenePolicy;
using static Weave.Windows.Core.WindowsSceneOwnerStop;

namespace Weave.Windows.Core.Tests;

public sealed class WindowsSceneOwnerStopTests
{
    private static readonly TimeSpan Deadline = TimeSpan.FromSeconds(5);
    private static readonly Evidence Clean = new(Child.ConfirmedTerminated, Runtime.VerifiedReleased,
        Backend.VerifiedReleased, Proxy.VerifiedRestored);

    // Intentionally use the same numeric generation for each lease; owner identity
    // must come from the actual committed capability and not that sequence alone.
    private static Connection Owner(CancellationToken lifetime) =>
        Connection.Intake.CaptureCommitted(8, lifetime, new WindowsNetworkOptions(), []).Owner;

    [Fact]
    public async Task StopRegistersBeforeCallbacksAndRunsOneOwnedConfirmationThroughSameGate()
    {
        using var gate = new SemaphoreSlim(1);
        using var lifetime = new CancellationTokenSource();
        using var staleLifetime = new CancellationTokenSource();
        using var waiter = new CancellationTokenSource();
        var owner = Owner(lifetime.Token);
        var stale = Owner(staleLifetime.Token);
        await gate.WaitAsync();
        bool held = true;
        var calls = 0;
        var entered = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        var complete = new TaskCompletionSource<Evidence>(TaskCreationOptions.RunContinuationsAsynchronously);
        WindowsSceneOwnerStop? stop = null;
        stop = new(owner, gate, async inspectedOwner =>
        {
            Assert.Same(owner, inspectedOwner);
            Interlocked.Increment(ref calls);
            Assert.True(lifetime.IsCancellationRequested);
            Assert.Equal(Phase.RetiredPending, stop!.State);
            entered.TrySetResult();
            return await complete.Task.WaitAsync(Deadline);
        });
        Phase phaseAtCallback = Phase.Active;
        using var registration = lifetime.Token.Register(() => phaseAtCallback = stop!.State);
        try
        {
            Assert.Null(stop.ConfirmAfterRevocationAsync(owner));
            Assert.False(stop.RegisterStop(stale));
            Assert.True(stop.RegisterStop(owner));
            Assert.False(stop.HasVerifiedCleanupFor(owner));
            Assert.Null(stop.ConfirmAfterRevocationAsync(owner));
            lifetime.Cancel();
            Assert.Equal(Phase.RetiredPending, phaseAtCallback);
            var first = Assert.IsAssignableFrom<Task<Receipt>>(stop.ConfirmAfterRevocationAsync(owner));
            Assert.Same(first, stop.ConfirmAfterRevocationAsync(owner));
            Assert.Null(stop.ConfirmAfterRevocationAsync(stale));
            Assert.Equal(0, calls);
            var canceledWait = first.WaitAsync(waiter.Token);
            waiter.Cancel();
            await Assert.ThrowsAnyAsync<OperationCanceledException>(async () => { await canceledWait; });
            Assert.False(first.IsCompleted);
            gate.Release();
            held = false;
            await entered.Task.WaitAsync(Deadline);
            Assert.False(stop.HasVerifiedCleanupFor(owner));
            complete.TrySetResult(Clean);
            var receipt = await first.WaitAsync(Deadline);
            Assert.Equal(new Receipt(Phase.VerifiedClean, Clean, false), receipt);
            Assert.True(stop.HasVerifiedCleanupFor(owner));
            Assert.False(stop.HasVerifiedCleanupFor(stale));
            Assert.Same(first, stop.ConfirmAfterRevocationAsync(owner));
            Assert.Equal(1, calls);
        }
        finally
        {
            complete.TrySetResult(default);
            if (held) gate.Release();
            if (stop.ConfirmAfterRevocationAsync(owner) is { } outstanding) await outstanding.WaitAsync(Deadline);
        }
    }

    [Fact]
    public async Task FreeGateBlockingObserverDoesNotDelayCallerOrInheritAmbientContext()
    {
        using var freeGate = new SemaphoreSlim(1);
        using var lifetime = new CancellationTokenSource();
        using var waiter = new CancellationTokenSource();
        using var entered = new ManualResetEventSlim();
        using var release = new ManualResetEventSlim();
        var owner = Owner(lifetime.Token);
        var ambient = new AsyncLocal<string?>();
        int callerThread = 0, observerThread = 0, calls = 0;
        string? captured = null;
        var stop = new WindowsSceneOwnerStop(owner, freeGate, _ =>
        {
            Interlocked.Increment(ref calls);
            observerThread = Environment.CurrentManagedThreadId;
            captured = ambient.Value;
            entered.Set();
            Assert.True(release.Wait(Deadline)); // deliberately blocks before returning any ValueTask
            return ValueTask.FromResult(Clean);
        });
        Assert.True(stop.RegisterStop(owner));
        lifetime.Cancel();
        var caller = Task.Factory.StartNew(() =>
        {
            callerThread = Environment.CurrentManagedThreadId;
            ambient.Value = "fixture caller only";
            return Assert.IsAssignableFrom<Task<Receipt>>(stop.ConfirmAfterRevocationAsync(owner));
        }, CancellationToken.None, TaskCreationOptions.LongRunning, TaskScheduler.Default);
        try
        {
            Assert.True(entered.Wait(Deadline));
            Assert.NotEqual(callerThread, observerThread); // deterministic red on inline invocation
            Assert.Null(captured);
            var work = await caller.WaitAsync(Deadline);
            Assert.False(work.IsCompleted);
            Assert.Same(work, stop.ConfirmAfterRevocationAsync(owner));
            var detachedWait = work.WaitAsync(waiter.Token);
            waiter.Cancel();
            await Assert.ThrowsAnyAsync<OperationCanceledException>(async () => { await detachedWait; });
            Assert.Equal(Phase.RetiredPending, stop.State);
            release.Set();
            Assert.Equal(Phase.VerifiedClean, (await work.WaitAsync(Deadline)).Disposition);
            Assert.Equal(1, calls);
        }
        finally
        {
            release.Set();
            var work = await caller.WaitAsync(Deadline);
            await work.WaitAsync(Deadline);
        }
    }

    [Theory]
    [InlineData(false)]
    [InlineData(true)]
    public async Task RetainedAndEarlyCallbacksCannotOutrunRejectedQueueOutcome(bool throws)
    {
        using var gate = new SemaphoreSlim(1);
        using var lifetime = new CancellationTokenSource();
        var owner = Owner(lifetime.Token);
        Func<Task>? retained = null;
        Task? early = null;
        int reads = 0;
        var stop = new WindowsSceneOwnerStop(owner, gate, _ =>
        {
            ++reads;
            return ValueTask.FromResult(Clean);
        }, proposed =>
        {
            retained = proposed;
            early = proposed(); // early invocation, still before a positive admission result
            Assert.Equal(0, reads);
            if (throws) throw new IOException();
            return false;
        });
        Assert.True(stop.RegisterStop(owner));
        lifetime.Cancel();
        var task = Assert.IsAssignableFrom<Task<Receipt>>(stop.ConfirmAfterRevocationAsync(owner));
        var receipt = await task.WaitAsync(Deadline);
        Assert.Equal(new Receipt(Phase.RetiredPending, default, true), receipt);
        Assert.NotNull(retained);
        Assert.NotNull(early);
        // Await both completions; a postponed bad callback cannot escape the assertion.
        await retained!().WaitAsync(Deadline);
        await early!.WaitAsync(Deadline);
        Assert.Equal(0, Volatile.Read(ref reads));
        Assert.False(stop.HasVerifiedCleanupFor(owner));
        Assert.Equal(Phase.RetiredPending, stop.State);
        Assert.Same(task, stop.ConfirmAfterRevocationAsync(owner));
        Assert.Equal(receipt, await task);
    }

    [Fact]
    public async Task EarlyAndDuplicateCallbacksCanOnlyAssessAfterPositiveQueueOutcomeOnce()
    {
        using var gate = new SemaphoreSlim(1);
        using var lifetime = new CancellationTokenSource();
        var owner = Owner(lifetime.Token);
        int reads = 0;
        var attempts = new List<Task>();
        var stop = new WindowsSceneOwnerStop(owner, gate, _ =>
        {
            Interlocked.Increment(ref reads);
            return ValueTask.FromResult(Clean);
        }, proposed =>
        {
            attempts.Add(proposed());
            attempts.Add(proposed());
            Assert.Equal(0, Volatile.Read(ref reads));
            return true;
        });
        Assert.True(stop.RegisterStop(owner));
        lifetime.Cancel();
        var result = await Assert.IsAssignableFrom<Task<Receipt>>(stop.ConfirmAfterRevocationAsync(owner)).WaitAsync(Deadline);
        Assert.Equal(new Receipt(Phase.VerifiedClean, Clean, false), result);
        await Task.WhenAll(attempts).WaitAsync(Deadline);
        Assert.Equal(1, Volatile.Read(ref reads));
    }

    [Fact]
    public async Task UnknownAckRetainedProxyFailureAndInvalidEvidenceNeverProveCleanup()
    {
        Evidence ackOnly = new(Child.BrokerStopAcknowledged, Runtime.Unknown, Backend.Unknown, Proxy.Unknown);
        Evidence[] incomplete =
        [
            default, // no client, EOF, local timeout, or unconfirmed native state
            ackOnly,
            Clean with { Termination = Child.Unknown },
            Clean with { Termination = (Child)90 },
            Clean with { OwnedFiles = Runtime.Retained },
            Clean with { OwnedFiles = (Runtime)90 },
            Clean with { Lease = Backend.StillOwned },
            Clean with { Lease = (Backend)90 },
            Clean with { Settings = Proxy.RestoreFailed },
            Clean with { Settings = (Proxy)90 },
        ];
        foreach (var evidence in incomplete)
        {
            using var gate = new SemaphoreSlim(1);
            using var lifetime = new CancellationTokenSource();
            var owner = Owner(lifetime.Token);
            var stop = new WindowsSceneOwnerStop(owner, gate, _ => ValueTask.FromResult(evidence));
            Assert.True(stop.RegisterStop(owner));
            lifetime.Cancel();
            var receipt = await Assert.IsAssignableFrom<Task<Receipt>>(stop.ConfirmAfterRevocationAsync(owner));
            Assert.Equal(new Receipt(Phase.RetiredPending, evidence, false), receipt);
            Assert.False(stop.HasVerifiedCleanupFor(owner));
        }
    }

    [Fact]
    public async Task BrokerAcknowledgementCanProveChildButOnlyAllOtherEvidenceProvesClean()
    {
        using var gate = new SemaphoreSlim(1);
        using var lifetime = new CancellationTokenSource();
        var owner = Owner(lifetime.Token);
        var evidence = new Evidence(Child.BrokerStopAcknowledged, Runtime.VerifiedNoReservation,
            Backend.VerifiedReleased, Proxy.VerifiedNotOwned);
        var stop = new WindowsSceneOwnerStop(owner, gate, _ => ValueTask.FromResult(evidence));
        Assert.True(stop.RegisterStop(owner));
        lifetime.Cancel();
        Assert.Equal(Phase.VerifiedClean,
            (await Assert.IsAssignableFrom<Task<Receipt>>(stop.ConfirmAfterRevocationAsync(owner))).Disposition);
    }

    [Fact]
    public void AlreadyRevokedWithoutPriorStopFenceIsPermanentlyPendingAndUnobserved()
    {
        using var gate = new SemaphoreSlim(1);
        using var lifetime = new CancellationTokenSource();
        var owner = Owner(lifetime.Token);
        lifetime.Cancel();
        var stop = new WindowsSceneOwnerStop(owner, gate, _ => throw new Exception("unexpected observer"));
        Assert.False(stop.RegisterStop(owner));
        Assert.Equal(Phase.RetiredPending, stop.State);
        Assert.Null(stop.ConfirmAfterRevocationAsync(owner));
        Assert.False(stop.RegisterStop(owner));
        Assert.False(stop.HasVerifiedCleanupFor(owner));
    }

    [Fact]
    public async Task CleanFactsDoNotSurviveALostConnectionGate()
    {
        using var gate = new SemaphoreSlim(1);
        using var lifetime = new CancellationTokenSource();
        var owner = Owner(lifetime.Token);
        // Sterile fake: simulate a shutdown path that lost its gate before it
        // could finish publishing a receipt, without touching a native owner.
        var stop = new WindowsSceneOwnerStop(owner, gate, _ =>
        {
            gate.Dispose();
            return ValueTask.FromResult(Clean);
        });
        Assert.True(stop.RegisterStop(owner));
        lifetime.Cancel();
        var receipt = await Assert.IsAssignableFrom<Task<Receipt>>(stop.ConfirmAfterRevocationAsync(owner));
        Assert.Equal(new Receipt(Phase.RetiredPending, default, true), receipt);
        Assert.False(stop.HasVerifiedCleanupFor(owner));
    }

    [Fact]
    public async Task FaultedOrCancelledObserverDoesNotProveAnyEffect()
    {
        foreach (var failure in new Exception[] { new IOException(), new OperationCanceledException() })
        {
            using var gate = new SemaphoreSlim(1);
            using var lifetime = new CancellationTokenSource();
            var owner = Owner(lifetime.Token);
            var calls = 0;
            var stop = new WindowsSceneOwnerStop(owner, gate, _ => { ++calls; return ValueTask.FromException<Evidence>(failure); });
            Assert.True(stop.RegisterStop(owner));
            lifetime.Cancel();
            var accepted = Assert.IsAssignableFrom<Task<Receipt>>(stop.ConfirmAfterRevocationAsync(owner));
            Assert.Equal(new Receipt(Phase.RetiredPending, default, true), await accepted);
            Assert.Same(accepted, stop.ConfirmAfterRevocationAsync(owner));
            Assert.Equal(1, calls);
        }
    }
}
