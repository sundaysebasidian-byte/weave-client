using static Weave.Windows.Core.WindowsNetworkScenePolicy;

namespace Weave.Windows.Core.Tests;

public sealed class WindowsNetworkScenePolicyTests : IDisposable
{
    private const long Generation = 100;
    private const long Revision = 37;
    private readonly CancellationTokenSource _lifetime = new();
    public void Dispose() => _lifetime.Dispose();

    private static WindowsNetworkOptions Baseline(RoutingMode mode = RoutingMode.Rule)
        => new() { RoutingMode = mode, DnsProfile = DnsProfile.Privacy };

    private Connection.Intake Capture(WindowsNetworkOptions baseline, params Override[] policy)
        => Connection.Intake.CaptureCommitted(Generation, _lifetime.Token, baseline, policy);

    private static ObservationFacts Wifi(bool? metered = false, WifiTrust trust = WifiTrust.NoTrustedMatch)
        => new(Transport.Wifi, metered, trust);

    private static ObservationFacts Other => new(Transport.Other, null, WifiTrust.Unknown);
    private static ObservationFacts Cellular => new(Transport.Cellular, null, WifiTrust.Unknown);

    private static Proposal? Plan(Connection.Intake intake, long revision, DnsProfile dns = DnsProfile.Privacy,
        bool direct = false, CancellationToken token = default)
        => intake.Policy.Plan(intake.Owner, revision, new Applied(dns, direct), token);

    private static Proposal? RecordAndPlan(Connection.Intake intake, long revision, ObservationFacts facts,
        DnsProfile dns = DnsProfile.Privacy, bool direct = false)
    {
        Assert.True(intake.RecordLatest(revision, facts));
        return Plan(intake, revision, dns, direct);
    }

    [Fact]
    public void TrustedAndMeteredUseTheAndroidFallbackAndNeverInheritEachOther()
    {
        var intake = Capture(Baseline(), new(Slot.Wifi, DnsProfile.AdBlock, true), new(Slot.MeteredWifi, DnsProfile.Family, null));
        var wifi = Assert.IsType<Proposal>(RecordAndPlan(intake, Revision, Wifi()));
        Assert.Equal(DnsProfile.AdBlock, wifi.Options.DnsProfile);
        Assert.True(wifi.Options.ChinaDirect);

        var metered = Assert.IsType<Proposal>(RecordAndPlan(intake, Revision + 1, Wifi(metered: true)));
        Assert.Equal(DnsProfile.Family, metered.Options.DnsProfile);
        Assert.False(metered.Options.ChinaDirect); // no field-by-field inheritance from the Wi-Fi scene

        var trustedMetered = Assert.IsType<Proposal>(RecordAndPlan(intake, Revision + 2, Wifi(true, WifiTrust.VerifiedSameWifi)));
        Assert.Equal(DnsProfile.AdBlock, trustedMetered.Options.DnsProfile);
        Assert.True(trustedMetered.Options.ChinaDirect); // absent Trusted falls back to plain Wi-Fi, not metered

        Assert.Null(RecordAndPlan(intake, Revision + 3, Cellular));
    }

    [Fact]
    public void PositiveSameLinkTrustPrecedesCostAndCellularIsExplicit()
    {
        var intake = Capture(Baseline(), new(Slot.Wifi, DnsProfile.AdBlock, null), new(Slot.MeteredWifi, DnsProfile.Family, null),
            new(Slot.TrustedWifi, null, true), new(Slot.Cellular, DnsProfile.Family, true));
        var trusted = Assert.IsType<Proposal>(RecordAndPlan(intake, Revision, Wifi(true, WifiTrust.VerifiedSameWifi)));
        Assert.Equal(DnsProfile.Privacy, trusted.Options.DnsProfile);
        Assert.True(trusted.Options.ChinaDirect);
        var cell = Assert.IsType<Proposal>(RecordAndPlan(intake, Revision + 1, Cellular));
        Assert.Equal(DnsProfile.Family, cell.Options.DnsProfile);
        Assert.True(cell.Options.ChinaDirect);

        var conflicting = new ObservationFacts(Transport.Cellular, true, WifiTrust.VerifiedSameWifi);
        Assert.Null(RecordAndPlan(intake, Revision + 2, conflicting));
        Assert.Null(RecordAndPlan(intake, Revision + 3, conflicting with { Link = Transport.Other }, DnsProfile.AdBlock));
    }

