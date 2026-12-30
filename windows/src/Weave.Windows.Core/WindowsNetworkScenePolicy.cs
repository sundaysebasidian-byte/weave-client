namespace Weave.Windows.Core;

/// <summary>
/// Offline proposal only. Capture known-successful options at the connection owner;
/// never feed pending settings changes or a guessed link into this policy.
/// </summary>
internal sealed class WindowsNetworkScenePolicy
{
    internal enum Transport { Unknown, Wifi, Cellular, Other }
    internal enum Slot { Wifi, Cellular, TrustedWifi, MeteredWifi }
    internal enum WifiTrust { Unknown, NoTrustedMatch, VerifiedSameWifi }
    internal readonly record struct Override(Slot Kind, DnsProfile? Dns, bool? ChinaDirect);
    internal readonly record struct Applied(DnsProfile Dns, bool ChinaDirect)
    {
        internal static Applied From(WindowsNetworkOptions options) => new(options.DnsProfile, options.ChinaDirect);
    }

    // A source value alone conveys no freshness or provenance. The existing
    // connection's intake must derive it from the same positively identified link.
    internal readonly record struct ObservationFacts(Transport Link, bool? WifiMetered, WifiTrust Trust);

    internal sealed class Connection
    {
        private readonly object _observationGate = new();
        private long _latestRevision;
        private ObservationFacts _latestFacts;
        private bool _hasCurrentObservation;

        internal long Generation { get; }
        internal CancellationToken Lifetime { get; }

        // The lifecycle owner keeps this intake and passes only its read-only lease
        // to planners. A second intake cannot attach to an existing connection.
        internal sealed class Intake
        {
            internal Connection Owner { get; }
            internal WindowsNetworkScenePolicy Policy { get; }

            private Intake(Connection owner, WindowsNetworkScenePolicy policy) => (Owner, Policy) = (owner, policy);

            internal static Intake CaptureCommitted(long generation, CancellationToken lifetime,
                WindowsNetworkOptions committedOptions, IReadOnlyList<Override> overrides)
            {
                var owner = new Connection(generation, lifetime);
                return new(owner, new WindowsNetworkScenePolicy(owner, committedOptions, overrides));
            }

            // Record ambiguous facts too, to invalidate a prior proposal without
            // suggesting a new one. There is no OS trust check in this passive API.
            internal bool RecordLatest(long revision, ObservationFacts facts) => Owner.RecordLatest(revision, facts);

            // Fence old evidence before acquisition: read-only platform calls can
            // complete out of order. An exception/cancellation leaves no evidence.
            // A null receipt means no current evidence was accepted.
            internal long? Sample(Func<ObservationFacts> read, CancellationToken token)
            {
                ArgumentNullException.ThrowIfNull(read);
                long revision;
                lock (Owner._observationGate)
                {
                    if (Owner.Lifetime.IsCancellationRequested || token.IsCancellationRequested) return null;
                    revision = checked(Owner._latestRevision + 1);
                    Owner._latestRevision = revision;
                    Owner._latestFacts = default;
                    Owner._hasCurrentObservation = false;
                }

                if (Owner.Lifetime.IsCancellationRequested || token.IsCancellationRequested) return null;
                // Never invoke OS APIs or caller code while holding the gate.
                var facts = read();

                lock (Owner._observationGate)
                {
                    if (Owner._latestRevision != revision || Owner.Lifetime.IsCancellationRequested ||
                        token.IsCancellationRequested) return null;
                    Owner._latestFacts = facts;
                    Owner._hasCurrentObservation = true;
                    return revision;
                }
            }
        }

        private Connection(long generation, CancellationToken lifetime)
        {
            if (generation <= 0) throw new ArgumentOutOfRangeException(nameof(generation));
            if (!lifetime.CanBeCanceled) throw new ArgumentException("Connection lifetime must be cancellable.", nameof(lifetime));
            Generation = generation;
            Lifetime = lifetime;
        }

        private bool RecordLatest(long revision, ObservationFacts facts)
        {
            lock (_observationGate)
            {
                if (Lifetime.IsCancellationRequested || revision <= _latestRevision) return false;
                _hasCurrentObservation = true;
                _latestFacts = facts;
                _latestRevision = revision;
                return true;
            }
        }

        internal bool TryReadCurrent(long revision, out ObservationFacts facts)
        {
            lock (_observationGate)
            {
                if (Lifetime.IsCancellationRequested || !_hasCurrentObservation || revision <= 0 || revision != _latestRevision)
                {
                    facts = default;
                    return false;
                }
                facts = _latestFacts;
                return true;
            }
        }
    }

    internal sealed class Proposal
    {
        private readonly Connection _owner;
        private readonly CancellationToken _operation;

        internal long Generation => _owner.Generation;
        internal long Revision { get; }
        internal WindowsNetworkOptions Options { get; }

        private Proposal(Connection owner, long revision, CancellationToken operation, WindowsNetworkOptions options)
            => (_owner, Revision, _operation, Options) = (owner, revision, operation, options);

