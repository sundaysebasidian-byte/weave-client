namespace Weave.Windows.Core;

/// <summary>One owner for deliberate stop recovery or an unexpected core-exit callback.</summary>
internal sealed class CoreExitRecoveryOwner
{
    private readonly object _gate = new();
    private Explicit? _explicit;

    // The model connection gate already serializes deliberate operations.
    // Wait for a recovery that entered before the deliberate operation, then
    // prevent its synchronous exit callback from doing competing recovery.
    internal IDisposable BeginExplicit()
    {
        lock (_gate)
        {
            if (_explicit is not null) throw new InvalidOperationException("Explicit core recovery is already owned.");
            return _explicit = new(this);
        }
    }

    // Never await or read native core readiness here: Process.Exited can be
    // called while the Process instance lock is held. The work only updates
    // current model evidence and uses the existing independent proxy adapter.
    internal bool TryUnexpected(Func<bool> recover)
    {
        lock (_gate)
        {
            if (_explicit is not null) return false;
            return recover();
        }
    }

    private sealed class Explicit(CoreExitRecoveryOwner owner) : IDisposable
    {
        public void Dispose()
        {
            lock (owner._gate)
                if (ReferenceEquals(owner._explicit, this)) owner._explicit = null;
        }
    }
}
