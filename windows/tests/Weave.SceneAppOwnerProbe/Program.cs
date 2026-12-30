using Weave.Windows.Core;
using static Weave.Windows.WeaveAppModel;
using static Weave.Windows.Core.WindowsNetworkScenePolicy;
using Stop = Weave.Windows.Core.WindowsSceneOwnerStop;

namespace Weave.Windows.Tests;

internal static class Program
{
    private sealed class FixtureFailure : Exception { }
    private static readonly TimeSpan Deadline = TimeSpan.FromSeconds(8);
    private static readonly ObservationFacts Wifi = new(Transport.Wifi, false, WifiTrust.NoTrustedMatch);
    private static readonly Stop.Evidence Clean = new(Stop.Child.ConfirmedTerminated, Stop.Runtime.VerifiedReleased,
        Stop.Backend.VerifiedReleased, Stop.Proxy.VerifiedRestored);
    private static readonly Override[] SceneOptions = [new(Slot.Wifi, DnsProfile.Privacy, true)];

    public static async Task<int> Main()
    {
        (string Name, Func<Task> Run)[] cases =
        [
            ("real-model-probe-rejects-default-null-and-native-paths", IsolationAsync),
            ("real-model-connect-commits-snapshot-rejects-old-exit", CommitAndStaleExitAsync),
            ("real-model-stop-fences-start-and-queued-connect", StopDuringStartAsync),
            ("real-model-late-observation-cannot-propose-after-stop", StopDuringObservationAsync),
            ("real-model-eof-and-ack-hold-retry", EofAndAcknowledgementAsync),
            ("real-model-hold-reasons-respect-owning-evidence", HoldReasonsAsync),
        ];
        foreach (var check in cases)
        {
            try { await check.Run(); }
            catch (Exception) { Console.Error.WriteLine("FAIL " + check.Name); return 1; }
            Console.WriteLine("PASS " + check.Name);
        }
        return 0;
    }

    private static async Task IsolationAsync()
    {
        Require(typeof(WeaveAppModel).GetConstructors().Length == 0);
        bool publicDefaultMissing = false, nullEffectsRejected = false;
        try { _ = Activator.CreateInstance(typeof(WeaveAppModel)); }
        catch (MissingMethodException) { publicDefaultMissing = true; }
        try { _ = CreateSceneFixture(null!); }
        catch (ArgumentNullException error) when (error.ParamName == "effects") { nullEffectsRejected = true; }
        Require(publicDefaultMissing && nullEffectsRejected);

        var model = Make((_, _) => throw new FixtureFailure());
        try
        {
            await ExpectUnsupported(model.LoadAsync());
            await ExpectUnsupported(model.RecheckAsync(default));
            await model.DisconnectAsync().WaitAsync(Deadline); // empty fake owner, not registry recovery
        }
        finally { model.DisposeSceneFixture(); }
    }

    private static async Task CommitAndStaleExitAsync()
    {
        var exits = new List<Action>();
        var model = Make((exit, _) =>
        {
            exits.Add(exit);
            return Task.FromResult(Endpoint());
        });
        try
        {
            await model.ConnectAsync("", null, default).WaitAsync(Deadline);
            Require(model.IsConnected && model.ActiveConnection is not null && exits.Count == 1);
            var oldEndpoint = model.ActiveConnection;
            model.NetworkOptions = new() { DnsProfile = DnsProfile.Privacy }; // not committed to the first runtime
            var proposal = await model.ReadSceneFixtureAsync(default).WaitAsync(Deadline);
            Require(proposal is not null && proposal.Options.DnsProfile == DnsProfile.Privacy && proposal.Options.ChinaDirect);
            Require(ReferenceEquals(model.ActiveConnection, oldEndpoint)); // no actuator ran

            await model.DisconnectAsync().WaitAsync(Deadline);
            Require(!model.IsConnected && model.ActiveConnection is null && model.SceneFixtureHold == SceneHold.None);
            model.NetworkOptions = new() { DnsProfile = DnsProfile.AdBlock };
            await model.ConnectAsync("", null, default).WaitAsync(Deadline);
            Require(model.IsConnected && model.ActiveConnection is not null && exits.Count == 2);
            var newEndpoint = model.ActiveConnection;
            Require(!ReferenceEquals(oldEndpoint, newEndpoint));
            exits[0](); // delayed notification from the retired owner
            Require(model.IsConnected && model.SceneFixtureHold == SceneHold.None && ReferenceEquals(model.ActiveConnection, newEndpoint));
            Require(await model.ReadSceneFixtureAsync(default).WaitAsync(Deadline) is not null);
            await model.DisconnectAsync().WaitAsync(Deadline);
        }
        finally { model.DisposeSceneFixture(); }
    }