        internal static Proposal? Decide(WindowsNetworkScenePolicy policy, Connection activeOwner,
            long newestRevision, Applied? knownApplied, CancellationToken token)
        {
            token.ThrowIfCancellationRequested();
            if (!policy._hasOverrides || !ReferenceEquals(activeOwner, policy._owner) ||
                knownApplied is not { } applied || !Enum.IsDefined(applied.Dns) ||
                (applied.Dns == DnsProfile.Custom && policy._baseline.DnsProfile != DnsProfile.Custom) ||
                !activeOwner.TryReadCurrent(newestRevision, out var current) ||
                !policy.TryChoose(current, out var selected))
                return null;

            var baseline = policy._baseline;
            var dns = selected?.Dns ?? baseline.DnsProfile;
            bool ruleMode = baseline.RoutingMode == RoutingMode.Rule;
            bool chinaDirect = (ruleMode ? selected?.ChinaDirect : null) ?? baseline.ChinaDirect;
            // Public Mihomo emits domestic direct rules and loads their data only in Rule mode.
            if (dns == applied.Dns && (!ruleMode || chinaDirect == applied.ChinaDirect)) return null;

            var options = Copy(baseline, baseline.DomainRules, new(dns, chinaDirect));
            token.ThrowIfCancellationRequested();
            return activeOwner.TryReadCurrent(newestRevision, out _)
                ? new Proposal(activeOwner, newestRevision, token, options) : null;
        }

        // Only a freshness check, not a reservation or atomic activation. The owner
        // still prevalidates readiness and serializes replacement with stop/rollback.
        internal bool IsCurrent(Connection activeOwner, long newestRevision, CancellationToken token) =>
            ReferenceEquals(_owner, activeOwner) && Revision == newestRevision && token == _operation &&
            !_operation.IsCancellationRequested && _owner.TryReadCurrent(Revision, out _);
    }

    private readonly Connection _owner;
    private readonly WindowsNetworkOptions _baseline;
    private readonly Override?[] _overrides = new Override?[4];
    private readonly bool _hasOverrides;

    private WindowsNetworkScenePolicy(Connection owner, WindowsNetworkOptions committedOptions,
        IReadOnlyList<Override> overrides)
    {
        ArgumentNullException.ThrowIfNull(owner);
        ArgumentNullException.ThrowIfNull(committedOptions);
        ArgumentNullException.ThrowIfNull(overrides);
        owner.Lifetime.ThrowIfCancellationRequested();
        if (!Enum.IsDefined(committedOptions.RoutingMode) || !Enum.IsDefined(committedOptions.DnsProfile))
            throw new ArgumentOutOfRangeException(nameof(committedOptions));
        if (overrides.Count > _overrides.Length) throw new ArgumentException("Too many scene overrides.", nameof(overrides));
        foreach (var item in overrides)
        {
            var slot = (int)item.Kind;
            if ((uint)slot >= (uint)_overrides.Length || !Enum.IsDefined(item.Kind) ||
                item.Dns is { } dns && dns is not (DnsProfile.Privacy or DnsProfile.AdBlock or DnsProfile.Family))
                throw new ArgumentException("Unsupported scene override.", nameof(overrides));
            if (_overrides[slot] is not null) throw new ArgumentException("Duplicate scene override.", nameof(overrides));
            _overrides[slot] = item;
        }
        _hasOverrides = _overrides.Any(item => item is { } rule && (rule.Dns is not null || rule.ChinaDirect is not null));
        _owner = owner;
        var rules = Array.AsReadOnly(committedOptions.DomainRules.ToArray());
        _baseline = Copy(committedOptions, rules, Applied.From(committedOptions));
    }

    internal Proposal? Plan(Connection activeOwner, long newestRevision, Applied? knownApplied, CancellationToken token)
        => Proposal.Decide(this, activeOwner, newestRevision, knownApplied, token);

    private bool TryChoose(ObservationFacts current, out Override? selected)
    {
        selected = null;
        // Wi-Fi evidence has to describe the same selected physical link. Conflicting
        // signals must be reconciled by the owner, never treated as trusted here.
        if (current.Link != Transport.Wifi && (current.WifiMetered is not null || current.Trust != WifiTrust.Unknown))
            return false;
        switch (current.Link)
        {
            case Transport.Cellular: // never inherits any Wi-Fi override
                selected = _overrides[(int)Slot.Cellular];
                return true;
            case Transport.Other: // observed and classified physical link: revert to the owned baseline
                return true;
            case Transport.Wifi when current.WifiMetered is { } metered &&
                current.Trust is WifiTrust.NoTrustedMatch or WifiTrust.VerifiedSameWifi:
                var slot = current.Trust == WifiTrust.VerifiedSameWifi ? Slot.TrustedWifi : metered ? Slot.MeteredWifi : Slot.Wifi;
                selected = _overrides[(int)slot] ?? _overrides[(int)Slot.Wifi];
                return true;
            default: // stale/absent observations never force a restart or revert
                return false;
        }
    }

    private static WindowsNetworkOptions Copy(WindowsNetworkOptions source, IReadOnlyList<DomainRoute> rules,
        Applied effective) => new()
    {
        RoutingMode = source.RoutingMode,
        EnableTun = source.EnableTun,
        Ipv6Enabled = source.Ipv6Enabled,
        BlockUdpStun = source.BlockUdpStun,
        ChinaDirect = effective.ChinaDirect,
        DnsProfile = effective.Dns,
        // Preserve the dormant text too. Existing runtime code consumes it only when DNS is Custom;
        // a scene cannot request Custom or supply a replacement endpoint.
        CustomDnsEndpoint = source.CustomDnsEndpoint,
        GeoDataDirectory = source.GeoDataDirectory,
        ChainEntrySubscriptionId = source.ChainEntrySubscriptionId,
        ChainEntryNodeId = source.ChainEntryNodeId,
        DomainRules = rules,
    };
}
