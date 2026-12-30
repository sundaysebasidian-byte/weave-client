using System.Runtime.InteropServices;
using Weave.Windows.Core;
using static Weave.Windows.Core.WindowsNetworkSceneObservation;
using static Weave.Windows.Core.WindowsNetworkScenePolicy;
using static Weave.Windows.WindowsNetworkSceneProfileReader;

namespace Weave.Windows.Tests;

internal static class Program
{
    private sealed class FixtureFailure : Exception { }

    private static readonly TimeSpan Deadline = TimeSpan.FromSeconds(10);
    private static readonly Guid SyntheticAdapter = new("f0000000-0000-0000-0000-000000000001");
    private static ProfileReading Wifi => new(SyntheticAdapter, 71, true, false, true, Cost.Unrestricted, false);
    private static ProfileReading Metered => Wifi with { NetworkCost = Cost.Fixed };
    private static ProfileReading Cellular => new(SyntheticAdapter, 243, false, true, true, Cost.Unknown, false);
    private static readonly WindowsNetworkOptions Committed = new()
    {
        RoutingMode = RoutingMode.Rule, DnsProfile = DnsProfile.AdBlock, ChinaDirect = false,
        Ipv6Enabled = true, EnableTun = false, BlockUdpStun = true,
    };
    private static readonly Applied Installed = Applied.From(Committed);

    public static async Task<int> Main()
    {
        (string Name, Func<Task> Run)[] cases =
        [
            ("paired-profile-and-effective-options", () => RunSync(CheckProfiles)),
            ("fault-and-ambiguity-hold", () => RunSync(CheckFailures)),
            ("newer-pair-owns-revision", CheckOutOfOrderAsync),
            ("owner-stop-fences-old-proposal", () => RunSync(CheckOwnerStop)),
            ("paused-owner-stop-no-rest-read", () => CheckCancellationAsync(ownerStop: true)),
            ("paused-operation-cancel-no-rest-read", () => CheckCancellationAsync(ownerStop: false)),
        ];
        foreach (var check in cases)
        {
            try { await check.Run(); }
            catch (Exception) { Console.Error.WriteLine("FAIL " + check.Name); return 1; }
            Console.WriteLine("PASS " + check.Name);
        }
        return 0;
    }

    private static Task RunSync(Action action)
    {
        action();
        return Task.CompletedTask;
    }

    private static Connection.Intake NewOwner(CancellationToken lifetime) =>
        Connection.Intake.CaptureCommitted(1, lifetime, Committed,
          [new(Slot.Wifi, DnsProfile.Privacy, true), new(Slot.MeteredWifi, DnsProfile.Family, false),
           new(Slot.Cellular, DnsProfile.Family, true), new(Slot.TrustedWifi, null, false)]);

    private static long Pair(Connection.Intake owner, ProfileReading first, ProfileReading second, CancellationToken token = default)
    {
        int calls = 0;
        var stamp = SampleFixture(owner, token, () => (++calls) switch
        {
            1 => first, 2 => second, _ => throw new FixtureFailure(),
        });
        Require(calls == 2);
        return stamp ?? throw new FixtureFailure();
    }

    private static Proposal Planned(Connection.Intake owner, long revision, CancellationToken token = default)
        => owner.Policy.Plan(owner.Owner, revision, Installed, token) ?? throw new FixtureFailure();

    private static void CheckProfiles()
    {
        using var lifetime = new CancellationTokenSource();
        var owner = NewOwner(lifetime.Token);
        var wifi = Planned(owner, Pair(owner, Wifi, Wifi));
        Require(wifi.Options.DnsProfile == DnsProfile.Privacy && wifi.Options.ChinaDirect);
        Require(wifi.Options.Ipv6Enabled && wifi.Options.BlockUdpStun);
        Require(wifi.Options.RoutingMode == Committed.RoutingMode && wifi.Options.EnableTun == Committed.EnableTun);
        var metered = Planned(owner, Pair(owner, Metered, Metered));
        Require(metered.Options.DnsProfile == DnsProfile.Family && !metered.Options.ChinaDirect);
        var mobile = Planned(owner, Pair(owner, Cellular, Cellular));
        Require(mobile.Options.DnsProfile == DnsProfile.Family && mobile.Options.ChinaDirect);
        Require(Committed.DnsProfile == DnsProfile.AdBlock && !Committed.ChinaDirect); // no application
    }