    private static async Task StopDuringStartAsync()
    {
        var started = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        var ready = new TaskCompletionSource<ConnectionEndpoint>(TaskCreationOptions.RunContinuationsAsynchronously);
        var fenceSeen = new TaskCompletionSource<SceneHold>(TaskCreationOptions.RunContinuationsAsynchronously);
        int starting = 0, evidence = 0;
        WeaveAppModel? model = null;
        model = Make(async (_, token) =>
        {
            Interlocked.Increment(ref starting);
            using var registered = token.Register(() => fenceSeen.TrySetResult(model!.SceneFixtureHold));
            started.TrySetResult();
            return await ready.Task.WaitAsync(Deadline); // deliberately return readiness even after Stop
        }, stop: owner =>
        {
            Require(owner.Lifetime.IsCancellationRequested);
            Interlocked.Increment(ref evidence);
            return ValueTask.FromResult(Clean);
        });
        Task? active = null, queued = null, stopping = null;
        try
        {
            active = model.ConnectAsync("", null, default);
            await started.Task.WaitAsync(Deadline); // actual model currently holds the connection gate
            queued = model.ConnectAsync("", null, default);
            stopping = model.DisconnectAsync();
            Require(await fenceSeen.Task.WaitAsync(Deadline) == SceneHold.StopRequested);
            Require(!model.IsConnected && model.ActiveConnection is null);
            Require(Volatile.Read(ref evidence) == 0); // the Stop observer cannot enter the held connection gate
            ready.TrySetResult(Endpoint());
            await ExpectCancelled(active);
            await ExpectCancelled(queued); // a Connect admitted before the Stop cannot quietly start afterward
            await stopping.WaitAsync(Deadline);
            Require(starting == 1 && evidence == 1 && !model.IsConnected && model.SceneFixtureHold == SceneHold.None);
        }
        finally
        {
            ready.TrySetResult(Endpoint());
            await Drain(active, queued, stopping);
            model.DisposeSceneFixture();
        }
    }

    private static async Task StopDuringObservationAsync()
    {
        using var reading = new ManualResetEventSlim();
        using var release = new ManualResetEventSlim();
        var model = Make((_, _) => Task.FromResult(Endpoint()), read: () =>
        {
            reading.Set();
            Require(release.Wait(Deadline));
            return Wifi;
        });
        Task<Proposal?>? pending = null;
        try
        {
            await model.ConnectAsync("", null, default).WaitAsync(Deadline);
            pending = model.ReadSceneFixtureAsync(default);
            Require(reading.Wait(Deadline));
            await model.DisconnectAsync().WaitAsync(Deadline); // should not wait for the fake observation
            Require(!model.IsConnected && model.SceneFixtureHold == SceneHold.None && !pending.IsCompleted);
            release.Set();
            Require(await pending.WaitAsync(Deadline) is null);
        }
        finally
        {
            release.Set();
            await Drain(pending);
            model.DisposeSceneFixture();
        }
    }

