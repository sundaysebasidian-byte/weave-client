namespace Weave.Windows.Core;

/// <summary>
/// A stopped owner's evidence boundary, not a Stop actuator, recovery routine or
/// replacement authorization. Intended for one instance per committed connection.
/// </summary>
internal sealed class WindowsSceneOwnerStop
{
    internal enum Phase { Active, RetiredPending, VerifiedClean }
    internal enum Child { Unknown, BrokerStopAcknowledged, ConfirmedTerminated }
    internal enum Runtime { Unknown, Retained, VerifiedReleased, VerifiedNoReservation }
    internal enum Backend { Unknown, StillOwned, VerifiedReleased }
    internal enum Proxy { Unknown, RestoreFailed, VerifiedRestored, VerifiedNotOwned }

    // Facts must come from the old owner's actual stop/recovery evidence, not a
    // null client pointer, time elapsed, an open port, or a later owner's health.
    internal readonly record struct Evidence(Child Termination, Runtime OwnedFiles, Backend Lease, Proxy Settings);
    internal readonly record struct Receipt(Phase Disposition, Evidence Facts, bool ObservationFailed);

    private readonly WindowsNetworkScenePolicy.Connection _owner;
    private readonly SemaphoreSlim _connectionGate;
    private readonly Func<WindowsNetworkScenePolicy.Connection, ValueTask<Evidence>> _observe;
    private readonly Func<Func<Task>, bool> _schedule;
    private readonly object _admission = new();
    private int _assessmentStarted;
    private bool _registeredBeforeRevocation;
    private int _phase;
    private Task<Receipt>? _confirmation;

    internal WindowsSceneOwnerStop(WindowsNetworkScenePolicy.Connection owner, SemaphoreSlim connectionGate,
        Func<WindowsNetworkScenePolicy.Connection, ValueTask<Evidence>> observe)
        : this(owner, connectionGate, observe, QueueOnDefaultPool) { }

    // The injected scheduler serves deterministic queue-order tests only.
    internal WindowsSceneOwnerStop(WindowsNetworkScenePolicy.Connection owner, SemaphoreSlim connectionGate,
        Func<WindowsNetworkScenePolicy.Connection, ValueTask<Evidence>> observe, Func<Func<Task>, bool> schedule)
    {
        ArgumentNullException.ThrowIfNull(owner);
        ArgumentNullException.ThrowIfNull(connectionGate);
        ArgumentNullException.ThrowIfNull(observe);
        ArgumentNullException.ThrowIfNull(schedule);
        (_owner, _connectionGate, _observe, _schedule) = (owner, connectionGate, observe, schedule);
    }

    internal Phase State => (Phase)Volatile.Read(ref _phase);

    // The lifecycle owner calls this before cancelling its lease. No effect or
    // cancellation callback runs here. Retirement is permanent even if we know
    // nothing about cleanup. A racing earlier revocation fails closed.
    internal bool RegisterStop(WindowsNetworkScenePolicy.Connection expectedOwner)
    {
        if (!ReferenceEquals(_owner, expectedOwner)) return false;
        lock (_admission)
        {
            if (State != Phase.Active) return _registeredBeforeRevocation;
            Volatile.Write(ref _phase, (int)Phase.RetiredPending);
            _registeredBeforeRevocation = !_owner.Lifetime.IsCancellationRequested;
            return _registeredBeforeRevocation;
        }
    }

    // Call outside the connection gate. The fake/real evidence adapter is serialized
    // by that same gate; it must not acquire it again. Caller's wait cancellation
    // must use Task.WaitAsync, never cancel the admitted confirmation.
    internal Task<Receipt>? ConfirmAfterRevocationAsync(WindowsNetworkScenePolicy.Connection expectedOwner)
    {
        if (!ReferenceEquals(_owner, expectedOwner)) return null;
        TaskCompletionSource<Receipt> completion;
        TaskCompletionSource<bool> admitted;
        lock (_admission)
        {
            if (!_registeredBeforeRevocation || !_owner.Lifetime.IsCancellationRequested) return null;
            if (_confirmation is { } confirmation) return confirmation;
            completion = new(TaskCreationOptions.RunContinuationsAsynchronously);
            admitted = new(TaskCreationOptions.RunContinuationsAsynchronously);
            _confirmation = completion.Task;
        }

        // A queue can retain a callback before reporting failure. Until dispatch
        // returns true, neither an early callback nor a retained one can observe
        // the gate or supersede the pending fallback.
        bool scheduled;
        try { scheduled = _schedule(() => AssessIfAdmittedAsync(admitted.Task, completion)); }
        catch (Exception) { scheduled = false; }
        admitted.SetResult(scheduled);
        if (!scheduled) PublishReceipt(completion, new(Phase.RetiredPending, default, true));
        return completion.Task;
    }

    // A free semaphore does not force an async method to yield, so queue off the
    // caller by default and deliberately do not flow the caller's context.
    private static bool QueueOnDefaultPool(Func<Task> run)
        => ThreadPool.UnsafeQueueUserWorkItem(static work => { _ = work(); }, run, preferLocal: false);

    internal bool HasVerifiedCleanupFor(WindowsNetworkScenePolicy.Connection expectedOwner)
        => ReferenceEquals(_owner, expectedOwner) && State == Phase.VerifiedClean;

    private async Task AssessIfAdmittedAsync(Task<bool> admitted, TaskCompletionSource<Receipt> completion)
    {
        if (!await admitted.ConfigureAwait(false) || Interlocked.Exchange(ref _assessmentStarted, 1) != 0)
            return;
        var evidence = default(Evidence);
        var disposition = Phase.RetiredPending;
        bool observationFailed = false;
        try
        {
            await _connectionGate.WaitAsync().ConfigureAwait(false);
            try
            {
                // External work never runs under the admission lock. Pass only
                // the exact old owner and serialize observation on the app gate.
                evidence = await _observe(_owner).ConfigureAwait(false);
            }
            finally { _connectionGate.Release(); }
            // A failed gate release cannot leave a ready/clean receipt behind.
            // This is about a retired owner, not a live replacement reservation.
            if (IsClean(evidence)) disposition = Phase.VerifiedClean;
        }
        catch (Exception)
        {
            // A faulty, revoked or cancelled observation proves no OS effect.
            // Do not retain a diagnostic string or potentially sensitive context.
            evidence = default;
            observationFailed = true;
        }
        PublishReceipt(completion, new(disposition, evidence, observationFailed));
    }

    private void PublishReceipt(TaskCompletionSource<Receipt> completion, Receipt receipt)
    {
        lock (_admission)
        {
            if (completion.Task.IsCompleted) return;
            Volatile.Write(ref _phase, (int)receipt.Disposition);
            completion.SetResult(receipt);
        }
    }

    private static bool IsClean(Evidence facts)
        => facts.Termination is (Child.BrokerStopAcknowledged or Child.ConfirmedTerminated) &&
            facts.OwnedFiles is (Runtime.VerifiedReleased or Runtime.VerifiedNoReservation) &&
            facts.Lease == Backend.VerifiedReleased &&
            facts.Settings is (Proxy.VerifiedRestored or Proxy.VerifiedNotOwned);
}