    private static void CheckFailures()
    {
        using var lifetime = new CancellationTokenSource();
        var owner = NewOwner(lifetime.Token);
        var initial = Pair(owner, Wifi, Wifi);
        var proof = Planned(owner, initial);
        var unstable = Pair(owner, Wifi, Metered);
        Require(!proof.IsCurrent(owner.Owner, initial, default));
        Require(owner.Policy.Plan(owner.Owner, unstable, Installed, default) is null);
        int calls = 0;
        var denied = SampleFixture(owner, default, () =>
        {
            ++calls;
            if (calls == 1) return Wifi;
            throw new UnauthorizedAccessException();
        }) ?? throw new FixtureFailure();
        Require(calls == 2 && owner.Owner.TryReadCurrent(denied, out var facts) && facts == default);
        Require(owner.Policy.Plan(owner.Owner, denied, Installed, default) is null);
        var unavailable = SampleFixture(owner, default, () => throw new COMException()) ?? throw new FixtureFailure();
        Require(unavailable == denied + 1 && owner.Policy.Plan(owner.Owner, unavailable, Installed, default) is null);
        var assertionEscapedWinRtFallback = false;
        try { SampleFixture(owner, default, () => throw new FixtureFailure()); }
        catch (FixtureFailure) { assertionEscapedWinRtFallback = true; }
        Require(assertionEscapedWinRtFallback && !owner.Owner.TryReadCurrent(unavailable, out _) &&
            !owner.Owner.TryReadCurrent(unavailable + 1, out _));
    }

    private static async Task CheckOutOfOrderAsync()
    {
        using var lifetime = new CancellationTokenSource();
        using var entered = new ManualResetEventSlim();
        using var release = new ManualResetEventSlim();
        var owner = NewOwner(lifetime.Token);
        long oldRevision = Pair(owner, Wifi, Wifi);
        var former = Planned(owner, oldRevision);
        int taken = 0;
        var stale = StartWorker(() => SampleFixture(owner, default, () =>
        {
            if (++taken == 2)
            {
                entered.Set();
                Require(release.Wait(Deadline));
            }
            return Wifi;
        }));
        try
        {
            Require(entered.Wait(Deadline));
            Require(!former.IsCurrent(owner.Owner, oldRevision, default));
            Require(owner.Policy.Plan(owner.Owner, oldRevision + 1, Installed, default) is null);
            var newer = await StartWorker(() => Pair(owner, Cellular, Cellular)).WaitAsync(Deadline);
            var accepted = Planned(owner, newer);
            Require(newer == oldRevision + 2 && accepted.Options.DnsProfile == DnsProfile.Family);
            release.Set();
            Require(await stale.WaitAsync(Deadline) is null);
            Require(taken == 2 && accepted.IsCurrent(owner.Owner, newer, default));
        }
        finally { release.Set(); await stale.WaitAsync(Deadline); }
    }

    private static void CheckOwnerStop()
    {
        using var lifetime = new CancellationTokenSource();
        using var replacementLifetime = new CancellationTokenSource();
        var old = NewOwner(lifetime.Token);
        var replacement = NewOwner(replacementLifetime.Token); // equal numeric generation, different lease
        var revision = Pair(old, Wifi, Wifi);
        var obsolete = Planned(old, revision);
        Require(obsolete.IsCurrent(old.Owner, revision, default));
        lifetime.Cancel(); // real V3 owner closed, not WeaveAppModel.DisconnectAsync or broker Stop
        Require(!obsolete.IsCurrent(old.Owner, revision, default));
        int unexpectedReads = 0;
        Require(SampleFixture(old, default, () => { ++unexpectedReads; return Wifi; }) is null);
        Require(unexpectedReads == 0);
        Require(Pair(replacement, Wifi, Wifi) == revision);
        Require(!obsolete.IsCurrent(replacement.Owner, revision, default));
        Require(Planned(replacement, revision).IsCurrent(replacement.Owner, revision, default));
    }

    private static async Task CheckCancellationAsync(bool ownerStop)
    {
        using var lifetime = new CancellationTokenSource();
        using var operation = new CancellationTokenSource();
        using var entered = new ManualResetEventSlim();
        using var release = new ManualResetEventSlim();
        var owner = NewOwner(lifetime.Token);
        int calls = 0;
        var blocked = StartWorker(() => SampleFixture(owner, operation.Token, () =>
        {
            if (++calls == 1)
            {
                entered.Set();
                Require(release.Wait(Deadline));
            }
            return Wifi;
        }));
        try
        {
            Require(entered.Wait(Deadline));
            if (ownerStop) lifetime.Cancel(); else operation.Cancel();
            release.Set();
            Require(await blocked.WaitAsync(Deadline) is null);
            Require(calls == 1 && !owner.Owner.TryReadCurrent(1, out _));
            if (!ownerStop)
                Require(Planned(owner, Pair(owner, Cellular, Cellular)).Options.DnsProfile == DnsProfile.Family);
        }
        finally { release.Set(); await blocked.WaitAsync(Deadline); }
    }

    private static Task<T> StartWorker<T>(Func<T> action)
        => Task.Factory.StartNew(action, CancellationToken.None, TaskCreationOptions.LongRunning, TaskScheduler.Default);

    private static void Require(bool condition)
    {
        if (!condition) throw new FixtureFailure();
    }
}
