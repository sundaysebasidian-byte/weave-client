namespace Weave.Windows.Core;

// One visible camera modal owns a provisional result. Worker callbacks can
// read CanCapture; only the dispatcher opens, accepts, or closes the modal.
// No native camera operation happens while holding this state lock.
internal sealed class CameraScanLease
{
    private enum Stage { Created, Open, Found, AcceptedClosing, Canceled, Finished }
    private readonly object _gate = new();
    private Stage _stage;
    private string? _result;

    internal bool CanCapture { get { lock (_gate) return _stage == Stage.Open; } }
    internal bool IsFinished { get { lock (_gate) return _stage == Stage.Finished; } }

    internal bool TryOpen()
    {
        lock (_gate)
        {
            if (_stage != Stage.Created) return false;
            _stage = Stage.Open;
            return true;
        }
    }

    internal bool TryAccept(string value)
    {
        lock (_gate)
        {
            if (_stage != Stage.Open || value is null) return false;
            _result = value;
            _stage = Stage.Found;
            return true;
        }
    }

    // A user close before a queued Found callback wins. A result selected
    // by this visible owner still needs the actual matching closing event.
    internal void Closing()
    {
        lock (_gate)
        {
            if (_stage == Stage.Found) _stage = Stage.AcceptedClosing;
            else if (_stage is Stage.Created or Stage.Open)
            {
                _result = null;
                _stage = Stage.Canceled;
            }
        }
    }

    internal void Cancel()
    {
        lock (_gate)
        {
            if (_stage == Stage.Finished) return;
            _result = null;
            _stage = Stage.Canceled;
        }
    }

    // Only after the actual dialog close and owned camera cleanup settled.
    // A canceled window or unconfirmed release must not authorize a QR.
    internal string? CompleteAfterCleanup(bool cleanupSucceeded, bool ownerCurrent)
    {
        lock (_gate)
        {
            var result = cleanupSucceeded && ownerCurrent && _stage == Stage.AcceptedClosing ? _result : null;
            _result = null;
            _stage = Stage.Finished;
            return result;
        }
    }
}

// Dispatcher-owned one-session slot and shutdown join. Release only after a
// completed lease; uncertain camera release blocks another same-process scan.
internal sealed class CameraScanSlot
{
    private CameraScanLease? _owner;
    private TaskCompletionSource? _completion;
    internal bool CleanupUnconfirmed { get; private set; }
    internal Task Drain => _completion?.Task ?? Task.CompletedTask;

    internal CameraScanLease? TryBegin()
    {
        if (_owner is not null || CleanupUnconfirmed) return null;
        _completion = new(TaskCreationOptions.RunContinuationsAsynchronously);
        return _owner = new CameraScanLease();
    }

    internal bool IsOwner(CameraScanLease owner) => ReferenceEquals(_owner, owner);

    internal bool End(CameraScanLease owner, bool cleanupConfirmed)
    {
        if (!IsOwner(owner)) return false;
        if (!owner.IsFinished) throw new InvalidOperationException("Camera owner cannot be released before its cleanup boundary.");
        CleanupUnconfirmed |= !cleanupConfirmed;
        _owner = null;
        var completion = _completion;
        _completion = null;
        completion?.TrySetResult();
        return true;
    }
}

// Native frame callback ownership. A stop first fences new work, then the
// reader/capture disposer waits for the actual active callback to finish.
internal sealed class CameraFrameGate
{
    private readonly object _gate = new();
    private bool _busy, _stopping;
    private TaskCompletionSource? _drain;

    internal bool TryEnter()
    {
        lock (_gate)
        {
            if (_busy || _stopping) return false;
            _busy = true;
            return true;
        }
    }

    internal bool CanPublish { get { lock (_gate) return _busy && !_stopping; } }

    internal bool TryRetireForResult()
    {
        lock (_gate)
        {
            if (!_busy || _stopping) return false;
            _stopping = true;
            return true;
        }
    }

    internal void Leave()
    {
        TaskCompletionSource? signal;
        lock (_gate)
        {
            if (!_busy) throw new InvalidOperationException("No owned camera frame.");
            _busy = false;
            signal = _drain;
            _drain = null;
        }
        signal?.TrySetResult();
    }

    internal Task StopAndDrainAsync()
    {
        lock (_gate)
        {
            _stopping = true;
            return !_busy ? Task.CompletedTask : (_drain ??= new(TaskCreationOptions.RunContinuationsAsynchronously)).Task;
        }
    }
}
