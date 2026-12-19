using Weave.Windows.Core;
using static Weave.Windows.Core.WindowsNetworkScenePolicy;

namespace Weave.Windows;

// This partial and the compiler symbol exist only in the standalone no-effects
// probe project. Neither the shipping constructor nor an environment variable
// can select this fixture. All fixture start/evidence callbacks are injected.
internal sealed partial class WeaveAppModel
{
    internal sealed record SceneFixtureEffects(IReadOnlyList<Override> Overrides,
        Func<Action, CancellationToken, Task<ConnectionEndpoint>> Connect,
        Func<ObservationFacts> ReadObservation,
        Func<Connection, ValueTask<WindowsSceneOwnerStop.Evidence>> ObserveStop);

    internal enum SceneHold { None, StopRequested, TransportLost, StartUncertain, RevocationUnconfirmed,
        ChildUnconfirmed, RuntimeCleanupUnconfirmed, BackendLeaseUnconfirmed, ProxyRecoveryUnconfirmed, ReadFailed }

    private sealed class SceneFixtureOwner(CancellationTokenSource lifetime, Connection.Intake intake,
        WindowsSceneOwnerStop stop, Applied baseline)
    {
        internal CancellationTokenSource Lifetime { get; } = lifetime;
        internal Connection.Intake Intake { get; } = intake;
        internal WindowsSceneOwnerStop Stop { get; } = stop;
        internal Applied Baseline { get; } = baseline;
        internal TaskCompletionSource<bool> Revocation { get; } = new(TaskCreationOptions.RunContinuationsAsynchronously);
        internal int RevocationStarted;
    }

    private readonly SceneFixtureEffects _sceneFixtureEffects;
    private readonly object _sceneFixtureSync = new();
    private readonly List<SceneFixtureOwner> _sceneFixtureLeases = [];
    private SceneFixtureOwner? _sceneFixtureOwner;
    private long _sceneFixtureAdmission;
    private long _sceneFixtureGeneration;
    private bool _sceneFixtureConnected;
    private SceneHold _sceneFixtureHold;

    internal static WeaveAppModel CreateSceneFixture(SceneFixtureEffects effects) => new(effects);

    internal SceneHold SceneFixtureHold { get { lock (_sceneFixtureSync) return _sceneFixtureHold; } }

    private long CaptureSceneFixtureAdmission()
    {
        lock (_sceneFixtureSync) return _sceneFixtureAdmission;
    }

    // Caller is the actual ConnectAsync method and already holds _connectionGate.
    private async Task ConnectSceneFixtureUnderGateAsync(long admission, CancellationToken token)
    {
        var fixture = _sceneFixtureEffects;
        SceneFixtureOwner candidate;
        lock (_sceneFixtureSync)
        {
            if (admission != _sceneFixtureAdmission) throw new OperationCanceledException();
            if (_sceneFixtureConnected) return;
            if (_sceneFixtureOwner is { } prior && !prior.Stop.HasVerifiedCleanupFor(prior.Intake.Owner))
                throw new IOException("The prior scene owner is retired without a verified cleanup receipt.");

            var generation = checked(++_sceneFixtureGeneration);
            var options = NetworkOptions;
            var lifetime = new CancellationTokenSource();
            Connection.Intake intake;
            try { intake = Connection.Intake.CaptureCommitted(generation, lifetime.Token, options, fixture.Overrides); }
            catch { lifetime.Dispose(); throw; }
            candidate = new(lifetime, intake,
                new WindowsSceneOwnerStop(intake.Owner, _connectionGate, fixture.ObserveStop), Applied.From(options));
            _sceneFixtureLeases.Add(candidate);
            _sceneFixtureOwner = candidate;
            _sceneFixtureHold = SceneHold.None;
        }

        using var linked = CancellationTokenSource.CreateLinkedTokenSource(token, candidate.Lifetime.Token);
        try
        {
            linked.Token.ThrowIfCancellationRequested();
            var endpoint = await fixture.Connect(() => CoreExited(candidate), linked.Token).ConfigureAwait(false);
            lock (_sceneFixtureSync)
            {
                if (!ReferenceEquals(_sceneFixtureOwner, candidate) || candidate.Stop.State != WindowsSceneOwnerStop.Phase.Active)
                    throw new OperationCanceledException();
                linked.Token.ThrowIfCancellationRequested();
                ActiveConnection = endpoint;
                Volatile.Write(ref _sceneFixtureConnected, true);
            }
        }
        catch
        {
            if (TryFenceSceneFixture(candidate, SceneHold.StartUncertain)) _ = RevokeSceneFixtureAsync(candidate);
            throw;
        }
    }

    // Owned exit notification in the fixture only. The legacy CoreExited()
    // and its actual native event callbacks are untouched in the shipping app.
    private void CoreExited(SceneFixtureOwner expectedOwner)
    {
        if (TryFenceSceneFixture(expectedOwner, SceneHold.TransportLost)) _ = RevokeSceneFixtureAsync(expectedOwner);
    }

