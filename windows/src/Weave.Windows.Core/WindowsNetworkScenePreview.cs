using static Weave.Windows.Core.WindowsNetworkScenePolicy;

namespace Weave.Windows.Core;

/// <summary>One read-only advisory. The read slot belongs to the actual worker, not the UI wait.</summary>
internal sealed class WindowsNetworkScenePreview
{
    internal enum Category { Wifi, MeteredWifi, Cellular }
    internal sealed record Session(long Generation, ConnectionEndpoint Endpoint, object Backend, WindowsNetworkOptions Baseline);
    internal sealed class Request(Session owner, long networkRevision, CancellationToken viewLifetime)
    {
        // Registrations are disposed by the scoped UI/worker consumers. Never expose the
        // source or a wait handle, or race disposing it against a consumer registering.
        private readonly CancellationTokenSource _retirement = new();
        internal Session Owner { get; } = owner;
        internal long NetworkRevision { get; } = networkRevision;
        internal CancellationToken Lifetime => _retirement.Token;
        internal bool ViewCancelled => viewLifetime.IsCancellationRequested;
        internal void Retire() => _ = _retirement.CancelAsync();
    }
    internal sealed record Advice(Request Request, Category Network, Applied Current, Applied Suggested, bool RuleMode);
    internal sealed record Read(Request Request, Task<Advice?> Completion);

    private readonly object _gate = new();
    private long _generation;
    private long _minimumRevision;
    private Session? _owner;
    private Request? _latest;
    private Request? _worker;

    internal void Commit(ConnectionEndpoint endpoint, object backend, WindowsNetworkOptions options)
    {
        // The policy never retains DNS URLs, route lists or adapter identifiers.
        var baseline = new WindowsNetworkOptions {
            RoutingMode = options.RoutingMode, DnsProfile = options.DnsProfile, ChinaDirect = options.ChinaDirect
        };
        lock (_gate)
        {
            _generation = _generation == long.MaxValue ? 1 : _generation + 1;
            _owner = new(_generation, endpoint, backend, baseline);
            InvalidateLocked();
        }
    }

    // Null means the actual serialized Stop; an exit event supplies its exact old backend object.
    internal void Retire(object? backend = null)
    {
        lock (_gate)
        {
            if (backend is not null && !ReferenceEquals(_owner?.Backend, backend)) return;
            _owner = null;
            InvalidateLocked();
        }
    }

    internal void InvalidateOlderThan(long revision)
    {
        lock (_gate)
        {
            _minimumRevision = Math.Max(_minimumRevision, revision);
            if (_latest is { } request && request.NetworkRevision < _minimumRevision) InvalidateLocked();
        }
    }

    private void InvalidateLocked()
    {
        // .NET CancelAsync sets the token synchronously, but callbacks do not run inline.
        // In particular, Stop never waits for the UI or the native reader.
        _latest?.Retire();
        _latest = null;
    }

    internal Read? StartRead(ConnectionEndpoint? endpoint, object? backend, long revision, DnsProfile? dns,
        bool? chinaDirect, Func<Connection.Intake, CancellationToken, long?> sample, CancellationToken token)
    {
        Request request;
        lock (_gate)
        {
            if (_worker is not null || token.IsCancellationRequested || revision < _minimumRevision ||
                _owner is not { } owner || !ReferenceEquals(owner.Endpoint, endpoint) ||
                !ReferenceEquals(owner.Backend, backend) || !Enum.IsDefined(owner.Baseline.DnsProfile) ||
                !Enum.IsDefined(owner.Baseline.RoutingMode) ||
                dns is not (null or DnsProfile.Privacy or DnsProfile.AdBlock or DnsProfile.Family)) return null;
            InvalidateLocked();
            _latest = _worker = request = new(owner, revision, token);
        }

        var lifetime = CancellationTokenSource.CreateLinkedTokenSource(token, request.Lifetime);
        // Do not pass a cancellable scheduler token: even queued cancellation must
        // execute the finally that yields the slot. If the scheduler itself throws,
        // fail closed; a possibly queued callback still owns this slot until it exits.
        Task<Advice?> work;
        try
        {
            work = Task.Run(() =>
            {
                try { return Evaluate(request, dns, chinaDirect, sample, lifetime.Token); }
                finally
                {
                    lifetime.Dispose();
                    lock (_gate) _worker = null;
                }
            });
        }
        catch (TaskSchedulerException)
        {
            request.Retire();
            return null;
        }
        // The view can timeout or close before work faults; no exception text or profile escapes.
        _ = work.ContinueWith(static faulted => { _ = faulted.Exception; }, CancellationToken.None,
            TaskContinuationOptions.OnlyOnFaulted | TaskContinuationOptions.ExecuteSynchronously, TaskScheduler.Default);
        return new(request, work);
    }

    internal bool IsCurrent(Request request, ConnectionEndpoint? endpoint, object? backend, long revision)
    {
        lock (_gate)
        {
            return !request.ViewCancelled && !request.Lifetime.IsCancellationRequested && ReferenceEquals(_latest, request) &&
                ReferenceEquals(_owner, request.Owner) && ReferenceEquals(request.Owner.Endpoint, endpoint) &&
                ReferenceEquals(request.Owner.Backend, backend) && request.NetworkRevision == revision;
        }
    }

    private Advice? Evaluate(Request request, DnsProfile? dns, bool? chinaDirect,
        Func<Connection.Intake, CancellationToken, long?> sample, CancellationToken lifetime)
    {
        var owner = request.Owner;
        if (lifetime.IsCancellationRequested || !IsCurrent(request, owner.Endpoint, owner.Backend, request.NetworkRevision))
            return null;
        var intake = Connection.Intake.CaptureCommitted(owner.Generation, lifetime, owner.Baseline,
            [new(Slot.Wifi, dns, chinaDirect), new(Slot.Cellular, dns, chinaDirect)]);
        // The platform reader checks BOTH the intake (linked view/owner token) and
        // this raw owner token before its second getter. The raw token is already
        // cancelled at the Stop fence, independent of callback dispatch.
        var sampled = sample(intake, request.Lifetime);
        if (sampled is not { } revision || !intake.Owner.TryReadCurrent(revision, out var facts)) return null;
        Category? category = facts switch
        {
            { Link: Transport.Wifi, WifiMetered: false, Trust: WifiTrust.NoTrustedMatch } => Category.Wifi,
            { Link: Transport.Wifi, WifiMetered: true, Trust: WifiTrust.NoTrustedMatch } => Category.MeteredWifi,
            { Link: Transport.Cellular, WifiMetered: null, Trust: WifiTrust.Unknown } => Category.Cellular,
            _ => null
        };
        if (category is not { } known || lifetime.IsCancellationRequested) return null;
        var baseline = Applied.From(owner.Baseline);
        var proposal = intake.Policy.Plan(intake.Owner, revision, baseline, lifetime);
        if (!intake.Owner.TryReadCurrent(revision, out _) || lifetime.IsCancellationRequested ||
            !IsCurrent(request, owner.Endpoint, owner.Backend, request.NetworkRevision)) return null;
        return new(request, known, baseline, proposal is null ? baseline : Applied.From(proposal.Options),
            owner.Baseline.RoutingMode == RoutingMode.Rule);
    }
}