    [Fact]
    public void IndeterminateEvidenceCannotSwitchOrRestoreAnAlreadyAppliedScene()
    {
        var intake = Capture(Baseline(), new(Slot.Wifi, DnsProfile.AdBlock, true), new(Slot.TrustedWifi, DnsProfile.Family, false));
        Assert.Null(Plan(intake, Revision));
        long revision = Revision;
        foreach (var facts in new ObservationFacts[]
        {
            default, Wifi(null), Wifi(null, WifiTrust.VerifiedSameWifi),
            Wifi(true, WifiTrust.Unknown), Wifi(false, WifiTrust.Unknown), Wifi(true, (WifiTrust)99),
            new(Transport.Unknown, null, WifiTrust.Unknown), new((Transport)99, null, WifiTrust.Unknown),
        })
        {
            Assert.Null(RecordAndPlan(intake, ++revision, facts));
            Assert.Null(Plan(intake, revision, DnsProfile.AdBlock, direct: true));
        }

        var physicalOther = Assert.IsType<Proposal>(RecordAndPlan(intake, ++revision, Other, DnsProfile.AdBlock, direct: true));
        Assert.Equal(DnsProfile.Privacy, physicalOther.Options.DnsProfile);
        Assert.False(physicalOther.Options.ChinaDirect);
    }

    [Theory]
    [InlineData(RoutingMode.Global)]
    [InlineData(RoutingMode.Direct)]
    public void DomesticRoutingIsNotAppliedOrAReasonToSwitchOutsideRuleMode(RoutingMode mode)
    {
        var same = Capture(Baseline(mode), new Override(Slot.Wifi, null, true));
        Assert.Null(RecordAndPlan(same, Revision, Wifi()));
        var changed = Capture(Baseline(mode), new Override(Slot.Wifi, DnsProfile.Family, true));
        var proposal = Assert.IsType<Proposal>(RecordAndPlan(changed, Revision, Wifi(), direct: true));
        Assert.Equal(mode, proposal.Options.RoutingMode);
        Assert.Equal(DnsProfile.Family, proposal.Options.DnsProfile);
        Assert.False(proposal.Options.ChinaDirect);
    }

    [Fact]
    public void NoOpMissingAppliedAndUnknownRevisionCannotCreateAProposal()
    {
        var intake = Capture(Baseline(), new Override(Slot.Wifi, DnsProfile.AdBlock, true));
        Assert.False(intake.RecordLatest(0, Wifi()));
        Assert.False(intake.RecordLatest(-1, Wifi()));
        Assert.Null(Plan(intake, 0));
        Assert.Null(RecordAndPlan(intake, Revision, Wifi(), DnsProfile.AdBlock, direct: true));
        Assert.Null(intake.Policy.Plan(intake.Owner, Revision, null, CancellationToken.None));
        Assert.Null(Plan(intake, Revision, (DnsProfile)99));
        Assert.Null(Plan(intake, Revision + 1));
        Assert.Null(Plan(intake, Revision - 1));
        Assert.False(intake.RecordLatest(Revision, Other));
        Assert.False(intake.RecordLatest(Revision - 1, Other));
        Assert.Null(RecordAndPlan(Capture(Baseline()), Revision, Wifi(), DnsProfile.AdBlock, direct: true));
    }

    [Fact]
    public void CopiedOrForeignFactsCannotChangeRecordedRevisionOrOwner()
    {
        var intake = Capture(Baseline(), new(Slot.Wifi, DnsProfile.AdBlock, null), new(Slot.TrustedWifi, DnsProfile.Family, true));
        var ordinary = Wifi();
        var original = Assert.IsType<Proposal>(RecordAndPlan(intake, Revision, ordinary));
        var copied = ordinary with { Trust = WifiTrust.VerifiedSameWifi };
        Assert.False(intake.RecordLatest(Revision, copied));
        Assert.Equal(DnsProfile.AdBlock, Assert.IsType<Proposal>(Plan(intake, Revision)).Options.DnsProfile);
        Assert.True(original.IsCurrent(intake.Owner, Revision, CancellationToken.None));

        var otherIntake = Capture(Baseline(), new Override(Slot.TrustedWifi, DnsProfile.Family, true));
        var foreign = Assert.IsType<Proposal>(RecordAndPlan(otherIntake, Revision, copied));
        Assert.Equal(DnsProfile.Family, foreign.Options.DnsProfile);
        Assert.False(foreign.IsCurrent(intake.Owner, Revision, CancellationToken.None));
        Assert.Null(intake.Policy.Plan(otherIntake.Owner, Revision, new Applied(DnsProfile.Privacy, false), CancellationToken.None));

        // Even a caller that still supplies the old revision cannot use an old proposal.
        Assert.True(intake.RecordLatest(Revision + 1, default));
        Assert.False(original.IsCurrent(intake.Owner, Revision, CancellationToken.None));
        Assert.Null(Plan(intake, Revision));
        Assert.Null(Plan(intake, Revision + 1));
    }

