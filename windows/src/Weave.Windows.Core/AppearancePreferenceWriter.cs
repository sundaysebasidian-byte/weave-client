namespace Weave.Windows.Core;

// A single writer preserves the order of durable replacements without
// making a theme click wait for disk write-through/flush. Keep at most one
// queued setting while the active write is in flight.
internal sealed class AppearancePreferenceWriter(Action<AppearanceSetting> write, Action<long> failed)
{
    // Native replacement can return ACCESS_DENIED even when an existing
    // reader shared delete access. Retry a bounded latest preference only.
    private static readonly int[] RetryDelaysMs = [20, 50, 100, 200, 400];
    private readonly object _gate = new();
    private (AppearanceSetting Setting, long Revision)? _pending;
    private Task? _worker;
    private long _revision;
    private bool _closed;

    internal long Request(AppearanceSetting setting)
    {
        lock (_gate)
        {
            if (_closed) throw new InvalidOperationException("Appearance writer closed.");
            var revision = ++_revision;
            _pending = (setting, revision);
            // A newly accepted choice interrupts any obsolete retry delay.
            Monitor.Pulse(_gate);
            _worker ??= Task.Run(WritePending);
            return revision;
        }
    }

    internal bool IsLatest(long revision)
    {
        lock (_gate) return revision == _revision;
    }

    internal Task CloseAndDrainAsync()
    {
        lock (_gate)
        {
            _closed = true;
            return _worker ?? Task.CompletedTask;
        }
    }

    private void WritePending()
    {
        while (true)
        {
            (AppearanceSetting Setting, long Revision) next;
            lock (_gate)
            {
                if (_pending is not { } value)
                {
                    _worker = null;
                    return;
                }
                next = value;
                _pending = null;
            }

            WriteLatestWithRetry(next.Setting, next.Revision);
        }
    }

    private static bool IsTransientReplacementFailure(Exception error) =>
        (error is IOException or UnauthorizedAccessException) &&
        error.HResult is unchecked((int)0x80070005) or unchecked((int)0x80070020) or unchecked((int)0x80070021);

    private bool WaitToRetry(long revision, int milliseconds)
    {
        lock (_gate)
        {
            if (revision != _revision) return false;
            // Monitor.Wait releases the lock. UI requests remain immediate and
            // wake the writer to process a newer setting rather than retry stale data.
            Monitor.Wait(_gate, milliseconds);
            return revision == _revision;
        }
    }

    private void WriteLatestWithRetry(AppearanceSetting setting, long revision)
    {
        for (var attempt = 0; ; attempt++)
        {
            try { write(setting); return; }
            catch (Exception error)
            {
                if (attempt < RetryDelaysMs.Length && IsTransientReplacementFailure(error))
                {
                    if (!WaitToRetry(revision, RetryDelaysMs[attempt])) return;
                    continue;
                }

                // A permanent error or exhausted bounded retry is still
                // reported honestly. The previous atomic record remains intact.
                System.Diagnostics.Debug.WriteLine("Appearance persistence failed: " + error.GetType().Name);
                if (IsLatest(revision))
                    try { failed(revision); }
                    catch (Exception feedbackError)
                    { System.Diagnostics.Debug.WriteLine("Appearance feedback failed: " + feedbackError.GetType().Name); }
                return;
            }
        }
    }
}
