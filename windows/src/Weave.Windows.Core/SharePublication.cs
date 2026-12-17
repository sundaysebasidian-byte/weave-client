namespace Weave.Windows.Core;

/// <summary>Serializes ownership on the caller's UI context. Pending work never owns visible sharing UI.</summary>
internal sealed class SharePublication<T> where T : class, IAsyncDisposable
{
    internal sealed class Intent
    {
        internal readonly CancellationTokenSource Cancellation = new();
        internal readonly TaskCompletionSource Finished = new(TaskCreationOptions.RunContinuationsAsynchronously);
    }

    private readonly HashSet<Task> _retiring = [];
    private Intent? _running;
    private bool _closing;
    internal T? Active { get; private set; }
    internal Task InFlight => _running?.Finished.Task ?? Task.CompletedTask;

    internal Intent? TryBegin() => !_closing && _running is null ? _running = new() : null;

    internal bool IsCurrent(Intent intent) =>
        !_closing && ReferenceEquals(_running, intent) && !intent.Cancellation.IsCancellationRequested;

    internal void Invalidate() => _running?.Cancellation.Cancel();

    internal void Finish(Intent intent)
    {
        if (!ReferenceEquals(_running, intent)) return;
        _running = null;
        intent.Cancellation.Dispose();
        intent.Finished.TrySetResult();
    }

    internal Task ClearAsync(Action clear) => ClearOwnedAsync(clear);

    internal Task ClearIfActiveAsync(T expected, Action clear) =>
        ReferenceEquals(Active, expected) ? ClearOwnedAsync(clear) : Task.CompletedTask;

    internal async Task CloseAsync(Action clear)
    {
        _closing = true;
        var publishing = InFlight;
        try
        {
            try { Invalidate(); }
            finally { await ClearOwnedAsync(clear); }
        }
        finally
        {
            // No new intent can enter. A prior intent may still own a late factory result.
            await publishing;
            await Task.WhenAll(_retiring);
        }
    }

    private async Task ClearOwnedAsync(Action clear)
    {
        if (Active is not { } old)
        {
            clear();
            return;
        }
        // Register actual disposal before detachment, including synchronous UI reentry.
        var settled = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        _retiring.Add(settled.Task);
        Active = null;
        try { clear(); }
        finally
        {
            try { await old.DisposeAsync(); }
            finally
            {
                _retiring.Remove(settled.Task);
                // The owning call still observes disposal faults; close waits for settlement.
                settled.SetResult();
            }
        }
    }

    internal async Task StageAsync<TVisual>(Intent intent, Func<bool> eligible, Func<Task<T>> create,
        Func<T, Task<TVisual>> render, Func<T, bool> alive, Action clear, Action<T, TVisual> publish)
    {
        bool Allowed() => IsCurrent(intent) && eligible();
        T? pending = null;
        try
        {
            if (!Allowed()) return;
            await ClearOwnedAsync(clear);
            if (!Allowed()) return;
            // Don't abandon a successful constructor: only this continuation owns its result.
            pending = await create();
            if (!Allowed() || !alive(pending)) return;

            // On Stop/cancel, release the staged server even if QR generation hasn't completed.
            var rendering = render(pending);
            TVisual visual;
            try { visual = await rendering.WaitAsync(intent.Cancellation.Token); }
            catch (OperationCanceledException) when (!IsCurrent(intent))
            {
                _ = ObserveDiscardedRenderAsync(rendering);
                return;
            }
            if (!Allowed() || !alive(pending) || Active is not null) return;

            var server = pending;
            Active = server;
            pending = null; // Transfer exactly one owner before synchronous publication/observation.
            try { publish(server, visual); }
            catch
            {
                await ClearIfActiveAsync(server, clear);
                throw;
            }
        }
        finally { if (pending is not null) await pending.DisposeAsync(); }
    }

    private static async Task ObserveDiscardedRenderAsync(Task rendering)
    {
        try { await rendering; }
        catch { /* Its obsolete visual/error must not reach sharing UI. */ }
    }
}