    private bool TryFenceSceneFixture(SceneFixtureOwner owner, SceneHold hold)
    {
        lock (_sceneFixtureSync)
        {
            if (!ReferenceEquals(_sceneFixtureOwner, owner) || owner.Stop.State != WindowsSceneOwnerStop.Phase.Active)
                return false;
            owner.Stop.RegisterStop(owner.Intake.Owner);
            _sceneFixtureHold = hold;
            ActiveConnection = null;
            Volatile.Write(ref _sceneFixtureConnected, false);
            return true;
        }
    }

    private async Task DisconnectSceneFixtureAsync()
    {
        SceneFixtureOwner? owner;
        lock (_sceneFixtureSync)
        {
            checked { ++_sceneFixtureAdmission; } // supersede older Connect calls still waiting at the model gate
            owner = _sceneFixtureOwner;
            if (owner is null || owner.Stop.HasVerifiedCleanupFor(owner.Intake.Owner)) return;
            TryFenceSceneFixture(owner, SceneHold.StopRequested); // register synchronously before revocation/wait
        }

        var revoked = await RevokeSceneFixtureAsync(owner).ConfigureAwait(false);
        WindowsSceneOwnerStop.Receipt? receipt = null;
        if (revoked && owner.Stop.ConfirmAfterRevocationAsync(owner.Intake.Owner) is { } work)
            receipt = await work.ConfigureAwait(false); // capsule itself acquires _connectionGate

        // Apply only to the same retired generation; a delayed duplicate Stop
        // may finish after an explicitly requested, genuinely clean reconnect.
        var hold = !revoked ? SceneHold.RevocationUnconfirmed : ExplainSceneFixtureHold(receipt);
        lock (_sceneFixtureSync)
        {
            if (ReferenceEquals(_sceneFixtureOwner, owner)) _sceneFixtureHold = hold;
        }
        if (hold != SceneHold.None) throw new IOException("The retired scene owner could not be verified clean.");
    }

    private static SceneHold ExplainSceneFixtureHold(WindowsSceneOwnerStop.Receipt? report)
    {
        if (report is not { } receipt || receipt.ObservationFailed) return SceneHold.ReadFailed;
        if (receipt.Disposition == WindowsSceneOwnerStop.Phase.VerifiedClean) return SceneHold.None;
        var facts = receipt.Facts;
        if (facts.Termination is not (WindowsSceneOwnerStop.Child.BrokerStopAcknowledged or WindowsSceneOwnerStop.Child.ConfirmedTerminated))
            return SceneHold.ChildUnconfirmed;
        if (facts.OwnedFiles is not (WindowsSceneOwnerStop.Runtime.VerifiedReleased or WindowsSceneOwnerStop.Runtime.VerifiedNoReservation))
            return SceneHold.RuntimeCleanupUnconfirmed;
        if (facts.Lease != WindowsSceneOwnerStop.Backend.VerifiedReleased) return SceneHold.BackendLeaseUnconfirmed;
        return SceneHold.ProxyRecoveryUnconfirmed;
    }

    private static Task<bool> RevokeSceneFixtureAsync(SceneFixtureOwner owner)
    {
        if (Interlocked.Exchange(ref owner.RevocationStarted, 1) == 0) _ = SignalRevocationAsync(owner);
        return owner.Revocation.Task;
    }

    private static async Task SignalRevocationAsync(SceneFixtureOwner owner)
    {
        var observed = false;
        try
        {
            // This is outside both app gates. On a bad fixture callback, do not
            // reinterpret failure or timeout as a successfully revoked owner.
            await owner.Lifetime.CancelAsync().WaitAsync(TimeSpan.FromSeconds(5)).ConfigureAwait(false);
            observed = true;
        }
        catch (Exception) { }
        owner.Revocation.TrySetResult(observed);
    }

    internal async Task<Proposal?> ReadSceneFixtureAsync(CancellationToken token)
    {
        SceneFixtureOwner? owner;
        lock (_sceneFixtureSync) owner = _sceneFixtureConnected ? _sceneFixtureOwner : null;
        if (owner is null) return null;
        var fixture = _sceneFixtureEffects;

        // No native lookup. Sample starts a revision before invoking the synthetic
        // read, and cannot publish it if its owner was revoked while blocked.
        var revision = await Task.Run(() => owner.Intake.Sample(fixture.ReadObservation, token), token).ConfigureAwait(false);
        if (revision is null) return null;
        await _connectionGate.WaitAsync(token).ConfigureAwait(false);
        try
        {
            lock (_sceneFixtureSync)
            {
                if (!ReferenceEquals(_sceneFixtureOwner, owner) || !_sceneFixtureConnected ||
                    owner.Stop.State != WindowsSceneOwnerStop.Phase.Active) return null;
                return owner.Intake.Policy.Plan(owner.Intake.Owner, revision.Value, owner.Baseline, token);
            }
        }
        finally { _connectionGate.Release(); }
    }

    // Harness calls only after its owned tasks have finished. Not the App's
    // production DisposeAsync, registry recovery, or runtime directory cleanup.
    internal void DisposeSceneFixture()
    {
        foreach (var lease in _sceneFixtureLeases) lease.Lifetime.Dispose();
    }
}
