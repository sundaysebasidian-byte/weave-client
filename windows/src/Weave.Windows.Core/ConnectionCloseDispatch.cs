namespace Weave.Windows.Core;

// A close request is irreversible once the controller has accepted it. Bind
// the dispatch to the inspector's observed endpoint and network revision
// after the shared connection semaphore actually admits this waiter.
internal static class ConnectionCloseDispatch
{
    internal static async Task<bool> TryDispatchAsync(SemaphoreSlim gate, DiagnosticEvidenceIdentity owner,
        Func<long> readRevision, Func<ConnectionEndpoint?> readEndpoint, Func<bool> isConnected,
        Func<CancellationToken, Task> send, CancellationToken token)
    {
        await gate.WaitAsync(token).ConfigureAwait(false);
        try
        {
            token.ThrowIfCancellationRequested();
            if (DiagnosticEvidenceIdentity.IsHistoricalAtPreview(false, true, owner,
                readRevision, readEndpoint, isConnected)) return false;
            // Cancellation may become observable during current-owner reads.
            token.ThrowIfCancellationRequested();
            await send(token).ConfigureAwait(false);
            return true;
        }
        finally { gate.Release(); }
    }
}
