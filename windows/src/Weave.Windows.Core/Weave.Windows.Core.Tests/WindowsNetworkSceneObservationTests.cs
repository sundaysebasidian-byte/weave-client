using static Weave.Windows.Core.WindowsNetworkSceneObservation;
using static Weave.Windows.Core.WindowsNetworkScenePolicy;

namespace Weave.Windows.Core.Tests;

public sealed class WindowsNetworkSceneObservationTests
{
    private static readonly Guid AdapterA = Guid.Parse("10000000-0000-0000-0000-000000000001");
    private static readonly Guid AdapterB = Guid.Parse("10000000-0000-0000-0000-000000000002");
    private static readonly ObservationFacts Wifi = new(Transport.Wifi, false, WifiTrust.NoTrustedMatch);
    private static readonly ObservationFacts Cellular = new(Transport.Cellular, null, WifiTrust.Unknown);
    private static readonly TimeSpan Deadline = TimeSpan.FromSeconds(5);
    private static ProfileReading WifiProfile => new(AdapterA, 71, true, false, true, Cost.Unrestricted, false);
    private static Connection.Intake NewIntake(CancellationToken lifetime) =>
        Connection.Intake.CaptureCommitted(1, lifetime, new WindowsNetworkOptions { DnsProfile = DnsProfile.AdBlock },
            [new(Slot.Wifi, DnsProfile.Privacy, null), new(Slot.Cellular, DnsProfile.Family, null)]);

    [Fact]
    public void OnlyConsistentDefaultWirelessAndKnownWifiCostProduceFacts()
    {
        var wifi = WifiProfile;
        Assert.Equal(Wifi, WithoutTrustedWifiRules(wifi, wifi));
        foreach (var cost in new[] { Cost.Fixed, Cost.Variable })
        {
            var metered = wifi with { NetworkCost = cost };
            Assert.Equal(new ObservationFacts(Transport.Wifi, true, WifiTrust.NoTrustedMatch), WithoutTrustedWifiRules(metered, metered));
        }
        var restricted = wifi with { UsageRestricted = true };
        Assert.Equal(new ObservationFacts(Transport.Wifi, true, WifiTrust.NoTrustedMatch), WithoutTrustedWifiRules(restricted, restricted));
        foreach (uint type in new uint[] { 243, 244 })
        {
            var cell = new ProfileReading(AdapterA, type, false, true, true, Cost.Unknown, false);
            Assert.Equal(Cellular, WithoutTrustedWifiRules(cell, cell));
        }
        foreach (var ambiguous in new[]
        {
            default(ProfileReading), wifi with { Wwan = true }, wifi with { Wlan = false },
            wifi with { InternetAccess = false }, wifi with { Adapter = Guid.Empty },
            wifi with { NetworkCost = Cost.Unknown }, wifi with { NetworkCost = (Cost)99 },
            wifi with { InterfaceType = 6 }, wifi with { InterfaceType = 131 },
            wifi with { InterfaceType = 131, Wlan = false, Wwan = true },
        })
            Assert.Equal(default(ObservationFacts), WithoutTrustedWifiRules(ambiguous, ambiguous));
        foreach (var changed in new[]
        {
            wifi with { Adapter = AdapterB }, wifi with { NetworkCost = Cost.Fixed },
            wifi with { InterfaceType = 243, Wlan = false, Wwan = true }, default,
        })
            Assert.Equal(default(ObservationFacts), WithoutTrustedWifiRules(wifi, changed));
    }