    [Fact]
    public void DetachedProposalPreservesUnrelatedFieldsAndDormantDnsText()
    {
        var rules = new List<DomainRoute> { new("DOMAIN", "synthetic.invalid", "REJECT") };
        var baseline = new WindowsNetworkOptions
        {
            RoutingMode = RoutingMode.Rule, DnsProfile = DnsProfile.Custom,
            CustomDnsEndpoint = "https://fixture.invalid/dns-query", DomainRules = rules,
            ChinaDirect = false, EnableTun = false, Ipv6Enabled = false, BlockUdpStun = true,
            GeoDataDirectory = "opaque-fixture-geodata", ChainEntrySubscriptionId = "fixture-sub", ChainEntryNodeId = "fixture-node",
        };
        var overrides = new[] { new Override(Slot.Wifi, DnsProfile.Family, true) };
        var intake = Capture(baseline, overrides);
        rules.Clear();
        rules.Add(new("DOMAIN", "edited-after-connection.invalid", "DIRECT"));
        overrides[0] = new(Slot.Wifi, DnsProfile.AdBlock, false);

        var proposal = Assert.IsType<Proposal>(RecordAndPlan(intake, Revision, Wifi(), DnsProfile.Custom));
        Assert.Equal(DnsProfile.Family, proposal.Options.DnsProfile);
        Assert.Equal(baseline.CustomDnsEndpoint, proposal.Options.CustomDnsEndpoint);
        Assert.True(proposal.Options.ChinaDirect);
        Assert.Equal("synthetic.invalid", Assert.Single(proposal.Options.DomainRules).Value);
        Assert.Throws<NotSupportedException>(() => ((IList<DomainRoute>)proposal.Options.DomainRules).Clear());

        Assert.Equal(baseline.RoutingMode, proposal.Options.RoutingMode);
        Assert.Equal(baseline.EnableTun, proposal.Options.EnableTun);
        Assert.Equal(baseline.Ipv6Enabled, proposal.Options.Ipv6Enabled);
        Assert.Equal(baseline.BlockUdpStun, proposal.Options.BlockUdpStun);
        Assert.Equal(baseline.GeoDataDirectory, proposal.Options.GeoDataDirectory);
        Assert.Equal(baseline.ChainEntrySubscriptionId, proposal.Options.ChainEntrySubscriptionId);
        Assert.Equal(baseline.ChainEntryNodeId, proposal.Options.ChainEntryNodeId);

        var back = Assert.IsType<Proposal>(RecordAndPlan(intake, Revision + 1, Other, DnsProfile.Family, direct: true));
        Assert.Equal(DnsProfile.Custom, back.Options.DnsProfile);
        Assert.Equal(baseline.CustomDnsEndpoint, back.Options.CustomDnsEndpoint);
        Assert.False(back.Options.ChinaDirect);
        Assert.Equal("synthetic.invalid", Assert.Single(back.Options.DomainRules).Value);
    }

    [Fact]
    public void StockToStockAndBackPreserveDormantCustomDnsTextWithoutActivatingIt()
    {
        var baseline = new WindowsNetworkOptions { DnsProfile = DnsProfile.Privacy, CustomDnsEndpoint = "https://dormant-fixture.invalid/opaque" };
        var intake = Capture(baseline, new Override(Slot.Wifi, DnsProfile.AdBlock, false));
        var stock = Assert.IsType<Proposal>(RecordAndPlan(intake, Revision, Wifi()));
        Assert.Equal(DnsProfile.AdBlock, stock.Options.DnsProfile);
        Assert.Equal(baseline.CustomDnsEndpoint, stock.Options.CustomDnsEndpoint);
        var revert = Assert.IsType<Proposal>(RecordAndPlan(intake, Revision + 1, Other, DnsProfile.AdBlock));
        Assert.Equal(DnsProfile.Privacy, revert.Options.DnsProfile);
        Assert.Equal(baseline.CustomDnsEndpoint, revert.Options.CustomDnsEndpoint);
        Assert.Null(RecordAndPlan(intake, Revision + 2, Wifi(), DnsProfile.Custom));
    }

