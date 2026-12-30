namespace Weave.Windows.Core;

// A single writer preserves the order of durable replacements without
// making a theme click wait for disk write-through/flush. Keep at most one
// queued setting while the active write is in flight.
internal sealed class AppearancePreferenceWriter(Action<AppearanceSetting> write, Action<long> failed)
{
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

            try { write(next.Setting); }
            catch (Exception error)
            {
                // Preference persistence is best-effort. A failed writer
                // must not poison the queue or suppress the newest request.
                System.Diagnostics.Debug.WriteLine("Appearance persistence failed: " + error.GetType().Name);
                if (IsLatest(next.Revision))
                    try { failed(next.Revision); }
                    catch (Exception feedbackError)
                    { System.Diagnostics.Debug.WriteLine("Appearance feedback failed: " + feedbackError.GetType().Name); }
            }
        }
    }
}