    [Fact]
    public async Task NewReadInvalidatesOldProposalBeforeBlockedSourceCompletes()
    {
        using var lifetime = new CancellationTokenSource();
        using var blocked = new ManualResetEventSlim();
        using var entered = new ManualResetEventSlim();
        var intake = NewIntake(lifetime.Token);
        var baseline = Applied.From(new WindowsNetworkOptions { DnsProfile = DnsProfile.AdBlock });
        var old = Assert.IsType<long>(intake.Sample(() => Wifi, default));
        var oldProposal = Assert.IsType<Proposal>(intake.Policy.Plan(intake.Owner, old, baseline, default));
        Assert.Equal(DnsProfile.Privacy, oldProposal.Options.DnsProfile);
        Assert.NotEqual(baseline.Dns, oldProposal.Options.DnsProfile);
        var second = Task.Run(() => intake.Sample(() =>
        {
            entered.Set();
            Assert.True(blocked.Wait(Deadline));
            return Wifi;
        }, default));
        try
        {
            Assert.True(entered.Wait(Deadline));
            Assert.False(oldProposal.IsCurrent(intake.Owner, old, default));
            Assert.Null(intake.Policy.Plan(intake.Owner, old + 1, baseline, default));
            // This would deadlock/timeout if the first callback kept the policy lock.
            var newest = await Task.Run(() => intake.Sample(() => Cellular, default)).WaitAsync(Deadline);
            var revision = Assert.IsType<long>(newest);
            Assert.True(revision > old + 1);
            Assert.Equal(DnsProfile.Family, intake.Policy.Plan(intake.Owner, revision, baseline, default)?.Options.DnsProfile);
            blocked.Set();
            Assert.Null(await second.WaitAsync(Deadline));
            Assert.Equal(DnsProfile.Family, intake.Policy.Plan(intake.Owner, revision, baseline, default)?.Options.DnsProfile);
        }
        finally { blocked.Set(); await second.WaitAsync(Deadline); }
    }

    [Fact]
    public void CancelledAndThrowingReadsDoNotReinstatePriorFacts()
    {
        using var lifetime = new CancellationTokenSource();
        using var operation = new CancellationTokenSource();
        var intake = NewIntake(lifetime.Token);
        var prior = Assert.IsType<long>(intake.Sample(() => Wifi, default));
        Assert.Null(intake.Sample(() => { operation.Cancel(); return Wifi; }, operation.Token));
        Assert.False(intake.Owner.TryReadCurrent(prior, out _));
        Assert.False(intake.Owner.TryReadCurrent(prior + 1, out _));
        Assert.Throws<InvalidOperationException>(() => intake.Sample(() => throw new InvalidOperationException(), default));
        Assert.False(intake.Owner.TryReadCurrent(prior + 2, out _));
        Assert.Equal(prior + 3, Assert.IsType<long>(intake.Sample(() => Cellular, default)));
        Assert.Equal(Cellular, Read(intake, prior + 3));
        Assert.Null(intake.Sample(() => throw new Exception("must not call source"), operation.Token));
        Assert.Equal(Cellular, Read(intake, prior + 3));
    }

    [Fact]
    public void NestedReadAndReplacementOwnerDoNotPublishStaleCompletion()
    {
        using var firstLifetime = new CancellationTokenSource();
        using var nextLifetime = new CancellationTokenSource();
        var first = NewIntake(firstLifetime.Token);
        var next = NewIntake(nextLifetime.Token); // deliberately equal numeric session ID
        Assert.Null(first.Sample(() =>
        {
            Assert.Equal(2L, Assert.IsType<long>(first.Sample(() => Cellular, default)));
            return Wifi;
        }, default));
        Assert.Equal(Cellular, Read(first, 2));
        Assert.Null(first.Sample(() =>
        {
            firstLifetime.Cancel(); // stand-in for the actual owner closing its lease
            Assert.Equal(1L, Assert.IsType<long>(next.Sample(() => Wifi, default)));
            return Cellular;
        }, default));
        Assert.False(first.Owner.TryReadCurrent(3, out _));
        Assert.Equal(Wifi, Read(next, 1));
    }

    private static ObservationFacts Read(Connection.Intake intake, long revision)
    {
        Assert.True(intake.Owner.TryReadCurrent(revision, out var facts));
        return facts;
    }
}
