namespace Weave.Windows.Core;

// One dispatcher-owned generic cancellable operation. A retired presentation
// can never request cancellation of the next operation. Request callbacks are
// dispatched asynchronously; the owner must drain them before disposing CTS.
internal sealed class OperationCancellationTicket(CancellationTokenSource source)
{
    private Task? _dispatch;
    internal bool IsRequested => source.IsCancellationRequested;
    internal bool Owns(CancellationTokenSource? current) => ReferenceEquals(source,current);

    internal bool Request(CancellationTokenSource? current,bool closing)
    {
        if(closing || !Owns(current)) return false;
        if(source.IsCancellationRequested) return true;
        // CancelAsync marks the token immediately but runs registered
        // callbacks asynchronously; don't stall the desktop dispatcher.
        _dispatch=source.CancelAsync();
        return true;
    }

    internal async Task<bool> DrainAsync()
    {
        if(_dispatch is null) return true;
        try { await _dispatch.ConfigureAwait(false); return true; }
        catch(Exception) { return false; } // Never expose callback details or claim rollback.
    }
}