    private static async Task EofAndAcknowledgementAsync()
    {
        Action? coreExit = null;
        int starts = 0, reads = 0;
        var model = Make((exit, _) =>
        {
            coreExit = exit;
            ++starts;
            return Task.FromResult(Endpoint());
        }, stop: _ =>
        {
            Interlocked.Increment(ref reads);
            return ValueTask.FromResult(new Stop.Evidence(Stop.Child.BrokerStopAcknowledged,
                Stop.Runtime.Unknown, Stop.Backend.Unknown, Stop.Proxy.Unknown));
        });
        try
        {
            await model.ConnectAsync("", null, default).WaitAsync(Deadline);
            Require(coreExit is not null);
            coreExit!();
            Require(!model.IsConnected && model.ActiveConnection is null && model.SceneFixtureHold == SceneHold.TransportLost);
            Require(await model.ReadSceneFixtureAsync(default).WaitAsync(Deadline) is null);
            await ExpectHeld(model.ConnectAsync("", null, default));
            Require(starts == 1 && Volatile.Read(ref reads) == 0);
            await ExpectHeld(model.DisconnectAsync());
            Require(model.SceneFixtureHold == SceneHold.RuntimeCleanupUnconfirmed);
            await ExpectHeld(model.ConnectAsync("", null, default));
            await ExpectHeld(model.DisconnectAsync());
            Require(starts == 1 && reads == 1 && model.SceneFixtureHold == SceneHold.RuntimeCleanupUnconfirmed);
        }
        finally { model.DisposeSceneFixture(); }
    }

    private static async Task HoldReasonsAsync()
    {
        (Stop.Evidence Effects, SceneHold Reason)[] cases =
        [
            (default, SceneHold.ChildUnconfirmed),
            (Clean with { OwnedFiles = Stop.Runtime.Retained }, SceneHold.RuntimeCleanupUnconfirmed),
            (Clean with { Lease = Stop.Backend.StillOwned }, SceneHold.BackendLeaseUnconfirmed),
            (Clean with { Settings = Stop.Proxy.RestoreFailed }, SceneHold.ProxyRecoveryUnconfirmed),
        ];
        foreach (var check in cases)
        {
            var model = Make((_, _) => Task.FromResult(Endpoint()), stop: _ => ValueTask.FromResult(check.Effects));
            try
            {
                await model.ConnectAsync("", null, default).WaitAsync(Deadline);
                await ExpectHeld(model.DisconnectAsync());
                Require(!model.IsConnected && model.SceneFixtureHold == check.Reason);
                await ExpectHeld(model.ConnectAsync("", null, default));
            }
            finally { model.DisposeSceneFixture(); }
        }
    }

    private static WeaveAppModel Make(Func<Action, CancellationToken, Task<ConnectionEndpoint>> start,
        Func<ObservationFacts>? read = null, Func<Connection, ValueTask<Stop.Evidence>>? stop = null)
    {
        var model = CreateSceneFixture(new(SceneOptions, start, read ?? (() => Wifi),
            stop ?? (_ => ValueTask.FromResult(Clean))));
        model.NetworkOptions = new() { DnsProfile = DnsProfile.AdBlock, EnableTun = false, ChinaDirect = false };
        return model;
    }

    private static ConnectionEndpoint Endpoint() => new(0, false, new Dictionary<string, int>());

    private static async Task ExpectCancelled(Task work)
    {
        try { await work.WaitAsync(Deadline); }
        catch (OperationCanceledException) { return; }
        throw new FixtureFailure();
    }

    private static async Task ExpectUnsupported(Task work)
    {
        try { await work.WaitAsync(Deadline); }
        catch (NotSupportedException) { return; }
        throw new FixtureFailure();
    }

    private static async Task ExpectHeld(Task work)
    {
        try { await work.WaitAsync(Deadline); }
        catch (IOException) { return; }
        throw new FixtureFailure();
    }

    private static async Task Drain(params Task?[] tasks)
    {
        foreach (var task in tasks)
        {
            if (task is null) continue;
            try { await task.WaitAsync(Deadline); }
            catch (OperationCanceledException) { }
            catch (IOException) { }
        }
    }

    private static void Require(bool condition)
    {
        if (!condition) throw new FixtureFailure();
    }
}
