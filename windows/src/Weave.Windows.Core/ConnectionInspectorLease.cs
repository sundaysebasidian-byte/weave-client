namespace Weave.Windows.Core;

// One dispatcher-owned modal, not a reusable connection identity. A network
// revision changes the meaning of the observed snapshot even if the endpoint
// object is unchanged. Retirement is permanent for this dialog; a fresh
// inspector needs a fresh lease. No network operation or timer belongs here.
internal sealed class ConnectionInspectorLease : IDisposable
{
    private readonly ConnectionEndpoint _endpoint;
    private readonly long _revision;
    private readonly CancellationToken _windowLife;
    private readonly CancellationTokenSource _life;
    private readonly CancellationToken _token;
    private bool _disposed;
    internal ConnectionInspectorLease(ConnectionEndpoint endpoint, long revision, CancellationToken windowLife)
    {
        _endpoint = endpoint;
        _revision = revision;
        _windowLife = windowLife;
        _life = CancellationTokenSource.CreateLinkedTokenSource(windowLife);
        _token = _life.Token;
    }

    internal CancellationToken Token => _token;
    internal bool IsRetired { get; private set; }
    internal bool IsClosed { get; private set; }

    private bool Matches(ConnectionEndpoint? current, long revision, bool connected) =>
        !_disposed && !IsRetired && connected &&
        ReferenceEquals(_endpoint, current) && _revision == revision;

    internal bool CanUse(ConnectionEndpoint? current, long revision, bool connected) =>
        !IsClosed && !_token.IsCancellationRequested && Matches(current, revision, connected);

    internal bool CanPublish(ConnectionEndpoint? current, long revision, bool connected, bool requestedApps, bool showApps) =>
        requestedApps == showApps && CanUse(current, revision, connected);

    // Called on the modal's dispatcher. Return true only on the first
    // retirement, so the UI clears the stale rows exactly once.
    internal bool TryRetireIfChanged(ConnectionEndpoint? current, long revision, bool connected)
    {
        if (IsClosed || _disposed || IsRetired || Matches(current, revision, connected)) return false;
        IsRetired = true;
        Cancel();
        return true;
    }

    // A reviewed draft may be handed off after normal dialog close cancels
    // reads. The same endpoint/revision and the window lifetime still matter.
    internal bool CanHandoff(ConnectionEndpoint? current, long revision, bool connected) =>
        !_windowLife.IsCancellationRequested && Matches(current, revision, connected);

    internal void Close()
    {
        if (IsClosed || _disposed) return;
        IsClosed = true;
        Cancel();
    }

    private void Cancel()
    {
        try { _life.Cancel(); }
        catch (AggregateException error)
        {
            // All cancellation callbacks were invoked. Their failures must
            // not re-enable stale actions or prevent owned UI retirement.
            System.Diagnostics.Debug.WriteLine("Inspector cancellation callback failed: " + error.GetType().Name);
        }
    }

    public void Dispose()
    {
        if (_disposed) return;
        Close();
        _disposed = true;
        _life.Dispose();
    }
}

// Dispatcher-only physical row mutation fence. A synchronous selection
// callback may discover stale ownership inside a native Items operation.
// Cancel the lease immediately, but clear only when all current mutations
// unwind. Do not admit a new mutation once clearing has been requested.
internal sealed class InspectorRowMutationFence(Action clear)
{
    private int _depth;
    private bool _clearRequested, _cleared;
    internal bool IsMutating => _depth != 0;

    internal void Mutate(Action mutation)
    {
        if (_clearRequested || _cleared) return;
        _depth++;
        try { mutation(); }
        finally
        {
            _depth--;
            Flush();
        }
    }

    internal void RequestClear()
    {
        if (_cleared || _clearRequested) return;
        _clearRequested = true;
        Flush();
    }

    private void Flush()
    {
        if (_depth != 0 || !_clearRequested || _cleared) return;
        _clearRequested = false;
        _cleared = true;
        clear();
    }
}