    [Theory]
    [InlineData("different-owner-same-numbers")]
    [InlineData("stale-caller-claims-prior-revision")]
    [InlineData("replaced-live-token")]
    [InlineData("cancel-original")]
    [InlineData("cancel-original-with-live-replacement")]
    [InlineData("stop-owner-while-original-live")]
    public async Task AProposalRemainsBoundToRecordedAuthorityAfterFakePreflight(string scenario)
    {
        using var lifetime = new CancellationTokenSource();
        using var original = new CancellationTokenSource();
        using var replacement = new CancellationTokenSource();
        var intake = Connection.Intake.CaptureCommitted(Generation, lifetime.Token, Baseline(), [new(Slot.Wifi, DnsProfile.AdBlock, true)]);
        Assert.True(intake.RecordLatest(Revision, Wifi()));
        var proposal = Assert.IsType<Proposal>(Plan(intake, Revision, token: original.Token));
        Assert.True(proposal.IsCurrent(intake.Owner, Revision, original.Token));

        var gate = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        var currentOwner = intake.Owner;
        var currentToken = original.Token;
        async Task<bool> IsStillCurrentAfterFakePreflight()
        {
            await gate.Task;
            return proposal.IsCurrent(currentOwner, Revision, currentToken);
        }
        var completion = IsStillCurrentAfterFakePreflight();
        switch (scenario)
        {
            case "different-owner-same-numbers":
                var other = Connection.Intake.CaptureCommitted(Generation, lifetime.Token, Baseline(), [new(Slot.Wifi, DnsProfile.AdBlock, true)]);
                Assert.True(other.RecordLatest(Revision, Wifi()));
                currentOwner = other.Owner;
                break;
            case "stale-caller-claims-prior-revision":
                Assert.True(intake.RecordLatest(Revision + 1, default));
                break;
            case "replaced-live-token":
                currentToken = replacement.Token;
                break;
            case "cancel-original":
                original.Cancel();
                break;
            case "cancel-original-with-live-replacement":
                original.Cancel();
                currentToken = replacement.Token;
                break;
            case "stop-owner-while-original-live":
                lifetime.Cancel();
                break;
            default:
                throw new ArgumentException("Unexpected synthetic scenario.", nameof(scenario));
        }
        gate.SetResult();
        Assert.False(await completion);
        if (original.IsCancellationRequested)
            Assert.Throws<OperationCanceledException>(() => { _ = Plan(intake, Revision, token: original.Token); });
        if (lifetime.IsCancellationRequested)
        {
            Assert.False(intake.RecordLatest(Revision + 2, Wifi()));
            Assert.Null(Plan(intake, Revision, token: original.Token));
        }
    }

    [Fact]
    public void RejectsInvalidLeaseUnsupportedOverrideAndTooManySlots()
    {
        Assert.Throws<ArgumentOutOfRangeException>(() => Connection.Intake.CaptureCommitted(0, _lifetime.Token, Baseline(), []));
        Assert.Throws<ArgumentException>(() => Connection.Intake.CaptureCommitted(Generation, CancellationToken.None, Baseline(), []));
        Assert.Throws<ArgumentOutOfRangeException>(() => Capture(Baseline((RoutingMode)99)));
        Assert.Throws<ArgumentException>(() => Capture(Baseline(), new Override((Slot)99, null, true)));
        Assert.Throws<ArgumentException>(() => Capture(Baseline(), new Override(Slot.Wifi, DnsProfile.Custom, null)));
        Assert.Throws<ArgumentException>(() => Capture(Baseline(), new Override(Slot.Wifi, (DnsProfile)99, null)));
        Assert.Throws<ArgumentException>(() => Capture(Baseline(), new(Slot.Wifi, null, false), new(Slot.Wifi, null, true)));
        Assert.Throws<ArgumentException>(() => Capture(Baseline(),
            new(Slot.Wifi, null, false), new(Slot.TrustedWifi, null, true), new(Slot.Cellular, null, false),
            new(Slot.MeteredWifi, null, true), new(Slot.MeteredWifi, null, false)));
    }
}
